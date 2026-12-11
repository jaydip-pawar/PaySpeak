# 02 — Technical Audit & Improvement Gaps

*Every finding below was verified directly against PaySpeak source files and cross-audited by our Stage 2 Adversarial Checker.*

---

## 1. P0 — Critical Security, Privacy & Data-Loss Defects

### 1.1 Spoofable Payment Announcements (Security — Critical)
- **Location:** `services/PaymentAnnouncerService.kt:104-111`
- **Issue:** `paymentBroadcastReceiver` is registered with `Context.RECEIVER_EXPORTED` on API 33+ (and default-exported `registerReceiver` on API 26–32) with no signature permission. Any third-party app on the merchant's phone can broadcast `com.pp.payspeak.PAYMENT_DETECTED` with arbitrary `amount` extras to trigger fake payment announcements.
- **Fix:** Replace cross-component broadcast IPC with an in-process `PaymentAnnouncerController` backed by a `Channel(Channel.BUFFERED)` (NOT a `SharedFlow(replay = 0)`, which drops cold-start events when the service isn't running yet), or register with `Context.RECEIVER_NOT_EXPORTED`.

### 1.2 Unconditional PII Logging in Release Builds (Privacy — Critical)
- **Location:** `utils/DebugLogger.kt:7, 25-65` + direct `Log.d`/`Log.w` in `SMSBroadcastReceiver.kt:38`, `NotificationListenerServiceImpl.kt:62,93,127,131,150`, `AccessibilityServiceImpl.kt:54`, `PaymentExtractionEngine.kt:31`, `PaymentParsers.kt:27,35,41,48,59`, `DuplicateDetector.kt:104,118`, `PaymentAnnouncerService.kt:318,338,346`.
- **Issue:** `DebugLogger.debugEnabled = true` is hardcoded ON, `buildConfig` is not enabled in `app/build.gradle.kts`, `isMinifyEnabled = false` in release (`app/build.gradle.kts:23`), and raw SMS bodies, bank notifications, payer names, UTRs, and announcements are written to `logcat`.
- **Fix:** Enable `buildConfig = true` and `isMinifyEnabled = true` for release, gate `DebugLogger` on `BuildConfig.DEBUG`, and replace all PII fields in logs with opaque hashes, lengths, app enums, and stage tags.

### 1.3 Cloud Auto-Backup Leaks Financial History (Privacy — Critical)
- **Location:** `AndroidManifest.xml:25`, `res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`
- **Issue:** `android:allowBackup="true"` with empty default rules means that once PaySpeak retains merchant payment history in Room (`payspeak_database`), Android Auto Backup will silently upload merchant financial records to Google Drive.
- **Fix:** Explicitly exclude `payspeak_database` in `backup_rules.xml` and `data_extraction_rules.xml` (or set `android:allowBackup="false"`).

### 1.4 2-Minute Same-Amount Blackout & Dead Cooldown Upgrade (Merchant Bug — Critical)
- **Location:** `core/deduplication/DuplicateDetector.kt:71, 90-103` vs `services/PaymentAnnouncerService.kt:268-282`
- **Issues:**
  1. `shouldSuppressRecentAmount` drops **every** subsequent payment with the same `amount` within 120 seconds regardless of sender, UTR, or app. A shop selling ₹20 tea or ₹50 snacks silently misses the second customer's payment!
  2. Because `DuplicateDetector` runs inside each detector *before* forwarding to `PaymentAnnouncerService`, an SMS arriving 500ms before a Notification causes the Notification to be dropped before `PaymentAnnouncerService`'s 3-second priority upgrade can run.
  3. `shouldSuppressLowPriority` (L94) checks `overlap >= 0.1 || prev.amount == event.amount` (always true because L66 already requires equal amounts).
  4. L71 awards `+0.2` when both events have UTRs even if the UTRs are **disjoint** (disjoint valid UTRs prove two *different* transactions!).
  5. `extractUtrs` (L168) regex `[A-Z0-9]{9,22}` matches ordinary 9+ letter English words (`"transaction"`, `"successful"`, `"available"`), falsely awarding `+0.6` UTR overlap.
- **Fix:** Centralize deduplication *inside* `PaymentAnnouncerService` after the 3s cross-source merge window; require disjoint valid UTRs to *veto* suppression; only suppress same-amount events across *different* sources or identical `(sender, amount)` within a tight window, never two distinct Notification events from different payers.

### 1.5 Outgoing Payments & UPI Collect Requests Falsely Announced as Received (Parsing Bug — Critical)
- **Location:** `core/parser/PaymentParsers.kt:16, 19, 22, 38`
- **Issue:** `creditRegex` matches `paid\s+.*\bto\b` and `\bfrom\s+[A-Za-z\u0900-\u097F]`, while `debitRegex` only checks `(debited|deducted|spent|withdrawn)`. Outgoing payments (`"You paid ₹500 to Rahul"`, `"Sent ₹200 from your account"`) and **UPI collect requests** (`"Rahul requested ₹500"`) are falsely announced as received payments! Additionally, `amountRegex` allows whitespace before `.` that `toDoubleOrNull()` fails to parse.
- **Fix:** Remove `paid ... to` / bare `from ...` from `creditRegex`; expand `debitRegex` to veto `paid to`, `sent to`, `transferred to`, `requested`, `collect request`, `approve to pay`, `autopay`, `failed`, `declined`, `pending`; add per-app templates for top UPI apps (GPay, PhonePe, Paytm, BHIM, WhatsApp).

### 1.6 `SpeechEngine` Deadlock, WakeLock Crash & Ignored Settings (Reliability — Critical)
- **Location:** `core/speech/SpeechEngine.kt:21, 29-31, 62-73, 112-121, 135, 156-187, 215` & `services/PaymentAnnouncerService.kt:80-82`
- **Issues:**
  - `tts.speak()` return value (`TextToSpeech.ERROR`) is unchecked — synchronous failure permanently deadlocks `isSpeaking = true` and leaves `STREAM_MUSIC` stuck at MAX volume.
  - Only overrides deprecated `onError(String)` (missing 3-arg `onError` and `onStop`).
  - `wakeLock?.release()` in `finishCurrent()` is not guarded by `wakeLock?.isHeld == true` (crashes with `RuntimeException: WakeLock under-locked` if the 10s timeout already elapsed).
  - `isReady` is not `@Volatile`, and `pendingBeforeReady` has a check-then-act race with `announcePayment()`.
  - `processQueue(onComplete)` passes the caller's callback instead of `task.onComplete`.
  - `AudioFocusRequest` uses `USAGE_ASSISTANCE_ACCESSIBILITY` while `tts.speak()` plays on `STREAM_MUSIC` without `tts.setAudioAttributes()`.
  - `PaymentAnnouncerService` **never reads** user Speed, Pitch, Volume, or `ImproveDetection` preferences, and only reads Language once in `onCreate()`.

---

## 2. P0 — Google Play Policy & Android 14–16 Compliance Risks

| Risk Area | Location | Impact on Android 14–16 / Google Play | Recommended Remediation |
| :--- | :--- | :--- | :--- |
| **`mediaPlayback` FGS Type** | `AndroidManifest.xml:8, 54` | Play Store rejects passive listeners using `mediaPlayback`; Android 15+ (`targetSdk = 36`) throws `ForegroundServiceStartNotAllowedException` from `BOOT_COMPLETED`. | Rely on OS-bound `NotificationListenerService` for passive listening (no always-on FGS needed) + launch **`foregroundServiceType="shortService"`** (API 34+, exempt from Play FGS declarations) on-demand only while speaking. |
| **Background FGS Starts** | `BootReceiver.kt:24`, `PowerConnectionReceiver.kt:30`, `ServiceRestartReceiver.kt:25`, `ServiceWatchdogWorker.kt:58` | Throws `ForegroundServiceStartNotAllowedException` on Android 12–16 when not exempted; `ServiceWatchdogWorker` returns `Result.retry()` causing retry storms. | Catch `ForegroundServiceStartNotAllowedException` cleanly; remove always-on FGS dependency; only request NLS rebind in watchdog. |
| **`READ_SMS` & `NEARBY_WIFI_DEVICES`** | `AndroidManifest.xml:14, 18` | Completely unused in code; `READ_SMS` triggers immediate Play Store rejection. | Remove both permissions immediately. |
| **`RECEIVE_SMS`, `BIND_ACCESSIBILITY_SERVICE`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`** | `AndroidManifest.xml:13, 21, 22, 68-79` | High Play Store rejection/suspension risk (`AccessibilityService` cannot be used for payment scraping; `RECEIVE_SMS` & battery-opt exemption are restricted). | Split into **two Gradle product flavors**: `playStore` (NotificationListener-only, 100% Play-compliant) and `direct` (optional SMS fallback for sideloaded/enterprise merchant APKs). Remove `AccessibilityService` from Play flavor. |
| **Missing `<queries>` for OEM Autostart** | `OemAutoStartHelper.kt:88-91`, `AndroidManifest.xml` | On Android 11–16 (`targetSdk = 36`), package visibility hides OEM security center apps, causing `OemAutoStartHelper.isRequired()` to silently return `false`. | Add explicit `<queries>` `<package>` entries for Xiaomi, Oppo, Vivo, Realme, OnePlus, Samsung, Huawei autostart packages. |
| **Manifest Hardening & Notification Importance** | `AndroidManifest.xml:36, 47`, `PaymentAnnouncerService.kt:214-216` | `SettingsActivity` is `exported="true"` without intent-filter; `intentMatchingFlags="none"` disables Android 15 intent hardening; FGS channel uses `IMPORTANCE_HIGH` + vibration (annoying heads-up banners on every restart). | Set `SettingsActivity` `exported="false"`, remove `intentMatchingFlags="none"`, downgrade service notification channel to `IMPORTANCE_LOW` (silent). |

---

## 3. P1 — High-Priority Parsing, Concurrency & UI/UX Gaps

### Parsing & Concurrency Bugs
- **Multi-Part SMS Broken (`SMSBroadcastReceiver.kt:34, 83-90`):** Iterates PDUs individually instead of grouping by `originatingAddress` and concatenating bodies. Bank SMS >160 chars get split and dropped.
- **SMS Extractor Edge Cases (`SmsAmountExtractor.kt`):**
  - L551 merges hyphenated dates (`12-05-26` → `120526`) into integer candidates.
  - L605–616 & L833–836 match multi-word phrases (`"amount credited"`, `"min due"`, `"paid to"`) against single space-split tokens — they never match.
  - L567–588 deduplicates candidates by numeric value, keeping only the first occurrence (colliding with earlier ref/balance numbers).
- **Cooldown Race & Stale Cache (`PaymentAnnouncerService.kt:59-64, 268-302`):** Releasing `pendingLock` before storing the launched coroutine job allows duplicate cooldown jobs; `recentAnnouncements` never expires entries on read.
- **Accessibility Gaps (`AccessibilityServiceImpl.kt:26-34, 59`):** Only watches 7 hardcoded packages (wrong ICICI package `com.icicibank.imobile`) and never passes `packageApp` to `extractPayment()`.
- **Room DB Language & Retention (`DuplicateDetector.kt:29, 43, 128`, `PaySpeakDatabase.kt`):** Always writes `language = "en"`, lacks SQL indices on `timestamp`/`amount`, and deletes all records older than 1 hour.

### UI, UX & Copy Gaps
- **3 Empty Stub Tabs:** `ActivityFragment`, `VoiceFragment`, and `SettingsHomeFragment` render only a single centered title TextView — and `MainActivity` puts the setup-deferred badge on the empty `nav_settings` tab!
- **Static Home Dashboard:** `HomeFragment` Last Payment, Today Summary, Recent Transactions, and `View All` are static XML placeholders not connected to Room DB; status card always pulses green `"Listening for payments"` even when all permissions are disabled.
- **Setup & Home Permission Regressions:**
  - `SetupActivity` marks `POST_NOTIFICATIONS` granted on API 26–32, enabling `Continue to Home` with 0 real permissions granted.
  - `HomeFragment` sends SMS, Post Notifications, and Battery Optimization fix buttons to generic App Details Settings instead of runtime launchers / battery dialog.
  - Unguarded `startActivity(...)` calls risk `ActivityNotFoundException` crashes on OEM devices.
  - Duplicate permission-checking logic copy-pasted across `MainActivity`, `SetupActivity`, and `HomeFragment`.
- **Hardcoded Strings & Legacy Settings Layout:** `activity_settings.xml` and `SettingsActivity.kt` have 10+ hardcoded English strings, raw `SeekBar`/`Button` (no Material 3 tokens), and write `SharedPreferences` on every drag pixel.
- **Dark Mode Defects:** `res/raw/sensitive_visualization.svg` hardcodes white cards on dark background; `bg_chip_active.xml` and `bg_chip_inactive.xml` are byte-for-byte identical; `btnPermFixNow` lacks `textColor="@color/md_theme_onSecondary"`.
- **Dead Code & Unused Resources:** **19 unused drawables**, **13 unused strings** (`perm_fix_*`, etc.), unused `tvStatusListeningFeedback`, and `HomeFragment` `lateinit var` view leaks.

---

## 4. Baseline Quality Metrics

| Metric | Current Baseline | Target |
| :--- | :--- | :--- |
| **JVM Unit Tests (`app/src/test/`)** | 1 placeholder test (`2 + 2 == 4`) — **0% real coverage** | 90%+ on `core/parser/`, `core/extraction/`, `core/deduplication/`, `core/language/` |
| **Instrumented Tests (`app/src/androidTest/`)** | 1 template test (`useAppContext()`) | Room `MigrationTestHelper` + DAO tests + Espresso smoke tests |
| **Android Lint (`./gradlew lintDebug`)** | **156 warnings** (`43 UnusedResources`, `23 UseKtx`, `13 SmallSp`, `10 HardcodedText`, `10 GradleDependency`, `9 DefaultLocale`, `8 ContentDescription`, `7 Overdraw`, `KaptUsageInsteadOfKsp`, `QueryPermissionsNeeded`) | **0 errors**, <15 tracked warnings |
| **Build Modernization** | Deprecated AGP 9 flags (`builtInKotlin=false`, `newDsl=false`) + Kapt `1.9.24` | Built-in Kotlin + KSP + `viewBinding = true` + R8 release minification |
