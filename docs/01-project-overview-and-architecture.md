# 01 — PaySpeak Project Overview & Architecture

*Generated from a full codebase audit on 2026-12-11.*

---

## 1. Product Purpose
**PaySpeak** (`com.pp.payspeak`) turns any Android smartphone into a real-time **UPI & bank payment voice announcer** (software soundbox). It passively listens for incoming payment confirmations, extracts the amount, app, and sender, deduplicates across sources, and speaks the confirmation aloud in the user's preferred language — eliminating monthly hardware soundbox rental fees and protecting merchants against fake payment screenshots.

---

## 2. Tech Stack & Build Environment

| Component | Current Version / Setting | Notes |
| :--- | :--- | :--- |
| **Android Gradle Plugin (AGP)** | `9.1.0` (`build.gradle.kts`) / `9.0.0` (`libs.versions.toml`) | Uses deprecated `android.builtInKotlin=false`, `android.newDsl=false`, `android.disallowKotlinSourceSets=false` in `gradle.properties` |
| **Kotlin / Kapt** | Kotlin `2.2.10` / Kapt `1.9.24` | Lint flags `KaptUsageInsteadOfKsp`; KSP `2.0.0-1.0.24` is declared in `libs.versions.toml` but unused |
| **SDK / JVM** | `minSdk = 26`, `compileSdk = 36`, `targetSdk = 36`, Java 21 | Requires Android Studio JBR (`JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`) |
| **UI Layer** | XML Views, Material 3 (`1.13.0`), `ConstraintLayout`, `ViewPager2`, `AndroidSVG 1.4` | `viewBinding` is **not enabled**; all views use manual `findViewById` |
| **Persistence** | Room `2.7.1` (`PaySpeakDatabase`, schema v1 in `app/schemas/`) + `SharedPreferences` | `announced_payments` table currently purged hourly (`retainWindowMs = 1h`) |
| **Background & Async** | `WorkManager 2.8.1`, `kotlinx-coroutines 1.7.3`, `NotificationListenerService`, `AccessibilityService`, `BroadcastReceiver`, Foreground `Service` | `PaymentAnnouncerService` uses `foregroundServiceType="mediaPlayback"` |
| **Testing** | JUnit 4 (`4.13.2`), AndroidX JUnit (`1.3.0`), Espresso (`3.7.0`) | Only template tests exist (`ExampleUnitTest`, `ExampleInstrumentedTest`); **0% real coverage** |

---

## 3. End-to-End Architecture & Data Flow

```text
┌─────────────────────────────────────────────────────────────────────────┐
│                         PASSIVE INGESTION LAYER                         │
│  [1] NotificationListenerServiceImpl  (20 mapped UPI/bank apps)         │
│  [2] AccessibilityServiceImpl         (7 hardcoded packages)            │
│  [3] SMSBroadcastReceiver             (bank SMS via SMS_RECEIVED)       │
└──────────────────────────────────┬──────────────────────────────────────┘
                                   │
                                   ▼
┌─────────────────────────────────────────────────────────────────────────┐
│                      EXTRACTION & PARSING LAYER                         │
│  PaymentExtractionEngine                                                │
│   ├─ SMS            ──▶ SmsAmountEngine v5 (SmsAmountExtractor.kt)      │
│   └─ Notif / A11y   ──▶ CommonPaymentParser (PaymentParsers.kt)         │
└──────────────────────────────────┬──────────────────────────────────────┘
                                   │
                                   ▼
┌─────────────────────────────────────────────────────────────────────────┐
│                     DEDUPLICATION & PERSISTENCE                         │
│  PaymentEventManager (DuplicateDetector.kt)                             │
│   ├─ 20s strict rawHash window                                          │
│   ├─ 5m fuzzy score window (rawHash / UTR / sender 3-gram / app / time) │
│   ├─ 2m fallback suppression                                            │
│   └─ Writes to Room PaySpeakDatabase (`announced_payments`, 1h TTL)     │
└──────────────────────────────────┬──────────────────────────────────────┘
                                   │
                                   ▼
┌─────────────────────────────────────────────────────────────────────────┐
│                      ANNOUNCEMENT & SPEECH LAYER                        │
│  PaymentAnnouncerService (Foreground Service)                           │
│   ├─ PaymentBroadcastReceiver ("com.pp.payspeak.PAYMENT_DETECTED")      │
│   ├─ 3s amount-based cooldown buffer (priority: Notif < A11y < SMS)     │
│   ├─ In-memory `recentAnnouncements` LinkedHashMap                      │
│   ├─ LanguageManager (English / Hindi / Marathi templates)              │
│   └─ SpeechEngine (Android TextToSpeech + WakeLock + AudioFocus + Vol)  │
└─────────────────────────────────────────────────────────────────────────┘
```

### Resilience & Keep-Alive Components (`services/`)
- **`BootReceiver`**: Listens for `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED` to restart `PaymentAnnouncerService`, schedule `ServiceWatchdogWorker`, and request NLS rebind.
- **`PowerConnectionReceiver`**: Restarts service & watchdog on `ACTION_POWER_CONNECTED`.
- **`ServiceRestartReceiver`**: Triggered by a 1s `AlarmManager` alarm from `PaymentAnnouncerService.onTaskRemoved()` on non-OEM devices.
- **`ServiceWatchdogWorker`**: 15-minute periodic WorkManager job verifying `PaymentAnnouncerService.isRunning` and requesting NLS rebind.
- **`SetupReminderWorker`**: Daily reminder notification if setup was deferred and critical permissions remain ungranted.

---

## 4. Package Map (`app/src/main/java/com/pp/payspeak/`)

| Package | Files | Responsibility |
| :--- | :--- | :--- |
| `core/parser/` | `PackageAppMapper.kt`, `PaymentParsers.kt`, `SmsAmountExtractor.kt` | App package mapping (20 apps), notification regex parser, multi-stage SMS spam/credit/amount engine (v5) |
| `core/extraction/` | `PaymentExtractionEngine.kt` | Routes SMS vs notification/accessibility text to the appropriate parser |
| `core/deduplication/` | `DuplicateDetector.kt` | `PaymentEventManager` multi-window deduplication + Room history writes + hourly cleanup |
| `core/language/` | `LanguageManager.kt` | English, Hindi, Marathi announcement templates & localized app names |
| `core/speech/` | `SpeechEngine.kt` | `TextToSpeech` queue, `WakeLock`, `AudioFocus`, volume boost/restore |
| `database/` | `PaySpeakDatabase.kt` | Room DB v1 (`announced_payments` entity + DAO) |
| `model/` | `PaymentModels.kt` | `PaymentApp`, `PaymentSource`, `PaymentEvent`, `ExtractionResult`, `Language` |
| `services/` | 9 service/receiver/worker files | Passive ingestion, foreground announcement, boot/power/restart/watchdog resilience |
| `ui/` & `ui/onboarding/` | 12 Activity/Fragment/Adapter files | Onboarding (4 pages), Setup permission accordion, Main 4-tab shell, Home, Settings, plus 3 stub tabs |
| `utils/` | `DebugLogger.kt`, `OemAutoStartHelper.kt`, `PreferenceManager.kt` | Logging, OEM autostart detection/intents, SharedPreferences wrapper |

---

## 5. Supported Apps & Languages

- **20 Mapped UPI & Bank Apps (`PackageAppMapper.kt`):** Paytm, Google Pay, PhonePe, BHIM, Super Money, CRED, Amazon Pay, Jupiter, Fi Money, Kiwi, Slice, Tata Neu, MobiKwik, Airtel Thanks, WhatsApp (extra credit filter), SBI Pay, HDFC Bank, ICICI iMobile, Axis Pay, Kotak Bank.
- **3 Announcement Languages (`LanguageManager.kt`):** English (`en`), Hindi (`hi`), Marathi (`mr`) — with localized app names for all 20 apps.

---

## 6. Feature Completeness Matrix (Current State)

| Area | Status | Reality Check |
| :--- | :--- | :--- |
| **Onboarding Flow (4 pages)** | **Implemented** | Polished 4-page `ViewPager2` flow; dark-mode SVG contrast needs fixing. |
| **Permission Setup Checklist** | **Implemented** | Animated accordion with tiers; has API <33 premature-continue bug & missing `<queries>` for OEM autostart. |
| **Notification / SMS / A11y Detection** | **Implemented (with P0 bugs)** | Functional core, but suffers from outgoing-payment false positives, 2-min same-amount blackout, and broken multi-part SMS. |
| **Voice Announcement (`SpeechEngine`)** | **Implemented (with P0 bugs)** | Works on happy path, but ignores user speed/pitch/volume settings and has TTS deadlock / WakeLock crash risks. |
| **Home Dashboard** | **Partial (Static Placeholders)** | Permission fix cards work; **Last Payment, Today Summary, and Recent Transactions are static XML placeholders not wired to Room DB**; status card pulses green even when all permissions are off. |
| **Activity History Tab (`ActivityFragment`)** | **Stub (Empty)** | Displays a single `"Activity"` TextView. |
| **Voice Tab (`VoiceFragment`)** | **Stub (Empty)** | Displays a single `"Voice"` TextView. No language picker anywhere in the UI! |
| **Settings Tab (`SettingsHomeFragment`)** | **Stub (Empty)** | Displays a single `"Settings"` TextView (competes with legacy `SettingsActivity` reachable only from top-right gear). |
| **Automated Tests** | **Missing (0%)** | Only default `2 + 2 == 4` and `useAppContext()` template tests. |
