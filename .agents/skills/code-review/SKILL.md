---
name: code-review
description: >
  Systematic code review skill for PaySpeak. Uses Gradle lint, unit tests, and
  structured architectural, lifecycle, security, performance, dead code, and UX copy
  checklists to perform comprehensive reviews. Activate before any PR merge or when
  asked to audit a feature area.
---

# Code Review Process — PaySpeak

## When to Use This Skill

- Before merging any feature branch
- After completing a large refactor
- When debugging unexpected runtime, background-service, or TTS behavior
- Periodic audits of feature areas

---

## 1. Quick Static Analysis & Tests First

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"

# Unit tests + debug build + Android Lint
./gradlew testDebugUnitTest assembleDebug lintDebug --no-daemon

# Optional: Semgrep security & secrets scan (if installed)
semgrep --config=p/kotlin --config=p/secrets --error app/src/main/
```

---

## 2. Review Checklist

### Architecture & Modularity
- [ ] Core parsing, extraction, deduplication, and formatting logic lives in `core/` (free of `Activity`/`Fragment`/`View` dependencies)
- [ ] Services/receivers delegate business logic to `core/` and `database/` instead of embedding complex parsing inline
- [ ] Room DB schema changes increment version, export schema JSON to `app/schemas/`, and include a tested `Migration`
- [ ] Coroutines use structured concurrency and appropriate dispatchers (`Dispatchers.IO` for DB/disk, `Dispatchers.Default` for parsing, `Dispatchers.Main` for UI)

### Android Lifecycle & Reliability
- [ ] Foreground service types match `AndroidManifest.xml` and comply with Android 14+/15+/16+ rules (`targetSdk = 36`)
- [ ] `NotificationListenerService`, `AccessibilityService`, and `BroadcastReceiver` handle null/malformed extras defensively without crashing
- [ ] No main-thread disk/DB/blocking I/O (ANR prevention)
- [ ] Listeners, receivers, `TextToSpeech`, and `WakeLock` instances are cleanly released in `onDestroy` / `onStop`

### Security & Privacy
- [ ] Exported components in `AndroidManifest.xml` are strictly necessary and protected with appropriate permissions
- [ ] No raw SMS bodies, bank account numbers, UPI VPAs, or sensitive PII leaked to release logs
- [ ] No hardcoded credentials, API keys, or secrets

### UX Copy (Non-Technical)
- [ ] No raw exception messages or stack traces shown in `Toast`, `Snackbar`, `TextView`, or dialogs
- [ ] No technical jargon in user-visible strings
- [ ] All user-visible strings live in `res/values/strings.xml`
- [ ] Error states provide empathetic, actionable copy

### Dead Code Elimination
- [ ] No commented-out code blocks
- [ ] No unused imports, dead methods, or unused XML resources
- [ ] No orphaned feature flags or duplicate legacy code paths

### Testing
- [ ] New parsing/extraction/deduplication/business logic has JVM unit tests in `app/src/test/`
- [ ] Bug fixes include a regression test reproducing the failure case
- [ ] `./gradlew testDebugUnitTest` and `./gradlew assembleDebug` pass cleanly

---

## 3. Review Output Format

Structure your review as:

```markdown
## Code Review Summary

### Critical Issues (Must Fix Before Merge)
- [LIFECYCLE] app/src/main/java/com/pp/payspeak/services/ExampleService.kt:45 — WakeLock acquired without timeout or finally release
  -> Acquire with explicit timeout and release in finally/onDestroy

### High Priority (Fix in Same Sprint)
- [PERFORMANCE] app/src/main/java/com/pp/payspeak/ui/ActivityFragment.kt:123 — Room query executed on Main dispatcher
  -> Move query to Dispatchers.IO via lifecycleScope

### Medium Priority (Track in Backlog)
- [QUALITY] app/src/main/java/com/pp/payspeak/core/parser/PaymentParsers.kt:67 — Duplicate regex pattern across two parsers

### Strengths
- Clean separation between parser logic and NotificationListenerService
- Strong edge-case unit test coverage for multi-currency amounts
```
