"""One-command CLI entrypoint for running the ADK 2.x agent team."""

from __future__ import annotations

import argparse
import asyncio
import json
import os
from pathlib import Path
from typing import Any

from google.adk.runners import InMemoryRunner
from google.genai import types

from .config import TeamConfig
from .hybrid import run_hybrid_stage1_and_prepare_neon
from .models import build_explabs_adapters, build_free_gemini_adapters, is_free_gemini_healthy
from .tools import append_run_log, compute_weekly_report, load_run_logs
from .workflow import build_stage2_audit_workflow, build_team_workflow


async def _drive_workflow(
    config: TeamConfig,
    task_prompt: str,
    *,
    auto_logs: str | None = None,
    orchestrator_model: Any = None,
    worker_model: Any = None,
    review_only: bool = False,
    audit_only: bool = False,
) -> dict[str, Any]:
    """Run the ADK 2.x Workflow interactively across RequestInput pauses."""
    if audit_only:
        workflow = build_stage2_audit_workflow(config, orchestrator_model=orchestrator_model)
    else:
        workflow = build_team_workflow(
            config,
            orchestrator_model=orchestrator_model,
            worker_model=worker_model,
            review_only=review_only,
        )
    runner = InMemoryRunner(node=workflow, app_name="payspeak_agent_team")
    session = await runner.session_service.create_session(
        app_name="payspeak_agent_team", user_id="developer"
    )

    next_message: types.Content = types.Content(role="user", parts=[types.Part(text=task_prompt)])
    final_output: Any = None

    while True:
        pending_req = None
        async for event in runner.run_async(
            user_id="developer",
            session_id=session.id,
            new_message=next_message,
        ):
            if event.output is not None:
                final_output = event.output
                print(
                    f"\n[{event.author}] output:\n{json.dumps(event.output, indent=2, default=str)[:1200]}",
                    flush=True,
                )
            if event.content and event.content.parts:
                for part in event.content.parts:
                    if part.function_call:
                        print(f"[{event.author}] tool -> {part.function_call.name}", flush=True)
                        if part.function_call.name == "adk_request_input":
                            pending_req = part.function_call

        if pending_req is None:
            break

        args = pending_req.args or {}
        prompt_msg = args.get("message", "Input required:")
        print(f"\n=== HUMAN GATE ===\n{prompt_msg}")
        if auto_logs and "DeviceGate" in prompt_msg:
            user_reply = auto_logs
            print(f"[auto-supplied device logs]: {auto_logs[:120]}")
        else:
            user_reply = input("\nYour response> ").strip()

        next_message = types.Content(
            role="user",
            parts=[
                types.Part(
                    function_response=types.FunctionResponse(
                        id=pending_req.id,
                        name="adk_request_input",
                        response={"response": user_reply},
                    )
                )
            ],
        )

    return final_output if isinstance(final_output, dict) else {"result": final_output}


def _print_api_result(config: TeamConfig, result: dict[str, Any]) -> None:
    """Print structured workflow result and total run_log event count."""
    print("\n=== FINAL RESULT ===")
    print(json.dumps(result, indent=2, default=str))
    print(f"\nLogged events in {config.run_log_file}: {len(load_run_logs(config.run_log_file))}")


def _run_api_with_failover(
    config: TeamConfig,
    prompt_text: str,
    task_summary: str,
    *,
    auto_logs: str | None = None,
    review_only: bool = False,
    audit_only: bool = False,
    allow_paid: bool = False,
    force_free: bool = False,
    timeout_seconds: float = 240.0,
) -> tuple[dict[str, Any] | None, Exception | None]:
    """Try local free-gemini-api first ($0); only use paid Gemini/ExpLabs keys when allow_paid=True."""
    last_exc: Exception | None = None

    if config.has_free_gemini_api() and (force_free or is_free_gemini_healthy(config)):
        try:
            orch_free, worker_free = build_free_gemini_adapters(config)
            append_run_log(
                config.run_log_file,
                {
                    "run_id": "free_gemini_api",
                    "task": task_summary[:160],
                    "stage": "STAGE_0_INIT",
                    "agent": "Lead",
                    "event_type": "API_FREE_GEMINI",
                    "api_base": config.free_gemini_api_base,
                },
            )
            res = asyncio.run(
                asyncio.wait_for(
                    _drive_workflow(
                        config,
                        prompt_text,
                        auto_logs=auto_logs,
                        orchestrator_model=orch_free,
                        worker_model=worker_free,
                        review_only=review_only,
                        audit_only=audit_only,
                    ),
                    timeout=timeout_seconds,
                )
            )
            return res, None
        except Exception as exc:
            last_exc = exc
            if force_free:
                return None, last_exc

    if not allow_paid:
        return None, last_exc or RuntimeError(
            "Free Gemini API is not running and paid APIs are disabled to save cost."
        )

    api_keys = config.gemini_api_keys()
    for idx, api_key in enumerate(api_keys):
        os.environ["GEMINI_API_KEY"] = api_key
        try:
            res = asyncio.run(
                asyncio.wait_for(
                    _drive_workflow(
                        config,
                        prompt_text,
                        auto_logs=auto_logs,
                        review_only=review_only,
                        audit_only=audit_only,
                    ),
                    timeout=timeout_seconds,
                )
            )
            return res, None
        except Exception as exc:
            last_exc = exc
            if idx + 1 < len(api_keys):
                append_run_log(
                    config.run_log_file,
                    {
                        "run_id": "auto_key_failover",
                        "task": task_summary[:160],
                        "stage": "STAGE_0_INIT",
                        "agent": "Lead",
                        "event_type": "API_KEY_FAILOVER",
                        "error_type": type(exc).__name__,
                    },
                )

    if config.has_experimental_api():
        try:
            orch_exp, worker_exp = build_explabs_adapters(config)
            append_run_log(
                config.run_log_file,
                {
                    "run_id": "auto_explabs_failover",
                    "task": task_summary[:160],
                    "stage": "STAGE_0_INIT",
                    "agent": "Lead",
                    "event_type": "API_FAILOVER_TO_EXPLABS",
                    "error_type": type(last_exc).__name__ if last_exc else "NoGeminiKey",
                },
            )
            res = asyncio.run(
                asyncio.wait_for(
                    _drive_workflow(
                        config,
                        prompt_text,
                        auto_logs=auto_logs,
                        orchestrator_model=orch_exp,
                        worker_model=worker_exp,
                        review_only=review_only,
                        audit_only=audit_only,
                    ),
                    timeout=timeout_seconds,
                )
            )
            return res, None
        except Exception as exc:
            last_exc = exc

    return None, last_exc


def main(argv: list[str] | None = None) -> int:
    """CLI entrypoint."""
    parser = argparse.ArgumentParser(prog="agent-team", description="5-agent ADK 2.x team CLI")
    sub = parser.add_subparsers(dest="command", required=True)

    run_p = sub.add_parser("run", help="Run a task through the team (auto selects API or Hybrid mode)")
    run_p.add_argument("task", help="Bug report or feature task prompt for Lead")
    run_p.add_argument(
        "--mode",
        choices=["hybrid", "web", "free", "auto", "api"],
        default="hybrid",
        help=(
            "Execution mode: hybrid/web (Chrome Web Gemini + local tools, $0 default), "
            "free (local free-gemini-api at 127.0.0.1:8001, $0), "
            "auto (free-gemini-api -> hybrid fallback; paid APIs only if AGENT_TEAM_ALLOW_PAID_API=1), "
            "or api (paid API keys)"
        ),
    )
    run_p.add_argument("--symbol", default="", help="Optional primary symbol to sweep in hybrid/web mode")
    run_p.add_argument("--subdir", default="app/src/main/java", help="Workspace subdirectory for local searches")
    run_p.add_argument("--oss-language", default="kotlin", help="Primary language filter for GitHub OSS search")
    run_p.add_argument("--oss-domain", default="android_services", help="Curated OSS domain key (e.g. android_services, android_room_coroutines, android_tts_accessibility, android_material_ui)")
    run_p.add_argument("--file", dest="target_files", action="append", default=[], help="Target repo file(s) to scan")
    run_p.add_argument("--logs", default=None, help="Device log path(s) (comma-separated) or raw log text")
    run_p.add_argument("--tag", dest="tags", action="append", default=[], help="Expected log event tag(s)")
    run_p.add_argument("--workspace", default=None, help="Override workspace root path")
    run_p.add_argument(
        "--review-only",
        action="store_true",
        help="Run Stages 0-2 chunk review without Stage 3/4 code edits",
    )
    run_p.add_argument(
        "--audit-file",
        default=None,
        help="Run Stage 2 Checker audit via API on an existing JSON/Markdown AuditPacket",
    )
    run_p.add_argument(
        "--timeout",
        type=float,
        default=240.0,
        help="Per-key API timeout seconds before failing over to backup key or ExpLabs",
    )

    sub.add_parser("validate-graph", help="Validate ADK 2.x graph compilation without API calls")
    sub.add_parser("weekly", help="Run weekly improvement analysis on run_log.jsonl")

    args = parser.parse_args(argv)
    workspace = Path(args.workspace).resolve() if getattr(args, "workspace", None) else None
    config = TeamConfig.from_defaults(workspace_root=workspace)

    if args.command == "validate-graph":
        wf = build_team_workflow(config)
        print(f"Workflow '{wf.name}' validated cleanly with {len(wf.graph.nodes)} nodes.")
        return 0

    if args.command == "weekly":
        report = compute_weekly_report(config.run_log_file)
        print(json.dumps(report, indent=2))
        return 0

    if args.command == "run":
        prompt_text = args.task
        if args.audit_file:
            audit_path = Path(args.audit_file).expanduser().resolve()
            if not audit_path.is_file():
                print(f"Audit file not found: {audit_path}")
                return 2
            prompt_text = f"{args.task}\n\n{audit_path.read_text(encoding='utf-8')}"

        has_any_api = config.has_api_key() or config.has_experimental_api()
        allow_paid = args.mode == "api" or config.allow_paid_api
        use_api = args.mode in {"api", "free"} or (
            args.mode == "auto" and (config.has_free_gemini_api() or (allow_paid and has_any_api))
        )
        if args.mode in {"hybrid", "web"}:
            use_api = False
        if args.mode == "api" and not has_any_api:
            print(
                "GEMINI_API_KEY (or EXPLABS_API_KEY) is required for --mode api (or use --mode hybrid / --mode free / --mode auto).\n"
                'Export your key first: export GEMINI_API_KEY="<your-key>"'
            )
            return 2

        if not use_api:
            result = run_hybrid_stage1_and_prepare_neon(
                config,
                args.task,
                symbol=args.symbol,
                target_files=args.target_files,
                subdir=args.subdir,
                oss_language=args.oss_language,
                oss_domain=args.oss_domain,
                device_logs=args.logs,
                required_tags=args.tags,
                review_only=bool(args.review_only),
            )
            print(json.dumps(result, indent=2, default=str))
            return 0

        result, last_exc = _run_api_with_failover(
            config,
            prompt_text,
            args.task,
            auto_logs=args.logs,
            review_only=bool(args.review_only),
            audit_only=bool(args.audit_file),
            allow_paid=allow_paid,
            force_free=(args.mode == "free"),
            timeout_seconds=float(args.timeout),
        )
        if result is not None:
            _print_api_result(config, result)
            return 0

        if args.mode in {"api", "free"} and last_exc is not None:
            raise last_exc
        append_run_log(
            config.run_log_file,
            {
                "run_id": "auto_fallback",
                "task": args.task[:160],
                "stage": "STAGE_0_INIT",
                "agent": "Lead",
                "event_type": "API_FALLBACK_TO_BROWSER_NEON",
                "error_type": type(last_exc).__name__ if last_exc else "UnknownError",
            },
        )
        print(
            f"Gemini/ExpLabs API call failed ({type(last_exc).__name__ if last_exc else 'Error'}); "
            "falling back to Chrome 4 Neon hybrid mode (never substituting Hydrogen for Neon).",
        )
        result = run_hybrid_stage1_and_prepare_neon(
            config,
            args.task,
            symbol=args.symbol,
            target_files=args.target_files,
            device_logs=args.logs,
            required_tags=args.tags,
        )
        print(json.dumps(result, indent=2, default=str))
        return 0

    return 1


if __name__ == "__main__":
    raise SystemExit(main())
