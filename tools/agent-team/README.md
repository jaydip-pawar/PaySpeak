# 5-Agent Engineering Team (Google ADK 2.x + Antigravity Skills) — PaySpeak

## What This Solves
Replaces slow manual research-then-patch cycles with an evidence-backed 5-agent graph (`Lead`, `Investigator`, `Builder`, `Verifier`, `Checker`) + local `Tester` featuring:
- **3-way parallel independent research** (`Investigator` live OSS + repo root cause || `Checker` independent failure/CVE/OEM counter-research || `Verifier` baseline observability scan).
- **Citation-backed adversarial debates** capped at 2 rounds per gate before escalating with a 4-field decision payload.
- **Privacy-safe debug instrumentation & Android device/emulator logcat verification** (`Log-Assertion Contract` + automated PII/secret leak scanning).

## What Each Agent Does
1. **Lead (`gemini-4-neon`):** Sole developer interface, reads `team_memory.md`, coordinates parallel fan-out/join, manages HITL gates, logs every action to `run_log.jsonl`.
2. **Investigator (`gemini-4-neon`):** Inspects >=2 live open-source projects + codebase, writes `ImplementationPlan` and privacy-safe `Log-Assertion Contract`.
3. **Builder (`gemini-4-hydrogen`):** Runs Stage 3 read-only feasibility checks, implements approved fixes + debug hooks on a clean branch, passes local Gradle build/lint/tests.
4. **Verifier (`gemini-4-hydrogen`):** Maps baseline observability, writes unbiased `LogRubric`, runs deterministic leak/assertion checks on Android logcat files.
5. **Checker (`gemini-4-neon`):** Runs independent counter-research & API safety audits, enforces `DONE WELL` checklists across every stage (max 2 rounds).

## Architecture Overview
Built on **Google ADK 2.x** graph primitives (`Workflow`, `JoinNode`, `@node`, `EventActions(route=...)`, `RequestInput`, `InMemoryRunner`) — zero deprecated `SequentialAgent`, `ParallelAgent`, or `LoopAgent`.
- **Stage 1 -> Stage 2:** 3-way parallel research -> `join_research` -> `research_checker` (loop <=2 via `inv_res_followup`).
- **Stage 3:** 3-way parallel plan/feasibility/docs -> `join_plan` -> `plan_checker` (loop <=2) -> `PlanGate` HITL pause when Room DB schema, AndroidManifest permissions, or core service lifecycle changes.
- **Stage 4 -> Stage 5:** Parallel `builder_fix || ver_rubric` -> `join_fix` -> `post_fix_checker` (loop <=2) -> `DeviceGate` HITL pause.
- **Stage 6:** Parallel multi-log verification (`ver_log_a || ver_log_b -> join_logs`) + `verifier_logs` -> `verify_checker` -> either `closure_report` or `prepare_reentry` back to Stage 1.

## Installation
```bash
cd tools/agent-team
uv venv .venv && source .venv/bin/activate
uv pip install -e ".[dev]"
```

## How to Run the Team
- **Validate graph topology offline:**
  ```bash
  ./tools/agent-team/.venv/bin/agent-team validate-graph
  ```
- **Run Stage 2 / 3 / 5 / 6 audit via local Free Gemini API (`$0`):**
  ```bash
  ./tools/agent-team/.venv/bin/agent-team run "<task>" --audit-file <path> --mode free --timeout 300
  ```
- **Deep chunk review (hybrid / offline prep):**
  ```bash
  ./tools/agent-team/.venv/bin/agent-team run "Audit PaymentExtractionEngine deduplication" --review-only --oss-domain android_services --oss-language kotlin --subdir app/src/main/java
  ```
- **Weekly improvement review:**
  ```bash
  ./tools/agent-team/.venv/bin/agent-team weekly
  ```
- **Inside Antigravity:** Invoke `/team-lead` in chat to run the Antigravity skill pipeline.

> **Model & Fallback Policy:**
> - **Zero-Paid-API Default (`$0` Cost):** `--mode auto` checks the local `free-gemini-api` proxy (`http://127.0.0.1:8001/v1`) **first**. Start it scoped to a run from `tools/free-gemini-api/free-gemini-api` via `./goapi` and verify `curl -sf http://127.0.0.1:8001/health`. Otherwise `--mode auto` falls back to `--mode hybrid` — **paid keys (`GEMINI_API_KEY`, `EXPLABS_API_KEY`) remain disabled by default** unless `--mode api` or `AGENT_TEAM_ALLOW_PAID_API=1` is explicitly set.
