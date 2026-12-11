---
name: agentic-qe-testing
description: >
  Agentic Quality Engineering skill for PaySpeak (Android/Kotlin). Covers JVM unit
  testing (JUnit, coroutines, mocking), Room database migration/DAO tests, instrumented
  UI/integration tests (AndroidJUnitRunner, Espresso), regression test design, and
  coverage discipline. Activate when writing new features, fixing bugs, or auditing test coverage.
---

# Agentic Quality Engineering — PaySpeak

## Testing Pyramid for PaySpeak

```
          ┌──────────────────────┐
          │ Instrumented / E2E   │  ~10% — End-to-end Android flows
          │ (androidTest + ADB)  │         Emulator / real device
          ├──────────────────────┤
          │ Integration / DB     │  ~25% — Room DAOs, migrations,
          │ & Service Tests      │         parser + deduplication pipelines
          ├──────────────────────┤
          │ JVM Unit Tests       │  ~65% — Parsers, extractors, deduplication,
          │ (app/src/test/)      │         language formatting, models
          └──────────────────────┘
```

---

## 1. JVM Unit Testing (Kotlin + JUnit)

### Structure
Mirror `app/src/main/java/com/pp/payspeak/` under `app/src/test/java/com/pp/payspeak/`:
```
app/src/test/java/com/pp/payspeak/
  core/
    deduplication/DuplicateDetectorTest.kt
    extraction/PaymentExtractionEngineTest.kt
    language/LanguageManagerTest.kt
    parser/PaymentParsersTest.kt
    parser/SmsAmountExtractorTest.kt
```

### Patterns (AAA — Arrange, Act, Assert)
```kotlin
class SmsAmountExtractorTest {
    @Test
    fun `extracts rupee amount with commas and decimals`() {
        // Arrange
        val smsBody = "Rs. 1,250.50 credited to A/c XX1234 via UPI"

        // Act
        val result = SmsAmountExtractor.extractAmount(smsBody)

        // Assert
        assertEquals(125050L, result)
    }

    @Test
    fun `ignores OTP and debit alerts`() {
        // Arrange
        val smsBody = "Your OTP is 482910 for Rs. 500 debit"

        // Act
        val result = SmsAmountExtractor.extractAmount(smsBody)

        // Assert
        assertNull(result)
    }
}
```

### Run Unit Tests
```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew testDebugUnitTest --no-daemon
```

---

## 2. Instrumented & UI Tests (`app/src/androidTest/`)

Use instrumented tests for:
- Room database CRUD and schema migration verification (`Room.inMemoryDatabaseBuilder`)
- Activity/Fragment UI states (onboarding, setup checklist, activity history, settings)
- Verifying error states render user-friendly copy (never raw exceptions)

### Run Instrumented Tests (with Emulator or Device Connected)
```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew connectedDebugAndroidTest --no-daemon
```

---

## 3. Regression & Edge-Case Matrix for PaySpeak

When testing payment detection, extraction, deduplication, or speech:
- **Amount formats:** Whole rupees (`₹500`), decimals (`Rs. 125.50`), Indian comma grouping (`1,00,000`), paise-only, currency prefixes (`INR`, `Rs`, `₹`).
- **False positives:** OTP messages, promotional offers, cashbacks, debit/sent payments, balance inquiries, failed/pending transactions.
- **Deduplication:** Same payment arriving simultaneously via NotificationListener + SMS + Accessibility within the dedup window; distinct identical-amount payments arriving outside the dedup window.
- **Lifecycle & OEM resilience:** Service restart after task removal, boot completion, OTA package replacement, missing permissions degrading gracefully without crashes.
- **Privacy:** Verify tests and debug hooks never assert on or leak sensitive PII into release logs.

---

## 4. Target Coverage Guidelines

| Layer | Target Coverage |
|-------|-----------------|
| Core parsers & extraction (`core/parser/`, `core/extraction/`) | **90%+** |
| Deduplication & language formatting (`core/deduplication/`, `core/language/`) | **85%+** |
| Database DAOs & migrations (`database/`) | **80%+** |
| Services & UI state logic (`services/`, `ui/`) | **70%+** |

---

## 5. Testing Checklist

- [ ] Unit tests for all new/modified parsers, extractors, deduplication, and formatting logic
- [ ] Every bug fix includes a failing-before-fix regression test
- [ ] Edge cases covered (nulls, empty strings, malformed notifications, debit vs credit, duplicate events)
- [ ] Error state tests verify NO raw exception text is shown in UI
- [ ] `./gradlew testDebugUnitTest` passes with zero failures
- [ ] `./gradlew assembleDebug` and `./gradlew lintDebug` pass cleanly
