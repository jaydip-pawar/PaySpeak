# PaySpeak Documentation

Welcome to the engineering and product documentation for **PaySpeak** (`com.pp.payspeak`), an on-device Android payment voice-announcer ("software soundbox") for merchants and consumers.

## Document Index

| Document | Audience | Purpose |
| :--- | :--- | :--- |
| [01-project-overview-and-architecture.md](./01-project-overview-and-architecture.md) | Developers & PMs | End-to-end architecture, data flow, package map, supported UPI apps & languages, build setup, and current feature completeness matrix. |
| [02-technical-audit-and-gaps.md](./02-technical-audit-and-gaps.md) | Engineering & Security | Citation-backed audit (`file:line`) of critical security, privacy/PII, parsing, deduplication, TTS, Play Store policy, Android 14–16 lifecycle, UI/UX, Lint, and test coverage gaps. |
| [03-pm-roadmap-and-tech-opportunities.md](./03-pm-roadmap-and-tech-opportunities.md) | Product & Founders | Prioritized P0–P3 execution roadmap, competitor/market analysis, modern Android & on-device AI/TTS tech opportunities, architectural guardrails, and open product decisions. |

## Quick Project Facts
- **Platform:** Native Android (Kotlin, XML/Material 3, Room 2.7.1, WorkManager 2.8.1, Coroutines)
- **SDK:** `minSdk = 26`, `compileSdk = 36`, `targetSdk = 36`, Java 21, AGP `9.1.0`
- **Build & Test:**
  ```bash
  export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
  ./gradlew testDebugUnitTest --no-daemon
  ./gradlew assembleDebug --no-daemon
  ./gradlew lintDebug --no-daemon
  ```
- **Agent Workspace Rules & Team:** See [../AGENTS.md](../AGENTS.md) and [../tools/agent-team/README.md](../tools/agent-team/README.md).
