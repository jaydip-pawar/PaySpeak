"""PaySpeak self-hosted FastAPI backend: Feedback Ingestion + OTA Model CDN + 1-Click Admin Review."""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
from pathlib import Path
from typing import Any, Dict, List, Optional

from fastapi import Depends, FastAPI, Header, HTTPException, Query
from fastapi.responses import FileResponse, HTMLResponse
from pydantic import BaseModel, Field

from db import FeedbackDB
from scrubber import scrub_source_identifier, scrub_text, structural_fingerprint

BACKEND_DIR = Path(__file__).resolve().parent
PROJECT_ROOT = BACKEND_DIR.parent
DATA_DIR = Path(os.environ.get("PAYSPEAK_DATA_DIR", str(BACKEND_DIR / "data")))
RELEASES_DIR = Path(os.environ.get("PAYSPEAK_RELEASES_DIR", str(BACKEND_DIR / "releases")))
LIVE_DIR = RELEASES_DIR / "live"
STAGED_DIR = RELEASES_DIR / "staged"
ADMIN_API_KEY = os.environ.get("PAYSPEAK_ADMIN_KEY", "payspeak-dev-admin-key")
PUBLIC_MODEL_BASE_URL = os.environ.get("PAYSPEAK_PUBLIC_MODEL_BASE_URL", "").strip().rstrip("/")
ML_PIPELINE_SCRIPT = PROJECT_ROOT / "ml" / "payment_ner" / "feedback_pipeline.py"
ML_VENV_PYTHON = PROJECT_ROOT / "ml" / "payment_ner" / ".venv" / "bin" / "python"

VALID_INTENTS = {"GENUINE_CREDIT", "DEBIT", "COLLECT_REQUEST", "OTP_OR_INFO", "SPAM_OR_PROMO"}
VERSION_RE = re.compile(r"^v\d+$")
ARTIFACT_ID_RE = re.compile(r"^[a-z0-9_]+$")

LIVE_DIR.mkdir(parents=True, exist_ok=True)
STAGED_DIR.mkdir(parents=True, exist_ok=True)

db = FeedbackDB(DATA_DIR / "payspeak_feedback.db")
app = FastAPI(title="PaySpeak OTA & Feedback Server", version="1.0.0")


class FeedbackPayload(BaseModel):
    install_id: str = Field(default="", max_length=64)
    app_version: str = Field(default="1.0", max_length=32)
    app_version_code: int = Field(default=1)
    report_type: str = Field(..., pattern="^(FALSE_POSITIVE|FALSE_NEGATIVE)$")
    sub_reason: str = Field(default="NOT_A_PAYMENT", max_length=64)
    source: str = Field(default="SMS", max_length=32)
    source_identifier: str = Field(default="", max_length=100)
    app_name: str = Field(default="UNKNOWN", max_length=64)
    message_text: str = Field(..., min_length=3, max_length=1000)
    detected_amount_paise: int = Field(default=0, ge=0)
    expected_amount_paise: int = Field(default=0, ge=0)
    expected_sender: str = Field(default="", max_length=80)
    model_version: str = Field(default="unknown", max_length=32)
    client_timestamp_ms: int = Field(default=0)


class ApproveReportRequest(BaseModel):
    target_intent: str
    target_amount_str: str = ""
    target_sender_str: str = ""


def require_admin(x_admin_key: Optional[str] = Header(default=None), key: Optional[str] = Query(default=None)):
    provided = x_admin_key or key
    if provided != ADMIN_API_KEY:
        raise HTTPException(status_code=401, detail="Invalid admin key")


def compute_sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def load_live_manifest() -> Dict[str, Any]:
    manifest_file = LIVE_DIR / "manifest.json"
    if manifest_file.is_file():
        return json.loads(manifest_file.read_text(encoding="utf-8"))
    return {"schemaVersion": 1, "updatedAt": 0, "artifacts": {}}


def next_model_version() -> str:
    versions: List[int] = [4]
    live_manifest = load_live_manifest()
    ner_entry = live_manifest.get("artifacts", {}).get("ner_payment_intent_v1")
    if ner_entry and VERSION_RE.match(str(ner_entry.get("version", ""))):
        versions.append(int(ner_entry["version"][1:]))
    for folder in list(STAGED_DIR.glob("v*")) + list(LIVE_DIR.glob("v*")):
        if folder.is_dir() and VERSION_RE.match(folder.name):
            versions.append(int(folder.name[1:]))
    return f"v{max(versions) + 1}"


@app.get("/health")
def health() -> Dict[str, Any]:
    manifest = load_live_manifest()
    ner = manifest.get("artifacts", {}).get("ner_payment_intent_v1", {})
    return {
        "status": "ok",
        "active_ner_version": ner.get("version", "none"),
        "pending_reports": len(db.list_reports(status="PENDING")),
    }


@app.post("/api/v1/feedback")
def submit_feedback(payload: FeedbackPayload) -> Dict[str, Any]:
    cleaned_text = scrub_text(payload.message_text)
    if not cleaned_text:
        raise HTTPException(status_code=400, detail="Empty message after scrubbing")

    cleaned_source_id = scrub_source_identifier(payload.source_identifier)
    fp = structural_fingerprint(payload.report_type, payload.source, cleaned_text)

    res = db.upsert_report(
        fingerprint=fp,
        install_id=payload.install_id,
        report_type=payload.report_type,
        sub_reason=payload.sub_reason,
        source=payload.source,
        source_identifier=cleaned_source_id,
        app_name=payload.app_name,
        message_text=cleaned_text,
        detected_amount_paise=payload.detected_amount_paise,
        expected_amount_paise=payload.expected_amount_paise,
        expected_sender=payload.expected_sender.strip()[:60],
        model_version=payload.model_version,
    )
    return {"ok": True, **res}


@app.get("/models/manifest.json")
def get_manifest() -> Dict[str, Any]:
    manifest = load_live_manifest()
    if not manifest.get("artifacts"):
        raise HTTPException(status_code=404, detail="No live OTA model published yet")
    if PUBLIC_MODEL_BASE_URL:
        rewritten = json.loads(json.dumps(manifest))
        for entry in rewritten.get("artifacts", {}).values():
            url = str(entry.get("url", ""))
            if url.startswith("/models/"):
                entry["url"] = f"{PUBLIC_MODEL_BASE_URL}/{url.removeprefix('/models/')}"
        return rewritten
    return manifest


@app.get("/models/voices/{artifact_id}/{version}/{filename}")
def download_voice_pack(artifact_id: str, version: str, filename: str):
    if (
        not ARTIFACT_ID_RE.match(artifact_id)
        or not VERSION_RE.match(version)
        or "/" in filename
        or "\\" in filename
        or ".." in filename
    ):
        raise HTTPException(status_code=400, detail="Invalid voice pack path")
    file_path = LIVE_DIR / "voices" / artifact_id / version / filename
    if not file_path.is_file():
        raise HTTPException(status_code=404, detail="Voice pack not found")
    return FileResponse(
        path=file_path,
        media_type="application/octet-stream",
        filename=filename,
    )


@app.get("/models/{version}/{filename}")
def download_model_file(version: str, filename: str):
    if not VERSION_RE.match(version) or "/" in filename or "\\" in filename or ".." in filename:
        raise HTTPException(status_code=400, detail="Invalid artifact path")
    file_path = LIVE_DIR / version / filename
    if not file_path.is_file():
        raise HTTPException(status_code=404, detail="Model artifact not found")
    return FileResponse(
        path=file_path,
        media_type="application/octet-stream",
        filename=filename,
    )


@app.get("/admin/reports", dependencies=[Depends(require_admin)])
def list_admin_reports(status: Optional[str] = Query(default=None)):
    return {"reports": db.list_reports(status=status)}


@app.post("/admin/reports/{report_id}/approve", dependencies=[Depends(require_admin)])
def approve_admin_report(report_id: int, body: ApproveReportRequest):
    intent = body.target_intent.upper().strip()
    if intent not in VALID_INTENTS:
        raise HTTPException(status_code=400, detail=f"target_intent must be one of {sorted(VALID_INTENTS)}")
    updated = db.approve_report(
        report_id=report_id,
        target_intent=intent,
        target_amount_str=body.target_amount_str,
        target_sender_str=body.target_sender_str,
    )
    if updated is None:
        raise HTTPException(status_code=404, detail="Report not found")
    return {"ok": True, "report": updated}


@app.post("/admin/reports/{report_id}/reject", dependencies=[Depends(require_admin)])
def reject_admin_report(report_id: int):
    if not db.reject_report(report_id):
        raise HTTPException(status_code=404, detail="Report not found")
    return {"ok": True}


@app.get("/admin/releases", dependencies=[Depends(require_admin)])
def list_releases() -> Dict[str, Any]:
    live_manifest = load_live_manifest()
    staged_list: List[Dict[str, Any]] = []
    for folder in sorted(STAGED_DIR.glob("v*"), reverse=True):
        eval_file = folder / "eval_report.json"
        if eval_file.is_file():
            staged_list.append(json.loads(eval_file.read_text(encoding="utf-8")))
    return {
        "live": live_manifest,
        "staged": staged_list,
        "runs": db.list_pipeline_runs(limit=10),
    }


def _run_pipeline_bg(run_id: int, target_version: str) -> None:
    python_bin = str(ML_VENV_PYTHON) if ML_VENV_PYTHON.is_file() else sys.executable
    staged_target = STAGED_DIR / target_version
    cmd = [
        python_bin,
        str(ML_PIPELINE_SCRIPT),
        "--db-path",
        str(db.db_path),
        "--version",
        target_version,
        "--stage-dir",
        str(staged_target),
    ]
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, check=False)
        eval_file = staged_target / "eval_report.json"
        if proc.returncode == 0 and eval_file.is_file():
            metrics = json.loads(eval_file.read_text(encoding="utf-8"))
            status = "STAGED_READY" if metrics.get("quality_gate_passed") else "QUALITY_GATE_FAILED"
            db.finish_pipeline_run(run_id, status=status, metrics=metrics)
        else:
            err = (proc.stderr or proc.stdout or "Pipeline exited with non-zero status")[-1000:]
            db.finish_pipeline_run(run_id, status="FAILED", error_message=err)
    except Exception as exc:
        db.finish_pipeline_run(run_id, status="FAILED", error_message=str(exc))


@app.post("/admin/pipeline/run", dependencies=[Depends(require_admin)])
def trigger_pipeline():
    if not ML_PIPELINE_SCRIPT.is_file():
        raise HTTPException(status_code=500, detail="ML feedback_pipeline.py not found")
    approved = db.get_approved_reports()
    target_version = next_model_version()
    run_id = db.create_pipeline_run(target_version, len(approved))
    thread = threading.Thread(target=_run_pipeline_bg, args=(run_id, target_version), daemon=True)
    thread.start()
    return {
        "ok": True,
        "run_id": run_id,
        "target_version": target_version,
        "approved_reports_included": len(approved),
    }


@app.post("/admin/releases/{version}/publish", dependencies=[Depends(require_admin)])
def publish_staged_release(version: str):
    """1-click approval gate: promotes a staged passing model into live OTA manifest.json."""
    if not VERSION_RE.match(version):
        raise HTTPException(status_code=400, detail="Invalid version format")
    staged_dir = STAGED_DIR / version
    eval_file = staged_dir / "eval_report.json"
    zip_file = staged_dir / "ner_payment_intent_v1.zip"
    if not eval_file.is_file() or not zip_file.is_file():
        raise HTTPException(status_code=404, detail=f"Staged release {version} not found")

    eval_data = json.loads(eval_file.read_text(encoding="utf-8"))
    if not eval_data.get("quality_gate_passed", False):
        raise HTTPException(
            status_code=409,
            detail="Refusing to publish: staged release did not pass quality gate",
        )

    actual_sha = compute_sha256(zip_file)
    live_ver_dir = LIVE_DIR / version
    live_ver_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy2(zip_file, live_ver_dir / zip_file.name)
    shutil.copy2(eval_file, live_ver_dir / eval_file.name)

    manifest = load_live_manifest()
    manifest["schemaVersion"] = 1
    manifest["updatedAt"] = int(time.time() * 1000)
    manifest.setdefault("artifacts", {})["ner_payment_intent_v1"] = {
        "version": version,
        "minAppVersionCode": 1,
        "url": f"/models/{version}/{zip_file.name}",
        "sha256": actual_sha,
        "sizeBytes": zip_file.stat().st_size,
    }

    tmp_manifest = LIVE_DIR / "manifest.json.tmp"
    tmp_manifest.write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    tmp_manifest.replace(LIVE_DIR / "manifest.json")

    published_reports = db.mark_approved_as_published()
    return {
        "ok": True,
        "published_version": version,
        "sha256": actual_sha,
        "reports_marked_published": published_reports,
    }


@app.get("/admin", response_class=HTMLResponse)
def admin_ui():
    """Lightweight built-in review UI for 1-click report approval, retraining, and OTA publish."""
    return """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><title>PaySpeak ML &amp; OTA Review Console</title>
<style>
body{font-family:system-ui,sans-serif;max-width:980px;margin:24px auto;padding:0 16px;color:#191c1e;background:#f7f9fb}
.card{background:#fff;border:1px solid #d8dde3;border-radius:12px;padding:16px;margin-bottom:14px}
button{padding:7px 14px;border-radius:8px;border:none;cursor:pointer;font-weight:600}
.primary{background:#006c49;color:#fff}.danger{background:#ba1a1a;color:#fff}.muted{background:#e6e8ea;color:#191c1e}
pre{background:#f2f4f6;padding:10px;border-radius:8px;white-space:pre-wrap;font-size:13px}
input,select{padding:6px 8px;border:1px solid #c6c6cd;border-radius:6px;margin-right:6px}
.row{display:flex;gap:8px;align-items:center;flex-wrap:wrap;margin-top:8px}
.badge{display:inline-block;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:700;background:#e6f7f0;color:#006c49}
</style></head><body>
<h2>PaySpeak Feedback &amp; OTA Model Console</h2>
<div class="card">
  <div class="row">
    <label>Admin Key: <input id="key" type="password" value="payspeak-dev-admin-key"></label>
    <button class="muted" onclick="refreshAll()">Refresh</button>
    <button class="primary" onclick="runPipeline()">Train New Candidate Model</button>
  </div>
  <div id="status" style="margin-top:10px;font-size:13px;color:#45464d"></div>
</div>
<h3>Staged &amp; Live OTA Releases</h3>
<div id="releases"></div>
<h3>User Feedback Reports</h3>
<div id="reports"></div>
<script>
const H = () => ({'Content-Type':'application/json','X-Admin-Key':document.getElementById('key').value});
async function refreshAll(){
  const [repRes, relRes] = await Promise.all([
    fetch('/admin/reports',{headers:H()}), fetch('/admin/releases',{headers:H()})
  ]);
  if(!repRes.ok){document.getElementById('status').innerText='Auth failed';return;}
  const rep = await repRes.json(), rel = await relRes.json();
  const liveVer = rel.live?.artifacts?.ner_payment_intent_v1?.version || 'none';
  document.getElementById('status').innerText = 'Live OTA Model: ' + liveVer + ' | Total reports: ' + rep.reports.length;
  document.getElementById('releases').innerHTML = (rel.staged||[]).map(s => `
    <div class="card">
      <strong>${s.version}</strong> <span class="badge">${s.quality_gate_passed?'GATE PASSED':'GATE FAILED'}</span>
      <div style="font-size:13px;margin-top:6px">Val Acc: ${s.val_accuracy_pct}% | FP: ${s.false_positives} | Hard Benchmark: ${s.hard_passed}/${s.hard_total} | Size: ${s.int8_size_kb} KB</div>
      ${s.quality_gate_passed?`<div class="row"><button class="primary" onclick="publish('${s.version}')">Publish ${s.version} OTA</button></div>`:''}
    </div>`).join('') || '<div class="card">No staged releases yet.</div>';
  document.getElementById('reports').innerHTML = (rep.reports||[]).map(r => `
    <div class="card">
      <div><strong>#${r.id}</strong> <span class="badge">${r.status}</span> <strong>${r.report_type}</strong> (${r.sub_reason}) · ${r.source} · ${r.app_name} · Seen ${r.occurrence_count}x</div>
      <pre>${r.message_text.replace(/</g,'&lt;')}</pre>
      <div class="row">
        <select id="intent_${r.id}">
          ${['GENUINE_CREDIT','DEBIT','COLLECT_REQUEST','OTP_OR_INFO','SPAM_OR_PROMO'].map(i=>`<option value="${i}" ${r.target_intent===i?'selected':''}>${i}</option>`).join('')}
        </select>
        <input id="amt_${r.id}" placeholder="Amount (e.g. 500)" value="${r.target_amount_str||''}">
        <input id="snd_${r.id}" placeholder="Sender (optional)" value="${r.target_sender_str||''}">
        <button class="primary" onclick="approve(${r.id})">Approve for Training</button>
        <button class="danger" onclick="reject(${r.id})">Reject</button>
      </div>
    </div>`).join('') || '<div class="card">No reports submitted yet.</div>';
}
async function approve(id){
  await fetch('/admin/reports/'+id+'/approve',{method:'POST',headers:H(),body:JSON.stringify({
    target_intent:document.getElementById('intent_'+id).value,
    target_amount_str:document.getElementById('amt_'+id).value,
    target_sender_str:document.getElementById('snd_'+id).value
  })}); refreshAll();
}
async function reject(id){ await fetch('/admin/reports/'+id+'/reject',{method:'POST',headers:H()}); refreshAll(); }
async function runPipeline(){ const r=await fetch('/admin/pipeline/run',{method:'POST',headers:H()}); const j=await r.json(); alert('Training started for '+j.target_version); refreshAll(); }
async function publish(v){ const r=await fetch('/admin/releases/'+v+'/publish',{method:'POST',headers:H()}); const j=await r.json(); alert('Published '+j.published_version+' OTA!'); refreshAll(); }
refreshAll();
</script></body></html>"""
