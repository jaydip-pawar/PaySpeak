# 03 — PM Improvement Roadmap & Technology Opportunities

*Acting as Product Manager taking ownership of PaySpeak: this roadmap prioritizes stabilizing merchant trust and Play Store survivability first (P0), completing the core app experience (P1), differentiating against hardware soundboxes with modern Android & on-device voice tech (P2), and scaling to multi-counter shops & official merchant APIs (P3).*

---

## 1. Market Context & Competitive Positioning

Indian small-and-medium merchants currently pay **₹100–₹250/month** per hardware soundbox (Paytm, PhonePe, BharatPe) — and each box is locked to a single QR ecosystem. Software soundbox apps (UPI Alert, AlertPay, AwazPe) win when they deliver:
1. **Universal UPI Aggregation:** GPay, PhonePe, Paytm, BHIM, WhatsApp Pay, BharatPe, and Bank apps in one place (PaySpeak already maps 20 apps!).
2. **Zero Missed Payments & Zero False Alerts:** Merchant trust collapses immediately if a ₹500 customer payment is silently dropped (current 2-min blackout bug) or an outgoing payment is announced as received.
3. **Instant, Loud, Natural Regional Voice:** Clear Indian-accented announcements in the merchant's local language, audible in noisy shops, with Indian numbering (*Lakh* / *Crore*).
4. **Built-in Daily Khata (Ledger):** Instant visibility into Today's total collection (₹ + count), searchable history, and one-tap replay when a shop is noisy or a customer disputes a payment.
5. **100% Privacy & On-Device Processing:** No login required, no financial data uploaded to third-party servers — a major trust differentiator over ad-heavy competitors.

---

## 2. Prioritized Execution Roadmap (P0 → P3)

### Phase P0 — Stabilize, Secure & Comply *(Must-Do Before Any Release)*
*Goal: Eliminate merchant-trust bugs, security/privacy leaks, Play Store rejection traps, and establish a regression test net.*

| # | Initiative | Impact | Effort | Key Architectural Guardrails |
| :--- | :--- | :--- | :--- | :--- |
| **P0.1** | **Security & Privacy Hardening** | Critical | S | Replace exported broadcast with in-process `Channel(Channel.BUFFERED)` controller; gate `DebugLogger` on `BuildConfig.DEBUG` and scrub all raw PII `Log.*`; exclude `payspeak_database` in `backup_rules.xml` & `data_extraction_rules.xml`; enable R8 (`isMinifyEnabled = true`); set `SettingsActivity` `exported="false"`; remove `intentMatchingFlags="none"`. |
| **P0.2** | **Fix Payment Parsing & Deduplication** | Critical | M | Fix `CommonPaymentParser` to veto outgoing payments & UPI collect requests; add per-app templates for top 6 UPI apps; concatenate multi-part SMS PDUs; fix `SmsAmountExtractor` hyphenated-date, multi-word, and value-dedup bugs; centralize dedup inside `PaymentAnnouncerService` after 3s window; fix disjoint-UTR `+0.2` bug and eliminate 2-min same-amount merchant blackout. |
| **P0.3** | **Harden `SpeechEngine` & Wire Live Preferences** | Critical | S | Check `tts.speak()` return value; implement 3-arg `onError` + `onStop` + 15s watchdog timeout; guard `wakeLock.release()` with `isHeld`; make `isReady` `@Volatile`; match `AudioAttributes` to `AudioFocusRequest`; observe `SharedPreferences` live for language, speed, pitch, and volume; downgrade FGS notification channel to `IMPORTANCE_LOW`. |
| **P0.4** | **Play Store & Android 14–16 Compliance** | Critical | M | Remove unused `READ_SMS` & `NEARBY_WIFI_DEVICES`; add `<queries>` for `OemAutoStartHelper`; replace always-on `mediaPlayback` FGS with OS-bound `NotificationListenerService` + on-demand `foregroundServiceType="shortService"` (API 34+); introduce `playStore` (NLS-only) vs `direct` (optional SMS) Gradle flavors. |
| **P0.5** | **Core JVM Unit Test Suite** | Critical | M | Add `kotlinx-coroutines-test` & `mockk`; write 50+ unit tests covering `PaymentParsers`, `SmsAmountExtractor`, `DuplicateDetector`, `LanguageManager` (including real Indian UPI/bank fixtures, debit/collect-request vetoes, multi-part SMS, and repeat fixed-price merchant payments). |

---

### Phase P1 — Complete Core Product & Modernize Architecture *(MVP Launch Ready)*
*Goal: Turn the 3 empty stub tabs and static Home screen into a complete, trustworthy daily merchant tool.*

| # | Initiative | Impact | Effort | Key Architectural Guardrails |
| :--- | :--- | :--- | :--- | :--- |
| **P1.1** | **Room DB v2 + Real Merchant Ledger** | High | M | Retain `announced_payments` (configurable 30/90/365-day retention instead of 1h purge); add `source`, `utr`, `packageName` columns + `@Index(timestamp)` via explicit `Migration(1, 2)` + `MigrationTestHelper` tests (never destructive migration); expose reactive `Flow` queries for Today's Total, Last Payment, and History. |
| **P1.2** | **Wire Live Home Dashboard & Activity History** | High | M | Bind `HomeFragment` Last Payment, Today Summary, and Recent 5 Transactions to Room `Flow`; reflect honest permission status (Amber/Red when paused); add one-tap **"Test Payment Alert"** button; build `ActivityFragment` with `RecyclerView` + `ListAdapter`/`DiffUtil`, date grouping, search, app filter chips, and **one-tap Replay Announcement** on every row. |
| **P1.3** | **Build `VoiceFragment` & Unify `SettingsHomeFragment`** | High | M | Build `VoiceFragment` with **Language Picker** (native script labels), Material 3 `Slider`s for Speed/Pitch/Volume (persist on `onStopTrackingTouch`), Announcement Style (Amount only vs Amount + Sender + App, Repeat 2x toggle), optional Soundbox Chime before TTS, and localized Test button. Build `SettingsHomeFragment` (retiring competing `SettingsActivity`) with unified `PermissionStatusHelper`, Quiet Hours, Minimum Amount Threshold, Improve Detection toggle, and `ActivityNotFoundException` guards. |
| **P1.4** | **Build & UI Hygiene Cleanup** | Medium | S | Enable `viewBinding = true`, migrate Room from Kapt `1.9.24` to KSP, clean up deprecated AGP 9 flags, remove 19 unused drawables + 13 unused strings, localize all hardcoded strings, fix Dark Mode SVG & button contrast, and fix `MainActivity` fragment recreation on tab switch. |

---

### Phase P2 — Merchant Differentiation & Modern Tech Opportunities *(Growth & Retention)*
*Goal: Introduce high-leverage Android & on-device voice technology that makes PaySpeak better than paid hardware soundboxes.*

| # | Tech / Feature Opportunity | Why It Matters | Implementation Approach |
| :--- | :--- | :--- | :--- |
| **P2.1** | **10+ Indian Regional Languages + Indian Numbering** | Expands beyond EN/HI/MR to pan-India merchants (Gujarati, Tamil, Telugu, Kannada, Bengali, Punjabi, Malayalam, Odia). | Extend `LanguageManager` with localized templates, proper singular/plural, and Indian Lakh/Crore phrasing. |
| **P2.2** | **On-Device Neural Offline TTS (`Sherpa-ONNX` + `Piper`/`Kokoro-82M`)** | Stock Android TTS voices on budget Indian phones often sound robotic or lack downloaded regional voice packs, failing offline. | Offer an **optional downloadable neural Hindi/Indic voice pack** powered by `k2-fsa/sherpa-onnx` (precedent: `CodeBySonu95/VoxSherpa-TTS`). **Guardrail:** Deliver native `.so` libs via **Play Feature Delivery (Dynamic Feature Module)** so the base APK stays <10 MB. |
| **P2.3** | **Bluetooth Speaker Auto-Routing & Audio Ducking** | Many shopkeepers connect a ₹400 Bluetooth speaker at the counter. | Detect connected A2DP Bluetooth speakers, show a "Speaker Connected" pill on Home, smoothly duck background music during announcements, and restore previous volume afterward. |
| **P2.4** | **Daily Shift Reports & Export (CSV / PDF / WhatsApp)** | Shopkeepers reconcile cash + UPI totals at closing time every night. | One-tap "Share Today's Summary" (formatted text/WhatsApp or CSV/PDF via `FileProvider`), plus daily/weekly trend chart in Activity tab. |
| **P2.5** | **Quick Settings Tile & Home Screen Widget** | One-tap Mute/Resume during personal calls or lunch breaks without opening the app. | Android `TileService` + Glance/AppWidget showing Today's ₹ Total, Last Payment, and Mute toggle. |
| **P2.6** | **Smart Anti-Fraud & Fake-Screenshot Guardrails** | Fake UPI screenshot apps are the #1 pain point for Indian kirana stores. | Add an unmistakable audio chime + full-screen/overlay "Verified Payment Received" flash option, plus a **Suspicious Alert** warning if a notification mimics a UPI app from an unrecognized package. |

---

### Phase P3 — Scale, Multi-Counter Shops & Official Merchant APIs *(Expansion)*
*Goal: Support larger shops and unlock a 100% zero-scraping Play-Store-native enterprise tier.*

| # | Initiative | Strategic Value | Key Guardrails |
| :--- | :--- | :--- | :--- |
| **P3.1** | **Multi-Device Staff Relay (Shop Owner ↔ Cashier)** | Owner receives UPI on their phone, while the cashier counter phone announces the payment aloud. | Local Wi-Fi/NSD relay or opt-in encrypted FCM relay. **Guardrail:** Require QR/PIN pairing + HMAC-signed payloads so nearby devices on shop Wi-Fi cannot spoof fake announcements. |
| **P3.2** | **Official Merchant Gateway Webhook Mode** | 100% Play-Store-safe tier requiring **zero** `NotificationListenerService` or SMS permissions. | Optional merchant login connecting Razorpay / Cashfree / PhonePe Business / Paytm Business webhooks → lightweight cloud relay → FCM push to PaySpeak. |
| **P3.3** | **Smart Parser Telemetry (Opt-In Privacy-Safe)** | Improves detection accuracy when UPI apps change notification text formats. | Wire the existing `ImproveDetection` onboarding toggle to actually work: mask all amounts, names, VPAs, and numbers locally before allowing the user to optionally submit an anonymized format template. |

---

## 3. Open Product Decisions for the Founder / Developer

Before starting Stage 4 implementation, please confirm your preference on these 3 strategic decisions:

1. **Distribution Strategy (Play Store vs Direct APK):**
   - Do you plan to publish on **Google Play Store**? If yes, we should immediately adopt the `playStore` (NotificationListener-only, `shortService` FGS, zero `RECEIVE_SMS`/`AccessibilityService`) vs `direct` flavor split in P0.4.
2. **Payment History Retention Policy:**
   - Currently Room deletes payments after **1 hour**. Should we default to **90 days** (or Unlimited with a "Clear History" button) once we wire Home & Activity tabs in P1.1?
3. **First Execution Sprint:**
   - Recommend starting with **Sprint 1 = P0.1 + P0.2 + P0.3 + P0.5** (Security/PII fixes, Parser/Dedup fixes, `SpeechEngine` + live settings, and Core Unit Test Suite) before building the P1 UI tabs, so the foundation is rock-solid and regression-tested.
