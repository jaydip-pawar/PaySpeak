"""Configuration and verified model/safety constants for the agent team."""

from __future__ import annotations

import os
from dataclasses import dataclass, field
from pathlib import Path

from dotenv import load_dotenv


DEFAULT_ORCHESTRATOR_MODEL = "gemini-4-neon"
DEFAULT_WORKER_MODEL = "gemini-4-neon"


@dataclass(frozen=True)
class TeamConfig:
    """Runtime settings resolved from environment variables and workspace paths."""

    workspace_root: Path
    team_dir: Path
    memory_file: Path
    run_log_file: Path
    orchestrator_model: str = field(
        default_factory=lambda: os.environ.get("TEAM_ORCHESTRATOR_MODEL", DEFAULT_ORCHESTRATOR_MODEL)
    )
    worker_model: str = field(
        default_factory=lambda: os.environ.get("TEAM_WORKER_MODEL", DEFAULT_WORKER_MODEL)
    )
    investigator_model: str = field(
        default_factory=lambda: os.environ.get(
            "TEAM_INVESTIGATOR_MODEL",
            os.environ.get("TEAM_ORCHESTRATOR_MODEL", DEFAULT_ORCHESTRATOR_MODEL),
        )
    )
    checker_model: str = field(
        default_factory=lambda: os.environ.get(
            "TEAM_CHECKER_MODEL",
            os.environ.get("TEAM_ORCHESTRATOR_MODEL", DEFAULT_ORCHESTRATOR_MODEL),
        )
    )
    builder_model: str = field(
        default_factory=lambda: os.environ.get(
            "TEAM_BUILDER_MODEL",
            os.environ.get("TEAM_WORKER_MODEL", DEFAULT_WORKER_MODEL),
        )
    )
    verifier_model: str = field(
        default_factory=lambda: os.environ.get(
            "TEAM_VERIFIER_MODEL",
            os.environ.get("TEAM_WORKER_MODEL", DEFAULT_WORKER_MODEL),
        )
    )
    experimental_api_base: str = field(
        default_factory=lambda: os.environ.get(
            "EXPERIMENTAL_API_BASE", "https://api.experientiallabs.ai/v1"
        ).strip()
    )
    experimental_api_key: str = field(
        default_factory=lambda: (
            os.environ.get("EXPLABS_API_KEY") or os.environ.get("EXPERIMENTAL_API_KEY", "")
        ).strip()
    )
    free_gemini_api_base: str = field(
        default_factory=lambda: os.environ.get(
            "FREE_GEMINI_API_BASE", "http://127.0.0.1:8001/v1"
        ).strip()
    )
    free_gemini_api_key: str = field(
        default_factory=lambda: os.environ.get("FREE_GEMINI_API_KEY", "free-gemini").strip()
    )
    allow_paid_api: bool = field(
        default_factory=lambda: os.environ.get("AGENT_TEAM_ALLOW_PAID_API", "0").strip().lower()
        in {"1", "true", "yes"}
    )
    max_debate_rounds: int = 2
    max_outer_cycles: int = 2

    @classmethod
    def from_defaults(cls, workspace_root: Path | None = None) -> "TeamConfig":
        """Load optional .env in tools/agent-team/ and build default config."""
        team_dir = Path(__file__).resolve().parents[2]
        dotenv_path = team_dir / ".env"
        if dotenv_path.is_file():
            load_dotenv(dotenv_path, override=False)
        repo_root = workspace_root or team_dir.parents[1]
        return cls(
            workspace_root=repo_root,
            team_dir=team_dir,
            memory_file=team_dir / "team_memory.md",
            run_log_file=team_dir / "run_log.jsonl",
        )

    def has_api_key(self) -> bool:
        """Return True when GEMINI_API_KEY, GOOGLE_API_KEY, or GEMINI_API_KEY_BACKUP is configured."""
        return bool(self.gemini_api_keys())

    def gemini_api_keys(self) -> list[str]:
        """Return ordered non-empty Gemini API keys (primary first, optional backup second)."""
        candidates = [
            os.environ.get("GEMINI_API_KEY") or os.environ.get("GOOGLE_API_KEY", ""),
            os.environ.get("GEMINI_API_KEY_BACKUP", ""),
        ]
        keys: list[str] = []
        for k in candidates:
            cleaned = k.strip()
            if cleaned and cleaned not in keys:
                keys.append(cleaned)
        return keys

    def has_experimental_api(self) -> bool:
        """Return True when EXPERIMENTAL_API_BASE and EXPERIMENTAL_API_KEY are configured."""
        return bool(self.experimental_api_base and self.experimental_api_key)

    def has_free_gemini_api(self) -> bool:
        """Return True when FREE_GEMINI_API_BASE is configured."""
        return bool(self.free_gemini_api_base)
