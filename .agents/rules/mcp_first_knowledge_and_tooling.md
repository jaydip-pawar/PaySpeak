# MCP-First Knowledge & Tooling Rule

This document defines mandatory protocols for all agents working in the PaySpeak workspace: **Always prioritize Model Context Protocol (MCP) servers and official tooling to acquire latest, authoritative knowledge and execute operations.**

---

## 1. Core Principle: Latest Knowledge Over Static Assumptions
* **No Outdated Assumptions**:
  Underlying frameworks (Android SDK 36+, Android Gradle Plugin 9+, Kotlin 2.x, Room, WorkManager, Material Components) and Android background/foreground service policies evolve continuously. The agent must **never** rely on stale training data or assumed API signatures.
* **MCP As Primary Knowledge Source**:
  Whenever investigating build warnings, API deprecations, library versions, Android OEM/foreground-service restrictions, or framework behavior, the agent must proactively consult configured MCP servers before attempting code changes.

---

## 2. Tooling Selection Matrix

| Domain / Task | Mandatory Toolchain |
| :--- | :--- |
| **Framework & Library Docs** (AndroidX, Kotlin, Room, WorkManager, Material) | **Context7** (`resolve-library-id` -> `query-docs`) and **Firecrawl** (`firecrawl_scrape`, `firecrawl_search`) |
| **Web Research & Live OSS Issues** | **DuckDuckGo MCP** (`search`, `fetch_content`) and `search_web` |
| **Android Build, Devices & Emulators** | `./gradlew` (with Android Studio JBR `JAVA_HOME`), `adb`, and `android` CLI |
| **GitHub & Repository Research** | **GitHub MCP** (`search_repositories`, `search_code`, `get_issue`) |
| **UI Design & Prototyping** | **Stitch MCP** (configured in `.vscode/mcp.json`) |
| **Cross-Session Knowledge & Entities** | **Memory MCP** (`read_graph`, `create_entities`, `create_relations`) |
| **Complex Multi-Step Reasoning** | **Sequential-Thinking MCP** (`sequentialthinking`) |

---

## 3. Investigation & Modification Workflow
1. **Query Relevant MCP**: Call the domain-specific MCP tool to fetch recent breaking change guides, release notes, or official Android/Kotlin documentation.
2. **Inspect Active Workspace Code**: Cross-reference discovered patterns directly against `app/build.gradle.kts`, `gradle/libs.versions.toml`, `AndroidManifest.xml`, and Kotlin source files.
3. **Execute Non-Breaking Modern Implementation**: Implement changes according to current Android/Kotlin best practices and API-level guards (`minSdk = 26`, `targetSdk = 36`).
4. **Tool-Assisted Verification**:
   - Run `./gradlew testDebugUnitTest` to verify zero regression.
   - Run `./gradlew assembleDebug` (and `./gradlew lintDebug` when touching Android components/resources) to verify clean builds.
