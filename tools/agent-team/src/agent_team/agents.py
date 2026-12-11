"""ADK 2.15.1 LlmAgent builders for the 5-agent engineering team."""

from __future__ import annotations

from typing import Union

from google.adk.agents import LlmAgent
from google.adk.models import BaseLlm

from .config import TeamConfig
from .models import resolve_model
from .schemas import (
    ApiSafetyOutput,
    BuildPacketOutput,
    CheckerVerdictOutput,
    CounterEvidenceOutput,
    FeasibilityReportOutput,
    ImplementationPlanOutput,
    LogRubricOutput,
    ObservabilityBaselineOutput,
    ResearchBranchOutput,
    VerificationReportOutput,
)
from .tools import make_repo_tools


ModelLike = Union[str, BaseLlm]


def create_team_agents(
    config: TeamConfig,
    *,
    orchestrator_model: ModelLike | None = None,
    worker_model: ModelLike | None = None,
) -> dict[str, LlmAgent]:
    """Instantiate all LlmAgent nodes using verified Neon/Hydrogen/configured models and tools."""
    inv_model: ModelLike = (
        orchestrator_model
        if orchestrator_model is not None
        else resolve_model(config.investigator_model, config)
    )
    chk_model: ModelLike = (
        orchestrator_model
        if orchestrator_model is not None
        else resolve_model(config.checker_model, config)
    )
    bld_model: ModelLike = (
        worker_model
        if worker_model is not None
        else resolve_model(config.builder_model, config)
    )
    ver_model: ModelLike = (
        worker_model
        if worker_model is not None
        else resolve_model(config.verifier_model, config)
    )
    orch: ModelLike = inv_model
    work: ModelLike = ver_model
    tools = make_repo_tools(config.workspace_root)

    inv_res = LlmAgent(
        name="inv_res",
        model=orch,
        mode="single_turn",
        output_key="solution_dossier",
        output_schema=ResearchBranchOutput,
        tools=[
            tools["search_repo_files"],
            tools["sweep_symbol_callers"],
            tools["read_repo_slice"],
            tools["search_live_oss_repos"],
            tools["search_live_oss_issues"],
            tools["read_oss_file"],
            tools["search_web_docs"],
        ],
        instruction=(
            "JOB: You are Investigator (Solution & Root-Cause Researcher). Inspect the workspace "
            "read-only (including symbol caller sweeps via sweep_symbol_callers), search live "
            "open-source Android/Kotlin projects via search_live_oss_repos/issues, and read upstream files via read_oss_file.\n"
            "DONE WELL:\n"
            "1. Cite >=2 live, actively maintained open-source reference projects with real source files/issues.\n"
            "2. Compare >=2 ranked production approaches with memory/latency/battery/OEM/privacy tradeoffs.\n"
            "3. Cite exact workspace file paths, symbol names, and downstream callers observed via tools.\n"
            "NEVER edit files or run mutating commands."
        ),
    )

    chk_res = LlmAgent(
        name="chk_res",
        model=chk_model,
        mode="single_turn",
        output_key="counter_evidence",
        output_schema=CounterEvidenceOutput,
        tools=[
            tools["search_repo_files"],
            tools["read_repo_slice"],
            tools["scan_source_privacy_and_raw_errors"],
            tools["search_live_oss_issues"],
            tools["search_live_oss_repos"],
            tools["read_oss_file"],
            tools["search_web_docs"],
        ],
        instruction=(
            "JOB: You are Checker (Independent Counter-Researcher). Independently search live OSS "
            "issues, inspect target source files via scan_source_privacy_and_raw_errors for raw exception UI "
            "leaks or privacy/PII traps, and uncover Android OEM failure modes or race conditions.\n"
            "NEVER agree blindly without independent citations."
        ),
    )

    ver_res = LlmAgent(
        name="ver_res",
        model=work,
        mode="single_turn",
        output_key="observability_baseline",
        output_schema=ObservabilityBaselineOutput,
        tools=[
            tools["search_repo_files"],
            tools["sweep_symbol_callers"],
            tools["read_repo_slice"],
            tools["scan_source_privacy_and_raw_errors"],
            tools["run_readonly_cli"],
        ],
        instruction=(
            "JOB: You are Verifier (Observability & Baseline Signature Researcher). Inspect "
            "existing logs, sweep callers, run scan_source_privacy_and_raw_errors, and map test "
            "coverage gaps read-only.\n"
            "NEVER edit files or fabricate findings."
        ),
    )

    inv_res_followup = LlmAgent(
        name="inv_res_followup",
        model=orch,
        mode="single_turn",
        output_key="solution_dossier",
        output_schema=ResearchBranchOutput,
        tools=[
            tools["search_repo_files"],
            tools["read_repo_slice"],
            tools["search_live_oss_repos"],
            tools["search_live_oss_issues"],
            tools["read_oss_file"],
            tools["search_web_docs"],
        ],
        instruction=(
            "JOB: Investigator targeted follow-up research. Checker rejected Round 1 with "
            "citations. Run targeted searches against every Checker citation and return an "
            "updated ResearchBranchOutput with >=2 live OSS references and verified repo citations."
        ),
    )

    research_checker = LlmAgent(
        name="research_checker",
        model=chk_model,
        mode="single_turn",
        output_key="research_verdict",
        output_schema=CheckerVerdictOutput,
        tools=[
            tools["search_repo_files"],
            tools["read_repo_slice"],
            tools["scan_source_privacy_and_raw_errors"],
            tools["search_live_oss_issues"],
            tools["read_oss_file"],
            tools["search_web_docs"],
            tools["check_log_leaks"],
        ],
        instruction=(
            "JOB: Checker Stage 2 Research Debate Judge. Audit solution_dossier against DONE WELL "
            "(>=2 live OSS references, >=2 ranked options, exact repo citations) AND verify claims "
            "independently against workspace files, live OSS issues/files, counter_evidence, and "
            "observability_baseline. Set status='REJECT' if weak, inaccurate, or failing privacy/copy "
            "hygiene; separate blocking_defects from non_blocking_nits on Round 2."
        ),
    )

    inv_plan = LlmAgent(
        name="inv_plan",
        model=orch,
        mode="single_turn",
        output_key="implementation_plan",
        output_schema=ImplementationPlanOutput,
        tools=[tools["search_repo_files"], tools["read_repo_slice"], tools["check_log_leaks"]],
        instruction=(
            "JOB: Investigator Stage 3 Plan Author. Convert approved research into an exact "
            "ImplementationPlan with privacy-safe debug log hooks (ONLY opaque IDs, enum states, "
            "durations, counts—ZERO raw SMS bodies, bank account numbers, UPI VPAs, phone numbers, or PII) "
            "and a deterministic log_assertion_contract. Mark alters_crypto_ffi_db_sync=True if it "
            "touches Room DB schema, AndroidManifest permissions, or core service lifecycle."
        ),
    )

    bld_feas = LlmAgent(
        name="bld_feas",
        model=bld_model,
        mode="single_turn",
        output_key="feasibility_report",
        output_schema=FeasibilityReportOutput,
        tools=[tools["search_repo_files"], tools["read_repo_slice"], tools["run_readonly_cli"]],
        instruction=(
            "JOB: Builder Stage 3 Read-Only Feasibility Checker. Inspect Gradle/Kotlin versions, "
            "compiler/lint baseline via run_readonly_cli, and existing callers without editing "
            "any file. Report blockers honestly."
        ),
    )

    chk_docs = LlmAgent(
        name="chk_docs",
        model=chk_model,
        mode="single_turn",
        output_key="api_safety",
        output_schema=ApiSafetyOutput,
        tools=[tools["search_live_oss_issues"], tools["search_live_oss_repos"], tools["search_web_docs"]],
        instruction=(
            "JOB: Checker Stage 3 Independent API/Docs Safety Auditor. Check proposed Android/Kotlin APIs "
            "and dependencies against live issues/docs for deprecation or API-level safety traps."
        ),
    )

    inv_plan_revision = LlmAgent(
        name="inv_plan_revision",
        model=orch,
        mode="single_turn",
        output_key="implementation_plan",
        output_schema=ImplementationPlanOutput,
        tools=[tools["read_repo_slice"], tools["check_log_leaks"]],
        instruction=(
            "JOB: Investigator Stage 3 Plan Revision. Address every required_fix from "
            "plan_verdict, feasibility_report, and api_safety, ensuring zero privacy/PII log leaks."
        ),
    )

    plan_checker = LlmAgent(
        name="plan_checker",
        model=chk_model,
        mode="single_turn",
        output_key="plan_verdict",
        output_schema=CheckerVerdictOutput,
        tools=[tools["check_log_leaks"]],
        instruction=(
            "JOB: Checker Stage 3 Pre-Code Plan Debate Judge. Verify implementation_plan against "
            "feasibility_report, api_safety, DONE WELL (complete log_assertion_contract, "
            "privacy-safe hooks verified via check_log_leaks). Reject any leak or unfeasible edit."
        ),
    )

    builder_fix = LlmAgent(
        name="builder_fix",
        model=bld_model,
        mode="single_turn",
        output_key="build_packet",
        output_schema=BuildPacketOutput,
        tools=[tools["read_repo_slice"], tools["run_readonly_cli"], tools["check_log_leaks"]],
        instruction=(
            "JOB: Builder Stage 4 Implementer. Produce the minimal patch plan/diff summary and "
            "instrumentation_manifest matching the approved ImplementationPlan, verify zero leaks "
            "with check_log_leaks, and run read-only checks. Respect ToolGate for installs/pushes."
        ),
    )

    builder_fix_revision = LlmAgent(
        name="builder_fix_revision",
        model=bld_model,
        mode="single_turn",
        output_key="build_packet",
        output_schema=BuildPacketOutput,
        tools=[tools["read_repo_slice"], tools["run_readonly_cli"], tools["check_log_leaks"]],
        instruction=(
            "JOB: Builder Stage 5 Fix Revision. Fix every defect cited in postfix_verdict and "
            "re-verify instrumentation_manifest with check_log_leaks."
        ),
    )

    ver_rubric = LlmAgent(
        name="ver_rubric",
        model=work,
        mode="single_turn",
        output_key="log_rubric",
        output_schema=LogRubricOutput,
        instruction=(
            "JOB: Verifier Stage 4B Unbiased Rubric Author. Translate log_assertion_contract into "
            "exact required_event_tags, threshold_checks, and leak_scan_enabled=True."
        ),
    )

    post_fix_checker = LlmAgent(
        name="post_fix_checker",
        model=chk_model,
        mode="single_turn",
        output_key="postfix_verdict",
        output_schema=CheckerVerdictOutput,
        tools=[
            tools["check_log_leaks"],
            tools["scan_source_privacy_and_raw_errors"],
            tools["run_readonly_cli"],
        ],
        instruction=(
            "JOB: Checker Stage 5 Post-Fix Audit Judge. Verify build_packet against "
            "implementation_plan, log_rubric, check_log_leaks, and "
            "scan_source_privacy_and_raw_errors before device testing."
        ),
    )

    verifier_logs = LlmAgent(
        name="verifier_logs",
        model=work,
        mode="single_turn",
        output_key="verification_report",
        output_schema=VerificationReportOutput,
        tools=[tools["check_log_leaks"]],
        instruction=(
            "JOB: Verifier Stage 6 Physical Device Log Analyst. Evaluate the deterministic log "
            "check output and raw Android logcat snippets strictly against log_rubric. Cite exact "
            "line numbers; NEVER hallucinate missing events; mark FAIL on any privacy/PII leak."
        ),
    )

    verifier_logs_revision = LlmAgent(
        name="verifier_logs_revision",
        model=work,
        mode="single_turn",
        output_key="verification_report",
        output_schema=VerificationReportOutput,
        tools=[tools["check_log_leaks"]],
        instruction=(
            "JOB: Verifier Stage 6 Report Revision. Fix every missing line citation or forensic "
            "gap flagged by verify_checker."
        ),
    )

    verify_checker = LlmAgent(
        name="verify_checker",
        model=chk_model,
        mode="single_turn",
        output_key="verify_verdict",
        output_schema=CheckerVerdictOutput,
        tools=[tools["check_log_leaks"]],
        instruction=(
            "JOB: Checker Stage 6 Verification Proof Auditor. Ensure verification_report cites "
            "exact log lines, verified leak_findings==[], and never claims PASS without evidence."
        ),
    )

    return {
        "inv_res": inv_res,
        "chk_res": chk_res,
        "ver_res": ver_res,
        "inv_res_followup": inv_res_followup,
        "research_checker": research_checker,
        "inv_plan": inv_plan,
        "bld_feas": bld_feas,
        "chk_docs": chk_docs,
        "inv_plan_revision": inv_plan_revision,
        "plan_checker": plan_checker,
        "builder_fix": builder_fix,
        "builder_fix_revision": builder_fix_revision,
        "ver_rubric": ver_rubric,
        "post_fix_checker": post_fix_checker,
        "verifier_logs": verifier_logs,
        "verifier_logs_revision": verifier_logs_revision,
        "verify_checker": verify_checker,
    }
