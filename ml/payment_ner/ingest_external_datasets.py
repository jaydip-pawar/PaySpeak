#!/usr/bin/env python3
"""
Convert verified permissive-license (Apache-2.0 / MIT / CC-BY-4.0) Indian banking & UPI
internet datasets into PaySpeak's 5-class Intent + BIO NER training schema.

Strictly ingests ONLY training/validation splits:
  - Ranjit0034/finee-dataset (Apache-2.0): finee_train_sample.jsonl + finee_valid.jsonl
  - TARizvi/indian-bank-txn-parsing (Apache-2.0): tarizvi_train.jsonl + tarizvi_val.jsonl
  - Meowniece/tiny-aya-sms-extract-data (CC-BY-4.0): meowniece_train_curated.jsonl + meowniece_dev.jsonl
  - Yash1072006/hinglish-scam-text-dataset (CC-BY-4.0): yash_hinglish_scam.json
  - Ridham115/indian-scam-sms-synthetic-audited (CC-BY-4.0): ridham_indian_scam.csv (scam rows only)

Strictly EXCLUDES all OOD & gold evaluation sets (tarizvi_test_ood, meowniece_test_ood,
meowniece_challenge_set, skyaara_indian_payment_sms, harshsingh-io) so they remain 100% held-out!
"""

from __future__ import annotations

import csv
import json
import random
import re
from pathlib import Path

DEVANAGARI_TO_ASCII = str.maketrans("०१२३४५६७८९", "0123456789")

NON_COMPLETED_RE = re.compile(
    r"(?i)\b(?:will\s+be\s+(?:debited|credited|deducted|transferred|refunded)|"
    r"scheduled\s+(?:to\s+be|on|for)|upcoming\s+debit|pre-?debit|mandate\s+(?:created|registered|approved)|"
    r"standing\s+instruction\s+(?:activated|registered|created)|"
    r"has\s+failed|was\s+failed|payment\s+failed|txn\s+failed|transaction\s+failed|unsuccessful|declined|"
    r"insufficient\s+(?:funds?|balance|limit)|not\s+(?:debited|credited|received)|"
    r"collect\s+request|requested\s+(?:money|rs|inr|₹)|approve\s+to\s+pay|"
    r"statement\s+(?:is\s+)?generated|bill\s+generated|total\s+(?:amt|amount)\s+due|min(?:imum)?\s+(?:amt|amount)?\s+due|"
    r"towards\s+(?:your\s+)?(?:[a-z0-9\s]{0,20})?credit\s+card|on\s+your\s+[a-z\s]{0,20}credit\s+card\s+through|"
    r"is\s+(?:your|the)\s+(?:otp|one[- ]time\s+password)|otp\s+(?:is\s+)?\d{4,8})\b"
)

COLLECT_RE = re.compile(
    r"(?i)\b(?:collect\s+request|has\s+requested\s+(?:money|rs|inr|₹)|requested\s+(?:rs|inr|₹)|approve\s+to\s+pay)\b"
)

FOREIGN_CURR_RE = re.compile(r"(?i)\b(?:usd|eur|gbp|aed|sgd|aud|cad|jpy|chf)\s*[\d,.]+")

BALANCE_BEFORE_RE = re.compile(
    r"(?i)(?:avl\.?\s*bal(?:ance)?|avbl\.?\s*bal(?:ance)?|avail(?:able)?\.?\s*bal(?:ance)?|"
    r"clear\s*bal(?:ance)?|closing\s*bal(?:ance)?|updated\s*bal(?:ance)?|\bbal(?:ance)?|"
    r"avl\.?\s*l(?:i?m(?:i?t)?)|credit\s*limit)\s*(?:is|of)?\s*[:=\-]?\s*(?:rs\.?|inr\.?|₹)?\s*$"
)


def _find_amount_span(text: str, amount_val: float | int | str | None) -> tuple[int, int] | None:
    """Locate the exact character span of `amount_val` inside `text` (never inside a balance clause)."""
    if amount_val is None:
        return None
    try:
        target = float(str(amount_val).replace(",", "").strip())
    except ValueError:
        return None
    if target <= 0 or target > 100_000_000:
        return None

    norm = text.translate(DEVANAGARI_TO_ASCII)
    best: tuple[int, int] | None = None
    acct_before_re = re.compile(r"(?i)(?:[xX*]{1,6}|ending\s*(?:with\s*)?|a/c\s*(?:no\.?\s*)?|card\s*(?:no\.?\s*)?)\s*$")
    for m in re.finditer(r"(?<![0-9,])(\d{1,3}(?:,\d{2,3})+|\d+)(?:\.(\d{1,2}))?(?![0-9.,])", norm):
        s, e = m.span()
        # Reject decimals that are part of a preceding decimal (e.g. "50" inside "12.50")
        if s >= 2 and norm[s - 1] == "." and norm[s - 2].isdigit():
            continue
        # Reject alphanumeric IDs like UTR "AXISP123456" unless preceded by Rs./INR/₹
        if s > 0 and norm[s - 1].isalpha():
            pre_alpha = norm[max(0, s - 4) : s].lower()
            if not (pre_alpha.endswith("rs") or pre_alpha.endswith("inr")):
                continue
        prefix = norm[max(0, s - 40) : s]
        if acct_before_re.search(prefix):
            continue
        try:
            cand = float(m.group(0).replace(",", ""))
        except ValueError:
            continue
        # Match exact value OR integer floor if source JSON rounded/dropped paise (e.g. 95509 vs 95509.58)
        exact = abs(cand - target) < 0.011
        int_match = (m.group(2) is None) and abs(cand - int(target)) < 1e-6 and abs(target - cand) < 1.0
        if not (exact or int_match):
            continue
        if BALANCE_BEFORE_RE.search(prefix):
            continue
        if exact:
            return (s, e)
        if best is None:
            best = (s, e)
    return best


def _find_entity_span(text: str, val: str | None) -> tuple[int, int] | None:
    if not val:
        return None
    v = str(val).strip()
    if len(v) < 2 or v.lower() in ("none", "null", "unknown", "na", "n/a"):
        return None
    idx = text.lower().find(v.lower())
    if idx >= 0:
        return (idx, idx + len(v))
    return None


def _build_row(
    text: str,
    intent: int,
    amount_span: tuple[int, int] | None = None,
    sender_span: tuple[int, int] | None = None,
    app_span: tuple[int, int] | None = None,
    utr_span: tuple[int, int] | None = None,
) -> dict:
    entities = []
    used: list[tuple[int, int]] = []

    def add_ent(sp: tuple[int, int] | None, label: str) -> None:
        if sp is None or sp[0] < 0 or sp[1] <= sp[0] or sp[1] > len(text):
            return
        for us, ue in used:
            if not (sp[1] <= us or sp[0] >= ue):
                return
        used.append(sp)
        entities.append({"start": sp[0], "end": sp[1], "label": label})

    if intent in (0, 1):
        add_ent(amount_span, "AMOUNT")
        add_ent(sender_span, "SENDER")
        add_ent(app_span, "APP")
        add_ent(utr_span, "UTR")
    return {"text": text.strip(), "intent": intent, "spans": entities}


def load_tarizvi(ext_dir: Path) -> list[dict]:
    rows: list[dict] = []
    for split in ("tarizvi_train.jsonl", "tarizvi_val.jsonl"):
        p = ext_dir / split
        if not p.is_file():
            continue
        for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
            if not line.strip():
                continue
            r = json.loads(line)
            text = (r.get("text") or "").strip()
            meta = r.get("meta") or {}
            lbl = r.get("label") or {}
            # Prefer real SMS formats; include a clean slice of bank statement narrations only if concise
            if len(text) < 12 or len(text) > 360:
                continue
            if FOREIGN_CURR_RE.search(text):
                continue
            direction = (lbl.get("direction") or "").lower()
            if direction not in ("credit", "debit"):
                continue
            # Ensure non-completed/bill/OTP notices are not mislabeled as completed credit/debit
            if NON_COMPLETED_RE.search(text):
                continue
            amt_sp = _find_amount_span(text, lbl.get("amount"))
            if amt_sp is None:
                continue
            intent = 0 if direction == "credit" else 1
            snd_sp = _find_entity_span(text, lbl.get("counterparty"))
            utr_sp = _find_entity_span(text, lbl.get("reference"))
            # Include all SMS rows, and keep concise statement narrations too
            if meta.get("source") == "sms" or len(text) <= 140:
                rows.append(_build_row(text, intent, amt_sp, snd_sp, None, utr_sp))
    return rows


def load_meowniece(ext_dir: Path) -> list[dict]:
    rows: list[dict] = []
    for split in ("meowniece_train_curated.jsonl", "meowniece_dev.jsonl"):
        p = ext_dir / split
        if not p.is_file():
            continue
        for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
            if not line.strip():
                continue
            r = json.loads(line)
            text = (r.get("sms") or "").strip()
            family = (r.get("family") or "").lower()
            gold = r.get("gold") or {}
            if len(text) < 10 or len(text) > 360:
                continue
            if FOREIGN_CURR_RE.search(text):
                continue

            # Explicit PaySpeak intent mapping (strictly treats failed_txn as OTP_OR_INFO!)
            if family in ("failed_txn", "otp", "bill_due", "scheduled_debit", "balance_info"):
                rows.append(_build_row(text, 3))
                continue
            if family == "promo":
                rows.append(_build_row(text, 4))
                continue
            if COLLECT_RE.search(text):
                rows.append(_build_row(text, 2))
                continue

            is_txn = bool(gold.get("is_transaction"))
            ttype = (gold.get("type") or "").lower()
            if is_txn and ttype in ("credit", "debit"):
                if NON_COMPLETED_RE.search(text) and family != "refund_reversal":
                    rows.append(_build_row(text, 3))
                    continue
                amt_sp = _find_amount_span(text, gold.get("amount"))
                if amt_sp is None:
                    continue
                intent = 0 if ttype == "credit" else 1
                snd_sp = _find_entity_span(text, gold.get("counterparty"))
                utr_sp = _find_entity_span(text, gold.get("reference"))
                rows.append(_build_row(text, intent, amt_sp, snd_sp, None, utr_sp))
            else:
                rows.append(_build_row(text, 3))
    return rows


def load_finee(ext_dir: Path, max_rows: int = 24000, seed: int = 42) -> list[dict]:
    rng = random.Random(seed)
    credits: list[dict] = []
    debits: list[dict] = []
    infos: list[dict] = []
    for split in ("finee_train_sample.jsonl", "finee_valid.jsonl"):
        p = ext_dir / split
        if not p.is_file():
            continue
        for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
            if not line.strip():
                continue
            try:
                obj = json.loads(line)
                msgs = obj.get("messages") or []
                if len(msgs) < 3:
                    continue
                user_msg = msgs[1].get("content") or ""
                # Strip instruction prefix before "\n\n"
                text = user_msg.split("\n\n", 1)[-1].strip()
                if len(text) < 12 or len(text) > 360:
                    continue
                if FOREIGN_CURR_RE.search(text):
                    continue
                lbl = json.loads(msgs[2].get("content") or "{}")
            except Exception:
                continue

            status = str(lbl.get("status") or "").lower()
            if status in ("failed", "declined", "pending", "cancelled", "reversed"):
                infos.append(_build_row(text, 3))
                continue
            if COLLECT_RE.search(text):
                continue
            if NON_COMPLETED_RE.search(text):
                # Keep as hard negative OTP_OR_INFO unless it's a true completed refund credit
                if not (str(lbl.get("type") or "").lower() == "credit" and "refund" in text.lower() and "will be refunded" not in text.lower()):
                    infos.append(_build_row(text, 3))
                    continue

            ttype = str(lbl.get("type") or "").lower()
            if ttype not in ("credit", "debit"):
                continue
            amt_sp = _find_amount_span(text, lbl.get("amount"))
            if amt_sp is None:
                continue
            intent = 0 if ttype == "credit" else 1
            snd_sp = _find_entity_span(text, lbl.get("beneficiary") or lbl.get("merchant") or lbl.get("vpa"))
            utr_sp = _find_entity_span(text, lbl.get("reference"))
            app_sp = _find_entity_span(text, lbl.get("bank"))
            row = _build_row(text, intent, amt_sp, snd_sp, app_sp, utr_sp)
            if intent == 0:
                credits.append(row)
            else:
                debits.append(row)

    rng.shuffle(credits)
    rng.shuffle(debits)
    rng.shuffle(infos)
    # Balance FinEE contribution so credits & debits are both richly represented
    half = max_rows // 2
    out = credits[:half] + debits[:half] + infos[:2000]
    rng.shuffle(out)
    return out


def load_scam_and_chat_negatives(ext_dir: Path, max_rows: int = 2600, seed: int = 42) -> list[dict]:
    rng = random.Random(seed)
    scams: list[dict] = []
    chats: list[dict] = []

    p_yash = ext_dir / "yash_hinglish_scam.json"
    genuine_txn_guard_re = re.compile(
        r"(?i)\b(?:credited|debited|auto-?debited|payment\s+of|received\s+from|upi\s+ref(?:erence)?|salary)\b"
    )
    if p_yash.is_file():
        obj = json.loads(p_yash.read_text(encoding="utf-8", errors="ignore"))
        for r in obj.get("rows") or []:
            text = (r.get("text") or "").strip()
            if not (8 <= len(text) <= 340):
                continue
            if int(r.get("label", 0)) == 1:
                scams.append(_build_row(text, 4))
            elif not genuine_txn_guard_re.search(text):
                chats.append(_build_row(text, 4))

    p_ridham = ext_dir / "ridham_indian_scam.csv"
    if p_ridham.is_file():
        with p_ridham.open(encoding="utf-8", errors="ignore") as fh:
            for r in csv.DictReader(fh):
                if (r.get("label") or "").strip().lower() != "scam":
                    continue
                text = (r.get("text") or "").strip()
                if 10 <= len(text) <= 340:
                    intent = 3 if (r.get("scam_type") or "").lower() == "fake_bank_otp" else 4
                    scams.append(_build_row(text, intent))

    rng.shuffle(scams)
    rng.shuffle(chats)
    rows = scams + chats[:600]
    rng.shuffle(rows)
    return rows[:max_rows]


def load_all_external_training_rows(ext_dir: Path, seed: int = 42) -> list[dict]:
    if not ext_dir.is_dir():
        return []
    tz = load_tarizvi(ext_dir)
    mw = load_meowniece(ext_dir)
    fe = load_finee(ext_dir, max_rows=18000, seed=seed)
    sc = load_scam_and_chat_negatives(ext_dir, max_rows=2600, seed=seed)
    combined = tz + mw + fe + sc
    print(
        f"Ingested external open-license rows: TARizvi={len(tz)}, Meowniece={len(mw)}, "
        f"FinEE={len(fe)}, Yash+Ridham={len(sc)} -> TOTAL={len(combined)}"
    )
    return combined


if __name__ == "__main__":
    import sys

    target_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("./external_datasets")
    rows = load_all_external_training_rows(target_dir)
    from collections import Counter
    print("Intent counts:", Counter(r["intent"] for r in rows))
