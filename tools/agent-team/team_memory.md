# AI Engineering Team Memory — PaySpeak

*(Read by `Lead` at Stage 0 before every new run.)*

## 1. Agent responsibilities
- **Lead (`gemini-4-neon`):** Sole developer interface, Stage 0 memory/log upkeep, parallel fan-out/join routing, 2-round gate enforcement, escalation & weekly proposals.
- **Investigator (`gemini-4-neon`):** Live open-source + docs + codebase root-cause research, ranked candidate options, `ImplementationPlan` & privacy-safe `Log-Assertion Contract`.
- **Builder (`gemini-4-hydrogen`):** Stage 3 read-only feasibility checks, Stage 4 feature-branch implementation, privacy-safe debug instrumentation, Room schema/migration upkeep, local Gradle build/lint/test runs.
- **Tester (`local-device-runner`):** Stage 5B automated Android Emulator/device E2E execution and runtime `adb logcat` collection once code & Stage 5 review pass (always shuts down spawned emulators/processes on exit).
- **Verifier (`gemini-4-hydrogen`):** Stage 1 observability/signature baseline, Stage 4B unbiased `LogRubric`, Stage 6 Android logcat forensics & privacy/PII leak detection.
- **Checker (`gemini-4-neon`):** Stage 1 independent counter-research (OSS issues/CVEs/Android OEM traps), Stage 3/5 API safety checks, universal `DONE WELL` gatekeeper (max 2 rounds + materiality judge).

## 2. Important decisions
- `[2026-12-11 | arch-v1]` Use 5 strictly non-overlapping ADK roles (`Lead`, `Investigator`, `Builder`, `Verifier`, `Checker`) + local `Tester` with multi-agent independent research before/during debate.
- `[2026-12-11 | graph-v1]` Google ADK 2.x (`Workflow`, `JoinNode`, `FunctionNode`, `LlmAgent`, `RequestInput`, `EventActions(route=...)`) used exclusively; deprecated `SequentialAgent`/`ParallelAgent`/`LoopAgent` forbidden.
- `[2026-12-11 | safety-v1]` Debug instrumentation must emit ONLY opaque IDs, enum states, durations, and counts—zero raw SMS bodies, bank account numbers, UPI VPAs, phone numbers, or PII.
- `[2026-12-11 | repo-v1]` Keep the agent team (`.agents/skills/team-*` and `tools/agent-team/`) inside the PaySpeak repo; `tools/free-gemini-api/` is gitignored and linked locally.
- `[2026-12-12 | build-v2]` Gradle uses `JAVA_HOME=$(/usr/libexec/java_home)` (OpenJDK 17 launcher + Foojay Java 21 toolchain); release APK builds via `./gradlew assembleRelease --no-daemon` with R8 keep rules in `app/proguard-rules.pro` and optional `keystore.properties` (fallback to debug keystore for local testing).
- `[2026-12-12 | product-v1]` Distribution: Target Google Play Store primarily (with direct APK fallback if policy restricts SMS/Accessibility). Payment history retention: **Unlimited**. Priority order: fix P0 false-detection, reliability ("stops working"), and security/privacy bugs first, then complete UI/ledger and build **own multi-language offline neural voices** (independent of device TTS packs).
- `[2026-12-12 | ml-voice-v5]` On-device NER+Intent upgraded to OTA-only 4-layer Multi-Scale DilatedConv (`dim=128`, `498 KB` INT8 ONNX / `388.8 KB` ZIP, MIT, 54k samples, 8100/8100 val, 0 FP, 70/70 hard benchmark incl. Paytm/PhonePe/GPay look-alikes). Zero Android device TTS dependency: English bundled (4 Apache-2.0 personas in `voices.npz`) + 6 self-hosted OTA Indian voices (`hi` KittenTTS Apache-2.0 9.3 MB + `mr, gu, bn, kn, te` IISc SYSPIN VITS INT8 MIT/CC-BY-4.0 ~25 MB each with per-model `blank_id` in `voice_meta.json`), plus pure-Kotlin royalty-free pre-announcement chimes (`PaymentChimePlayer`).
- `[2026-12-12 | ops-v1]` NEVER leave `IsDaemon: true` background tasks running at end of turn (misleads the user into thinking the agent is still working). Always run test servers inside scoped subshells with `trap cleanup EXIT`.
- `[2026-12-12 | cloudflare-v1]` Production serverless backend & OTA CDN deployed on Cloudflare (`$0/month` free tier): Worker `https://payspeak-api.payspeak-in.workers.dev` + R2 bucket `payspeak-ota` (APAC, 7 OTA artifacts live with HTTP/2 `206` Range resume) + D1 database `payspeak-feedback` (`561c95b6-dda7-4f34-afa2-1d87ff65f5c3`, APAC). Admin key stored strictly as an encrypted Cloudflare Worker secret (`ADMIN_API_KEY`) and locally in gitignored `cloudflare-worker/.env.cloudflare`.
- `[2026-12-23 | admob-testing-v1]` Developer explicitly requires **Google's official test AdMob IDs** (`ca-app-pub-3940256099942544~3347511713` / `ca-app-pub-3940256099942544/5224354917`) for ALL Internal App Sharing and closed-testing `playStoreRelease` AAB/APK builds (pass `-PPAYSPEAK_ALLOW_TEST_RELEASE=true -PPAYSPEAK_ADMOB_APP_ID=... -PPAYSPEAK_ADMOB_REWARDED_ID=...`; keep `gradle.properties` production IDs intact until the developer explicitly promotes from closed testing to live Play Store production).
- `[2026-12-23 | default-team-lead-v1]` Always follow `team-lead` (`.agents/skills/team-lead/SKILL.md`) by default on every request in this workspace without waiting for the developer to type `/team-lead`.

## 3. Known issues
- *(None recorded yet — verify live source files before assuming any issue exists.)*

## 4. Previous improvements
- *(None yet — populated only after explicit developer approval at `WeeklyGate`.)*

## 5. Developer preferences and instructions
- **Free Gemini API First (No Manual Web UI):** Always route structured `Checker` / `Verifier` audits via local **`free-gemini-api`** (`http://127.0.0.1:8001/v1`, `agent-team --mode free`), starting `goapi` from inside `tools/free-gemini-api/free-gemini-api/` with `trap cleanup EXIT` so no background proxy lingers. Avoid token-consuming manual Chrome Web UI operations.
- **Live OSS priority:** Stage 1 research must inspect source code/issues from **at least 2 live, actively maintained open-source reference projects** (not just blogs/tutorials).
- **Evidence-backed debate:** Multiple agents research independently before debating; Round 1 rejects require targeted follow-up research on cited counter-evidence.
- **Tester & Auto-Push Closure:** Always include **Tester** to run Android Emulator/device E2E after code & Stage 5 review pass. Once host Gradle tests, Android E2E, and Stage 5/6 `free-gemini-api` audits all `PASS`, Lead commits and pushes the branch cleanly.
- **Strict approval gates (non-push):** Ask before installing new Gradle dependencies, deleting untracked workspace data, or altering persisted Room DB schemas without migrations / AndroidManifest permissions.
- **Zero raw errors / zero hidden failures:** Every failed round stays logged in `tools/agent-team/run_log.jsonl`; escalate after 2 failed rounds with the 4-field payload.
