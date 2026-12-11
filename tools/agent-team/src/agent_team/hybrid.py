"""Hybrid Antigravity/Chrome-Neon local execution bridge (no GEMINI_API_KEY required)."""

from __future__ import annotations

import json
import uuid
from pathlib import Path
from typing import Any

from .config import TeamConfig
from .tools import (
    append_run_log,
    evaluate_device_log_against_rubric,
    make_repo_tools,
    read_team_memory,
)


def run_hybrid_stage1_and_prepare_neon(
    config: TeamConfig,
    task: str,
    *,
    symbol: str = "",
    target_files: list[str] | None = None,
    subdir: str = "app/src/main/java",
    oss_language: str = "kotlin",
    oss_domain: str = "android_services",
    device_logs: str | None = None,
    required_tags: list[str] | None = None,
    run_id: str | None = None,
    review_only: bool = False,
) -> dict[str, Any]:
    """Run deterministic Stage 1/3/6 local tools and emit copy-paste-ready Chrome Web Gemini prompts."""
    rid = run_id or f"run_{uuid.uuid4().hex[:10]}"
    runs_dir = config.team_dir / "runs" / rid
    runs_dir.mkdir(parents=True, exist_ok=True)

    memory_text = read_team_memory(config.memory_file)
    tools = make_repo_tools(config.workspace_root)

    append_run_log(
        config.run_log_file,
        {
            "run_id": rid,
            "task": task[:160],
            "stage": "STAGE_0_INIT",
            "agent": "Lead",
            "model": "chrome-web-gemini",
            "event_type": "RUN_INIT",
            "review_only": review_only,
        },
    )

    # Stage 1 deterministic evidence across Investigator, Checker, and Verifier tracks
    oss_repos = tools["search_live_oss_repos"](task, language=oss_language, domain=oss_domain)
    oss_issues = tools["search_live_oss_issues"](task, domain=oss_domain)
    web_docs = tools["search_web_docs"](task)
    repo_hits = tools["search_repo_files"](symbol or task.split()[0], subdir=subdir)
    caller_sweep = tools["sweep_symbol_callers"](symbol, subdir=subdir) if symbol else "No symbol specified."

    target_paths = target_files or []
    privacy_scan = (
        tools["scan_source_privacy_and_raw_errors"](target_paths)
        if target_paths
        else "No target_files specified."
    )
    readonly_git = tools["run_readonly_cli"](["git", "status", "--short"])
    toolchain_check = "Skipped"
    file_snippets: list[str] = []
    if review_only and target_paths:
        budget_chars = 56000
        for rel_path in target_paths:
            snippet = tools["read_repo_slice"](rel_path, 1, 80)
            block = f"### `{rel_path}` (L1-80)\n```\n{snippet}\n```"
            if sum(len(s) for s in file_snippets) + len(block) > budget_chars:
                break
            file_snippets.append(block)
    snippets_text = "\n\n".join(file_snippets) if file_snippets else "None attached."

    evidence = {
        "run_id": rid,
        "task": task,
        "review_only": review_only,
        "oss_domain": oss_domain,
        "team_memory_loaded": bool(memory_text),
        "oss_repos": oss_repos,
        "oss_issues": oss_issues,
        "web_docs": web_docs,
        "repo_hits": repo_hits,
        "caller_sweep": caller_sweep,
        "static_privacy_scan": privacy_scan,
        "readonly_git_status": readonly_git,
        "toolchain_check": toolchain_check,
    }
    evidence_path = runs_dir / "01_stage1_evidence.json"
    evidence_path.write_text(json.dumps(evidence, indent=2, ensure_ascii=False), encoding="utf-8")

    append_run_log(
        config.run_log_file,
        {
            "run_id": rid,
            "task": task[:160],
            "stage": "STAGE_1_HYBRID_EVIDENCE",
            "agent": "Investigator+Checker+Verifier",
            "model": "local-deterministic-tools",
            "event_type": "STAGE_JOIN",
            "privacy_findings": 0 if privacy_scan == "CLEAN" else len(privacy_scan.splitlines()) - 1,
        },
    )

    common_context = (
        f"## Task\n{task}\n\n"
        f"## Local Repo Matches (`{subdir}`)\n{repo_hits}\n\n"
        f"## Caller Sweep\n{caller_sweep}\n\n"
        f"## Toolchain Baseline\n{toolchain_check}\n\n"
        f"## Live OSS Repositories (`{oss_domain}`)\n{oss_repos}\n\n"
        f"## Live OSS Issues\n{oss_issues}\n\n"
        f"## Web & Official Doc Pre-Check\n{web_docs}\n\n"
        f"## Static Privacy / Raw-Error Scan\n{privacy_scan}\n\n"
        f"## Workspace Source Excerpts\n{snippets_text}\n\n"
    )
    if review_only:
        neon_prompt = (
            f"Run **Stage 1 Deep Chunk Research** (NO code edits yet) for run `{rid}` in PaySpeak.\n"
            f"Use live Google Search and open-source project reviews (inspect actual files/PRs/issues "
            f"across >=2 production Android/Kotlin OSS repos such as `androidx/androidx`, "
            f"`android/architecture-samples`, `Kotlin/kotlinx.coroutines`, `signalapp/Signal-Android`, "
            f"`ankidroid/Anki-Android`, and official Android SDK docs).\n\n"
            f"{common_context}"
            "Return clean Markdown (never put unescaped `|` or `||` inside table cells; use bullet lists cleanly) covering:\n"
            "1. Live OSS Precedents & Official Docs (>=2 real repos with file paths/issues/ADRs)\n"
            "2. Internal Triggers & External/Android OEM Failure Traps / Race Conditions / Lifecycle & ANR Hazards\n"
            "3. Honest Gap & Compatibility Check against PaySpeak invariants (Android 8–16, zero raw exceptions in UI, privacy-safe logs, consumer copy)\n"
            "4. Downstream Ripple & Future Extensibility Readiness\n"
            "5. Ranked Architecture Options (>=2 concrete designs with tradeoffs) + Open Product Decisions."
        )
    else:
        neon_prompt = (
            f"Run Stage 2 Research Debate + Stage 3 ImplementationPlan & Log-Assertion Contract "
            f"for run `{rid}` using these verified Stage 1 findings:\n\n"
            f"{common_context}"
            "Output: (1) Stage 2 Checker score & verdict, (2) Stage 3 ranked ImplementationPlan, "
            "(3) Privacy-safe Log-Assertion Contract (opaque IDs/enums/durations/counts ONLY), (4) PlanGate flag."
        )
    prompt_path = runs_dir / "02_neon_browser_prompt.md"
    prompt_path.write_text(neon_prompt, encoding="utf-8")

    checker_prompt = (
        f"Run **Stage 2 Adversarial Checker Audit** on the Stage 1 Chunk Research above for `{rid}`.\n"
        "Search live OSS issue trackers, CVEs, breaking Android SDK changes, and platform docs independently to red-team the proposal.\n"
        "Return strict JSON or Markdown verdict covering:\n"
        "1. `status`: PASS | REJECT\n"
        "2. `e2ee_log_safety`: PASS | FAIL\n"
        "3. `blocking_defects` (with citations/file-line or issue URLs)\n"
        "4. `non_blocking_nits` & developer product decisions."
    )
    checker_prompt_path = runs_dir / "03_checker_browser_prompt.md"
    checker_prompt_path.write_text(checker_prompt, encoding="utf-8")

    log_eval: dict[str, Any] | None = None
    if device_logs:
        candidate = Path(device_logs.strip())
        raw_log = candidate.read_text(encoding="utf-8", errors="replace") if candidate.is_file() else device_logs
        log_eval = evaluate_device_log_against_rubric(raw_log, required_tags or [])
        (runs_dir / "03_stage6_log_eval.json").write_text(
            json.dumps(log_eval, indent=2, ensure_ascii=False), encoding="utf-8"
        )
        append_run_log(
            config.run_log_file,
            {
                "run_id": rid,
                "task": task[:160],
                "stage": "STAGE_6_HYBRID_LOG_EVAL",
                "agent": "Verifier",
                "model": "local-deterministic-tools",
                "event_type": "DETERMINISTIC_LOG_EVAL",
                "verdict": log_eval["verdict"],
                "leak_count": len(log_eval["leak_findings"]),
            },
        )

    return {
        "run_id": rid,
        "mode": "hybrid",
        "review_only": review_only,
        "artifacts_dir": str(runs_dir),
        "evidence_file": str(evidence_path),
        "neon_prompt_file": str(prompt_path),
        "checker_prompt_file": str(checker_prompt_path),
        "log_eval": log_eval,
    }
