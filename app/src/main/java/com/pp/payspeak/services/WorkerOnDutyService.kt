package com.pp.payspeak.services

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.pp.payspeak.R
import com.pp.payspeak.core.shop.RelayedShopPayment
import com.pp.payspeak.core.shop.Rfc6455WebSocket
import com.pp.payspeak.core.shop.ShopApiResult
import com.pp.payspeak.core.shop.ShopEventBridge
import com.pp.payspeak.core.shop.ShopRelayClient
import com.pp.payspeak.core.shop.ShopRelayProtocol
import com.pp.payspeak.core.shop.ShopTeamPrefs
import com.pp.payspeak.core.shop.WorkerScope
import com.pp.payspeak.ui.MainActivity
import com.pp.payspeak.utils.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

private const val TAG = "WorkerOnDutyService"
private const val CHANNEL_ID = "payspeak_worker_shift"
private const val NOTIF_ID = 4102
private const val HEARTBEAT_INTERVAL_MS = 45_000L

enum class WorkerConnectionState {
    OFF_DUTY,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    PAUSED_BY_OWNER,
    REVOKED
}

/**
 * Android 14–16 compliant `remoteMessaging` foreground service (NO 6-hour timeout cap!) for
 * Shop Staff / Cashier phones while toggled **On Duty**.
 *
 * Maintains a low-power Cloudflare Durable Object WebSocket Hibernation connection with `"ping"`/`"pong"`
 * edge heartbeats ($0 idle compute) and automatic REST catch-up across brief network drops.
 */
class WorkerOnDutyService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val orderedPaymentChannel = Channel<RelayedShopPayment>(Channel.UNLIMITED)
    private var consumerJob: Job? = null
    private var connectionJob: Job? = null
    @Volatile private var activeSocket: Rfc6455WebSocket? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val shopPrefs = ShopTeamPrefs(this)
        val link = shopPrefs.getWorkerLink()
        val displayShop = link?.shopName ?: getString(R.string.shop_default_name)

        // Always satisfy Android 12–16 startForegroundService() contract before any early stopSelf(),
        // and preserve current live connection status so re-entrant starts never overwrite "Connected" with "Reconnecting".
        createChannelIfNeeded()
        val fgStarted = startForegroundSafe(
            buildNotification(
                shopName = displayShop,
                isConnected = _connectionState.value == WorkerConnectionState.CONNECTED
            )
        )
        if (!fgStarted) {
            // OS blocked FGS start (e.g., START_STICKY background restart on Android 12–16 / OEM ROM).
            // Preserve onDutyEnabled so returning to the app resumes cleanly without crashing.
            _connectionState.value = WorkerConnectionState.OFF_DUTY
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_STOP_SHIFT) {
            shopPrefs.setWorkerOnDutyEnabled(false)
            stopShiftCleanly(WorkerConnectionState.OFF_DUTY)
            return START_NOT_STICKY
        }

        if (link == null || !link.onDutyEnabled) {
            stopShiftCleanly(WorkerConnectionState.OFF_DUTY)
            return START_NOT_STICKY
        }

        PaymentAnnouncerController.getInstance(this).warmUp()

        if (consumerJob?.isActive != true) {
            consumerJob = serviceScope.launch {
                for (payment in orderedPaymentChannel) {
                    ShopEventBridge.handleIncomingWorkerPayment(applicationContext, payment)
                }
            }
        }
        if (connectionJob?.isActive != true) {
            connectionJob = serviceScope.launch { runWorkerRelayLoop() }
        }
        return if (shouldRestartSticky(foregroundStarted = true, isStopAction = false, onDutyEnabled = true)) {
            START_STICKY
        } else {
            START_NOT_STICKY
        }
    }

    private suspend fun runWorkerRelayLoop() {
        val shopPrefs = ShopTeamPrefs(this)
        var backoffMs = 2_000L

        while (serviceScope.isActive) {
            val link = shopPrefs.getWorkerLink()
            if (link == null || !link.onDutyEnabled) {
                stopShiftCleanly(WorkerConnectionState.OFF_DUTY)
                return
            }

            _connectionState.value = if (backoffMs == 2_000L) {
                WorkerConnectionState.CONNECTING
            } else {
                WorkerConnectionState.RECONNECTING
            }
            updateNotification(link.shopName, isConnected = false)

            // 1. Catch up any missed events over HTTPS first
            when (val catchUp = ShopRelayClient.fetchMissedEvents(link.shopId, link.workerToken, link.lastEventSeq)) {
                is ShopApiResult.Success -> {
                    val (latestScope, events) = catchUp.value
                    shopPrefs.updateWorkerScope(latestScope)
                    for (ev in events) {
                        ShopEventBridge.handleIncomingWorkerPayment(applicationContext, ev)
                    }
                }
                is ShopApiResult.Failure -> {
                    if (catchUp.statusCode == 401) {
                        handleRevokedByOwner()
                        return
                    }
                    if (catchUp.statusCode == 403) {
                        _connectionState.value = WorkerConnectionState.PAUSED_BY_OWNER
                        delay(30_000L)
                        continue
                    }
                }
            }

            // 2. Open Cloudflare Durable Object WebSocket Hibernation connection (token sent in Bearer header)
            val refreshedLink = shopPrefs.getWorkerLink() ?: return
            val wsUrl = ShopRelayClient.buildWorkerWebSocketUrl(
                shopId = refreshedLink.shopId,
                afterSeq = refreshedLink.lastEventSeq
            )
            val result = Rfc6455WebSocket.connect(wsUrl, bearerToken = refreshedLink.workerToken)
            if (result.httpStatus == 401) {
                handleRevokedByOwner()
                return
            }
            if (result.httpStatus == 403) {
                _connectionState.value = WorkerConnectionState.PAUSED_BY_OWNER
                updateNotification(refreshedLink.shopName, isConnected = false)
                delay(30_000L)
                continue
            }

            val ws = result.socket
            if (ws == null) {
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                continue
            }

            activeSocket = ws
            backoffMs = 2_000L
            _connectionState.value = WorkerConnectionState.CONNECTED
            updateNotification(refreshedLink.shopName, isConnected = true)
            DebugLogger.logServiceStart("$TAG:CONNECTED")

            val heartbeatJob = serviceScope.launch {
                while (isActive) {
                    delay(HEARTBEAT_INTERVAL_MS)
                    if (!ws.sendText("ping")) break
                }
            }

            val closeCode = ws.readLoop { msg ->
                if (msg == "pong") return@readLoop
                runCatching {
                    val json = JSONObject(msg)
                    when (json.optString("type")) {
                        "hello" -> {
                            val scope = WorkerScope.fromApi(json.optString("scope"))
                            shopPrefs.updateWorkerScope(scope)
                        }
                        "payment" -> {
                            val parsed = ShopRelayProtocol.parseRelayedPayment(json)
                            if (parsed != null) {
                                orderedPaymentChannel.trySend(parsed)
                            }
                        }
                    }
                }
            }
            heartbeatJob.cancel()
            activeSocket = null

            if (closeCode == 4403) {
                handleRevokedByOwner()
                return
            }
            if (closeCode == 4408) {
                _connectionState.value = WorkerConnectionState.PAUSED_BY_OWNER
                updateNotification(refreshedLink.shopName, isConnected = false)
                delay(30_000L)
                continue
            }

            if (serviceScope.isActive && shopPrefs.getWorkerLink()?.onDutyEnabled == true) {
                _connectionState.value = WorkerConnectionState.RECONNECTING
                updateNotification(refreshedLink.shopName, isConnected = false)
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
        }
    }

    private fun handleRevokedByOwner() {
        ShopTeamPrefs(this).clearWorkerLink()
        stopShiftCleanly(WorkerConnectionState.REVOKED)
    }

    private fun closeActiveSocketAsync() {
        val sock = activeSocket ?: return
        activeSocket = null
        CoroutineScope(Dispatchers.IO).launch { sock.closeQuietly() }
    }

    private fun stopShiftCleanly(finalState: WorkerConnectionState) {
        _connectionState.value = finalState
        closeActiveSocketAsync()
        connectionJob?.cancel()
        consumerJob?.cancel()
        stopForegroundSafe()
        stopSelf()
    }

    private fun stopForegroundSafe() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    private fun startForegroundSafe(notification: Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
        true
    } catch (e: Exception) {
        val blockedByOs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            e is ForegroundServiceStartNotAllowedException
        if (blockedByOs || e is SecurityException || e is IllegalStateException) {
            DebugLogger.logError(TAG, "Foreground promotion blocked (${e.javaClass.simpleName})", e)
            false
        } else {
            throw e
        }
    }

    private fun updateNotification(shopName: String, isConnected: Boolean) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.notify(NOTIF_ID, buildNotification(shopName, isConnected))
        }
    }

    private fun buildNotification(shopName: String, isConnected: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, WorkerOnDutyService::class.java).setAction(ACTION_STOP_SHIFT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val statusText = if (isConnected) {
            getString(R.string.worker_notif_connected, shopName)
        } else {
            getString(R.string.worker_notif_reconnecting, shopName)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_soundwave_brand)
            .setContentTitle(getString(R.string.worker_notif_title))
            .setContentText(statusText)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.worker_end_shift), stopIntent)
            .build()
    }

    private fun createChannelIfNeeded() {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.worker_notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.worker_notif_channel_desc)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    override fun onDestroy() {
        closeActiveSocketAsync()
        orderedPaymentChannel.close()
        serviceScope.cancel()
        if (_connectionState.value != WorkerConnectionState.REVOKED) {
            _connectionState.value = WorkerConnectionState.OFF_DUTY
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_SHIFT = "com.pp.payspeak.action.WORKER_START_SHIFT"
        const val ACTION_STOP_SHIFT = "com.pp.payspeak.action.WORKER_STOP_SHIFT"

        private val _connectionState = MutableStateFlow(WorkerConnectionState.OFF_DUTY)
        val connectionState: StateFlow<WorkerConnectionState> = _connectionState.asStateFlow()

        /** Pure policy helper: never request sticky background restart after a stop or denied FGS start. */
        internal fun shouldRestartSticky(
            foregroundStarted: Boolean,
            isStopAction: Boolean,
            onDutyEnabled: Boolean
        ): Boolean = foregroundStarted && !isStopAction && onDutyEnabled

        fun startShift(context: Context) {
            val appCtx = context.applicationContext
            ShopTeamPrefs(appCtx).setWorkerOnDutyEnabled(true)
            val intent = Intent(appCtx, WorkerOnDutyService::class.java).setAction(ACTION_START_SHIFT)
            runCatching { ContextCompat.startForegroundService(appCtx, intent) }
                .onFailure { DebugLogger.logError(TAG, "Could not start WorkerOnDutyService", it) }
        }

        fun stopShift(context: Context) {
            val appCtx = context.applicationContext
            ShopTeamPrefs(appCtx).setWorkerOnDutyEnabled(false)
            runCatching { appCtx.stopService(Intent(appCtx, WorkerOnDutyService::class.java)) }
            _connectionState.value = WorkerConnectionState.OFF_DUTY
        }
    }
}
