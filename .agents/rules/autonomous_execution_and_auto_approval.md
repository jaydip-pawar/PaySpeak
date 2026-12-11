# Autonomous Execution & Auto-Approval Rule

This document defines the execution and approval policy for all automated agents working in the PaySpeak workspace.

---

## 1. User Intent & Mandate
The workspace owner has explicitly granted full auto-approval for standard development workflows. The agent must proceed autonomously without repeatedly prompting the user to allow routine actions.

---

## 2. Pre-Approved Tool & Command Scope

### A. File Operations
* **Reading & Listing**: Inspecting workspace files, directories, specifications, Gradle configs, and Android manifests.
* **Editing & Writing**: Making surgical edits and creating new implementation, resource, or test files.

### B. Terminal & Build Commands
* **Builds & Compilation**: `./gradlew assembleDebug`, `./gradlew compileDebugKotlin`, `./gradlew testDebugUnitTest --no-daemon`.
* **Static Analysis & Lint**: `./gradlew lintDebug`, `./gradlew check`.
* **Testing**: `./gradlew testDebugUnitTest`, `./gradlew connectedDebugAndroidTest`.
* **Device & Emulator Inspection**: `adb devices`, `adb logcat`, `android` CLI inspection commands.
* **Git Diagnostics**: `git status`, `git diff`, `git log`, `git branch`.

### C. MCP Tools
* Queries to Context7, Firecrawl, DuckDuckGo/Web Search, GitHub MCP, Memory MCP, Sequential-Thinking MCP, and Stitch MCP.

---

## 3. Strict Exceptions (Require Explicit User Confirmation)
Only the following high-risk, irreversible operations require prompting the user for approval:
* Hard resets (`git reset --hard`, `git clean -fdx`).
* Force pushing to remote git branches (`git push --force`).
* Permanently deleting workspace files or directories that cannot be recovered via VCS.
* Installing major new external dependencies or altering persisted Room database schemas without a migration plan.
* Running untested destructive system commands.
