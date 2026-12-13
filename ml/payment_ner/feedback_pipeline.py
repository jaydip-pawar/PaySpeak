#!/usr/bin/env python3
"""Automated Active-Learning Pipeline: Approved User Reports -> Synthetic Expansion -> ONNX Retrain -> Staged Release.

How it works:
1. Reads APPROVED / PUBLISHED user feedback reports from PaySpeak's SQLite DB (`backend/data/payspeak_feedback.db`).
2. Parameterizes each real reported SMS/notification into a reusable structural template
   (`{AMT}`, `{BAL}`, `{ACCT}`, `{DATE}`, `{TIME}`, `{UTR}`, `{VPA}`, `{SENDER}`).
3. Generates hundreds of realistic synthetic variations per reported failure with exact BIO spans
   and intent labels, merging them with the base Indian bank/UPI corpus.
4. Permanently adds every approved real report to `hard_test.jsonl` so future models NEVER regress on it.
5. Trains & quantizes the upgraded 4-layer Multi-Scale DilatedConv INT8 ONNX model and enforces
   strict quality gates (`hard_passed == hard_total`, `false_positives == 0`, `val_accuracy >= 99.5%`).
6. Stages the release in `backend/releases/staged/<version>/` (or optionally publishes straight to live
   when `--publish-live` is passed for initial bootstrap).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import random
import re
import shutil
import sqlite3
import subprocess
import sys
import time
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

SCRIPT_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPT_DIR))

import generate_dataset as gd

INTENT_TO_ID = {
    "GENUINE_CREDIT": 0,
    "DEBIT": 1,
    "COLLECT_REQUEST": 2,
    "OTP_OR_INFO": 3,
    "SPAM_OR_PROMO": 4,
}

BALANCE_AMT_RE = re.compile(
    r"(?i)((?:avl\.?\s*bal(?:ance)?|avail(?:able)?\.?\s*bal(?:ance)?|new\s*bal|closing\s*bal|bal(?:ance)?)\s*[:=\-]?\s*(?:rs\.?|inr|₹)?\s*)([0-9][0-9,]*(?:\.[0-9]{1,2})?)"
)
CURRENCY_AMT_RE = re.compile(r"(?i)(₹\s*|rs\.?\s*|inr\.?\s*)([0-9][0-9,]*(?:\.[0-9]{1,2})?)")
ACCOUNT_RE = re.compile(r"(?i)\b[xX*]{1,6}\d{3,6}\b")
DATE_RE = re.compile(r"\b\d{1,2}[-/][A-Za-z0-9]{2,3}[-/]\d{2,4}\b")
TIME_RE = re.compile(r"\b\d{2}:\d{2}:\d{2}\b")
UTR_RE = re.compile(r"\b\d{8,18}\b")
VPA_RE = re.compile(r"\b[A-Za-z0-9._-]{2,}@[A-Za-z0-9]{2,20}\b")


def extract_template(
    message_text: str,
    target_intent: str,
    target_amount_str: str = "",
    target_sender_str: str = "",
) -> str:
    """Converts a real reported message into a parameterized template while preserving exact phrasing."""
    tmpl = message_text.strip()

    # 1. Replace confirmed sender first so name tokens aren't mangled
    if target_sender_str and target_sender_str in tmpl:
        tmpl = tmpl.replace(target_sender_str, "{SENDER}", 1)

    # 2. Replace balance amounts BEFORE generic currency amounts so AvlBal stays distinct from txn {AMT}
    tmpl = BALANCE_AMT_RE.sub(r"\g<1>{BAL}", tmpl)

    # 3. Replace transaction amount (prefer explicit target_amount_str if present)
    amt_replaced = False
    if target_amount_str and target_amount_str in tmpl:
        tmpl = tmpl.replace(target_amount_str, "{AMT}", 1)
        amt_replaced = True
    if not amt_replaced:
        def _repl_first_amt(match: re.Match[str]) -> str:
            nonlocal amt_replaced
            if not amt_replaced:
                amt_replaced = True
                return f"{match.group(1)}{{AMT}}"
            return f"{match.group(1)}{{OTHER_AMT}}"

        tmpl = CURRENCY_AMT_RE.sub(_repl_first_amt, tmpl)

    # 4. Replace VPAs, dates, times, accounts, long UTRs
    tmpl = VPA_RE.sub("{VPA}", tmpl)
    tmpl = DATE_RE.sub("{DATE}", tmpl)
    tmpl = TIME_RE.sub("{TIME}", tmpl)
    tmpl = ACCOUNT_RE.sub("{ACCT}", tmpl)
    tmpl = UTR_RE.sub("{UTR}", tmpl)
    return tmpl


def instantiate_template(
    tmpl: str,
    intent_id: int,
    rng: random.Random,
) -> Dict[str, Any]:
    """Generates one synthetic training example with exact BIO character spans."""
    amt = gd._rand_amount(rng, small_bias=(rng.random() < 0.25))
    other_amt = gd._rand_amount(rng)
    bal = gd._rand_balance(rng)
    sender = gd._rand_name(rng)
    vpa = gd._rand_vpa(rng, sender)
    acct = f"{rng.choice(['XX', 'X', '*'])}{rng.randint(1000, 9999)}"
    dt = rng.choice(gd.DATES)
    tm = rng.choice(gd.TIMES)
    utr = gd._rand_utr(rng)

    replacements = {
        "{AMT}": amt,
        "{OTHER_AMT}": other_amt,
        "{BAL}": bal,
        "{SENDER}": sender,
        "{VPA}": vpa,
        "{ACCT}": acct,
        "{DATE}": dt,
        "{TIME}": tm,
        "{UTR}": utr,
    }

    text = tmpl
    # Track exact span locations when filling placeholders in sequence
    spans: List[Dict[str, Any]] = []
    token_re = re.compile(r"\{(?:AMT|OTHER_AMT|BAL|SENDER|VPA|ACCT|DATE|TIME|UTR)\}")

    out_parts: List[str] = []
    cursor = 0
    pos = 0
    for m in token_re.finditer(text):
        lit = text[pos : m.start()]
        out_parts.append(lit)
        cursor += len(lit)
        placeholder = m.group(0)
        val = replacements[placeholder]
        start_idx = cursor
        out_parts.append(val)
        cursor += len(val)
        if intent_id in (0, 1):
            if placeholder == "{AMT}":
                spans.append({"start": start_idx, "end": cursor, "label": "AMOUNT"})
            elif placeholder == "{SENDER}":
                spans.append({"start": start_idx, "end": cursor, "label": "SENDER"})
            elif placeholder == "{VPA}" and "{SENDER}" not in text:
                spans.append({"start": start_idx, "end": cursor, "label": "SENDER"})
            elif placeholder == "{UTR}":
                spans.append({"start": start_idx, "end": cursor, "label": "UTR"})
        pos = m.end()
    out_parts.append(text[pos:])
    final_text = "".join(out_parts)

    return {"text": final_text, "intent": intent_id, "spans": spans}


def load_approved_reports(
    db_path: Optional[Path],
    cloudflare_url: Optional[str] = None,
    cloudflare_admin_key: Optional[str] = None,
) -> List[Dict[str, Any]]:
    if cloudflare_url:
        import urllib.request

        endpoint = f"{cloudflare_url.rstrip('/')}/admin/reports/export"
        req = urllib.request.Request(
            endpoint,
            headers={
                "X-Admin-Key": cloudflare_admin_key or "",
                "User-Agent": "PaySpeak-Pipeline/1.0",
            },
        )
        with urllib.request.urlopen(req, timeout=30) as resp:
            data = json.loads(resp.read().decode("utf-8"))
            return list(data.get("reports", []))
    if db_path is None or not db_path.is_file():
        return []
    conn = sqlite3.connect(str(db_path))
    conn.row_factory = sqlite3.Row
    try:
        rows = conn.execute(
            "SELECT * FROM feedback_reports WHERE status IN ('APPROVED', 'TRAINED_AND_PUBLISHED') ORDER BY id ASC"
        ).fetchall()
        return [dict(r) for r in rows]
    finally:
        conn.close()


def expand_feedback_reports(
    reports: List[Dict[str, Any]],
    train_variants_per_report: int = 400,
    val_variants_per_report: int = 50,
    seed: int = 101,
) -> Tuple[List[Dict[str, Any]], List[Dict[str, Any]], List[Dict[str, Any]]]:
    rng = random.Random(seed)
    extra_train: List[Dict[str, Any]] = []
    extra_val: List[Dict[str, Any]] = []
    extra_hard: List[Dict[str, Any]] = []

    for rep in reports:
        intent_name = str(rep.get("target_intent", "")).upper().strip()
        if intent_name not in INTENT_TO_ID:
            continue
        intent_id = INTENT_TO_ID[intent_name]
        raw_text = str(rep.get("message_text", "")).strip()
        if not raw_text:
            continue

        amt_str = str(rep.get("target_amount_str", "")).strip()
        snd_str = str(rep.get("target_sender_str", "")).strip()
        tmpl = extract_template(raw_text, intent_name, amt_str, snd_str)

        for _ in range(train_variants_per_report):
            extra_train.append(instantiate_template(tmpl, intent_id, rng))
        for _ in range(val_variants_per_report):
            extra_val.append(instantiate_template(tmpl, intent_id, rng))

        hard_entry: Dict[str, Any] = {"text": raw_text, "intent": intent_id}
        if intent_id in (0, 1) and amt_str:
            cleaned = re.sub(r"[,\s]", "", amt_str)
            try:
                paise = round(float(cleaned) * 100)
                if paise > 0:
                    hard_entry["expected_amount"] = paise
            except ValueError:
                pass
        if intent_id in (0, 1) and snd_str:
            hard_entry["expected_sender"] = snd_str
        extra_hard.append(hard_entry)

    return extra_train, extra_val, extra_hard


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def publish_to_live(stage_dir: Path, live_dir: Path, version: str) -> None:
    eval_file = stage_dir / "eval_report.json"
    zip_file = stage_dir / "ner_payment_intent_v1.zip"
    eval_data = json.loads(eval_file.read_text(encoding="utf-8"))
    if not eval_data.get("quality_gate_passed", False):
        raise RuntimeError(f"Quality gate failed for {version}; refusing to publish to live!")

    live_ver_dir = live_dir / version
    live_ver_dir.mkdir(parents=True, exist_ok=True)
    shutil.copy2(zip_file, live_ver_dir / zip_file.name)
    shutil.copy2(eval_file, live_ver_dir / eval_file.name)

    manifest_path = live_dir / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8")) if manifest_path.is_file() else {
        "schemaVersion": 1,
        "updatedAt": 0,
        "artifacts": {},
    }
    manifest["schemaVersion"] = 1
    manifest["updatedAt"] = int(time.time() * 1000)
    manifest["artifacts"]["ner_payment_intent_v1"] = {
        "version": version,
        "minAppVersionCode": 1,
        "url": f"/models/{version}/{zip_file.name}",
        "sha256": sha256_file(zip_file),
        "sizeBytes": zip_file.stat().st_size,
    }
    tmp = live_dir / "manifest.json.tmp"
    tmp.write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    tmp.replace(manifest_path)
    print(f"Published {version} to live OTA manifest: {manifest_path}")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--db-path", type=Path, default=None)
    parser.add_argument("--cloudflare-url", type=str, default=None)
    parser.add_argument("--cloudflare-admin-key", type=str, default=None)
    parser.add_argument("--version", type=str, default="v7")
    parser.add_argument("--base-samples", type=int, default=100000)
    parser.add_argument("--epochs", type=int, default=14)
    parser.add_argument("--batch-size", type=int, default=128)
    parser.add_argument("--dim", type=int, default=128)
    parser.add_argument("--hidden", type=int, default=128)
    parser.add_argument("--work-dir", type=Path, default=SCRIPT_DIR / "data")
    parser.add_argument("--stage-dir", type=Path, default=SCRIPT_DIR.parent.parent / "backend" / "releases" / "staged" / "v7")
    parser.add_argument("--publish-live", action="store_true")
    parser.add_argument("--live-dir", type=Path, default=SCRIPT_DIR.parent.parent / "backend" / "releases" / "live")
    args = parser.parse_args()

    # 1. Generate base dataset
    args.work_dir.mkdir(parents=True, exist_ok=True)
    subprocess.run(
        [sys.executable, str(SCRIPT_DIR / "generate_dataset.py"), "--out-dir", str(args.work_dir), "--samples", str(args.base_samples)],
        check=True,
    )

    # 2. Load & synthetically amplify approved user feedback reports
    reports = load_approved_reports(
        args.db_path,
        cloudflare_url=args.cloudflare_url,
        cloudflare_admin_key=args.cloudflare_admin_key,
    )
    extra_train, extra_val, extra_hard = expand_feedback_reports(reports)
    if reports:
        print(
            f"Expanded {len(reports)} approved user reports -> +{len(extra_train)} train, +{len(extra_val)} val, +{len(extra_hard)} permanent hard-test cases"
        )
        for fname, extra in [
            ("train.jsonl", extra_train),
            ("val.jsonl", extra_val),
            ("hard_test.jsonl", extra_hard),
        ]:
            path = args.work_dir / fname
            with path.open("a", encoding="utf-8") as fh:
                for row in extra:
                    fh.write(json.dumps(row, ensure_ascii=False) + "\n")
    else:
        print("No approved user feedback reports yet; training base + Paytm/PhonePe/GPay look-alike corpus.")

    # 3. Train & quantize upgraded OTA ONNX model directly into stage_dir
    args.stage_dir.mkdir(parents=True, exist_ok=True)
    subprocess.run(
        [
            sys.executable,
            str(SCRIPT_DIR / "train_compact_onnx.py"),
            "--data-dir",
            str(args.work_dir),
            "--out-dir",
            str(args.stage_dir),
            "--epochs",
            str(args.epochs),
            "--batch-size",
            str(args.batch_size),
            "--dim",
            str(args.dim),
            "--hidden",
            str(args.hidden),
            "--version",
            args.version,
        ],
        check=True,
    )

    eval_data = json.loads((args.stage_dir / "eval_report.json").read_text(encoding="utf-8"))
    print(f"\n=== Staged Release {args.version} Summary ===")
    print(json.dumps(eval_data, indent=2))

    if args.publish_live:
        publish_to_live(args.stage_dir, args.live_dir, args.version)


if __name__ == "__main__":
    main()
