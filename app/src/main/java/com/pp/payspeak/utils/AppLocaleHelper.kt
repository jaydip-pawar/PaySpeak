package com.pp.payspeak.utils

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.text.format.DateFormat
import androidx.appcompat.app.AppCompatDelegate
import com.pp.payspeak.R
import com.pp.payspeak.core.analytics.ChartAxisLabels
import com.pp.payspeak.core.language.Language
import com.pp.payspeak.core.language.RelativeTimeLabels
import com.pp.payspeak.ui.components.MotionExtensions
import java.text.BreakIterator
import java.text.DateFormatSymbols
import java.util.Calendar
import java.util.Locale

/**
 * Single source of truth for per-app locale resolution across Android 8–16 (API 26–36).
 * Prevents `Locale.getDefault()` drift on API 26–32 and syncs Android 13+ System App Language
 * changes back into [PreferenceManager].
 */
object AppLocaleHelper {

    /**
     * Applies the user's chosen language directly to an Activity's base [Context] during the first
     * session before Android's [LocaleManager] has committed it — avoiding `AppCompatDelegate.setApplicationLocales()`
     * destroying and recreating `LanguageStartActivity` with a pure `#000000` gap (Issue 266331459).
     *
     * Whenever a per-app locale IS already set in System Settings / [LocaleManager] / AppCompat,
     * [base] is returned untouched so System App Language remains the single source of truth.
     */
    fun wrapBaseContext(base: Context): Context = runCatching {
        val prefs = PreferenceManager(base)
        if (!prefs.isLanguageSelected()) return base

        if (!prefs.isLocalePendingSystemSync()) {
            val hasSystemAppLocale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                base.getSystemService(LocaleManager::class.java)?.applicationLocales?.isEmpty == false
            } else {
                !AppCompatDelegate.getApplicationLocales().isEmpty
            }
            if (hasSystemAppLocale) return base
        }

        val locale = Locale.forLanguageTag(prefs.getAppLanguage().code)
        val cfg = Configuration(base.resources.configuration).apply {
            setLocale(locale)
            setLayoutDirection(locale)
        }
        base.createConfigurationContext(cfg)
    }.getOrDefault(base)

    /**
     * Silently commits the in-app chosen language into Android 13+ System App Language
     * ([LocaleManager]) when no Activity is visible (cold start in `Application.onCreate()` or
     * when backgrounded after onboarding), so System Settings stays in sync with zero black flash.
     */
    fun syncSystemLocaleIfNeeded(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        runCatching {
            val prefs = PreferenceManager(context)
            if (!prefs.isLanguageSelected()) return
            val lm = context.getSystemService(LocaleManager::class.java) ?: return
            val pending = prefs.isLocalePendingSystemSync()
            if (!pending && !lm.applicationLocales.isEmpty) return

            val desiredCode = prefs.getAppLanguage().code
            val desiredTags = LocaleList.forLanguageTags(desiredCode)
            val currentTags = lm.applicationLocales.toLanguageTags()
            if (!currentTags.equals(desiredTags.toLanguageTags(), ignoreCase = true)) {
                lm.applicationLocales = desiredTags
            }
            if (pending) {
                prefs.setLocalePendingSystemSync(false)
            }
        }
    }

    fun activeLocale(context: Context): Locale {
        val appLocales = AppCompatDelegate.getApplicationLocales()
        if (!appLocales.isEmpty) {
            appLocales.get(0)?.let { return it }
        }
        val cfgLocales = context.resources.configuration.locales
        if (!cfgLocales.isEmpty) {
            return cfgLocales.get(0)
        }
        return Locale.getDefault()
    }

    fun resolveAppLanguage(context: Context, prefs: PreferenceManager): Language {
        if (prefs.isLocalePendingSystemSync()) {
            return prefs.getAppLanguage()
        }
        val appLocales = AppCompatDelegate.getApplicationLocales()
        val tagLang = if (!appLocales.isEmpty) appLocales.get(0)?.language else null
        // Never overwrite prefs with a stale AppCompat locale while an explicit switch is committing!
        val pendingCode = MotionExtensions.activePendingLocaleCode(tagLang)
        if (pendingCode != null) {
            Language.entries.firstOrNull { it.code.equals(pendingCode, ignoreCase = true) }?.let {
                return it
            }
        }
        val matched = tagLang?.let { code ->
            Language.entries.firstOrNull { it.code.equals(code, ignoreCase = true) }
        }
        return if (matched != null) {
            if (prefs.getAppLanguage() != matched) prefs.setAppLanguage(matched)
            matched
        } else {
            prefs.getAppLanguage()
        }
    }

    fun relativeTimeLabels(context: Context): RelativeTimeLabels = RelativeTimeLabels(
        justNow = context.getString(R.string.time_just_now),
        minutesAgoFmt = context.getString(R.string.time_minutes_ago_fmt),
        todayFmt = context.getString(R.string.time_today_fmt),
        yesterdayFmt = context.getString(R.string.time_yesterday_fmt),
        locale = activeLocale(context)
    )

    fun chartAxisLabels(context: Context): ChartAxisLabels {
        val locale = activeLocale(context)
        val dfs = DateFormatSymbols.getInstance(locale)
        // Monday..Sunday short names from ICU/DateFormatSymbols
        val rawDays = dfs.shortWeekdays // 1=Sun, 2=Mon..7=Sat
        val weekOrder = listOf(
            Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
            Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY, Calendar.SUNDAY
        )
        val weekDays = weekOrder.map { idx ->
            rawDays.getOrNull(idx)?.takeIf { it.isNotBlank() }?.let { takeGraphemes(it, 3, locale) } ?: ""
        }
        val months = if (locale.language.equals("en", ignoreCase = true)) {
            listOf("J", "F", "M", "A", "M", "J", "J", "A", "S", "O", "N", "D")
        } else {
            val rawMonths = dfs.shortMonths
            (0 until 12).map { m ->
                rawMonths.getOrNull(m)?.takeIf { it.isNotBlank() }?.let { takeGraphemes(it, 1, locale) } ?: "${m + 1}"
            }
        }
        val weekPrefix = context.getString(R.string.chart_week_prefix)
        return ChartAxisLabels(
            todaySlots = listOf(
                context.getString(R.string.chart_slot_0),
                context.getString(R.string.chart_slot_4),
                context.getString(R.string.chart_slot_8),
                context.getString(R.string.chart_slot_12),
                context.getString(R.string.chart_slot_16),
                context.getString(R.string.chart_slot_20)
            ),
            weekDays = weekDays,
            monthWeeks = (1..5).map { "$weekPrefix$it" },
            yearMonths = months
        )
    }

    fun statementLabels(context: Context): StatementLabels = StatementLabels(
        todayReceivedFmt = context.getString(R.string.statement_today_received),
        todaySentFmt = context.getString(R.string.statement_today_sent),
        allTimeReceivedFmt = context.getString(R.string.statement_all_received),
        allTimeSentFmt = context.getString(R.string.statement_all_sent),
        receivedWord = context.getString(R.string.txn_type_received),
        sentWord = context.getString(R.string.txn_type_sent),
        unknownWord = context.getString(R.string.payment_bank_transfer),
        shareSubject = context.getString(R.string.share_summary_header)
    )

    private fun takeGraphemes(text: String, maxClusters: Int, locale: Locale): String {
        val it = BreakIterator.getCharacterInstance(locale)
        it.setText(text)
        var end = it.first()
        var count = 0
        while (count < maxClusters) {
            val next = it.next()
            if (next == BreakIterator.DONE) break
            end = next
            count++
        }
        return text.substring(0, end)
    }

    fun formatClockMinutes(context: Context, totalMinutes: Int): String {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, (totalMinutes / 60) % 24)
            set(Calendar.MINUTE, totalMinutes % 60)
            set(Calendar.SECOND, 0)
        }
        return DateFormat.getTimeFormat(context).format(cal.time)
    }
}
