"""Google ADK 2.x Workflow graph implementing the 5-agent architecture."""

from __future__ import annotations

import json
import uuid
from pathlib import Path
from typing import Any

from google.adk import Event, Workflow
from google.adk.agents.context import Context
from google.adk.events import EventActions, RequestInput
from google.adk.workflow import JoinNode, node

from .agents import ModelLike, create_team_agents
from .config import TeamConfig
from .tools import (
    append_run_log,
    evaluate_device_log_against_rubric,
    read_team_memory,
)


def _extract_decision(reply: Any) -> str:
    """Normalize a RequestInput reply (string or dict) into a lowercase command."""
    if isinstance(reply, dict):
        for key in ("decision", "response", "action", "result", "value"):
            if key in reply and reply[key] is not None:
                return str(reply[key]).strip().lower()
        return json.dumps(reply).lower()
    return str(reply or "").strip().lower()


def _extract_text_payload(reply: Any) -> str:
    """Extract raw log text or file path from a DeviceGate reply."""
    if isinstance(reply, dict):
        for key in ("logs", "log_path", "response", "text", "result"):
            if key in reply and reply[key] is not None:
                return str(reply[key])
        return json.dumps(reply)
    return str(reply or "")


def _format_escalation_message(stage: str, verdict: dict[str, Any]) -> str:
    """Build the mandatory 4-field escalation payload after Round 2 failure."""
    failed_items = [
        f"- {d.get('check')}: {d.get('evidence')}"
        for d in verdict.get("done_well_results", [])
        if not d.get("passed", True)
    ]
    blockers = verdict.get("blocking_defects") or verdict.get("required_fixes") or ["Unresolved gate defect"]
    return (
        f"[EscalationGate | {stage} | Max 2 Rounds Reached]\n"
        f"1. What failed: {'; '.join(failed_items) or verdict.get('source_agent', 'Agent')} failed gate checks.\n"
        f"2. What was corrected: Round 1 fixes attempted ({'; '.join(verdict.get('required_fixes', [])[:3]) or 'see run_log.jsonl'}).\n"
        f"3. What remains wrong: {'; '.join(blockers)}\n"
        f"4. What decision is required from me: Reply 'override' to continue, 'abort' to stop, or provide direction."
    )


def build_team_workflow(
    config: TeamConfig,
    *,
    orchestrator_model: ModelLike | None = None,
    worker_model: ModelLike | None = None,
    review_only: bool = False,
) -> Workflow:
    """Construct the validated Google ADK 2.x graph workflow (zero deprecated wrappers)."""
    agents = create_team_agents(
        config,
        orchestrator_model=orchestrator_model,
        worker_model=worker_model,
    )

    def _log(ctx: Context, stage: str, agent: str, event_type: str, **extra: Any) -> None:
        append_run_log(
            config.run_log_file,
            {
                "run_id": ctx.state.get("run_id", "unknown"),
                "task": ctx.state.get("task_summary", "")[:160],
                "stage": stage,
                "agent": agent,
                "event_type": event_type,
                **extra,
            },
        )

    @node(name="lead_init")
    def lead_init(ctx: Context, node_input: str) -> str:
        task_text = node_input.strip() if isinstance(node_input, str) else json.dumps(node_input, default=str)
        run_id = ctx.state.get("run_id") or f"run_{uuid.uuid4().hex[:10]}"
        memory_text = read_team_memory(config.memory_file)
        ctx.state["run_id"] = run_id
        ctx.state["task_summary"] = task_text
        ctx.state["team_memory"] = memory_text
        ctx.state["outer_cycle"] = 1
        ctx.state["research_round"] = 0
        ctx.state["plan_round"] = 0
        ctx.state["postfix_round"] = 0
        ctx.state["verify_round"] = 0
        _log(ctx, "STAGE_0_INIT", "Lead", "RUN_INIT", outer_cycle=1)
        return (
            f"TASK:\n{task_text}\n\n"
            f"TEAM MEMORY (must obey all constraints):\n{memory_text[:2000]}"
        )

    join_research = JoinNode(name="join_research")

    @node(name="prep_research_debate")
    def prep_research_debate(ctx: Context, node_input: Any) -> str:
        if isinstance(node_input, dict) and {"inv_res", "chk_res", "ver_res"} <= set(node_input.keys()):
            ctx.state["joined_research"] = node_input
            _log(ctx, "STAGE_1_RESEARCH_JOIN", "Lead", "STAGE_JOIN", branches=sorted(node_input.keys()))
        packet = {
            "task": ctx.state.get("task_summary"),
            "round": ctx.state.get("research_round", 0) + 1,
            "solution_dossier": ctx.state.get("solution_dossier"),
            "counter_evidence": ctx.state.get("counter_evidence"),
            "observability_baseline": ctx.state.get("observability_baseline"),
        }
        return json.dumps(packet, ensure_ascii=False)

    @node(name="research_gate_router")
    def research_gate_router(ctx: Context, node_input: dict[str, Any]) -> Event:
        verdict = node_input if isinstance(node_input, dict) else {}
        ctx.state["research_verdict"] = verdict
        rnd = int(ctx.state.get("research_round", 0)) + 1
        ctx.state["research_round"] = rnd
        status = verdict.get("status", "PASS")
        blockers = verdict.get("blocking_defects") or []
        _log(
            ctx,
            "STAGE_2_RESEARCH_DEBATE",
            "Checker",
            "CHECKER_VERDICT",
            round=rnd,
            source_agent="Investigator",
            checker_verdict=status,
            citations=verdict.get("citations", []),
            required_fixes=verdict.get("required_fixes", []),
        )
        if status == "PASS":
            return Event(
                output=ctx.state.get("joined_research"),
                actions=EventActions(route="REVIEW_DONE" if review_only else "PASS"),
            )
        if rnd < config.max_debate_rounds:
            return Event(
                output=json.dumps(
                    {
                        "task": ctx.state.get("task_summary"),
                        "checker_citations": verdict.get("citations", []),
                        "required_fixes": verdict.get("required_fixes", []),
                    }
                ),
                actions=EventActions(route="RETRY"),
            )
        if not blockers:
            _log(ctx, "STAGE_2_RESEARCH_DEBATE", "Checker", "MATERIALITY_PASS", round=rnd)
            return Event(
                output=ctx.state.get("joined_research"),
                actions=EventActions(route="REVIEW_DONE" if review_only else "PASS"),
            )
        if review_only:
            return Event(
                output=verdict,
                actions=EventActions(route="REVIEW_DONE"),
            )
        return Event(output=verdict, actions=EventActions(route="ESCALATE"))

    @node(name="research_escalation_gate")
    def research_escalation_gate(ctx: Context, node_input: Any):
        verdict = node_input if isinstance(node_input, dict) else ctx.state.get("research_verdict", {})
        yield RequestInput(
            message=_format_escalation_message("STAGE_2_RESEARCH_DEBATE", verdict),
            payload=verdict,
        )

    @node(name="resolve_research_escalation")
    def resolve_research_escalation(ctx: Context, node_input: Any) -> Event:
        decision = _extract_decision(node_input)
        _log(ctx, "STAGE_2_RESEARCH_DEBATE", "User", "ESCALATION_DECISION", decision=decision)
        if "abort" in decision:
            return Event(output="Aborted by developer at Stage 2 EscalationGate.", actions=EventActions(route="ABORT"))
        return Event(output=ctx.state.get("joined_research"), actions=EventActions(route="PASS"))

    @node(name="stage3_dispatch")
    def stage3_dispatch(ctx: Context, node_input: Any) -> str:
        ctx.state["plan_round"] = 0
        payload = {
            "task": ctx.state.get("task_summary"),
            "solution_dossier": ctx.state.get("solution_dossier"),
            "counter_evidence": ctx.state.get("counter_evidence"),
            "observability_baseline": ctx.state.get("observability_baseline"),
        }
        return json.dumps(payload, ensure_ascii=False)

    join_plan = JoinNode(name="join_plan")

    @node(name="prep_plan_debate")
    def prep_plan_debate(ctx: Context, node_input: Any) -> str:
        if isinstance(node_input, dict) and {"inv_plan", "bld_feas", "chk_docs"} <= set(node_input.keys()):
            ctx.state["joined_plan"] = node_input
            _log(ctx, "STAGE_3_PLAN_JOIN", "Lead", "STAGE_JOIN", branches=sorted(node_input.keys()))
        packet = {
            "implementation_plan": ctx.state.get("implementation_plan"),
            "feasibility_report": ctx.state.get("feasibility_report"),
            "api_safety": ctx.state.get("api_safety"),
        }
        return json.dumps(packet, ensure_ascii=False)

    @node(name="plan_gate_router")
    def plan_gate_router(ctx: Context, node_input: dict[str, Any]) -> Event:
        verdict = node_input if isinstance(node_input, dict) else {}
        ctx.state["plan_verdict"] = verdict
        rnd = int(ctx.state.get("plan_round", 0)) + 1
        ctx.state["plan_round"] = rnd
        status = verdict.get("status", "PASS")
        _log(
            ctx,
            "STAGE_3_PLAN_DEBATE",
            "Checker",
            "CHECKER_VERDICT",
            round=rnd,
            source_agent="Investigator",
            checker_verdict=status,
            e2ee_log_safety=verdict.get("e2ee_log_safety", "PASS"),
            required_fixes=verdict.get("required_fixes", []),
        )
        if status == "REJECT":
            if rnd < config.max_debate_rounds:
                return Event(output=json.dumps(verdict), actions=EventActions(route="RETRY"))
            if verdict.get("blocking_defects"):
                return Event(output=verdict, actions=EventActions(route="ESCALATE"))

        plan = ctx.state.get("implementation_plan") or {}
        if plan.get("alters_crypto_ffi_db_sync") or plan.get("requires_tool_install_or_push"):
            return Event(output=plan, actions=EventActions(route="APPROVE_PLAN"))
        return Event(output=plan, actions=EventActions(route="PASS"))

    @node(name="plan_escalation_gate")
    def plan_escalation_gate(ctx: Context, node_input: Any):
        verdict = node_input if isinstance(node_input, dict) else ctx.state.get("plan_verdict", {})
        yield RequestInput(
            message=_format_escalation_message("STAGE_3_PLAN_DEBATE", verdict),
            payload=verdict,
        )

    @node(name="resolve_plan_escalation")
    def resolve_plan_escalation(ctx: Context, node_input: Any) -> Event:
        decision = _extract_decision(node_input)
        _log(ctx, "STAGE_3_PLAN_DEBATE", "User", "ESCALATION_DECISION", decision=decision)
        if "abort" in decision:
            return Event(output="Aborted at Stage 3 EscalationGate.", actions=EventActions(route="ABORT"))
        plan = ctx.state.get("implementation_plan") or {}
        if plan.get("alters_crypto_ffi_db_sync") or plan.get("requires_tool_install_or_push"):
            return Event(output=plan, actions=EventActions(route="APPROVE_PLAN"))
        return Event(output=plan, actions=EventActions(route="PASS"))

    @node(name="plan_approval_gate")
    def plan_approval_gate(ctx: Context, node_input: Any):
        plan = node_input if isinstance(node_input, dict) else (ctx.state.get("implementation_plan") or {})
        yield RequestInput(
            message=(
                "[PlanGate / ToolGate Approval Required]\n"
                f"Approach: {plan.get('chosen_approach', 'N/A')}\n"
                f"Target files: {plan.get('target_files', [])}\n"
                f"Alters crypto/FFI/DB/sync: {plan.get('alters_crypto_ffi_db_sync')}\n"
                f"Requires installs/push: {plan.get('requires_tool_install_or_push')}\n"
                "Reply 'approve' to proceed to Stage 4 or 'abort' to stop."
            ),
            payload=plan,
        )

    @node(name="resolve_plan_approval")
    def resolve_plan_approval(ctx: Context, node_input: Any) -> Event:
        decision = _extract_decision(node_input)
        _log(ctx, "STAGE_3_PLAN_GATE", "User", "PLAN_GATE_DECISION", decision=decision)
        if "abort" in decision or "reject" in decision or "deny" in decision:
            return Event(output="Plan rejected at PlanGate.", actions=EventActions(route="ABORT"))
        return Event(output=ctx.state.get("implementation_plan") or {}, actions=EventActions(route="PASS"))

    @node(name="stage4_dispatch")
    def stage4_dispatch(ctx: Context, node_input: Any) -> str:
        ctx.state["postfix_round"] = 0
        return json.dumps(ctx.state.get("implementation_plan") or {}, ensure_ascii=False)

    join_fix = JoinNode(name="join_fix")

    @node(name="prep_postfix_debate")
    def prep_postfix_debate(ctx: Context, node_input: Any) -> str:
        if isinstance(node_input, dict) and {"builder_fix", "ver_rubric"} <= set(node_input.keys()):
            ctx.state["joined_fix"] = node_input
            _log(ctx, "STAGE_4_FIX_JOIN", "Lead", "STAGE_JOIN", branches=sorted(node_input.keys()))
        return json.dumps(
            {
                "implementation_plan": ctx.state.get("implementation_plan"),
                "build_packet": ctx.state.get("build_packet"),
                "log_rubric": ctx.state.get("log_rubric"),
            },
            ensure_ascii=False,
        )

    @node(name="postfix_gate_router")
    def postfix_gate_router(ctx: Context, node_input: dict[str, Any]) -> Event:
        verdict = node_input if isinstance(node_input, dict) else {}
        ctx.state["postfix_verdict"] = verdict
        rnd = int(ctx.state.get("postfix_round", 0)) + 1
        ctx.state["postfix_round"] = rnd
        status = verdict.get("status", "PASS")
        _log(
            ctx,
            "STAGE_5_POST_FIX_DEBATE",
            "Checker",
            "CHECKER_VERDICT",
            round=rnd,
            source_agent="Builder",
            checker_verdict=status,
            e2ee_log_safety=verdict.get("e2ee_log_safety", "PASS"),
            required_fixes=verdict.get("required_fixes", []),
        )
        if status == "PASS":
            return Event(output=ctx.state.get("build_packet") or {}, actions=EventActions(route="PASS"))
        if rnd < config.max_debate_rounds:
            return Event(output=json.dumps(verdict), actions=EventActions(route="RETRY"))
        if not verdict.get("blocking_defects"):
            return Event(output=ctx.state.get("build_packet") or {}, actions=EventActions(route="PASS"))
        return Event(output=verdict, actions=EventActions(route="ESCALATE"))

    @node(name="postfix_escalation_gate")
    def postfix_escalation_gate(ctx: Context, node_input: Any):
        verdict = node_input if isinstance(node_input, dict) else ctx.state.get("postfix_verdict", {})
        yield RequestInput(
            message=_format_escalation_message("STAGE_5_POST_FIX_DEBATE", verdict),
            payload=verdict,
        )

    @node(name="resolve_postfix_escalation")
    def resolve_postfix_escalation(ctx: Context, node_input: Any) -> Event:
        decision = _extract_decision(node_input)
        _log(ctx, "STAGE_5_POST_FIX_DEBATE", "User", "ESCALATION_DECISION", decision=decision)
        if "abort" in decision:
            return Event(output="Aborted at Stage 5 EscalationGate.", actions=EventActions(route="ABORT"))
        return Event(output=ctx.state.get("build_packet") or {}, actions=EventActions(route="PASS"))

    @node(name="device_test_gate")
    def device_test_gate(ctx: Context, node_input: Any):
        build = ctx.state.get("build_packet") or {}
        rubric = ctx.state.get("log_rubric") or {}
        yield RequestInput(
            message=(
                "[DeviceGate: Run on Real Device & Return Logs]\n"
                f"Branch: {build.get('feature_branch', 'current-branch')}\n"
                f"Modified: {build.get('modified_files', [])}\n"
                f"Expected log tags: {rubric.get('required_event_tags', [])}\n"
                "Provide device log file path(s) (comma-separated for parallel VerLogA||VerLogB) or raw log text:"
            ),
            payload={"build_packet": build, "log_rubric": rubric},
        )

    def _read_log_source(raw: str) -> str:
        candidate = Path(raw.strip())
        if candidate.is_file():
            return candidate.read_text(encoding="utf-8", errors="replace")
        return raw

    @node(name="split_device_logs")
    def split_device_logs(ctx: Context, node_input: Any) -> dict[str, Any]:
        ctx.state["verify_round"] = 0
        raw_payload = _extract_text_payload(node_input)
        parts = [p.strip() for p in raw_payload.split(",") if p.strip()]
        if len(parts) >= 2 and all(Path(p).is_file() for p in parts[:2]):
            slice_a = _read_log_source(parts[0])
            slice_b = _read_log_source("\n".join(parts[1:]))
        else:
            full_text = _read_log_source(raw_payload)
            lines = full_text.splitlines()
            mid = max(1, len(lines) // 2)
            slice_a = "\n".join(lines[:mid])
            slice_b = "\n".join(lines[mid:])
        ctx.state["log_slice_a"] = slice_a
        ctx.state["log_slice_b"] = slice_b
        return {"slice_a_lines": len(slice_a.splitlines()), "slice_b_lines": len(slice_b.splitlines())}

    @node(name="ver_log_a")
    def ver_log_a(ctx: Context, node_input: Any) -> dict[str, Any]:
        rubric = ctx.state.get("log_rubric") or {}
        tags = rubric.get("required_event_tags") or []
        slice_a = str(ctx.state.get("log_slice_a") or "")
        return evaluate_device_log_against_rubric(slice_a, tags)

    @node(name="ver_log_b")
    def ver_log_b(ctx: Context, node_input: Any) -> dict[str, Any]:
        rubric = ctx.state.get("log_rubric") or {}
        tags = rubric.get("required_event_tags") or []
        slice_b = str(ctx.state.get("log_slice_b") or "")
        if not slice_b.strip():
            return {"verdict": "SKIPPED_EMPTY", "leak_findings": [], "assertion_results": [], "failure_forensics": ""}
        return evaluate_device_log_against_rubric(slice_b, tags)

    join_logs = JoinNode(name="join_logs")

    @node(name="merge_log_evidence")
    def merge_log_evidence(ctx: Context, node_input: dict[str, Any]) -> str:
        res_a = (node_input or {}).get("ver_log_a") or {}
        res_b = (node_input or {}).get("ver_log_b") or {}
        rubric = ctx.state.get("log_rubric") or {}
        tags = rubric.get("required_event_tags") or []
        combined_leaks = list(res_a.get("leak_findings", [])) + list(res_b.get("leak_findings", []))
        assertions_by_id: dict[str, dict[str, Any]] = {}
        for branch_res in (res_a, res_b):
            for item in branch_res.get("assertion_results", []):
                aid = item["assertion_id"]
                prev = assertions_by_id.get(aid)
                if prev is None or (not prev["passed"] and item["passed"]):
                    assertions_by_id[aid] = item
        merged_assertions = list(assertions_by_id.values())
        all_passed = bool(tags) and all(a["passed"] for a in merged_assertions) and len(merged_assertions) >= len(tags)
        verdict = "FAIL" if combined_leaks or not all_passed else "PASS"
        deterministic_eval = {
            "verdict": verdict,
            "leak_findings": combined_leaks,
            "assertion_results": merged_assertions,
            "failure_forensics": res_a.get("failure_forensics") or res_b.get("failure_forensics") or "",
        }
        ctx.state["deterministic_log_eval"] = deterministic_eval
        _log(
            ctx,
            "STAGE_6_DEVICE_LOG_EVAL",
            "Verifier",
            "DETERMINISTIC_LOG_EVAL",
            verdict=verdict,
            leak_count=len(combined_leaks),
            parallel_slices=2,
        )
        raw_excerpt = (str(ctx.state.get("log_slice_a") or "") + "\n" + str(ctx.state.get("log_slice_b") or ""))[:4000]
        return json.dumps(
            {
                "log_rubric": rubric,
                "deterministic_eval": deterministic_eval,
                "raw_log_excerpt": raw_excerpt,
            },
            ensure_ascii=False,
        )

    @node(name="prep_verify_audit")
    def prep_verify_audit(ctx: Context, node_input: Any) -> str:
        report = node_input if isinstance(node_input, dict) else (ctx.state.get("verification_report") or {})
        return json.dumps(
            {
                "verification_report": report,
                "deterministic_eval": ctx.state.get("deterministic_log_eval"),
                "log_rubric": ctx.state.get("log_rubric"),
            },
            ensure_ascii=False,
        )

    @node(name="verify_gate_router")
    def verify_gate_router(ctx: Context, node_input: dict[str, Any]) -> Event:
        verdict = node_input if isinstance(node_input, dict) else {}
        ctx.state["verify_verdict"] = verdict
        rnd = int(ctx.state.get("verify_round", 0)) + 1
        ctx.state["verify_round"] = rnd
        status = verdict.get("status", "PASS")
        report = ctx.state.get("verification_report") or {}
        _log(
            ctx,
            "STAGE_6_VERIFY_AUDIT",
            "Checker",
            "CHECKER_VERDICT",
            round=rnd,
            source_agent="Verifier",
            checker_verdict=status,
            report_verdict=report.get("verdict"),
            required_fixes=verdict.get("required_fixes", []),
        )
        if status == "REJECT":
            if rnd < config.max_debate_rounds:
                return Event(output=json.dumps(verdict), actions=EventActions(route="RETRY"))
            if verdict.get("blocking_defects"):
                return Event(output=verdict, actions=EventActions(route="ESCALATE"))

        if report.get("verdict") == "PASS":
            return Event(output=report, actions=EventActions(route="BUG_FIXED"))

        cycle = int(ctx.state.get("outer_cycle", 1))
        if cycle < config.max_outer_cycles:
            return Event(output=report, actions=EventActions(route="BUG_PERSISTS"))
        return Event(
            output={
                "status": "REJECT",
                "source_agent": "Verifier",
                "blocking_defects": [report.get("failure_forensics") or "Bug persisted past max outer cycles"],
                "required_fixes": ["Review device failure forensics and choose next direction."],
            },
            actions=EventActions(route="ESCALATE"),
        )

    @node(name="verify_escalation_gate")
    def verify_escalation_gate(ctx: Context, node_input: Any):
        verdict = node_input if isinstance(node_input, dict) else ctx.state.get("verify_verdict", {})
        yield RequestInput(
            message=_format_escalation_message("STAGE_6_VERIFY_AUDIT", verdict),
            payload=verdict,
        )

    @node(name="resolve_verify_escalation")
    def resolve_verify_escalation(ctx: Context, node_input: Any) -> Event:
        decision = _extract_decision(node_input)
        _log(ctx, "STAGE_6_VERIFY_AUDIT", "User", "ESCALATION_DECISION", decision=decision)
        if "abort" in decision:
            return Event(output="Aborted at Stage 6 EscalationGate.", actions=EventActions(route="ABORT"))
        if "retry" in decision or "loop" in decision:
            return Event(output=ctx.state.get("verification_report") or {}, actions=EventActions(route="BUG_PERSISTS"))
        return Event(output=ctx.state.get("verification_report") or {}, actions=EventActions(route="BUG_FIXED"))

    @node(name="prepare_reentry")
    def prepare_reentry(ctx: Context, node_input: Any) -> str:
        next_cycle = int(ctx.state.get("outer_cycle", 1)) + 1
        ctx.state["outer_cycle"] = next_cycle
        ctx.state["research_round"] = 0
        ctx.state["plan_round"] = 0
        ctx.state["postfix_round"] = 0
        ctx.state["verify_round"] = 0
        _log(ctx, "STAGE_6_REENTRY", "Lead", "OUTER_REENTRY", outer_cycle=next_cycle)
        return json.dumps(
            {
                "task": ctx.state.get("task_summary"),
                "outer_cycle": next_cycle,
                "prior_failure_forensics": node_input,
            },
            ensure_ascii=False,
        )

    @node(name="closure_report")
    def closure_report(ctx: Context, node_input: Any) -> dict[str, Any]:
        report = {
            "run_id": ctx.state.get("run_id"),
            "status": "COMPLETED",
            "outer_cycles": ctx.state.get("outer_cycle"),
            "build_packet": ctx.state.get("build_packet"),
            "verification_report": ctx.state.get("verification_report"),
        }
        _log(ctx, "STAGE_6_CLOSURE", "Lead", "CLOSURE", verdict="PASS", outer_cycles=ctx.state.get("outer_cycle"))
        return report

    @node(name="review_report")
    def review_report(ctx: Context, node_input: Any) -> dict[str, Any]:
        """Persist and return Stage 1-2 chunk review findings without triggering Stage 3/4 edits."""
        verdict = ctx.state.get("research_verdict") or {}
        run_id = str(ctx.state.get("run_id") or "review")
        escalated = verdict.get("status") == "REJECT" and bool(verdict.get("blocking_defects"))
        out_dir = config.team_dir / "runs" / run_id
        out_dir.mkdir(parents=True, exist_ok=True)
        artifact = {
            "run_id": run_id,
            "mode": "review_only",
            "status": "ESCALATION_REQUIRED" if escalated else "REVIEW_PASSED",
            "research_rounds": ctx.state.get("research_round", 1),
            "solution_dossier": ctx.state.get("solution_dossier"),
            "counter_evidence": ctx.state.get("counter_evidence"),
            "observability_baseline": ctx.state.get("observability_baseline"),
            "research_verdict": verdict,
        }
        artifact_path = out_dir / "chunk_review.json"
        artifact_path.write_text(json.dumps(artifact, indent=2, ensure_ascii=False, default=str), encoding="utf-8")
        artifact["artifact_file"] = str(artifact_path)
        _log(
            ctx,
            "STAGE_2_REVIEW_COMPLETE",
            "Lead",
            "CHUNK_REVIEW_DONE",
            verdict=artifact["status"],
            artifact_file=str(artifact_path),
        )
        return artifact

    @node(name="aborted_node")
    def aborted_node(ctx: Context, node_input: Any) -> dict[str, Any]:
        _log(ctx, "ABORTED", "Lead", "CLOSURE", verdict="ABORTED", reason=str(node_input))
        return {"run_id": ctx.state.get("run_id"), "status": "ABORTED", "reason": str(node_input)}

    return Workflow(
        name="payspeak_agent_team_graph",
        edges=[
            # Stage 0 -> Stage 1 (3-way parallel research fan-out -> JoinNode)
            ("START", lead_init),
            (lead_init, agents["inv_res"]),
            (lead_init, agents["chk_res"]),
            (lead_init, agents["ver_res"]),
            (agents["inv_res"], join_research),
            (agents["chk_res"], join_research),
            (agents["ver_res"], join_research),

            # Stage 2 (Citation-backed research debate capped at 2 rounds)
            (join_research, prep_research_debate, agents["research_checker"], research_gate_router),
            (
                research_gate_router,
                {
                    "PASS": stage3_dispatch,
                    "REVIEW_DONE": review_report,
                    "RETRY": agents["inv_res_followup"],
                    "ESCALATE": research_escalation_gate,
                },
            ),
            (agents["inv_res_followup"], prep_research_debate),
            (research_escalation_gate, resolve_research_escalation),
            (
                resolve_research_escalation,
                {
                    "PASS": stage3_dispatch,
                    "ABORT": aborted_node,
                },
            ),

            # Stage 3 (3-way parallel plan + feasibility + API safety -> JoinNode -> debate <= 2 rounds)
            (stage3_dispatch, agents["inv_plan"]),
            (stage3_dispatch, agents["bld_feas"]),
            (stage3_dispatch, agents["chk_docs"]),
            (agents["inv_plan"], join_plan),
            (agents["bld_feas"], join_plan),
            (agents["chk_docs"], join_plan),
            (join_plan, prep_plan_debate, agents["plan_checker"], plan_gate_router),
            (
                plan_gate_router,
                {
                    "PASS": stage4_dispatch,
                    "APPROVE_PLAN": plan_approval_gate,
                    "RETRY": agents["inv_plan_revision"],
                    "ESCALATE": plan_escalation_gate,
                },
            ),
            (agents["inv_plan_revision"], prep_plan_debate),
            (plan_escalation_gate, resolve_plan_escalation),
            (
                resolve_plan_escalation,
                {
                    "PASS": stage4_dispatch,
                    "APPROVE_PLAN": plan_approval_gate,
                    "ABORT": aborted_node,
                },
            ),
            (plan_approval_gate, resolve_plan_approval),
            (
                resolve_plan_approval,
                {
                    "PASS": stage4_dispatch,
                    "ABORT": aborted_node,
                },
            ),

            # Stage 4 (Parallel build + unbiased rubric -> JoinNode)
            (stage4_dispatch, agents["builder_fix"]),
            (stage4_dispatch, agents["ver_rubric"]),
            (agents["builder_fix"], join_fix),
            (agents["ver_rubric"], join_fix),

            # Stage 5 (Post-fix debate <= 2 rounds -> DeviceGate HITL pause)
            (join_fix, prep_postfix_debate, agents["post_fix_checker"], postfix_gate_router),
            (
                postfix_gate_router,
                {
                    "PASS": device_test_gate,
                    "RETRY": agents["builder_fix_revision"],
                    "ESCALATE": postfix_escalation_gate,
                },
            ),
            (agents["builder_fix_revision"], prep_postfix_debate),
            (postfix_escalation_gate, resolve_postfix_escalation),
            (
                resolve_postfix_escalation,
                {
                    "PASS": device_test_gate,
                    "ABORT": aborted_node,
                },
            ),

            # Stage 6 (Parallel VerLogA || VerLogB -> JoinNode -> audit -> Closure OR Stage 1 loop-back)
            (device_test_gate, split_device_logs),
            (split_device_logs, ver_log_a),
            (split_device_logs, ver_log_b),
            (ver_log_a, join_logs),
            (ver_log_b, join_logs),
            (
                join_logs,
                merge_log_evidence,
                agents["verifier_logs"],
                prep_verify_audit,
                agents["verify_checker"],
                verify_gate_router,
            ),
            (
                verify_gate_router,
                {
                    "BUG_FIXED": closure_report,
                    "BUG_PERSISTS": prepare_reentry,
                    "RETRY": agents["verifier_logs_revision"],
                    "ESCALATE": verify_escalation_gate,
                },
            ),
            (agents["verifier_logs_revision"], prep_verify_audit),
            (verify_escalation_gate, resolve_verify_escalation),
            (
                resolve_verify_escalation,
                {
                    "BUG_FIXED": closure_report,
                    "BUG_PERSISTS": prepare_reentry,
                    "ABORT": aborted_node,
                },
            ),
            (prepare_reentry, agents["inv_res"]),
            (prepare_reentry, agents["chk_res"]),
            (prepare_reentry, agents["ver_res"]),
        ],
    )


def build_stage2_audit_workflow(
    config: TeamConfig,
    *,
    orchestrator_model: ModelLike | None = None,
) -> Workflow:
    """Run Stage 2 Checker verification on an externally assembled AuditPacket (no code edits)."""
    agents = create_team_agents(config, orchestrator_model=orchestrator_model)

    @node(name="audit_init")
    def audit_init(ctx: Context, node_input: str) -> str:
        run_id = ctx.state.get("run_id") or f"audit_{uuid.uuid4().hex[:10]}"
        ctx.state["run_id"] = run_id
        append_run_log(
            config.run_log_file,
            {
                "run_id": run_id,
                "task": node_input[:160],
                "stage": "STAGE_2_EXTERNAL_AUDIT",
                "agent": "Lead",
                "event_type": "RUN_INIT",
            },
        )
        return node_input

    @node(name="audit_record")
    def audit_record(ctx: Context, node_input: Any) -> dict[str, Any]:
        verdict = node_input if isinstance(node_input, dict) else (ctx.state.get("research_verdict") or {})
        run_id = str(ctx.state.get("run_id") or "audit")
        out_dir = config.team_dir / "runs" / run_id
        out_dir.mkdir(parents=True, exist_ok=True)
        artifact_path = out_dir / "stage2_audit_result.json"
        artifact_path.write_text(json.dumps(verdict, indent=2, ensure_ascii=False, default=str), encoding="utf-8")
        append_run_log(
            config.run_log_file,
            {
                "run_id": run_id,
                "task": "Stage 2 external Checker audit",
                "stage": "STAGE_2_RESEARCH_DEBATE",
                "agent": "Checker",
                "event_type": "CHECKER_VERDICT",
                "checker_verdict": verdict.get("status", "UNKNOWN"),
                "e2ee_log_safety": verdict.get("e2ee_log_safety", "UNKNOWN"),
                "blocking_defects": verdict.get("blocking_defects", []),
                "artifact_file": str(artifact_path),
            },
        )
        return {**verdict, "run_id": run_id, "artifact_file": str(artifact_path)}

    return Workflow(
        name="payspeak_stage2_audit_graph",
        edges=[
            ("START", audit_init, agents["research_checker"], audit_record),
        ],
    )
