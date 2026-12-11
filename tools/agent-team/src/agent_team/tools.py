"""Deterministic tools, memory/log stores, smart OSS search, and static leak scanners."""

from __future__ import annotations

import json
import re
import subprocess
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import httpx


SKIP_DIRS = {
    ".git",
    ".venv",
    ".gradle",
    ".idea",
    ".kotlin",
    "build",
    "node_modules",
    "__pycache__",
}

STOP_WORDS = {
    "a", "an", "and", "are", "as", "at", "be", "by", "for", "from", "how",
    "in", "into", "is", "it", "of", "on", "or", "that", "the", "to", "with",
}

CURATED_OSS_REPOS: dict[str, list[str]] = {
    "android_services": [
        "androidx/androidx",
        "android/architecture-samples",
        "signalapp/Signal-Android",
    ],
    "android_room_coroutines": [
        "androidx/androidx",
        "Kotlin/kotlinx.coroutines",
        "android/nowinandroid",
    ],
    "android_tts_accessibility": [
        "ankidroid/Anki-Android",
        "signalapp/Signal-Android",
        "androidx/androidx",
    ],
    "android_material_ui": [
        "material-components/material-components-android",
        "android/nowinandroid",
        "android/architecture-samples",
    ],
}

READONLY_PREFIXES = (
    ("git", "status"),
    ("git", "diff"),
    ("git", "log"),
    ("git", "branch"),
    ("adb", "devices"),
    ("./gradlew", "testDebugUnitTest"),
    ("./gradlew", "lintDebug"),
    ("./gradlew", "assembleDebug"),
)

LEAK_PATTERNS: list[tuple[str, re.Pattern[str]]] = [
    ("hex_key_or_secret", re.compile(r"\b[0-9a-fA-F]{32,}\b")),
    ("pem_private_key", re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----")),
    ("bearer_or_api_token", re.compile(r"(?i)(api[_-]?key|token|secret|password)\s*[:=]\s*[^\s,;]{6,}")),
    ("unredacted_device_path", re.compile(r"(/Users/|/home/|/storage/emulated/|C:\\Users\\)[^\s\"']+")),
    ("upi_vpa_or_phone_pii", re.compile(r"\b[a-zA-Z0-9._-]{3,}@(?:okaxis|okhdfcbank|okicici|oksbi|ybl|ibl|axl|paytm|upi)\b")),
]

SOURCE_PRIVACY_PATTERNS: list[tuple[str, re.Pattern[str]]] = [
    (
        "raw_error_in_log_or_ui",
        re.compile(
            r"(?:Toast\.makeText|Snackbar\.make|setText|text\s*=)\s*\(?[^;\n]*(?:\$(?:e|err|error|ex|t)\b|\$\{(?:e|err|error|ex|t)[^}]*\}|\.(?:message|localizedMessage|toString)\b)"
        ),
    ),
    ("unredacted_device_path", re.compile(r"(/Users/|/home/|/storage/emulated/)[^\s\"']+")),
    ("hardcoded_hex_secret", re.compile(r"['\"][0-9a-fA-F]{64}['\"]")),
]


def utc_now_iso() -> str:
    """Return current UTC timestamp in ISO-8601 format."""
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def read_team_memory(memory_file: Path) -> str:
    """Load concise team memory read by Lead before every run."""
    if not memory_file.exists():
        return "Team memory file not found."
    return memory_file.read_text(encoding="utf-8")


def append_run_log(log_file: Path, record: dict[str, Any]) -> None:
    """Append one immutable JSON line to run_log.jsonl."""
    log_file.parent.mkdir(parents=True, exist_ok=True)
    payload = {"ts_utc": utc_now_iso(), **record}
    with log_file.open("a", encoding="utf-8") as fh:
        fh.write(json.dumps(payload, ensure_ascii=False) + "\n")


def load_run_logs(log_file: Path) -> list[dict[str, Any]]:
    """Read all valid JSONL records from run_log.jsonl."""
    if not log_file.exists():
        return []
    records: list[dict[str, Any]] = []
    for line in log_file.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        records.append(json.loads(line))
    return records


def decompose_oss_terms(query: str, max_terms: int = 3) -> list[str]:
    """Extract crisp keywords from natural-language queries so GitHub search avoids 0-hit AND traps."""
    tokens = re.findall(r"[A-Za-z0-9_.-]+", query.lower())
    filtered = [t for t in tokens if len(t) >= 2 and t not in STOP_WORDS]
    deduped: list[str] = []
    for tok in filtered:
        if tok not in deduped:
            deduped.append(tok)
    return deduped[:max_terms] or tokens[:max_terms]


def scan_text_for_e2ee_leaks(text: str) -> list[str]:
    """Return descriptive findings if logs or instrumentation contain secret/PII leaks."""
    findings: list[str] = []
    for idx, line in enumerate(text.splitlines(), start=1):
        for label, pattern in LEAK_PATTERNS:
            if pattern.search(line):
                findings.append(f"line {idx}: matched {label}")
    return findings


def evaluate_device_log_against_rubric(
    raw_log_text: str,
    required_tags: list[str],
) -> dict[str, Any]:
    """Deterministically inspect raw device logs for required event tags and privacy leaks."""
    leaks = scan_text_for_e2ee_leaks(raw_log_text)
    lines = raw_log_text.splitlines()
    assertions: list[dict[str, Any]] = []
    all_tags_found = True

    for tag in required_tags:
        matches = [f"L{idx}: {line[:180]}" for idx, line in enumerate(lines, start=1) if tag in line]
        passed = len(matches) > 0
        if not passed:
            all_tags_found = False
        assertions.append(
            {
                "assertion_id": f"tag:{tag}",
                "passed": passed,
                "cited_lines": matches[:5],
                "detail": "Observed in device log" if passed else f"Missing required event tag '{tag}'",
            }
        )

    if leaks:
        verdict = "FAIL"
        forensics = f"Privacy/PII leak detected in device logs: {'; '.join(leaks[:5])}"
    elif not required_tags or not all_tags_found:
        verdict = "FAIL" if lines else "INCONCLUSIVE"
        missing = [a["assertion_id"] for a in assertions if not a["passed"]]
        forensics = f"Missing expected instrumentation events: {', '.join(missing)}"
    else:
        verdict = "PASS"
        forensics = ""

    return {
        "verdict": verdict,
        "leak_findings": leaks,
        "assertion_results": assertions,
        "failure_forensics": forensics,
    }


def make_repo_tools(workspace_root: Path):
    """Build workspace-scoped read-only & verification tools for ADK LlmAgents."""

    def _safe_resolve(rel_path: str) -> Path:
        candidate = (workspace_root / rel_path).resolve()
        root = workspace_root.resolve()
        if candidate != root and root not in candidate.parents:
            raise ValueError(f"Path '{rel_path}' escapes workspace root")
        return candidate

    def search_repo_files(query: str, subdir: str = "", max_hits: int = 25) -> str:
        """Search workspace text files read-only for a case-insensitive substring."""
        base = _safe_resolve(subdir) if subdir else workspace_root
        if not base.exists():
            return f"Directory not found: {subdir}"
        needle = query.lower()
        hits: list[str] = []
        for path in sorted(base.rglob("*")):
            if any(part in SKIP_DIRS for part in path.parts) or not path.is_file():
                continue
            if path.suffix.lower() in {".png", ".jpg", ".jpeg", ".webp", ".so", ".jar", ".zip", ".db"}:
                continue
            try:
                content = path.read_text(encoding="utf-8", errors="ignore")
            except OSError:
                continue
            for line_no, line in enumerate(content.splitlines(), start=1):
                if needle in line.lower():
                    rel = path.relative_to(workspace_root)
                    hits.append(f"{rel}:{line_no}: {line.strip()[:140]}")
                    if len(hits) >= max_hits:
                        return "\n".join(hits)
        return "\n".join(hits) if hits else "No matches found."

    def sweep_symbol_callers(symbol: str, subdir: str = "app/src/main/java", max_hits: int = 30) -> str:
        """Sweep callers and references for a class, method, or field across a target subtree."""
        return search_repo_files(query=symbol, subdir=subdir, max_hits=max_hits)

    def read_repo_slice(rel_path: str, start_line: int = 1, end_line: int = 250) -> str:
        """Read a bounded line range (capped at 350 lines) from a workspace file."""
        target = _safe_resolve(rel_path)
        if not target.is_file():
            return f"File not found: {rel_path}"
        lines = target.read_text(encoding="utf-8", errors="replace").splitlines()
        start = max(1, start_line)
        end = min(len(lines), end_line, start + 349)
        return "\n".join(f"{i}: {lines[i - 1]}" for i in range(start, end + 1))

    def scan_source_privacy_and_raw_errors(rel_paths: list[str]) -> str:
        """Scan Kotlin/Java/XML source files for raw exception UI interpolation and privacy leaks."""
        findings: list[str] = []
        for rel in rel_paths:
            target = _safe_resolve(rel)
            if not target.is_file():
                findings.append(f"{rel}: file not found")
                continue
            lines = target.read_text(encoding="utf-8", errors="replace").splitlines()
            for idx, line in enumerate(lines, start=1):
                for label, pattern in SOURCE_PRIVACY_PATTERNS:
                    if pattern.search(line):
                        findings.append(f"{rel}:{idx}: [{label}] {line.strip()[:140]}")
        return "CLEAN" if not findings else "PRIVACY_OR_RAW_ERROR_FINDINGS:\n" + "\n".join(findings)

    def _github_get(url: str, params: dict[str, Any] | None = None) -> dict[str, Any]:
        with httpx.Client(timeout=10.0) as client:
            resp = client.get(url, params=params, headers={"Accept": "application/vnd.github+json"})
            resp.raise_for_status()
            return resp.json()

    def search_live_oss_repos(
        query: str,
        language: str = "",
        min_stars: int = 50,
        domain: str = "android_services",
        limit: int = 5,
    ) -> str:
        """Search public GitHub repositories using decomposed terms, fallback broadening, and curated domain refs."""
        terms = decompose_oss_terms(query, max_terms=3)
        lang_filter = f" language:{language}" if language else ""
        candidates = [
            f"{' '.join(terms)}{lang_filter} stars:>={min_stars}".strip(),
            f"{' OR '.join(terms[:2])}{lang_filter} stars:>={min_stars}".strip(),
        ]
        items: list[dict[str, Any]] = []
        seen_names: set[str] = set()
        used_query = ""
        try:
            for q in candidates:
                data = _github_get(
                    "https://api.github.com/search/repositories",
                    {"q": q, "sort": "stars", "order": "desc", "per_page": min(limit, 10)},
                )
                found = data.get("items", [])
                if found:
                    used_query = q
                    for it in found:
                        if it["full_name"] not in seen_names:
                            items.append(it)
                            seen_names.add(it["full_name"])
                    break
            for curated in CURATED_OSS_REPOS.get(domain, []):
                if curated not in seen_names and len(items) < min(limit + 3, 8):
                    try:
                        repo_data = _github_get(f"https://api.github.com/repos/{curated}")
                        if repo_data.get("full_name") and repo_data.get("html_url"):
                            items.append(repo_data)
                            seen_names.add(curated)
                    except Exception:
                        continue
        except Exception as exc:
            return f"Live OSS search unavailable ({type(exc).__name__}): {exc}"
        if not items:
            return "No matching public GitHub repositories returned."
        header = f"[query={used_query or 'curated'}]"
        lines = [
            f"- {item['full_name']} ({item.get('stargazers_count', 0)}★, pushed {str(item.get('pushed_at', ''))[:10]}): "
            f"{item.get('description') or ''} | {item['html_url']}"
            for item in items[: max(limit, 5)]
        ]
        return header + "\n" + "\n".join(lines)

    def search_live_oss_issues(
        query: str,
        repos: list[str] | None = None,
        domain: str = "android_services",
        limit: int = 5,
    ) -> str:
        """Search public GitHub issues scoped to relevant live OSS repos to avoid off-topic noise."""
        terms = decompose_oss_terms(query, max_terms=3)
        target_repos = repos if repos is not None else CURATED_OSS_REPOS.get(domain, [])
        repo_qual = " ".join(f"repo:{r}" for r in target_repos[:3])
        queries = []
        if repo_qual:
            queries.append(f"{' '.join(terms[:2])} {repo_qual} is:issue")
            queries.append(f"{terms[0]} {repo_qual} is:issue")
        queries.append(f"{' '.join(terms[:2])} is:issue comments:>2")

        try:
            for q in queries:
                data = _github_get(
                    "https://api.github.com/search/issues",
                    {"q": q, "sort": "comments", "order": "desc", "per_page": min(limit, 10)},
                )
                items = data.get("items", [])
                if items:
                    header = f"[query={q}]"
                    lines = [f"- [{it['state']}] {it['title']} | {it['html_url']}" for it in items]
                    return header + "\n" + "\n".join(lines)
        except Exception as exc:
            return f"Live OSS issue search unavailable ({type(exc).__name__}): {exc}"
        return "No matching public GitHub issues returned."

    def read_oss_file(repo_full_name: str, file_path: str, start_line: int = 1, end_line: int = 80) -> str:
        """Fetch bounded source lines from a public GitHub repo (default branch) for code verification."""
        if "/" not in repo_full_name or ".." in file_path:
            return "Invalid repo_full_name or file_path."
        url = f"https://api.github.com/repos/{repo_full_name}/contents/{file_path.lstrip('/')}"
        try:
            with httpx.Client(timeout=10.0) as client:
                resp = client.get(url, headers={"Accept": "application/vnd.github.raw+json"})
                resp.raise_for_status()
                lines = resp.text.splitlines()
        except Exception as exc:
            return f"OSS file read unavailable ({type(exc).__name__}): {exc}"
        start = max(1, start_line)
        end = min(len(lines), end_line)
        return "\n".join(f"{i}: {lines[i - 1]}" for i in range(start, end + 1))

    def run_readonly_cli(command_args: list[str], cwd_rel: str = "") -> str:
        """Execute strictly allowlisted read-only git/adb/gradle checks."""
        if not command_args:
            return "Empty command rejected."
        head = tuple(command_args[:2])
        if head not in READONLY_PREFIXES:
            return (
                f"Blocked non-read-only command {command_args!r}. "
                "Mutations, dependency installs, and pushes require explicit ToolGate approval."
            )
        cwd = _safe_resolve(cwd_rel) if cwd_rel else workspace_root
        try:
            proc = subprocess.run(
                command_args,
                cwd=str(cwd),
                capture_output=True,
                text=True,
                timeout=60,
                check=False,
            )
        except Exception as exc:
            return f"Command failed to launch: {type(exc).__name__}: {exc}"
        output = (proc.stdout + "\n" + proc.stderr).strip()
        return f"exit={proc.returncode}\n{output[:3000]}"

    def check_log_leaks(sample_text: str) -> str:
        """Scan proposed debug log formats or device logs for secret/PII leaks."""
        findings = scan_text_for_e2ee_leaks(sample_text)
        return "CLEAN" if not findings else "LEAKS_FOUND:\n" + "\n".join(findings)

    def search_web_docs(query: str, max_results: int = 5) -> str:
        """Search public web/documentation pages read-only via DuckDuckGo Lite."""
        try:
            with httpx.Client(timeout=12.0, follow_redirects=True) as client:
                resp = client.get(
                    "https://html.duckduckgo.com/html/",
                    params={"q": query},
                    headers={"User-Agent": "Mozilla/5.0 (compatible; PaySpeakAgentTeam/1.0)"},
                )
                resp.raise_for_status()
                html_text = resp.text
        except Exception as exc:
            return f"Web doc search unavailable ({type(exc).__name__}): {exc}"

        matches = re.findall(
            r'<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>',
            html_text,
            flags=re.S | re.I,
        )
        results: list[str] = []
        for href, raw_title in matches[: max(1, min(max_results, 8))]:
            clean_title = re.sub(r"<[^>]+>", "", raw_title).strip()
            results.append(f"- {clean_title} | {href}")
        return "\n".join(results) if results else "No documentation results found."

    return {
        "search_repo_files": search_repo_files,
        "sweep_symbol_callers": sweep_symbol_callers,
        "read_repo_slice": read_repo_slice,
        "scan_source_privacy_and_raw_errors": scan_source_privacy_and_raw_errors,
        "search_live_oss_repos": search_live_oss_repos,
        "search_live_oss_issues": search_live_oss_issues,
        "read_oss_file": read_oss_file,
        "search_web_docs": search_web_docs,
        "run_readonly_cli": run_readonly_cli,
        "check_log_leaks": check_log_leaks,
    }


def stage_patch_artifact(
    runs_dir: Path,
    run_id: str,
    target_rel_path: str,
    unified_diff_text: str,
) -> Path:
    """Stage a proposed unified diff inside runs/<run_id>/ without touching repo files."""
    safe_run = re.sub(r"[^A-Za-z0-9_.-]+", "_", run_id)
    out_dir = runs_dir / safe_run
    out_dir.mkdir(parents=True, exist_ok=True)
    patch_file = out_dir / "proposed.patch"
    header = f"# Target: {target_rel_path}\n# Staged at: {utc_now_iso()} (requires PlanGate/ToolGate approval to apply)\n"
    patch_file.write_text(header + unified_diff_text.rstrip() + "\n", encoding="utf-8")
    return patch_file


def compute_weekly_report(log_file: Path) -> dict[str, Any]:
    """Analyze run_log.jsonl and propose ONE improvement for the weakest agent."""
    records = load_run_logs(log_file)
    if not records:
        return {
            "runs_analyzed": 0,
            "first_pass_device_verification_rate": None,
            "counter_research_catch_rate": None,
            "weakest_agent": None,
            "reject_counts_by_agent": {},
            "proposed_prompt_improvement": "No execution records yet. Run at least 1 task first.",
            "rationale": "Weekly improvement needs logged runs in run_log.jsonl.",
        }

    run_ids = sorted({r.get("run_id") for r in records if r.get("run_id")})
    first_pass_wins = 0
    counter_catches = 0
    rejects_by_agent: Counter[str] = Counter()

    for rid in run_ids:
        run_events = [r for r in records if r.get("run_id") == rid]
        outer_loops = [r for r in run_events if r.get("event_type") == "OUTER_REENTRY"]
        closures = [r for r in run_events if r.get("event_type") == "CLOSURE" and r.get("verdict") == "PASS"]
        if closures and not outer_loops:
            first_pass_wins += 1

        stage2_or_3_rejects = [
            r
            for r in run_events
            if r.get("event_type") == "CHECKER_VERDICT"
            and r.get("checker_verdict") == "REJECT"
            and r.get("stage") in {"STAGE_2_RESEARCH_DEBATE", "STAGE_3_PLAN_DEBATE"}
        ]
        if stage2_or_3_rejects:
            counter_catches += 1

        for r in run_events:
            if r.get("event_type") == "CHECKER_VERDICT" and r.get("checker_verdict") == "REJECT":
                src = r.get("source_agent") or "Unknown"
                rejects_by_agent[src] += 1

    total_runs = len(run_ids)
    first_pass_rate = round(first_pass_wins / total_runs, 3)
    catch_rate = round(counter_catches / total_runs, 3)

    if rejects_by_agent:
        weakest_agent, top_rejects = rejects_by_agent.most_common(1)[0]
        proposal = (
            f"Update `{weakest_agent}` DONE WELL #1 to require citing exact upstream file paths "
            "and running leak/rubric pre-checks before emitting output."
        )
        rationale = (
            f"`{weakest_agent}` accumulated {top_rejects} Checker rejection(s) across {total_runs} "
            f"run(s); tightening pre-handoff verification targets the #1 source of rework."
        )
    else:
        weakest_agent = "None (0 rejections logged)"
        proposal = "Tighten Checker Stage 1 counter-research query specificity to catch edge cases earlier."
        rationale = "Zero rejections logged so far; raise counter-research sensitivity slightly and verify next week."

    return {
        "runs_analyzed": total_runs,
        "first_pass_device_verification_rate": first_pass_rate,
        "counter_research_catch_rate": catch_rate,
        "weakest_agent": weakest_agent,
        "reject_counts_by_agent": dict(rejects_by_agent),
        "proposed_prompt_improvement": proposal,
        "rationale": rationale,
    }
