# Clean Architecture, Modularity & Resource Hygiene

This document defines architectural standards for modularity, separation of concerns, and UI decoupling across the PaySpeak Android codebase.

---

## 1. Layered Separation of Concerns
Keep code cleanly separated across PaySpeak's package boundaries (`com.pp.payspeak`):

* **Core Logic (`core/`, `model/`)**:
  - Pure business logic: payment extraction, parsers, deduplication, language formatting, and domain models.
  - Keep free of `Activity`, `Fragment`, and `View` dependencies so core logic is fast and easy to unit test on the JVM (`testDebugUnitTest`) without Robolectric or a device.
* **Data & Persistence (`database/`)**:
  - Room entities, DAOs, database definitions, and schema migrations.
  - Always export Room schemas (`app/schemas/`) and provide explicit migrations when bumping database versions.
* **Android Services & Receivers (`services/`)**:
  - `PaymentAnnouncerService`, `NotificationListenerServiceImpl`, `AccessibilityServiceImpl`, `SMSBroadcastReceiver`, `BootReceiver`, `WorkManager` workers.
  - Delegate parsing, deduplication, and speech formatting to `core/` components rather than embedding business rules directly inside service callbacks.
* **Presentation (`ui/`)**:
  - Activities, Fragments, Adapters, and UI state binding.
  - Keep UI free of raw database queries, regex parsing, or heavy I/O on the main thread.

---

## 2. Resource & Theme Token Discipline
* **No Hardcoded Styling or Strings**:
  - Avoid raw hex colors, arbitrary pixel dimensions, and hardcoded user-facing strings inside Kotlin code or XML layouts.
  - Consume centralized resources in `res/values/colors.xml`, `res/values-night/colors.xml`, `res/values/dimens.xml`, `res/values/styles.xml`, `res/values/themes.xml`, and `res/values/strings.xml`.
* **Privacy-Safe Diagnostics**:
  - Debug logs must never emit raw SMS bodies, full bank/UPI account numbers, payer phone numbers, or other sensitive PII in release builds. Prefer opaque hashes/IDs, lengths, app identifiers, and enum states.
