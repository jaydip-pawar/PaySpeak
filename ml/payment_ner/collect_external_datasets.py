#!/usr/bin/env python3
"""Clean-room external dataset collector for PaySpeak ONNX NER v10.

Strictly enforces PaySpeak's commercial license allowlist (MIT, Apache-2.0, CC-BY-4.0, CC0-1.0)
and Checker Round-2 compliance rules:
  - NEVER downloads/ingests AGPL/GPL/unlicensed repos (PennyWise, Cashiro, Kanri, RupeeRing).
  - NEVER downloads/ingests Meowniece `train_v3.jsonl` (Aya CC-BY-NC) or `unrelated.jsonl` (Wikipedia CC-BY-SA).
  - NEVER ingests `finndot` `parser/*` template IDs (clean-room provenance guard) or non-Indian banks (ADCB/CharlesSchwab/Mashreq).
  - NEVER ingests `chakravyuh-bench-v0` into train_pool (strictly eval-only per author "Do NOT train" directive).
  - Streams large HuggingFace JSONL files to keep local disk usage <200 MB.
  - Strictly isolates `train_pool/` from `ood_eval_holdout/`.
"""

from __future__ import annotations

import csv
import hashlib
import io
import json
import os
import random
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.request
import zipfile
from collections import Counter
from pathlib import Path

ROOT_OUT = Path(__file__).resolve().parent / "data" / "external_datasets"
TRAIN_DIR = ROOT_OUT / "train_pool"
OOD_DIR = ROOT_OUT / "ood_eval_holdout"
META_DIR = ROOT_OUT / "metadata"

HEADERS = {"User-Agent": "PaySpeak-DatasetCollector/1.0"}

# Hard refusal list — asserted before any URL download!
FORBIDDEN_URL_SUBSTRINGS = (
    "pennywiseai-tracker",
    "ritesh-kanwar/Cashiro",
    "omkarnub/Kanri",
    "MunasirPv/RupeeRing",
    "train_v3.jsonl",
    "unrelated.jsonl",
    "safety_mix.jsonl",
    "hindavipatil/scamshield-dataset",
    "rasheq/scam-shield-sms",
    "vishal24102/suraksha-desk",
    "kumarjesh/indic-upi-safety",
    "Yash1072006/hinglish-scam",
    "CloveAI/india-spam-sms",
    "4-alokk/flashflow",
    "skyaara",
)

NON_INDIAN_FINNAI_BANKS = {
    "adcb", "charlesschwab", "charles schwab", "mashreq", "chase", "bofa",
    "wells fargo", "revolut", "monzo", "barclays uk", "emirates nbd", "fab", "dib",
}
FOREIGN_CURR_RE = re.compile(r"(?i)\b(?:usd|eur|gbp|aed|sgd|aud|cad|jpy|chf|sar|qar|omr|kwd|bhd|pkr|lkr|npr)\s*[\d,.]+")


def _assert_url_allowed(url: str) -> None:
    low = url.lower()
    for bad in FORBIDDEN_URL_SUBSTRINGS:
        if bad.lower() in low:
            raise RuntimeError(f"REFUSED forbidden/non-compliant source URL: {url} (matched {bad!r})")


def download_file(url: str, dest: Path, timeout: int = 90) -> bool:
    _assert_url_allowed(url)
    dest.parent.mkdir(parents=True, exist_ok=True)
    req = urllib.request.Request(url, headers=HEADERS)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp, dest.open("wb") as fh:
            shutil.copyfileobj(resp, fh)
        print(f"  [OK] {dest.name} ({dest.stat().st_size / 1024:.1f} KB)")
        return True
    except Exception as exc:
        print(f"  [WARN] Failed {url}: {exc}")
        return False


def _stream_lines(url: str, timeout: int = 180):
    _assert_url_allowed(url)
    req = urllib.request.Request(url, headers=HEADERS)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        wrapper = io.TextIOWrapper(resp, encoding="utf-8", errors="ignore")
        for line in wrapper:
            yield line


def _is_clean_finnai_indian_sms(row: dict) -> bool:
    if row.get("task") != "sms":
        return False
    tmpl = str(row.get("template_id") or "")
    # STRICT CLEAN-ROOM GUARD: exclude all `parser/*` template IDs!
    if tmpl.lower().startswith("parser/"):
        return False
    bank = str(row.get("bank") or "").strip().lower()
    if bank in NON_INDIAN_FINNAI_BANKS:
        return False
    sms = str(row.get("sms") or "").strip()
    if len(sms) < 10 or len(sms) > 400:
        return False
    if FOREIGN_CURR_RE.search(sms):
        return False
    return True


def collect_finnai_v4() -> None:
    """Stream-collect Apache-2.0 finndot/finnai-slm-data-v4 via /resolve/main/ (Git LFS).
    Strictly filters task=='sms', Indian/INR only, and excludes all `parser/*` template IDs."""
    print("\n[1] Collecting finndot/finnai-slm-data-v4 (Apache-2.0, stream-filtered)...")
    base = "https://huggingface.co/datasets/finndot/finnai-slm-data-v4/resolve/main"
    prefixes_seen: Counter[str] = Counter()
    gold_types: Counter[str] = Counter()

    def stream_split(remote_name: str, out_path: Path) -> int:
        kept = 0
        out_path.parent.mkdir(parents=True, exist_ok=True)
        try:
            with out_path.open("w", encoding="utf-8") as fh:
                for line in _stream_lines(f"{base}/{remote_name}"):
                    line = line.strip()
                    if not line:
                        continue
                    try:
                        r = json.loads(line)
                    except Exception:
                        continue
                    if not _is_clean_finnai_indian_sms(r):
                        continue
                    tmpl = str(r.get("template_id") or "")
                    prefixes_seen[tmpl.split("/")[0] if "/" in tmpl else tmpl.split("_")[0]] += 1
                    g = r.get("gold") or {}
                    gold_types[str(g.get("type") or "NONE")] += 1
                    slim = {
                        "id": r.get("id"),
                        "bank": r.get("bank"),
                        "template_id": tmpl,
                        "sender": r.get("sender"),
                        "sms": r.get("sms"),
                        "gold": g,
                    }
                    fh.write(json.dumps(slim, ensure_ascii=False) + "\n")
                    kept += 1
            print(f"  [OK] {out_path.name}: {kept} clean Indian non-parser SMS rows")
        except Exception as exc:
            print(f"  [WARN] finnai {remote_name} failed: {exc}")
        return kept

    stream_split("train.jsonl", TRAIN_DIR / "finnai_v4_train_sms.jsonl")
    stream_split("val.jsonl", TRAIN_DIR / "finnai_v4_val_sms.jsonl")
    n_test = stream_split("test_sms.jsonl", OOD_DIR / "finnai_v4_test_sms.jsonl")
    if n_test < 100:
        print("  [INFO] test_sms.jsonl had few non-parser rows; falling back to test.jsonl (task=='sms', non-parser)")
        stream_split("test.jsonl", OOD_DIR / "finnai_v4_test_sms.jsonl")

    print("  [AUDIT] FinnAI retained template prefixes:", dict(prefixes_seen.most_common(15)))
    print("  [AUDIT] FinnAI gold.type distribution:", dict(gold_types))


def collect_finee_stream(max_train_rows: int = 30000, seed: int = 42) -> None:
    """Stream-collect balanced slice of Ranjit0034/finee-dataset (Apache-2.0) without saving 200 MB raw."""
    print("\n[2] Collecting Ranjit0034/finee-dataset (Apache-2.0, stream-balanced)...")
    base = "https://huggingface.co/datasets/Ranjit0034/finee-dataset/resolve/main/data"
    download_file(f"{base}/valid.jsonl", TRAIN_DIR / "finee_valid.jsonl", timeout=120)

    # Reservoir sample balanced credits / debits / non-completed from 198 MB train.jsonl stream!
    rng = random.Random(seed)
    buckets: dict[str, list[str]] = {"credit": [], "debit": [], "other": []}
    limits = {"credit": max_train_rows // 2, "debit": max_train_rows // 2, "other": 3000}
    seen = Counter()
    try:
        for line in _stream_lines(f"{base}/train.jsonl", timeout=300):
            s = line.strip()
            if not s:
                continue
            try:
                obj = json.loads(s)
                msgs = obj.get("messages") or []
                if len(msgs) < 3:
                    continue
                lbl = json.loads(msgs[2].get("content") or "{}")
            except Exception:
                continue
            ttype = str(lbl.get("type") or "").lower()
            status = str(lbl.get("status") or "").lower()
            key = "other" if status in ("failed", "declined", "pending", "cancelled", "reversed") else (
                "credit" if ttype == "credit" else ("debit" if ttype == "debit" else "other")
            )
            seen[key] += 1
            b = buckets[key]
            lim = limits[key]
            if len(b) < lim:
                b.append(s)
            else:
                j = rng.randint(0, seen[key] - 1)
                if j < lim:
                    b[j] = s
        out_path = TRAIN_DIR / "finee_train_sample.jsonl"
        combined = buckets["credit"] + buckets["debit"] + buckets["other"]
        rng.shuffle(combined)
        out_path.write_text("\n".join(combined) + "\n", encoding="utf-8")
        print(
            f"  [OK] finee_train_sample.jsonl: {len(combined)} rows "
            f"(credit={len(buckets['credit'])}, debit={len(buckets['debit'])}, other={len(buckets['other'])}; scanned={sum(seen.values())})"
        )
    except Exception as exc:
        print(f"  [WARN] FinEE train stream failed: {exc}")


def collect_tarizvi() -> None:
    print("\n[3] Collecting TARizvi/indian-bank-txn-parsing (Apache-2.0)...")
    base = "https://huggingface.co/datasets/TARizvi/indian-bank-txn-parsing/resolve/main"
    download_file(f"{base}/train.jsonl", TRAIN_DIR / "tarizvi_train.jsonl")
    download_file(f"{base}/val.jsonl", TRAIN_DIR / "tarizvi_val.jsonl")
    download_file(f"{base}/test_ood.jsonl", OOD_DIR / "tarizvi_test_ood.jsonl")


def collect_meowniece() -> None:
    """Stage 1 pure programmatic CC-BY-4.0 ONLY for training; eval splits strictly in ood_eval_holdout."""
    print("\n[4] Collecting Meowniece Stage 1 (CC-BY-4.0) + Held-Out Eval Splits...")
    base_v1 = "https://huggingface.co/datasets/Meowniece/tiny-aya-sms-extract-data/resolve/main/data"
    download_file(f"{base_v1}/train_curated.jsonl", TRAIN_DIR / "meowniece_train_curated.jsonl")
    download_file(f"{base_v1}/dev.jsonl", TRAIN_DIR / "meowniece_dev.jsonl")

    base_v3 = "https://huggingface.co/datasets/Meowniece/tiny-aya-sms-extract-v3-data/resolve/main/data"
    # Strictly eval-only splits! NEVER download train_v3.jsonl (Aya CC-BY-NC) or unrelated.jsonl (Wiki CC-BY-SA)!
    download_file(f"{base_v3}/test_ood.jsonl", OOD_DIR / "meowniece_test_ood.jsonl")
    download_file(f"{base_v3}/challenge.jsonl", OOD_DIR / "meowniece_challenge.jsonl")
    download_file(f"{base_v3}/test_ood_rephrased.jsonl", OOD_DIR / "meowniece_test_ood_rephrased.jsonl")
    download_file(f"{base_v3}/challenge_rephrased.jsonl", OOD_DIR / "meowniece_challenge_rephrased.jsonl")


def _skeleton_key(text: str) -> str:
    s = re.sub(r"\d+", "#", text.lower())
    s = re.sub(r"\s+", " ", s).strip()
    return hashlib.sha1(s[:120].encode("utf-8")).hexdigest()[:12]


def collect_indian_promo_and_scam() -> None:
    print("\n[5] Collecting Real Indian Telecom Promo, Scam & Multilingual Negatives (MIT / Apache-2.0 / CC-BY-4.0)...")
    # 5a. junioralive/india-spam-sms-classification (GitHub, MIT) -> 80/20 template-disjoint split!
    raw_junior = TRAIN_DIR / "_tmp_junioralive.csv"
    if download_file(
        "https://raw.githubusercontent.com/junioralive/india-spam-sms-classification/main/dataset/spam_ham_india.csv",
        raw_junior,
    ):
        groups: dict[str, list[dict]] = {}
        with raw_junior.open(encoding="utf-8", errors="ignore") as fh:
            for row in csv.DictReader(fh):
                msg = (row.get("Msg") or row.get("msg") or row.get("text") or "").strip()
                lbl = (row.get("Label") or row.get("label") or "").strip().lower()
                if len(msg) < 10 or lbl not in ("spam", "ham"):
                    continue
                groups.setdefault(_skeleton_key(msg), []).append({"text": msg, "label": lbl})
        keys = sorted(groups.keys())
        rng = random.Random(42)
        rng.shuffle(keys)
        split_idx = int(len(keys) * 0.80)
        train_rows = [r for k in keys[:split_idx] for r in groups[k]]
        ood_rows = [r for k in keys[split_idx:] for r in groups[k]]
        (TRAIN_DIR / "junioralive_train.jsonl").write_text(
            "\n".join(json.dumps(r, ensure_ascii=False) for r in train_rows) + "\n", encoding="utf-8"
        )
        (OOD_DIR / "junioralive_ood.jsonl").write_text(
            "\n".join(json.dumps(r, ensure_ascii=False) for r in ood_rows) + "\n", encoding="utf-8"
        )
        raw_junior.unlink(missing_ok=True)
        print(
            f"  [OK] junioralive template-disjoint split: train={len(train_rows)} "
            f"(spam={sum(1 for r in train_rows if r['label']=='spam')}), "
            f"ood={len(ood_rows)} (spam={sum(1 for r in ood_rows if r['label']=='spam')})"
        )

    # 5b. anmolshrivastav/scam-ham-india (Apache-2.0)
    download_file(
        "https://huggingface.co/datasets/anmolshrivastav/scam-ham-india/resolve/main/scam_hum_india.csv",
        TRAIN_DIR / "anmol_scam_ham_india.csv",
    )

    # 5c. ysangam/Indian_Cyber_Scam_PhoneCall_Hinglish_Dataset (Apache-2.0)
    download_file(
        "https://huggingface.co/datasets/ysangam/Indian_Cyber_Scam_PhoneCall_Hinglish_Dataset/resolve/main/India_Cyber_Scam_Hinglish_Dataset.csv",
        TRAIN_DIR / "ysangam_indian_cyber_scam.csv",
    )

    # 5d. Ridham115/indian-scam-sms-synthetic-audited (CC-BY-4.0 — strictly groq/openai/gpt-oss-120b rows)
    raw_ridham = TRAIN_DIR / "_tmp_ridham.csv"
    if download_file(
        "https://huggingface.co/datasets/Ridham115/indian-scam-sms-synthetic-audited/resolve/main/data/synthetic_audited.csv",
        raw_ridham,
    ):
        kept = []
        with raw_ridham.open(encoding="utf-8", errors="ignore") as fh:
            for row in csv.DictReader(fh):
                if (row.get("generator") or "").strip() != "groq/openai/gpt-oss-120b":
                    continue
                if (row.get("label") or "").strip().lower() != "scam":
                    continue
                txt = (row.get("text") or "").strip()
                if 10 <= len(txt) <= 360:
                    kept.append({"text": txt, "scam_type": row.get("scam_type", ""), "language": row.get("language", "")})
        (TRAIN_DIR / "ridham_groq_scam.jsonl").write_text(
            "\n".join(json.dumps(r, ensure_ascii=False) for r in kept) + "\n", encoding="utf-8"
        )
        raw_ridham.unlink(missing_ok=True)
        print(f"  [OK] ridham_groq_scam.jsonl: {len(kept)} groq-only scam rows")

    # 5e. Mendeley BTTC (CC-BY-4.0) — strictly Source==SMS & Label in (PROMO, SPAM), replacing 'XXXXX'
    tmp_zip = TRAIN_DIR / "_tmp_bttc.zip"
    if download_file("https://data.mendeley.com/public-api/zip/5wrm959d6f/download/1", tmp_zip, timeout=120):
        rng = random.Random(42)
        bttc_rows = []
        try:
            with zipfile.ZipFile(tmp_zip) as zf:
                csv_names = [n for n in zf.namelist() if n.lower().endswith(".csv")]
                for cname in csv_names:
                    with zf.open(cname) as raw_f:
                        text_f = io.TextIOWrapper(raw_f, encoding="utf-8", errors="ignore")
                        for row in csv.DictReader(text_f):
                            src = (row.get("Source") or "").strip().upper()
                            lbl = (row.get("Label") or "").strip().upper()
                            if src != "SMS" or lbl not in ("PROMO", "SPAM"):
                                continue
                            txt = (row.get("Text_Clean") or row.get("Text") or "").strip()
                            if not (10 <= len(txt) <= 340):
                                continue
                            # Replace literal XXXXX masks so model never learns an XXXXX shortcut!
                            txt = re.sub(
                                r"X{4,}",
                                lambda _: str(rng.randint(1000, 99999)),
                                txt,
                            )
                            bttc_rows.append({"text": txt, "label": lbl})
            (TRAIN_DIR / "bttc_bangla_promo_spam.jsonl").write_text(
                "\n".join(json.dumps(r, ensure_ascii=False) for r in bttc_rows) + "\n", encoding="utf-8"
            )
            print(f"  [OK] bttc_bangla_promo_spam.jsonl: {len(bttc_rows)} Bangla SMS PROMO/SPAM rows")
        except Exception as exc:
            print(f"  [WARN] BTTC parse failed: {exc}")
        finally:
            tmp_zip.unlink(missing_ok=True)

    # 5f. Shreyy24/chakravyuh-bench-v0 (CC-BY-4.0, STRICTLY EVAL-ONLY per author "Do NOT train"!)
    raw_chak = OOD_DIR / "_tmp_chakravyuh.jsonl"
    if download_file(
        "https://huggingface.co/datasets/Shreyy24/chakravyuh-bench-v0/resolve/main/scenarios.jsonl",
        raw_chak,
    ):
        kept = []
        for line in raw_chak.read_text(encoding="utf-8", errors="ignore").splitlines():
            if not line.strip():
                continue
            r = json.loads(line)
            if str(r.get("channel") or "").lower() != "sms":
                continue
            gt = r.get("ground_truth") or {}
            if not gt.get("is_scam"):
                continue
            txt = (r.get("message") or r.get("text") or r.get("content") or "").strip()
            if len(txt) >= 10:
                kept.append({"text": txt, "language": r.get("language", ""), "scam_type": gt.get("scam_type", "")})
        (OOD_DIR / "chakravyuh_sms_scam_eval.jsonl").write_text(
            "\n".join(json.dumps(r, ensure_ascii=False) for r in kept) + "\n", encoding="utf-8"
        )
        raw_chak.unlink(missing_ok=True)
        print(f"  [OK] chakravyuh_sms_scam_eval.jsonl (EVAL-ONLY): {len(kept)} SMS scam rows")


def collect_oss_permissive_corpora() -> None:
    print("\n[6] Collecting Permissive MIT / Apache-2.0 OSS Bank & UPI Corpora...")
    # 6a. akshar2324/txnparse (MIT) — 183 labeled SMS across 52 Indian banks/issuers (EVAL-ONLY)
    download_file(
        "https://raw.githubusercontent.com/akshar2324/txnparse/main/src/test/resources/corpus/bank-sms-samples.json",
        OOD_DIR / "txnparse_bank_sms_samples.json",
    )

    # 6b. l1khith/CashBuddy (Apache-2.0) — labelled_v1.csv (EVAL-ONLY) + generate train split ONLY
    download_file(
        "https://raw.githubusercontent.com/l1khith/CashBuddy/main/docs/accuracy/labelled_v1.csv",
        OOD_DIR / "cashbuddy_labelled_v1.csv",
    )
    with tempfile.TemporaryDirectory(prefix="payspeak_cb_") as tmpdir:
        cb_dir = Path(tmpdir) / "CashBuddy"
        res = subprocess.run(
            ["git", "clone", "--depth", "1", "--filter=blob:none", "--sparse", "https://github.com/l1khith/CashBuddy.git", str(cb_dir)],
            capture_output=True, text=True,
        )
        if res.returncode == 0:
            subprocess.run(["git", "-C", str(cb_dir), "sparse-checkout", "set", "LICENSE", "trainingdata"], capture_output=True)
            gen_script = cb_dir / "trainingdata" / "generate_dataset.py"
            if gen_script.is_file():
                cb_out = Path(tmpdir) / "cb_out"
                r2 = subprocess.run([sys.executable, str(gen_script), "--seed", "42", "--out", str(cb_out)], capture_output=True, text=True)
                train_cand = next((p for p in cb_out.rglob("*train*.jsonl")), None) if cb_out.is_dir() else None
                if r2.returncode == 0 and train_cand is not None:
                    shutil.copy2(train_cand, TRAIN_DIR / "cashbuddy_train.jsonl")
                    print(f"  [OK] cashbuddy_train.jsonl generated ({train_cand.stat().st_size / 1024:.1f} KB)")
                else:
                    print(f"  [WARN] CashBuddy generator note: rc={r2.returncode} {r2.stderr[:200]}")

    # 6c. harshsingh-io/indian-bank-sms-parser (MIT) — 67 redacted real-inbox fixtures (EVAL-ONLY)
    with tempfile.TemporaryDirectory(prefix="payspeak_hs_") as tmpdir:
        hs_dir = Path(tmpdir) / "harshsingh"
        res = subprocess.run(
            ["git", "clone", "--depth", "1", "--filter=blob:none", "--sparse", "https://github.com/harshsingh-io/indian-bank-sms-parser.git", str(hs_dir)],
            capture_output=True, text=True,
        )
        if res.returncode == 0:
            subprocess.run(["git", "-C", str(hs_dir), "sparse-checkout", "set", "LICENSE", "tests/fixtures"], capture_output=True)
            fixtures = []
            for jf in sorted((hs_dir / "tests" / "fixtures").rglob("*.json")):
                try:
                    obj = json.loads(jf.read_text(encoding="utf-8", errors="ignore"))
                    if isinstance(obj, list):
                        for item in obj:
                            if isinstance(item, dict):
                                item["_file"] = str(jf.relative_to(hs_dir))
                                fixtures.append(item)
                    elif isinstance(obj, dict):
                        obj["_file"] = str(jf.relative_to(hs_dir))
                        fixtures.append(obj)
                except Exception:
                    continue
            (OOD_DIR / "harshsingh_fixtures.jsonl").write_text(
                "\n".join(json.dumps(x, ensure_ascii=False) for x in fixtures) + "\n", encoding="utf-8"
            )
            print(f"  [OK] harshsingh_fixtures.jsonl (EVAL-ONLY): {len(fixtures)} entries")

    # 6d. akhilnarang/bank-sms-parser (MIT) — 18 Indian bank/card .txt fixture sets (EVAL-ONLY)
    with tempfile.TemporaryDirectory(prefix="payspeak_an_") as tmpdir:
        an_dir = Path(tmpdir) / "akhilnarang"
        res = subprocess.run(
            ["git", "clone", "--depth", "1", "--filter=blob:none", "--sparse", "https://github.com/akhilnarang/bank-sms-parser.git", str(an_dir)],
            capture_output=True, text=True,
        )
        if res.returncode == 0:
            subprocess.run(["git", "-C", str(an_dir), "sparse-checkout", "set", "LICENSE", "tests/fixtures/sms"], capture_output=True)
            rows = []
            sms_root = an_dir / "tests" / "fixtures" / "sms"
            if sms_root.is_dir():
                for tf in sorted(sms_root.rglob("*.txt")):
                    rel = tf.relative_to(sms_root)
                    bank = rel.parts[0]
                    if bank.lower() == "revolut":
                        continue
                    txt = tf.read_text(encoding="utf-8", errors="ignore").strip()
                    if not txt or FOREIGN_CURR_RE.search(txt):
                        continue
                    rows.append({
                        "bank": bank,
                        "file": str(rel),
                        "is_negative_dir": "negative" in [p.lower() for p in rel.parts],
                        "text": txt,
                    })
            (OOD_DIR / "akhilnarang_fixtures.jsonl").write_text(
                "\n".join(json.dumps(x, ensure_ascii=False) for x in rows) + "\n", encoding="utf-8"
            )
            print(f"  [OK] akhilnarang_fixtures.jsonl (EVAL-ONLY): {len(rows)} Indian bank/card .txt fixtures")

    # 6e. DLT Sender Registries & Demo SMS: itsluminous/ClearSMS (Apache-2.0) + avksr/PhishLens (MIT)
    download_file(
        "https://raw.githubusercontent.com/itsluminous/ClearSMS/main/rules/brands/brands.json",
        META_DIR / "clearsms_brands.json",
    )
    download_file(
        "https://raw.githubusercontent.com/avksr/PhishLens/main/backend/data/trai_dlt_registry.json",
        META_DIR / "phishlens_trai_dlt_registry.json",
    )


def main() -> None:
    TRAIN_DIR.mkdir(parents=True, exist_ok=True)
    OOD_DIR.mkdir(parents=True, exist_ok=True)
    META_DIR.mkdir(parents=True, exist_ok=True)

    collect_finnai_v4()
    collect_finee_stream(max_train_rows=30000, seed=42)
    collect_tarizvi()
    collect_meowniece()
    collect_indian_promo_and_scam()
    collect_oss_permissive_corpora()

    print("\n=== Collection Complete ===")
    for folder in (TRAIN_DIR, OOD_DIR, META_DIR):
        total_kb = sum(p.stat().st_size for p in folder.glob("*") if p.is_file()) / 1024.0
        print(f"  {folder.name:18s}: {len(list(folder.glob('*')))} files ({total_kb:.1f} KB)")


if __name__ == "__main__":
    main()
