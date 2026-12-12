"""SQLite persistence layer for user feedback reports & model release tracking."""

from __future__ import annotations

import json
import sqlite3
import time
from pathlib import Path
from typing import Any, Dict, List, Optional


class FeedbackDB:
    def __init__(self, db_path: Path):
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._init_schema()

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(str(self.db_path))
        conn.row_factory = sqlite3.Row
        return conn

    def _init_schema(self) -> None:
        with self._connect() as conn:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS feedback_reports (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    fingerprint TEXT NOT NULL UNIQUE,
                    report_type TEXT NOT NULL,
                    sub_reason TEXT NOT NULL,
                    source TEXT NOT NULL,
                    source_identifier TEXT NOT NULL,
                    app_name TEXT NOT NULL,
                    message_text TEXT NOT NULL,
                    detected_amount_paise INTEGER NOT NULL DEFAULT 0,
                    expected_amount_paise INTEGER NOT NULL DEFAULT 0,
                    expected_sender TEXT NOT NULL DEFAULT '',
                    model_version TEXT NOT NULL DEFAULT '',
                    occurrence_count INTEGER NOT NULL DEFAULT 1,
                    unique_installs_json TEXT NOT NULL DEFAULT '[]',
                    status TEXT NOT NULL DEFAULT 'PENDING',
                    target_intent TEXT NOT NULL DEFAULT '',
                    target_amount_str TEXT NOT NULL DEFAULT '',
                    target_sender_str TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS pipeline_runs (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    target_version TEXT NOT NULL,
                    status TEXT NOT NULL,
                    approved_report_count INTEGER NOT NULL DEFAULT 0,
                    metrics_json TEXT NOT NULL DEFAULT '{}',
                    error_message TEXT NOT NULL DEFAULT '',
                    started_at INTEGER NOT NULL,
                    finished_at INTEGER NOT NULL DEFAULT 0
                )
                """
            )
            conn.commit()

    def suggest_intent(self, report_type: str, sub_reason: str) -> str:
        if report_type == "FALSE_NEGATIVE":
            return "GENUINE_CREDIT"
        reason = (sub_reason or "").upper()
        if reason == "DEBIT":
            return "DEBIT"
        if reason == "WRONG_AMOUNT":
            return "GENUINE_CREDIT"
        return "SPAM_OR_PROMO"

    def upsert_report(
        self,
        *,
        fingerprint: str,
        install_id: str,
        report_type: str,
        sub_reason: str,
        source: str,
        source_identifier: str,
        app_name: str,
        message_text: str,
        detected_amount_paise: int,
        expected_amount_paise: int,
        expected_sender: str,
        model_version: str,
    ) -> Dict[str, Any]:
        now = int(time.time() * 1000)
        suggested_intent = self.suggest_intent(report_type, sub_reason)
        expected_amt_str = (
            f"{expected_amount_paise / 100:.2f}".rstrip("0").rstrip(".")
            if expected_amount_paise > 0
            else ""
        )

        with self._connect() as conn:
            existing = conn.execute(
                "SELECT * FROM feedback_reports WHERE fingerprint = ?", (fingerprint,)
            ).fetchone()

            if existing is not None:
                installs = set(json.loads(existing["unique_installs_json"] or "[]"))
                if install_id:
                    installs.add(install_id)
                new_count = int(existing["occurrence_count"]) + 1
                conn.execute(
                    """
                    UPDATE feedback_reports
                    SET occurrence_count = ?,
                        unique_installs_json = ?,
                        updated_at = ?
                    WHERE id = ?
                    """,
                    (new_count, json.dumps(sorted(installs)), now, existing["id"]),
                )
                conn.commit()
                return {
                    "id": existing["id"],
                    "deduplicated": True,
                    "occurrence_count": new_count,
                    "status": existing["status"],
                }

            installs_json = json.dumps([install_id] if install_id else [])
            cur = conn.execute(
                """
                INSERT INTO feedback_reports (
                    fingerprint, report_type, sub_reason, source, source_identifier,
                    app_name, message_text, detected_amount_paise, expected_amount_paise,
                    expected_sender, model_version, occurrence_count, unique_installs_json,
                    status, target_intent, target_amount_str, target_sender_str,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, 'PENDING', ?, ?, ?, ?, ?)
                """,
                (
                    fingerprint,
                    report_type,
                    sub_reason,
                    source,
                    source_identifier,
                    app_name,
                    message_text,
                    detected_amount_paise,
                    expected_amount_paise,
                    expected_sender,
                    model_version,
                    installs_json,
                    suggested_intent,
                    expected_amt_str,
                    expected_sender,
                    now,
                    now,
                ),
            )
            conn.commit()
            return {
                "id": cur.lastrowid,
                "deduplicated": False,
                "occurrence_count": 1,
                "status": "PENDING",
            }

    def list_reports(self, status: Optional[str] = None, limit: int = 100) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            if status:
                rows = conn.execute(
                    "SELECT * FROM feedback_reports WHERE status = ? ORDER BY occurrence_count DESC, updated_at DESC LIMIT ?",
                    (status.upper(), limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM feedback_reports ORDER BY CASE status WHEN 'PENDING' THEN 0 WHEN 'APPROVED' THEN 1 ELSE 2 END, occurrence_count DESC, updated_at DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            return [dict(r) for r in rows]

    def approve_report(
        self,
        report_id: int,
        target_intent: str,
        target_amount_str: str = "",
        target_sender_str: str = "",
    ) -> Optional[Dict[str, Any]]:
        now = int(time.time() * 1000)
        with self._connect() as conn:
            row = conn.execute("SELECT * FROM feedback_reports WHERE id = ?", (report_id,)).fetchone()
            if row is None:
                return None
            conn.execute(
                """
                UPDATE feedback_reports
                SET status = 'APPROVED',
                    target_intent = ?,
                    target_amount_str = ?,
                    target_sender_str = ?,
                    updated_at = ?
                WHERE id = ?
                """,
                (target_intent, target_amount_str.strip(), target_sender_str.strip(), now, report_id),
            )
            conn.commit()
            updated = conn.execute("SELECT * FROM feedback_reports WHERE id = ?", (report_id,)).fetchone()
            return dict(updated) if updated else None

    def reject_report(self, report_id: int) -> bool:
        now = int(time.time() * 1000)
        with self._connect() as conn:
            cur = conn.execute(
                "UPDATE feedback_reports SET status = 'REJECTED', updated_at = ? WHERE id = ?",
                (now, report_id),
            )
            conn.commit()
            return cur.rowcount > 0

    def get_approved_reports(self) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM feedback_reports WHERE status IN ('APPROVED', 'TRAINED_AND_PUBLISHED') ORDER BY id ASC"
            ).fetchall()
            return [dict(r) for r in rows]

    def mark_approved_as_published(self) -> int:
        now = int(time.time() * 1000)
        with self._connect() as conn:
            cur = conn.execute(
                "UPDATE feedback_reports SET status = 'TRAINED_AND_PUBLISHED', updated_at = ? WHERE status = 'APPROVED'",
                (now,),
            )
            conn.commit()
            return cur.rowcount

    def create_pipeline_run(self, target_version: str, approved_count: int) -> int:
        now = int(time.time() * 1000)
        with self._connect() as conn:
            cur = conn.execute(
                """
                INSERT INTO pipeline_runs (target_version, status, approved_report_count, started_at)
                VALUES (?, 'RUNNING', ?, ?)
                """,
                (target_version, approved_count, now),
            )
            conn.commit()
            return int(cur.lastrowid)

    def finish_pipeline_run(
        self, run_id: int, status: str, metrics: Optional[Dict[str, Any]] = None, error_message: str = ""
    ) -> None:
        now = int(time.time() * 1000)
        with self._connect() as conn:
            conn.execute(
                """
                UPDATE pipeline_runs
                SET status = ?, metrics_json = ?, error_message = ?, finished_at = ?
                WHERE id = ?
                """,
                (status, json.dumps(metrics or {}), error_message[:1000], now, run_id),
            )
            conn.commit()

    def list_pipeline_runs(self, limit: int = 20) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM pipeline_runs ORDER BY id DESC LIMIT ?", (limit,)
            ).fetchall()
            return [dict(r) for r in rows]
