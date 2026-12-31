"""Integration tests for the ADK 2.15.1 5-agent Workflow graph."""

from __future__ import annotations

import json
from collections.abc import AsyncGenerator
from pathlib import Path
from typing import Any

import pytest
from google.adk.models import BaseLlm
from google.adk.models.llm_request import LlmRequest
from google.adk.models.llm_response import LlmResponse
from google.adk.runners import InMemoryRunner
from google.genai import types

from agent_team.cli import main as cli_main
from agent_team.config import TeamConfig
from agent_team.hybrid import run_hybrid_stage1_and_prepare_neon
from agent_team.models import OpenAICompatibleLlm, resolve_model
from agent_team.tools import (
    compute_weekly_report,
    decompose_oss_terms,
    evaluate_device_log_against_rubric,
    load_run_logs,
    make_repo_tools,
    stage_patch_artifact,
)
from agent_team.workflow import build_stage2_audit_workflow, build_team_workflow


class ScriptedTeamLlm(BaseLlm):
    """Deterministic BaseLlm test double keyed by agent schema fields."""

    scenario: str = "round1_reject_then_pass"
    calls: dict[str, int] = {}

    def _bump(self, key: str) -> int:
        count = self.calls.get(key, 0) + 1
        self.calls[key] = count
        return count

    async def generate_content_async(
        self, llm_request: LlmRequest, stream: bool = False
    ) -> AsyncGenerator[LlmResponse, None]:
        sys_text = ""
        if llm_request.config and llm_request.config.system_instruction:
            sys_text = str(llm_request.config.system_instruction)

        payload: dict[str, Any]
        if "Solution & Root-Cause Researcher" in sys_text:
            payload = {
                "live_oss_references": ["ente-io/ente (mobile gallery cache)", "immich-app/immich"],
                "repo_root_causes": ["app/src/main/java/com/pp/payspeak/database/PaySpeakDatabase.kt:init"],
                "ranked_options": [
                    {"name": "Paged Hydration", "summary": "Page 500 items first", "pros": ["Low RSS"], "cons": ["Lazy load"], "oss_precedent": "immich"}
                ],
                "recommended_approach": "Paged Hydration",
            }
        elif "follow-up research" in sys_text:
            payload = {
                "live_oss_references": ["ente-io/ente#1234", "immich-app/immich#5678", "cryptomator/android"],
                "repo_root_causes": ["app/src/main/java/com/pp/payspeak/database/PaySpeakDatabase.kt:init"],
                "ranked_options": [
                    {"name": "Paged Hydration + Cursor", "summary": "Indexed cursor", "pros": ["Bounded heap"], "cons": [], "oss_precedent": "ente"}
                ],
                "recommended_approach": "Paged Hydration + Cursor",
            }
        elif "Independent Counter-Researcher" in sys_text:
            payload = {
                "counter_citations": ["ente-io/ente#991 cursor drift on delete"],
                "risks_and_edge_cases": ["Offset pagination skips rows on concurrent delete"],
                "e2ee_or_perf_traps": ["Never log filenames during cache hydration"],
            }
        elif "Observability & Baseline Signature" in sys_text:
            payload = {
                "existing_log_hooks": ["[GalleryCache] init"],
                "test_coverage_gaps": ["No cold-start heap assertion"],
                "baseline_failure_signatures": ["Unbounded select().get()"],
            }
        elif "Stage 2 Research Debate Judge" in sys_text:
            n = self._bump("research_checker")
            if self.scenario == "round1_reject_then_pass" and n == 1:
                payload = {
                    "status": "REJECT",
                    "stage": "STAGE_2_RESEARCH_DEBATE",
                    "source_agent": "Investigator",
                    "done_well_results": [{"check": "Counter-evidence addressed", "passed": False, "evidence": "Offset drift unaddressed"}],
                    "citations": ["ente-io/ente#991"],
                    "required_fixes": ["Address cursor drift from ente-io/ente#991"],
                    "e2ee_log_safety": "PASS",
                    "blocking_defects": ["Offset pagination race"],
                }
            elif self.scenario == "round2_escalate":
                payload = {
                    "status": "REJECT",
                    "stage": "STAGE_2_RESEARCH_DEBATE",
                    "source_agent": "Investigator",
                    "done_well_results": [{"check": "Counter-evidence addressed", "passed": False, "evidence": f"Failed round {n}"}],
                    "citations": ["ente-io/ente#991"],
                    "required_fixes": ["Provide cursor proof"],
                    "e2ee_log_safety": "PASS",
                    "blocking_defects": ["Unresolved cursor race"],
                }
            else:
                payload = {
                    "status": "PASS",
                    "stage": "STAGE_2_RESEARCH_DEBATE",
                    "source_agent": "Investigator",
                    "done_well_results": [{"check": "Live OSS >=2", "passed": True, "evidence": "2 OSS repos cited"}],
                    "citations": [],
                    "required_fixes": [],
                    "e2ee_log_safety": "PASS",
                }
        elif "Stage 3 Plan Author" in sys_text or "Stage 3 Plan Revision" in sys_text:
            payload = {
                "chosen_approach": "Paged Hydration + Cursor",
                "target_files": ["app/src/main/java/com/pp/payspeak/database/PaySpeakDatabase.kt"],
                "step_by_step_edits": ["Add keyset cursor limit(500)"],
                "privacy_safe_log_hooks": ["GALLERY_HYDRATE_PAGE page_count=500 elapsed_ms=12"],
                "log_assertion_contract": [
                    {"assertion_id": "A1", "event_tag": "GALLERY_HYDRATE_PAGE", "expected_condition": "page_count<=500"}
                ],
                "alters_crypto_ffi_db_sync": True,
                "requires_tool_install_or_push": False,
            }
        elif "Read-Only Feasibility Checker" in sys_text:
            payload = {"checked_commands": ["flutter analyze"], "verified_versions_or_apis": ["drift 2.x"], "blockers": [], "feasible": True}
        elif "Independent API/Docs Safety" in sys_text:
            payload = {"checked_apis": ["Drift limit/orderBy"], "deprecated_or_unsafe_apis": [], "safe": True}
        elif "Stage 3 Pre-Code Plan Debate Judge" in sys_text:
            payload = {
                "status": "PASS",
                "stage": "STAGE_3_PLAN_DEBATE",
                "source_agent": "Investigator",
                "done_well_results": [{"check": "Privacy-safe hooks", "passed": True, "evidence": "Opaque counts only"}],
                "e2ee_log_safety": "PASS",
            }
        elif "Builder Stage 4" in sys_text or "Builder Stage 5" in sys_text:
            payload = {
                "feature_branch": "fix/paged-hydration",
                "modified_files": ["app/src/main/java/com/pp/payspeak/database/PaySpeakDatabase.kt"],
                "instrumentation_manifest": ["GALLERY_HYDRATE_PAGE page_count=<int>"],
                "local_test_commands": ["flutter test"],
                "local_tests_passed": True,
                "notes": "Clean minimal diff",
            }
        elif "Stage 4B Unbiased Rubric" in sys_text:
            payload = {
                "required_event_tags": ["GALLERY_HYDRATE_PAGE"],
                "threshold_checks": ["page_count<=500"],
                "leak_scan_enabled": True,
            }
        elif "Stage 5 Post-Fix Audit Judge" in sys_text:
            payload = {
                "status": "PASS",
                "stage": "STAGE_5_POST_FIX_DEBATE",
                "source_agent": "Builder",
                "done_well_results": [{"check": "Zero PII leaks", "passed": True, "evidence": "CLEAN"}],
                "e2ee_log_safety": "PASS",
            }
        elif "Stage 6 Physical Device Log Analyst" in sys_text or "Stage 6 Report Revision" in sys_text:
            n = self._bump("verifier_logs")
            if self.scenario == "outer_loop_then_pass" and n == 1:
                payload = {
                    "verdict": "FAIL",
                    "leak_findings": [],
                    "assertion_results": [{"assertion_id": "tag:GALLERY_HYDRATE_PAGE", "passed": False, "cited_lines": [], "detail": "Missing tag"}],
                    "failure_forensics": "Cold start path bypassed paged hydrate",
                }
            else:
                payload = {
                    "verdict": "PASS",
                    "leak_findings": [],
                    "assertion_results": [{"assertion_id": "tag:GALLERY_HYDRATE_PAGE", "passed": True, "cited_lines": ["L1: GALLERY_HYDRATE_PAGE page_count=500"], "detail": "Observed"}],
                    "failure_forensics": "",
                }
        else:
            payload = {
                "status": "PASS",
                "stage": "STAGE_6_VERIFY_AUDIT",
                "source_agent": "Verifier",
                "done_well_results": [{"check": "Line cited", "passed": True, "evidence": "L1 cited"}],
                "e2ee_log_safety": "PASS",
            }

        yield LlmResponse(content=types.Content(role="model", parts=[types.Part(text=json.dumps(payload))]))


def _make_test_config(tmp_path: Path) -> TeamConfig:
    mem = tmp_path / "team_memory.md"
    mem.write_text("# Memory\n- Prefer live OSS references.\n", encoding="utf-8")
    return TeamConfig(
        workspace_root=Path("/Users/jaydip/Jaydip/Projects/PaySpeak"),
        team_dir=tmp_path,
        memory_file=mem,
        run_log_file=tmp_path / "run_log.jsonl",
    )


async def _run_with_scripted_replies(wf, replies: list[str]) -> Any:
    runner = InMemoryRunner(node=wf, app_name="test_team")
    session = await runner.session_service.create_session(app_name="test_team", user_id="dev")
    msg = types.Content(role="user", parts=[types.Part(text="Fix cold-start gallery heap spike")])
    reply_iter = iter(replies)
    last_out = None

    while True:
        req = None
        async for ev in runner.run_async(user_id="dev", session_id=session.id, new_message=msg):
            if ev.output is not None:
                last_out = ev.output
            if ev.content and ev.content.parts:
                for p in ev.content.parts:
                    if p.function_call and p.function_call.name == "adk_request_input":
                        req = p.function_call
        if req is None:
            return last_out
        reply_val = next(reply_iter)
        msg = types.Content(
            role="user",
            parts=[
                types.Part(
                    function_response=types.FunctionResponse(
                        id=req.id,
                        name="adk_request_input",
                        response={"response": reply_val},
                    )
                )
            ],
        )


@pytest.mark.asyncio
async def test_full_graph_round1_reject_hitl_and_weekly(tmp_path: Path) -> None:
    cfg = _make_test_config(tmp_path)
    llm = ScriptedTeamLlm(model="scripted", scenario="round1_reject_then_pass", calls={})
    wf = build_team_workflow(cfg, orchestrator_model=llm, worker_model=llm)

    # PlanGate -> approve, DeviceGate -> valid clean device log
    result = await _run_with_scripted_replies(
        wf,
        ["approve", "2026-11-26T00:30:00Z GALLERY_HYDRATE_PAGE page_count=500 elapsed_ms=11"],
    )

    assert result["status"] == "COMPLETED"
    logs = load_run_logs(cfg.run_log_file)
    stages = [entry["stage"] for entry in logs]
    assert "STAGE_1_RESEARCH_JOIN" in stages
    assert "STAGE_2_RESEARCH_DEBATE" in stages
    assert "STAGE_3_PLAN_JOIN" in stages
    assert "STAGE_4_FIX_JOIN" in stages
    assert "STAGE_6_CLOSURE" in stages

    rejects = [e for e in logs if e.get("checker_verdict") == "REJECT"]
    assert len(rejects) == 1
    assert rejects[0]["round"] == 1

    weekly = compute_weekly_report(cfg.run_log_file)
    assert weekly["runs_analyzed"] == 1
    assert weekly["weakest_agent"] == "Investigator"
    assert weekly["counter_research_catch_rate"] == 1.0


@pytest.mark.asyncio
async def test_round2_escalation_abort(tmp_path: Path) -> None:
    cfg = _make_test_config(tmp_path)
    llm = ScriptedTeamLlm(model="scripted", scenario="round2_escalate", calls={})
    wf = build_team_workflow(cfg, orchestrator_model=llm, worker_model=llm)

    result = await _run_with_scripted_replies(wf, ["abort"])
    assert result["status"] == "ABORTED"
    logs = load_run_logs(cfg.run_log_file)
    rejects = [e for e in logs if e.get("checker_verdict") == "REJECT"]
    assert len(rejects) == 2


@pytest.mark.asyncio
async def test_outer_bug_persists_loop_reenters_joins(tmp_path: Path) -> None:
    cfg = _make_test_config(tmp_path)
    llm = ScriptedTeamLlm(model="scripted", scenario="outer_loop_then_pass", calls={})
    wf = build_team_workflow(cfg, orchestrator_model=llm, worker_model=llm)

    result = await _run_with_scripted_replies(
        wf,
        [
            "approve",
            "2026-11-26T00:30:00Z OTHER_EVENT only",
            "approve",
            "2026-11-26T00:35:00Z GALLERY_HYDRATE_PAGE page_count=400 elapsed_ms=9",
        ],
    )
    assert result["status"] == "COMPLETED"
    assert result["outer_cycles"] == 2
    logs = load_run_logs(cfg.run_log_file)
    assert any(e.get("event_type") == "OUTER_REENTRY" for e in logs)


def test_leak_detector_blocks_sensitive_device_logs() -> None:
    bad_log = "PAYMENT_DETECTED path=/Users/jaydip/secret.txt vpa=merchant@okaxis key=0123456789abcdef0123456789abcdef"
    res = evaluate_device_log_against_rubric(bad_log, ["PAYMENT_DETECTED"])
    assert res["verdict"] == "FAIL"
    assert len(res["leak_findings"]) >= 2


@pytest.mark.asyncio
async def test_stage6_parallel_multi_log_join(tmp_path: Path) -> None:
    cfg = _make_test_config(tmp_path)
    llm = ScriptedTeamLlm(model="scripted", scenario="round1_reject_then_pass", calls={})
    wf = build_team_workflow(cfg, orchestrator_model=llm, worker_model=llm)

    log_a = tmp_path / "cold_start.log"
    log_b = tmp_path / "bg_sync.log"
    log_a.write_text("2026-11-26T00:50:00Z GALLERY_HYDRATE_PAGE page_count=200\n", encoding="utf-8")
    log_b.write_text("2026-11-26T00:50:05Z TAIL_SYNC_OK count=100\n", encoding="utf-8")

    result = await _run_with_scripted_replies(wf, ["approve", f"{log_a}, {log_b}"])
    assert result["status"] == "COMPLETED"
    logs = load_run_logs(cfg.run_log_file)
    eval_events = [e for e in logs if e.get("event_type") == "DETERMINISTIC_LOG_EVAL"]
    assert eval_events and eval_events[-1]["parallel_slices"] == 2
    assert eval_events[-1]["verdict"] == "PASS"


def test_v2_v3_oss_decomposition_static_scan_and_patch_staging(tmp_path: Path) -> None:
    assert decompose_oss_terms("android foreground service notification listener") == [
        "android",
        "foreground",
        "service",
    ]
    sample_kt = tmp_path / "Sample.kt"
    sample_kt.write_text('Toast.makeText(ctx, "Error: ${e.message}", Toast.LENGTH_SHORT).show()\n', encoding="utf-8")
    tools = make_repo_tools(tmp_path)
    scan_res = tools["scan_source_privacy_and_raw_errors"](["Sample.kt"])
    assert "raw_error_in_log_or_ui" in scan_res

    staged = stage_patch_artifact(tmp_path / "runs", "run_test_1", "Sample.kt", "--- a/Sample.kt\n+++ b/Sample.kt")
    assert staged.exists()
    assert "Target: Sample.kt" in staged.read_text(encoding="utf-8")


def test_hybrid_mode_creates_neon_brief_without_api_key(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.delenv("GEMINI_API_KEY", raising=False)
    monkeypatch.delenv("GOOGLE_API_KEY", raising=False)
    sample_kt = tmp_path / "app" / "src" / "main" / "java" / "Sample.kt"
    sample_kt.parent.mkdir(parents=True)
    sample_kt.write_text('fun init(e: Exception) { Toast.makeText(ctx, "fail: $e", 0).show() }\n', encoding="utf-8")
    mem = tmp_path / "team_memory.md"
    mem.write_text("# Memory\n", encoding="utf-8")
    cfg = TeamConfig(
        workspace_root=tmp_path,
        team_dir=tmp_path / "team",
        memory_file=mem,
        run_log_file=tmp_path / "run_log.jsonl",
    )
    # Stub GitHub HTTP calls via monkeypatch on httpx.Client to keep unit test offline-safe
    import httpx

    class _FakeResp:
        def raise_for_status(self) -> None:
            return None

        def json(self) -> dict[str, Any]:
            return {"items": []}

    monkeypatch.setattr(httpx.Client, "get", lambda self, *a, **kw: _FakeResp())

    res = run_hybrid_stage1_and_prepare_neon(
        cfg,
        "Fix foreground service restart",
        symbol="init",
        target_files=["app/src/main/java/Sample.kt"],
        subdir="app/src/main/java",
        oss_domain="android_services",
        device_logs="F01_SERVICE_READY status=OK",
        required_tags=["F01_SERVICE_READY"],
        run_id="run_hybrid_unit",
        review_only=True,
    )
    assert res["mode"] == "hybrid"
    assert res["review_only"] is True
    assert Path(res["evidence_file"]).exists()
    assert Path(res["neon_prompt_file"]).exists()
    assert Path(res["checker_prompt_file"]).exists()
    assert res["log_eval"]["verdict"] == "PASS"
    assert "raw_error_in_log_or_ui" in Path(res["evidence_file"]).read_text(encoding="utf-8")

    # Verify default CLI mode stays 'hybrid' (Chrome Web Gemini) even if GEMINI_API_KEY is set
    monkeypatch.setenv("GEMINI_API_KEY", "should-not-be-called-by-default")
    import agent_team.cli as cli_mod

    monkeypatch.setattr(cli_mod.TeamConfig, "from_defaults", classmethod(lambda cls, workspace_root=None: cfg))
    rc_default = cli_main(["run", "Review default web mode", "--review-only", "--workspace", str(tmp_path)])
    assert rc_default == 0


def test_resolve_model_and_api_fallback_to_browser_neon(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    cfg_missing = TeamConfig(
        workspace_root=tmp_path,
        team_dir=tmp_path,
        memory_file=tmp_path / "team_memory.md",
        run_log_file=tmp_path / "run_log.jsonl",
        experimental_api_base="",
        experimental_api_key="",
    )
    assert resolve_model("gemini-4-neon", cfg_missing) == "gemini-4-neon"
    with pytest.raises(ValueError, match="EXPERIMENTAL_API_BASE"):
        resolve_model("gpt-6-luna", cfg_missing)

    cfg_exp = TeamConfig(
        workspace_root=tmp_path,
        team_dir=tmp_path,
        memory_file=tmp_path / "team_memory.md",
        run_log_file=tmp_path / "run_log.jsonl",
        experimental_api_base="https://example.invalid/v1",
        experimental_api_key="test-placeholder",
    )
    adapter = resolve_model("deepseek-v4.1-flash-1017", cfg_exp)
    assert isinstance(adapter, OpenAICompatibleLlm)
    assert adapter.model == "deepseek-v4.1-flash-1017"

    # Simulate GEMINI_API_KEY set but failing -> auto mode falls back to hybrid Chrome Neon
    monkeypatch.setenv("GEMINI_API_KEY", "test-placeholder")
    import agent_team.cli as cli_mod
    import httpx

    async def _boom(*args, **kwargs):
        raise RuntimeError("API quota exhausted")

    monkeypatch.setattr(cli_mod, "_drive_workflow", _boom)
    monkeypatch.setattr(
        cli_mod.TeamConfig,
        "from_defaults",
        classmethod(lambda cls, workspace_root=None: cfg_missing),
    )
    (tmp_path / "team_memory.md").write_text("# Mem\n", encoding="utf-8")

    class _FakeResp:
        def raise_for_status(self) -> None:
            return None

        def json(self) -> dict[str, Any]:
            return {"items": []}

    monkeypatch.setattr(httpx.Client, "get", lambda self, *a, **kw: _FakeResp())
    rc = cli_main(["run", "Test fallback", "--mode", "auto", "--workspace", str(tmp_path)])
    assert rc == 0
    logs = load_run_logs(cfg_missing.run_log_file)
    assert any(e.get("event_type") == "API_FALLBACK_TO_BROWSER_NEON" for e in logs)
    assert (tmp_path / "runs").exists()


@pytest.mark.asyncio
async def test_review_only_and_stage2_audit_stop_before_code_edits(tmp_path: Path) -> None:
    cfg = _make_test_config(tmp_path)
    llm = ScriptedTeamLlm(model="scripted", scenario="round1_reject_then_pass", calls={})
    wf = build_team_workflow(cfg, orchestrator_model=llm, worker_model=llm, review_only=True)
    result = await _run_with_scripted_replies(wf, [])
    assert result["status"] == "REVIEW_PASSED"
    assert Path(result["artifact_file"]).is_file()
    logs = load_run_logs(cfg.run_log_file)
    assert not any(e.get("stage") == "STAGE_3_PLAN_JOIN" for e in logs)

    audit_wf = build_stage2_audit_workflow(cfg, orchestrator_model=llm)
    audit_res = await _run_with_scripted_replies(audit_wf, [])
    assert audit_res["status"] == "PASS"
    assert Path(audit_res["artifact_file"]).is_file()


def test_openai_compatible_tool_serialization_and_explabs_failover(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    from agent_team.models import _serialize_openai_messages, _serialize_openai_tools
    from google.adk.models.llm_request import LlmRequest

    req = LlmRequest(
        model="gemini-4-neon",
        contents=[
            types.Content(role="user", parts=[types.Part(text="Audit chunk")]),
            types.Content(
                role="model",
                parts=[types.Part(function_call=types.FunctionCall(id="c1", name="check_log_leaks", args={"sample_text": "ok"}))],
            ),
            types.Content(
                role="user",
                parts=[types.Part(function_response=types.FunctionResponse(id="c1", name="check_log_leaks", response={"result": "CLEAN"}))],
            ),
        ],
        config=types.GenerateContentConfig(
            system_instruction="Sys",
            tools=[
                types.Tool(
                    function_declarations=[
                        types.FunctionDeclaration(
                            name="check_log_leaks",
                            description="Scan logs",
                            parameters_json_schema={"type": "object", "properties": {"sample_text": {"type": "string"}}},
                        )
                    ]
                )
            ],
        ),
    )
    msgs = _serialize_openai_messages(req)
    tools_schema = _serialize_openai_tools(req)
    assert msgs[0] == {"role": "system", "content": "Sys"}
    assert msgs[2]["tool_calls"][0]["function"]["name"] == "check_log_leaks"
    assert msgs[3]["role"] == "tool" and msgs[3]["tool_call_id"] == "c1"
    assert tools_schema[0]["function"]["name"] == "check_log_leaks"

    # Fail Gemini key -> verify CLI invokes EXPLABS_API_KEY adapter when allow_paid_api=True
    monkeypatch.setenv("GEMINI_API_KEY", "test-placeholder")
    cfg_exp = TeamConfig(
        workspace_root=tmp_path,
        team_dir=tmp_path,
        memory_file=tmp_path / "team_memory.md",
        run_log_file=tmp_path / "run_log.jsonl",
        free_gemini_api_base="",
        experimental_api_base="https://example.invalid/v1",
        experimental_api_key="test-explabs",
        allow_paid_api=True,
    )
    (tmp_path / "team_memory.md").write_text("# Mem\n", encoding="utf-8")
    import agent_team.cli as cli_mod

    seen_calls: list[Any] = []

    async def _fake_drive(config, prompt_text, *, orchestrator_model=None, **kwargs):
        seen_calls.append(orchestrator_model)
        if orchestrator_model is None:
            raise RuntimeError("429 RESOURCE_EXHAUSTED")
        return {"status": "REVIEW_PASSED", "via": type(orchestrator_model).__name__}

    monkeypatch.setattr(cli_mod, "_drive_workflow", _fake_drive)
    monkeypatch.setattr(cli_mod.TeamConfig, "from_defaults", classmethod(lambda cls, workspace_root=None: cfg_exp))
    rc = cli_main(["run", "Review chunk 02", "--mode", "auto", "--review-only", "--workspace", str(tmp_path)])
    assert rc == 0
    assert isinstance(seen_calls[-1], OpenAICompatibleLlm)
    logs = load_run_logs(cfg_exp.run_log_file)
    assert any(e.get("event_type") == "API_FAILOVER_TO_EXPLABS" for e in logs)


def test_free_gemini_api_priority_and_paid_api_disabled_by_default(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    from agent_team.models import _strip_markdown_json_fence
    import agent_team.cli as cli_mod
    import httpx

    assert _strip_markdown_json_fence('```json\n{"status": "PASS"}\n```') == '{"status": "PASS"}'

    cfg_free = TeamConfig(
        workspace_root=tmp_path,
        team_dir=tmp_path,
        memory_file=tmp_path / "team_memory.md",
        run_log_file=tmp_path / "run_log.jsonl",
        free_gemini_api_base="http://127.0.0.1:8001/v1",
        experimental_api_base="https://example.invalid/v1",
        experimental_api_key="test-explabs",
        allow_paid_api=False,
    )
    (tmp_path / "team_memory.md").write_text("# Mem\n", encoding="utf-8")

    # 1. When free-gemini-api is healthy, --mode auto routes to it ($0) without touching paid keys
    seen_adapters: list[Any] = []

    async def _fake_drive_free(config, prompt_text, *, orchestrator_model=None, worker_model=None, **kwargs):
        seen_adapters.append((orchestrator_model, worker_model))
        return {"status": "PASS", "via": "free-gemini-api"}

    monkeypatch.setattr(cli_mod, "is_free_gemini_healthy", lambda cfg: True)
    monkeypatch.setattr(cli_mod, "_drive_workflow", _fake_drive_free)
    monkeypatch.setattr(cli_mod.TeamConfig, "from_defaults", classmethod(lambda cls, workspace_root=None: cfg_free))

    rc = cli_main(["run", "Audit chunk 17", "--mode", "auto", "--review-only", "--workspace", str(tmp_path)])
    assert rc == 0
    orch, worker = seen_adapters[-1]
    assert isinstance(orch, OpenAICompatibleLlm)
    assert orch.api_base == "http://127.0.0.1:8001/v1"
    assert orch.extra_headers == {"X-Session-ID": "agent_team-orch"}
    assert worker.extra_headers == {"X-Session-ID": "agent_team-worker"}
    logs = load_run_logs(cfg_free.run_log_file)
    assert any(e.get("event_type") == "API_FREE_GEMINI" for e in logs)

    # 2. When free-gemini-api is down and allow_paid_api=False, --mode auto falls back to hybrid ($0)
    monkeypatch.setenv("GEMINI_API_KEY", "test-paid-key")
    monkeypatch.setattr(cli_mod, "is_free_gemini_healthy", lambda cfg: False)

    class _FakeResp:
        def raise_for_status(self) -> None:
            return None

        def json(self) -> dict[str, Any]:
            return {"items": []}

    monkeypatch.setattr(httpx.Client, "get", lambda self, *a, **kw: _FakeResp())
    rc2 = cli_main(["run", "Audit chunk 17", "--mode", "auto", "--workspace", str(tmp_path)])
    assert rc2 == 0
    logs2 = load_run_logs(cfg_free.run_log_file)
    assert any(e.get("event_type") == "API_FALLBACK_TO_BROWSER_NEON" for e in logs2)
    assert not any(e.get("event_type") == "API_FAILOVER_TO_EXPLABS" for e in logs2)
