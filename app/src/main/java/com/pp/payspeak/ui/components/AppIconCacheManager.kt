package com.pp.payspeak.ui.components

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Non-blocking permanent disk + memory Bitmap cache for BOTH:
 * 1. Remote PaySpeak R2 icons (`filesDir/app_icons/remote/<slug>.png`) — ZERO icons bundled in APK/AAB!
 *    Fetched once on demand over HTTPS, deduplicated across concurrent rows, and stored permanently
 *    in app internal storage (`filesDir`, NOT `cacheDir`) so icons are never re-downloaded.
 * 2. Local authentic Android icons from `PackageManager` or incoming payment notifications
 *    (`filesDir/app_icons/<hash>.png`).
 */
object AppIconCacheManager {

    private const val CACHE_DIR_NAME = "app_icons"
    private const val REMOTE_DIR_NAME = "remote"
    private const val REMOTE_VERSION_FILE = ".icons_version"
    @Volatile private var checkedVersion: Int = -1
    private const val MAX_ICON_PX = 192
    private const val MAX_REMOTE_BYTES = 128 * 1024
    private const val MAX_PM_CACHED_FILES = 80
    private const val MAX_REMOTE_CACHED_FILES = 300
    private const val MISS_TTL_MS = 5L * 60L * 1000L
    private val SAFE_SLUG_RE = Regex("^[a-z0-9_-]{1,48}$")

    private val memoryCache = LruCache<String, Bitmap>(120)
    private val missCache = ConcurrentHashMap<String, Long>()
    private val inFlightCaptures = ConcurrentHashMap<String, Boolean>()
    private val inFlightRemote = ConcurrentHashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Fast, zero-I/O memory-only lookup safe to call directly on the main UI thread. */
    fun getCachedBitmap(packageName: String): Bitmap? {
        if (packageName.isBlank() || "." !in packageName) return null
        return memoryCache.get(packageName)
    }

    /** Fast, zero-I/O memory-only lookup preferring a previously loaded remote icon or installed app icon. */
    fun getCachedBitmapForBrand(iconSlug: String, packageCandidates: List<String>): Bitmap? {
        if (isValidSlug(iconSlug)) {
            memoryCache.get(remoteKey(iconSlug))?.let { return it }
        }
        for (pkg in packageCandidates) {
            if (pkg.isNotBlank() && "." in pkg) {
                memoryCache.get(pkg)?.let { return it }
            }
        }
        return null
    }

    fun isKnownMiss(key: String): Boolean {
        val ts = missCache[key] ?: return false
        if (SystemClock.elapsedRealtime() - ts >= MISS_TTL_MS) {
            missCache.remove(key, ts)
            return false
        }
        return true
    }

    fun needsAsyncLoad(iconSlug: String, iconUrl: String?, packageCandidates: List<String>): Boolean {
        if (isValidSlug(iconSlug) && !iconUrl.isNullOrBlank() && !isKnownMiss(remoteKey(iconSlug))) {
            return true
        }
        return packageCandidates.any { it.isNotBlank() && "." in it && !isKnownMiss(it) }
    }

    /**
     * Resolves an icon asynchronously on `Dispatchers.IO`:
     * 1. Permanent internal storage (`filesDir/app_icons/remote/<slug>.png`) — zero network!
     * 2. Installed `PackageManager` icon (instant, offline, zero network!)
     * 3. Previously captured notification icon (`filesDir/app_icons/<hash>.png`)
     * 4. On-demand HTTPS fetch from Cloudflare R2 (`iconUrl`), saved permanently to `filesDir/app_icons/remote/<slug>.png`.
     */
    fun loadOrFetchIconAsync(
        context: Context,
        iconSlug: String,
        iconUrl: String?,
        packageCandidates: List<String>,
        onResult: (Bitmap?) -> Unit
    ) {
        val appCtx = context.applicationContext
        val validSlug = isValidSlug(iconSlug)
        val safeUrl = iconUrl?.takeIf { validSlug && it.startsWith("https://", ignoreCase = true) }
        val rKey = if (validSlug) remoteKey(iconSlug) else ""
        val validPkgs = packageCandidates.filter { it.isNotBlank() && "." in it && !isKnownMiss(it) }

        if ((rKey.isEmpty() || isKnownMiss(rKey)) && validPkgs.isEmpty()) return

        ioScope.launch {
            if (validSlug) {
                val activeVer = com.pp.payspeak.core.parser.AppCatalogRegistry.getIconsVersion()
                ensureRemoteVersionSynced(appCtx, activeVer)
            }
            // 1. Permanent remote disk hit (already downloaded in an earlier session)
            if (validSlug) {
                memoryCache.get(rKey)?.let { bmp ->
                    withContext(Dispatchers.Main.immediate) { onResult(bmp) }
                    return@launch
                }
                val remoteFile = remoteIconFileFor(appCtx, iconSlug)
                if (remoteFile.isFile && remoteFile.length() > 0L) {
                    val bmp = runCatching { BitmapFactory.decodeFile(remoteFile.absolutePath) }.getOrNull()
                    if (bmp != null) {
                        memoryCache.put(rKey, bmp)
                        withContext(Dispatchers.Main.immediate) { onResult(bmp) }
                        return@launch
                    } else {
                        runCatching { remoteFile.delete() }
                    }
                }
            }

            // 2. Installed PackageManager icon or notification-captured disk cache (offline, instant)
            for (pkg in validPkgs) {
                val bmp = loadLocalPackageBitmapBlocking(appCtx, pkg)
                if (bmp != null) {
                    withContext(Dispatchers.Main.immediate) { onResult(bmp) }
                    return@launch
                }
            }

            // 3. One-time HTTPS fetch from R2 with per-slug request deduplication
            if (validSlug && safeUrl != null && !isKnownMiss(rKey)) {
                val listeners = mutableListOf(onResult)
                val existing = inFlightRemote.putIfAbsent(iconSlug, listeners)
                if (existing != null) {
                    synchronized(existing) { existing.add(onResult) }
                    return@launch
                }
                try {
                    val downloaded = downloadAndPersistRemoteIcon(appCtx, iconSlug, safeUrl)
                    val pending = synchronized(listeners) { listeners.toList().also { listeners.clear() } }
                    if (downloaded != null) {
                        memoryCache.put(rKey, downloaded)
                        missCache.remove(rKey)
                        withContext(Dispatchers.Main.immediate) {
                            pending.forEach { cb -> cb(downloaded) }
                        }
                    } else {
                        recordMiss(rKey)
                    }
                } finally {
                    inFlightRemote.remove(iconSlug)
                }
            }
        }
    }

    /** Back-compat wrapper for callers resolving strictly from local packages. */
    fun loadBitmapAsync(
        context: Context,
        packageCandidates: List<String>,
        onResult: (Bitmap?) -> Unit
    ) = loadOrFetchIconAsync(
        context = context,
        iconSlug = "",
        iconUrl = null,
        packageCandidates = packageCandidates,
        onResult = onResult
    )

    private fun loadLocalPackageBitmapBlocking(appCtx: Context, packageName: String): Bitmap? {
        memoryCache.get(packageName)?.let { return it }
        if (isKnownMiss(packageName)) return null

        val liveDrawable = runCatching { appCtx.packageManager.getApplicationIcon(packageName) }.getOrNull()
        if (liveDrawable != null) {
            val bmp = drawableToSquareBitmap(liveDrawable, MAX_ICON_PX)
            if (bmp != null) {
                memoryCache.put(packageName, bmp)
                return bmp
            }
        }

        val file = iconFileFor(appCtx, packageName)
        if (file.isFile && file.length() > 0L) {
            val bmp = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
            if (bmp != null) {
                memoryCache.put(packageName, bmp)
                return bmp
            }
        }

        recordMiss(packageName)
        return null
    }

    private fun downloadAndPersistRemoteIcon(appCtx: Context, slug: String, urlStr: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "image/png,image/webp,image/*")
            }
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { input ->
                val bos = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_REMOTE_BYTES) return null
                    bos.write(buf, 0, n)
                }
                bos.toByteArray()
            }
            if (bytes.isEmpty()) return null
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null

            val destFile = remoteIconFileFor(appCtx, slug)
            destFile.parentFile?.mkdirs()
            val tmp = File(destFile.parentFile, "${destFile.name}.${System.nanoTime()}.tmp")
            FileOutputStream(tmp).use { it.write(bytes) }
            if (!tmp.renameTo(destFile)) {
                tmp.copyTo(destFile, overwrite = true)
                tmp.delete()
            }
            pruneOldIcons(destFile.parentFile, MAX_REMOTE_CACHED_FILES)
            bmp
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Asynchronously captures & caches the authentic icon of [packageName] when a payment
     * notification arrives, ensuring even apps uninstalled later retain their crisp authentic icon.
     */
    fun captureFromNotificationAsync(
        context: Context,
        packageName: String,
        notification: Notification?
    ) {
        if (packageName.isBlank() || "." !in packageName) return
        val appCtx = context.applicationContext
        val destFile = iconFileFor(appCtx, packageName)
        if (inFlightCaptures.putIfAbsent(packageName, true) != null) return

        ioScope.launch {
            if (destFile.isFile && destFile.length() > 0L) {
                inFlightCaptures.remove(packageName)
                return@launch
            }
            try {
                // Never cache monochrome status-bar smallIcon (renders invisible white-on-white in Light Mode)
                val drawable: Drawable? =
                    runCatching { appCtx.packageManager.getApplicationIcon(packageName) }.getOrNull()
                        ?: runCatching { notification?.getLargeIcon()?.loadDrawable(appCtx) }.getOrNull()

                if (drawable != null) {
                    val bmp = drawableToSquareBitmap(drawable, MAX_ICON_PX)
                    if (bmp != null) {
                        destFile.parentFile?.mkdirs()
                        val tmp = File(destFile.parentFile, "${destFile.name}.${System.nanoTime()}.tmp")
                        FileOutputStream(tmp).use { fos ->
                            bmp.compress(Bitmap.CompressFormat.PNG, 90, fos)
                        }
                        if (!tmp.renameTo(destFile)) {
                            tmp.copyTo(destFile, overwrite = true)
                            tmp.delete()
                        }
                        missCache.remove(packageName)
                        memoryCache.put(packageName, bmp)
                        pruneOldIcons(destFile.parentFile, MAX_PM_CACHED_FILES)
                    }
                }
            } catch (_: Exception) {
                // Best-effort icon caching — never disrupt payment detection
            } finally {
                inFlightCaptures.remove(packageName)
            }
        }
    }

    private fun isValidSlug(slug: String): Boolean = slug.isNotBlank() && SAFE_SLUG_RE.matches(slug)

    private fun remoteKey(slug: String): String = "icon:$slug"

    private fun recordMiss(key: String) {
        if (missCache.size < 512) {
            missCache[key] = SystemClock.elapsedRealtime()
        }
    }

    private fun drawableToSquareBitmap(drawable: Drawable, sizePx: Int): Bitmap? {
        return runCatching {
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, sizePx, sizePx)
            drawable.draw(canvas)
            bmp
        }.getOrNull()
    }

    private fun iconFileFor(context: Context, packageName: String): File {
        val dir = File(context.applicationContext.filesDir, CACHE_DIR_NAME)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(packageName.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
        return File(dir, "$digest.png")
    }

    private fun remoteIconFileFor(context: Context, slug: String): File {
        val dir = File(File(context.applicationContext.filesDir, CACHE_DIR_NAME), REMOTE_DIR_NAME)
        return File(dir, "$slug.png")
    }

    private fun ensureRemoteVersionSynced(appCtx: Context, activeVersion: Int) {
        if (checkedVersion == activeVersion) return
        synchronized(this) {
            if (checkedVersion == activeVersion) return
            val dir = File(File(appCtx.filesDir, CACHE_DIR_NAME), REMOTE_DIR_NAME)
            val marker = File(dir, REMOTE_VERSION_FILE)
            val stored = runCatching { marker.takeIf { it.isFile }?.readText()?.trim()?.toInt() }.getOrNull() ?: 0
            if (stored != activeVersion) {
                dir.listFiles { f -> f.isFile && f.name.endsWith(".png") }?.forEach { runCatching { it.delete() } }
                memoryCache.evictAll()
                missCache.clear()
                dir.mkdirs()
                runCatching { marker.writeText(activeVersion.toString()) }
            }
            checkedVersion = activeVersion
        }
    }

    private fun pruneOldIcons(dir: File?, maxFiles: Int) {
        if (dir == null || !dir.isDirectory) return
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".png") } ?: return
        if (files.size <= maxFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxFiles)
            .forEach { runCatching { it.delete() } }
    }
}
