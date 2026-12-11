"""Typed Pydantic payloads exchanged between graph nodes."""

from __future__ import annotations

from typing import Literal
from pydantic import BaseModel, Field


class OptionTradeoff(BaseModel):
    """Ranked candidate engineering approach."""

    name: str
    summary: str
    pros: list[str] = Field(default_factory=list)
    cons: list[str] = Field(default_factory=list)
    oss_precedent: str = ""


class ResearchBranchOutput(BaseModel):
    """Stage 1 output from Investigator solution/root-cause research."""

    live_oss_references: list[str] = Field(
        default_factory=list,
        description="At least 2 live open-source projects inspected (repo URL + file/issue).",
    )
    repo_root_causes: list[str] = Field(
        default_factory=list,
        description="Exact workspace file paths and symbol names inspected.",
    )
    ranked_options: list[OptionTradeoff] = Field(default_factory=list)
    recommended_approach: str = ""


class CounterEvidenceOutput(BaseModel):
    """Stage 1 independent counter-research output from Checker."""

    counter_citations: list[str] = Field(
        default_factory=list,
        description="Real OSS issues, failure modes, CVEs, or deprecated patterns found independently.",
    )
    risks_and_edge_cases: list[str] = Field(default_factory=list)
    e2ee_or_perf_traps: list[str] = Field(default_factory=list)


class ObservabilityBaselineOutput(BaseModel):
    """Stage 1 baseline observability output from Verifier."""

    existing_log_hooks: list[str] = Field(default_factory=list)
    test_coverage_gaps: list[str] = Field(default_factory=list)
    baseline_failure_signatures: list[str] = Field(default_factory=list)


class LogAssertionRule(BaseModel):
    """Single deterministic assertion checked against real device logs."""

    assertion_id: str
    event_tag: str
    expected_condition: str
    forbidden_patterns: list[str] = Field(default_factory=list)


class ImplementationPlanOutput(BaseModel):
    """Stage 3 implementation plan and privacy-safe instrumentation contract."""

    chosen_approach: str
    target_files: list[str] = Field(default_factory=list)
    step_by_step_edits: list[str] = Field(default_factory=list)
    privacy_safe_log_hooks: list[str] = Field(default_factory=list)
    log_assertion_contract: list[LogAssertionRule] = Field(default_factory=list)
    alters_crypto_ffi_db_sync: bool = False
    requires_tool_install_or_push: bool = False


class FeasibilityReportOutput(BaseModel):
    """Stage 3 read-only toolchain feasibility output from Builder."""

    checked_commands: list[str] = Field(default_factory=list)
    verified_versions_or_apis: list[str] = Field(default_factory=list)
    blockers: list[str] = Field(default_factory=list)
    feasible: bool = True


class ApiSafetyOutput(BaseModel):
    """Stage 3 independent docs/API safety audit from Checker."""

    checked_apis: list[str] = Field(default_factory=list)
    deprecated_or_unsafe_apis: list[str] = Field(default_factory=list)
    safe: bool = True


class BuildPacketOutput(BaseModel):
    """Stage 4 output from Builder."""

    feature_branch: str = ""
    modified_files: list[str] = Field(default_factory=list)
    instrumentation_manifest: list[str] = Field(default_factory=list)
    local_test_commands: list[str] = Field(default_factory=list)
    local_tests_passed: bool = False
    notes: str = ""


class LogRubricOutput(BaseModel):
    """Stage 4B unbiased rubric derived from the Log-Assertion Contract."""

    required_event_tags: list[str] = Field(default_factory=list)
    threshold_checks: list[str] = Field(default_factory=list)
    leak_scan_enabled: bool = True


class AssertionResult(BaseModel):
    """Per-assertion result from physical device log inspection."""

    assertion_id: str
    passed: bool
    cited_lines: list[str] = Field(default_factory=list)
    detail: str = ""


class VerificationReportOutput(BaseModel):
    """Stage 6 forensic report produced by Verifier."""

    verdict: Literal["PASS", "FAIL", "INCONCLUSIVE"] = "INCONCLUSIVE"
    leak_findings: list[str] = Field(default_factory=list)
    assertion_results: list[AssertionResult] = Field(default_factory=list)
    failure_forensics: str = ""


class DoneWellItemResult(BaseModel):
    """Explicit evaluation of one DONE WELL checklist check."""

    check: str
    passed: bool
    evidence: str


class CheckerVerdictOutput(BaseModel):
    """Universal gate verdict returned by Checker at every stage gate."""

    status: Literal["PASS", "REJECT"]
    stage: str
    source_agent: str
    done_well_results: list[DoneWellItemResult] = Field(default_factory=list)
    citations: list[str] = Field(default_factory=list)
    required_fixes: list[str] = Field(default_factory=list)
    e2ee_log_safety: Literal["PASS", "FAIL"] = "PASS"
    blocking_defects: list[str] = Field(default_factory=list)
    non_blocking_nits: list[str] = Field(default_factory=list)
