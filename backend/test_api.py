"""End-to-end API tests for PaySpeak Feedback & OTA Model Server."""

from __future__ import annotations

import hashlib
import json
import os
import sys
import zipfile
from pathlib import Path

from fastapi.testclient import TestClient

BACKEND_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(BACKEND_DIR))


def test_feedback_scrubber_dedup_approve_and_publish_gate(tmp_path: Path):
    os.environ["PAYSPEAK_DATA_DIR"] = str(tmp_path / "data")
    os.environ["PAYSPEAK_RELEASES_DIR"] = str(tmp_path / "releases")
    os.environ["PAYSPEAK_ADMIN_KEY"] = "test-secret-key"

    # Re-import cleanly with temp paths
    import importlib
    import app as server_module

    importlib.reload(server_module)
    client = TestClient(server_module.app)

    # 1. Submit false-positive Paytm summary report with PII inside
    payload = {
        "install_id": "inst-001",
        "report_type": "FALSE_POSITIVE",
        "sub_reason": "NOT_A_PAYMENT",
        "source": "NOTIFICATION",
        "source_identifier": "net.one97.paytm",
        "app_name": "PAYTM_BUSINESS",
        "message_text": "Paytm for Business: Today's total collection is ₹12,500 across 24 payments in A/c X4331 (Ref 123456789012)",
        "detected_amount_paise": 1250000,
        "model_version": "v4",
    }
    r1 = client.post("/api/v1/feedback", json=payload)
    assert r1.status_code == 200
    body1 = r1.json()
    assert body1["ok"] is True
    assert body1["deduplicated"] is False
    report_id = body1["id"]

    # 2. Same template with different amount deduplicates cleanly
    payload2 = {**payload, "install_id": "inst-002", "message_text": "Paytm for Business: Today's total collection is ₹8,900 across 12 payments in A/c X9999 (Ref 987654321098)"}
    r2 = client.post("/api/v1/feedback", json=payload2)
    assert r2.status_code == 200
    assert r2.json()["deduplicated"] is True
    assert r2.json()["occurrence_count"] == 2

    # 3. Admin auth enforced
    assert client.get("/admin/reports").status_code == 401
    headers = {"X-Admin-Key": "test-secret-key"}
    reports = client.get("/admin/reports", headers=headers).json()["reports"]
    assert len(reports) == 1
    assert "X4331" not in reports[0]["message_text"]
    assert "123456789012" not in reports[0]["message_text"]
    assert "XX0000" in reports[0]["message_text"]

    # 4. Approve report for training
    appr = client.post(
        f"/admin/reports/{report_id}/approve",
        headers=headers,
        json={"target_intent": "SPAM_OR_PROMO"},
    )
    assert appr.status_code == 200
    assert appr.json()["report"]["status"] == "APPROVED"

    # 5. Failing staged release cannot be published
    bad_dir = server_module.STAGED_DIR / "v5"
    bad_dir.mkdir(parents=True, exist_ok=True)
    bad_zip = bad_dir / "ner_payment_intent_v1.zip"
    with zipfile.ZipFile(bad_zip, "w") as zf:
        zf.writestr("labels.json", "{}")
    (bad_dir / "eval_report.json").write_text(
        json.dumps({"version": "v5", "quality_gate_passed": False, "false_positives": 3}),
        encoding="utf-8",
    )
    assert client.post("/admin/releases/v5/publish", headers=headers).status_code == 409

    # 6. Passing staged release publishes atomically and serves HTTP Range downloads
    (bad_dir / "eval_report.json").write_text(
        json.dumps({"version": "v5", "quality_gate_passed": True, "false_positives": 0}),
        encoding="utf-8",
    )
    pub = client.post("/admin/releases/v5/publish", headers=headers)
    assert pub.status_code == 200
    expected_sha = hashlib.sha256(bad_zip.read_bytes()).hexdigest()
    assert pub.json()["sha256"] == expected_sha

    manifest = client.get("/models/manifest.json").json()
    art = manifest["artifacts"]["ner_payment_intent_v1"]
    assert art["version"] == "v5"
    assert art["sha256"] == expected_sha

    # Verify HTTP Range partial resume works for Pause/Resume downloader
    dl_partial = client.get(art["url"], headers={"Range": "bytes=0-15"})
    assert dl_partial.status_code == 206
    assert len(dl_partial.content) == 16

    # Verify voice pack OTA endpoint serves with HTTP Range resume support
    voice_dir = server_module.LIVE_DIR / "voices" / "voice_mr_in_v1" / "v1"
    voice_dir.mkdir(parents=True, exist_ok=True)
    voice_zip = voice_dir / "voice_mr_in_v1.zip"
    voice_zip.write_bytes(b"PK\x03\x04" + b"A" * 64)
    v_res = client.get("/models/voices/voice_mr_in_v1/v1/voice_mr_in_v1.zip", headers={"Range": "bytes=0-19"})
    assert v_res.status_code == 206
    assert len(v_res.content) == 20
