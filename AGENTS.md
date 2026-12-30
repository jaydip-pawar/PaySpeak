# Workspace Rules for PaySpeak

## Project Overview
- **Platform:** Native Android (Kotlin, Material Components, View-based UI, Room, WorkManager, Coroutines)
- **Package / Application ID:** `com.pp.payspeak`
- **SDK Targets:** `minSdk = 26`, `compileSdk = 36`, `targetSdk = 36`, Java 21
- **Core Purpose:** Real-time payment notification/SMS/accessibility detection, deduplication, and multi-language offline voice announcement (Sarvam Bulbul v4 Flash Opus voice packs) for merchants and consumers.
- **Key Packages (`app/src/main/java/com/pp/payspeak/`):**
  - `core/` — `parser/`, `extraction/`, `deduplication/`, `language/`, `speech/`
  - `database/` — Room database (`PaySpeakDatabase`), DAOs, schemas exported to `app/schemas/`
  - `model/` — Payment data models
  - `services/` — `PaymentAnnouncerService`, `NotificationListenerServiceImpl`, `AccessibilityServiceImpl`, `SMSBroadcastReceiver`, `BootReceiver`, `PowerConnectionReceiver`, `ServiceRestartReceiver`, `ServiceWatchdogWorker`, `SetupReminderWorker`
  - `ui/` — Activities, Fragments, and `onboarding/`
  - `utils/` — `DebugLogger`, `OemAutoStartHelper`, helpers

## Build & Verification Commands
Always set `JAVA_HOME` to Android Studio's bundled JBR when running Gradle from the shell:
```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew testDebugUnitTest --no-daemon   # JVM unit tests
./gradlew assembleDebug --no-daemon       # Debug APK build
./gradlew lintDebug --no-daemon           # Android Lint
./scripts/build_and_run.sh                # Interactive install & launch on device/emulator
```

---

## 1. MCP-First Knowledge & Tooling
* **Always consult MCP servers before making changes**:
  - Use **Context7** (`resolve-library-id` -> `query-docs`) and **Firecrawl** (`firecrawl_scrape`, `firecrawl_search`) for up-to-date AndroidX, Kotlin, Room, WorkManager, Material, and Android SDK documentation.
  - Use **DuckDuckGo MCP** (`search`, `fetch_content`) or `search_web` and **GitHub MCP** for live OSS issues and Android OEM behavior.
  - Use **Stitch MCP** (configured in `.vscode/mcp.json`) for UI design workflows.
* **Reject Stale Assumptions**:
  - Verify Gradle/AGP 9+ rules, Android 14–16 foreground service restrictions, and library APIs via MCP tools rather than relying on stale training data.

## 2. Autonomous Execution & Auto-Approval
* **Auto-Approved Standard Operations**:
  - Reading, writing, editing, and creating workspace files are pre-approved.
  - Non-destructive development commands (`./gradlew testDebugUnitTest`, `./gradlew assembleDebug`, `./gradlew lintDebug`, `adb` inspection, `git status/diff/log`) and MCP tools are pre-approved.
  - Proceed with implementations and verifications directly without pausing for repetitive permission.
  - Only prompt for confirmation on irreversibly destructive operations (`git reset --hard`, `git push --force`, deleting untracked directories), major new dependencies, or unmigrated Room schema / `AndroidManifest.xml` permission changes.

## 3. User-Centric UX & Non-Technical Copy Standard
* **Strictly Zero Technical Jargon in App UI**:
  - PaySpeak is built for everyday merchants and consumers, not developers. Never use technical terms in user-facing UI copy (avoid "NotificationListenerService", "AccessibilityNodeInfo", "TTS engine", "BroadcastReceiver", "Room DB", "regex", "WakeLock", etc.).
  - Keep all user-visible strings in `app/src/main/res/values/strings.xml`.
* **Never Show Raw Errors or Exceptions in the UI**:
  - Never print or interpolate raw exceptions, error objects, or stack traces in `Toast`, `Snackbar`, `TextView`, or dialogs.
  - Always map errors to empathetic, helpful, user-friendly messages.

## 4. Dead Code Elimination & Feature Migration Hygiene
* **Mandatory Removal of Superseded Code**:
  - Whenever any feature, screen, service, or parser is updated, refactored, or replaced, thoroughly remove all obsolete, deprecated, or superseded code (dead methods, unused imports, unused XML resources, commented-out blocks).
* **Eliminate Conflicting Legacy Triggers & Bypasses**:
  - When introducing dedicated interactive flows (e.g., onboarding or setup permission screens), remove any legacy automatic triggers or parallel code paths that bypass the new flow.
* **Single Source of Truth & Zero Redundancy**:
  - Route operations through a single designated path with zero redundant legacy pathways.

## 5. Clean Architecture, Resource Hygiene & Privacy-Safe Logging
* **Layered Separation**:
  - Keep `core/` parsing, extraction, deduplication, and formatting free of `Activity`/`Fragment`/`View` dependencies so they remain fast to unit test on the JVM.
  - Keep `services/` thin—delegate parsing and speech logic to `core/`.
  - Keep `ui/` free of blocking DB/disk I/O on the main thread.
* **Centralized Resource Tokens**:
  - Consume `@color/`, `@dimen/`, `@style/`, `@string/`, and theme attributes instead of hardcoding hex colors, arbitrary dimensions, or display strings.
* **Privacy-Safe Diagnostics**:
  - Never emit raw SMS bodies, bank account numbers, UPI VPAs, phone numbers, or sensitive PII in debug/release instrumentation logs. Use opaque IDs, lengths, app identifiers, and enum states.

## 6. Agent Team & Quality Skills (`.agents/skills/` & `tools/agent-team/`)
* **ALWAYS Use `team-lead` by Default (No `/team-lead` Required):**
  - Whatever the developer asks or tells you in this workspace, **always** read and follow `.agents/skills/team-lead/SKILL.md` (and `tools/agent-team/team_memory.md`) by default — even when the user does not type `/team-lead`.
  - Apply the full 6-agent pipeline (parallel Stage 1 research, adversarial Checker debate, Stage 3 safety check, Stage 4 build/rubric, Stage 5 diff/privacy review, Stage 6 emulator/device verification) proportional to the task (for simple factual questions or one-off build requests, still respect `team_memory.md` decisions and route outputs through concise Lead checks without skipping safety/verification rules).
* **6-Agent Engineering Team** (default via `team-lead`, or `./tools/agent-team/.venv/bin/agent-team` for automated audits):
  - `team-lead` — Orchestrator (parallel fan-out/join, 2-round adversarial debate, `--mode free` via local `tools/free-gemini-api`, escalation & closure; reads `tools/agent-team/team_memory.md`)
  - `team-investigator` — Deep live OSS + codebase root-cause research, `ImplementationPlan`, and `Log-Assertion Contract`
  - `team-builder` — Read-only feasibility checks, clean feature-branch implementation, Gradle build/lint/test verification
  - `team-checker` — Independent counter-research, API safety checks, and universal `DONE WELL` quality gatekeeper
  - `team-verifier` — Baseline observability, `LogRubric`, and Android `logcat` forensic verification
* **5-Agent UI/Design Sub-Team** (under `team-lead` for any screen, theme, typography, icon, logo, illustration, motion, or responsiveness task):
  - `design-director` — Creative lead & orchestrator under `team-lead` (3-way discovery, concept matrix + ASCII wireframes, `DesignBriefPack`, rendered multi-size check)
  - `design-researcher` — Live internet UI references, commercial-free icons, 7-script OFL typography, illustrations, & strict `AssetLedger` license verifier (`references/open_asset_catalog.md`)
  - `design-systems` — Single-source-of-truth M3 View/XML tokens, Light/Dark mode, & full Android responsiveness (`sw320dp`–`sw1200dp+`, landscape, Display Size, `fontScale` 0.85×–2.0×, 7-script expansion)
  - `design-illustrator` — Custom VectorDrawables, AVDs, logos (with optical & 16/24/48dp stress tests), M3 shapes, bespoke WebP illustrations, & physics-based `Canvas`/`SpringAnimation` motion
  - `design-critic` — 9-pass anti-AI-slop redline gatekeeper (`PASS`/`REJECT`, max 2 rounds; WCAG AA, zero slop tells, real rendered multi-size screenshots, license check; credits `heydamir/unslop` CC-BY-4.0)
* **Quality & Review Skills**:
  - `code-review` — Systematic Android/Kotlin code review checklist and severity report format
  - `agentic-qe-testing` — PaySpeak testing pyramid, JUnit/Room/Espresso patterns, and regression edge-case matrix

## 7. Work Efficiently
* Every turn re-sends the whole conversation, so batch: in each turn, issue in parallel every independent search, read and edit or write you need next. Run all independent search operations at once; read all needed files (data, documents, references, source) in the same turn; read whole files within the max limit of your tool to read files, otherwise substantial ranges per read, plus the top of the file (for headers) if you may edit it; create or edit all files in one turn.
* In the shell, chain dependent steps with `&&` and independent checks with `;` so execution, validation, and status or diff checks happen in a single command across all affected targets; when a command fails, fix all reported errors before re-running.
* Never one call per turn; never repeat a search or re-read content you already know that hasn't changed. Working efficiently never means skipping checks to save turns; don't re-run passing tests or diffs without new edits.
