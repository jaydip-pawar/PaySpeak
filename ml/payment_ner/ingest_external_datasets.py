#!/usr/bin/env python3
"""
Convert verified permissive-license (Apache-2.0 / MIT / CC-BY-4.0) Indian banking, UPI,
and real Indian promotional/scam datasets into PaySpeak's 5-class Intent + BIO NER training schema.

Strictly ingests ONLY approved `train_pool/` splits and deduplicates against EVERY text/skeleton
in `ood_eval_holdout/` so zero held-out evaluation contamination is possible!

Approved `train_pool/` sources:
  - finndot/finnai-slm-data-v4 (Apache-2.0, non-parser Indian INR SMS; maps CREDIT->DEBIT!)
  - Ranjit0034/finee-dataset (Apache-2.0, stream-balanced train + valid)
  - TARizvi/indian-bank-txn-parsing (Apache-2.0, train + val)
  - Meowniece/tiny-aya-sms-extract-data (CC-BY-4.0 Stage 1 pure programmatic ONLY)
  - l1khith/CashBuddy (Apache-2.0, train split ONLY — 29 UPI tray formats + 17 negative classes)
  - junioralive/india-spam-sms-classification (MIT, 80% template-disjoint real Indian telecom promos)
  - anmolshrivastav/scam-ham-india (Apache-2.0, Indian spam/promo SMS)
  - ysangam/Indian_Cyber_Scam_PhoneCall_Hinglish_Dataset (Apache-2.0, concise non-dialogue rows)
  - Ridham115/indian-scam-sms-synthetic-audited (CC-BY-4.0, strictly groq/openai/gpt-oss-120b scam rows)
  - BTTC Bangla Tri-class Corpus (CC-BY-4.0, SMS PROMO & SPAM only)
"""

from __future__ import annotations

import csv
import hashlib
import json
import random
import re
from collections import Counter
from pathlib import Path

INDIC_TO_ASCII = str.maketrans(
    "०१२३४५६७८९૦૧૨૩૪૫૬૭૮૯০১২৩৪৫৬৭৮৯೦೧೨೩೪೫೬೭೮೯౦౧౨౩౪౫౬౭౮౯",
    "01234567890123456789012345678901234567890123456789",
)

NON_COMPLETED_RE = re.compile(
    r"(?i)\b(?:will\s+be\s+(?:debited|credited|deducted|transferred|refunded)|"
    r"scheduled\s+(?:to\s+be|on|for)|upcoming\s+debit|pre-?debit|mandate\s+(?:created|registered|approved|paused|revoked)|"
    r"standing\s+instruction\s+(?:activated|registered|created)|asba\s+(?:block|mandate)|ipo\s+(?:mandate|block)|"
    r"has\s+failed|was\s+failed|payment\s+failed|txn\s+failed|transaction\s+failed|unsuccessful|declined|"
    r"insufficient\s+(?:funds?|balance|limit)|not\s+(?:debited|credited|received)|"
    r"collect\s+request|approval\s+request|requested\s+(?:money|rs|inr|₹)|approve\s+to\s+pay|"
    r"statement\s+(?:is\s+)?generated|bill\s+generated|total\s+(?:amt|amount)\s+due|min(?:imum)?\s*(?:amt\.?\s*)?due|due\s+by\s+\d|"
    r"smartemi|convert\s+[^\n]{0,45}\s+into\s+(?:smart)?emi|"
    r"towards\s+(?:your\s+)?(?:[a-z0-9\s]{0,25})?(?:credit\s+card|bobcard)|"
    r"for\s+(?:your\s+|the\s+)?(?:[a-z0-9\s]{0,20})?(?:bobcard|credit\s+card|slice\s+credit\s+card)|"
    r"on\s+your\s+[a-z\s]{0,20}credit\s+card\s+through|"
    r"is\s+(?:your|the)\s+(?:otp|one[- ]time\s+password)|otp\s+(?:is\s+)?\d{4,8})\b"
)

COLLECT_RE = re.compile(
    r"(?i)\b(?:collect\s+request|approval\s+request|has\s+requested\s+(?:money|rs|inr|₹)|requested\s+(?:rs|inr|₹)|approve\s+to\s+pay)\b"
)

FOREIGN_CURR_RE = re.compile(r"(?i)\b(?:usd|eur|gbp|aed|sgd|aud|cad|jpy|chf|sar|qar|omr|kwd|bhd|pkr|lkr|npr)\s*[\d,.]+")

BALANCE_BEFORE_RE = re.compile(
    r"(?i)(?:avl\.?\s*bal(?:ance)?|avbl\.?\s*bal(?:ance)?|avail(?:able)?\.?\s*bal(?:ance)?|"
    r"clear\s*bal(?:ance)?|closing\s*bal(?:ance)?|updated\s*bal(?:ance)?|curr(?:ent)?\.?\s*bal(?:ance)?|\bbal(?:ance)?|"
    r"avl\.?\s*l(?:i?m(?:i?t)?)|credit\s*limit)\s*(?:is|of)?\s*[:=\-]?\s*(?:rs\.?|inr\.?|₹)?\s*$"
)

VOICE_DIALOGUE_RE = re.compile(
    r"(?i)^(?:hello\b|hi\s+(?:sir|ma'?am|ji)\b|namaste\b|namaskar\b|ji\s+namaskar|good\s+(?:morning|afternoon|evening)\b|main\s+[^\n]{0,30}\s+bol\s+raha)"
)

GENUINE_TXN_GUARD_RE = re.compile(
    r"(?i)\b(?:a/c\s*[x*\d]|acct\s*[x*\d]|credited\s+(?:to|by|for|with)\s+(?:your\s+)?(?:a/c|acct|rs|inr|₹)|"
    r"debited\s+(?:from|by|for|with)\s+(?:your\s+)?(?:a/c|acct|rs|inr|₹)|upi\s+ref(?:erence)?\s*(?:no\.?)?\s*\d{8,}|"
    r"avl\.?\s*bal(?:ance)?\s*[:=\-]?\s*(?:rs|inr|₹))\b"
)

PROMO_HINT_RE = re.compile(
    r"(?i)\b(?:cashback|offer|discount|voucher|coupon|pre-?approved|loan|win|scratch|hurry|free|apply\s+now|click|redeem|deal|sale|save|flat|upto|up\s+to)\b"
)

CONSUMER_ORDER_RECEIPT_RE = re.compile(
    r"(?i)\b(?:ride\s+completed|order\s+confirmed|for\s+your\s+(?:amazon|flipkart|bigbasket|swiggy|zomato|blinkit|zepto|rapido|uber|ola)\s+order)\b"
)

CLEAR_DEBIT_TEXT_RE = re.compile(
    r"(?i)\b(?:debited\s+from|deducted\s+from|withdrawn\s+from|spent\s+(?:on|at)|dr\.?\s+from|has\s+been\s+debited|is\s+debited)\b"
)
CLEAR_CREDIT_TEXT_RE = re.compile(
    r"(?i)\b(?:credited\s+to\s+(?:your\s+)?(?:a/c|acct|account)|has\s+been\s+credited|is\s+credited\s+(?:by|with|for)|received\s+(?:rs\.?|inr\.?|₹))\b"
)


def _norm_key(text: str) -> str:
    s = text.translate(INDIC_TO_ASCII).lower()
    s = re.sub(r"\s+", " ", s).strip()
    return hashlib.sha1(s.encode("utf-8")).hexdigest()[:16]


def _skel_key(text: str) -> str:
    s = text.translate(INDIC_TO_ASCII).lower()
    s = re.sub(r"\d+", "#", s)
    s = re.sub(r"\s+", " ", s).strip()
    return hashlib.sha1(s[:140].encode("utf-8")).hexdigest()[:16]


def _iter_jsonl(path: Path):
    """Iterate JSONL lines strictly on LF/CRLF (never splitting on Unicode \\u2028/\\u2029 inside strings)."""
    if not path.is_file():
        return
    with path.open(encoding="utf-8", errors="ignore") as fh:
        for line in fh:
            s = line.strip()
            if not s:
                continue
            try:
                yield json.loads(s)
            except Exception:
                continue


def load_holdout_fingerprints(ood_dir: Path) -> tuple[set[str], set[str]]:
    """Build exact + skeleton fingerprint sets of EVERY row in `ood_eval_holdout/` so ZERO holdout leaks into train."""
    exact_set: set[str] = set()
    skel_set: set[str] = set()
    if not ood_dir.is_dir():
        return exact_set, skel_set

    def add_txt(txt: str | None) -> None:
        if not txt or len(txt.strip()) < 8:
            return
        t = txt.strip()
        exact_set.add(_norm_key(t))
        skel_set.add(_skel_key(t))

    for p in sorted(ood_dir.glob("*")):
        if not p.is_file():
            continue
        if p.suffix == ".jsonl":
            for r in _iter_jsonl(p):
                add_txt(r.get("text") or r.get("sms") or r.get("message"))
        elif p.suffix == ".json":
            try:
                obj = json.loads(p.read_text(encoding="utf-8", errors="ignore"))
                cases = obj.get("cases") if isinstance(obj, dict) else (obj if isinstance(obj, list) else [])
                for c in cases:
                    if isinstance(c, dict):
                        add_txt(c.get("body") or c.get("text") or c.get("sms"))
            except Exception:
                continue
        elif p.suffix == ".csv":
            with p.open(encoding="utf-8", errors="ignore") as fh:
                for row in csv.DictReader(fh):
                    add_txt(row.get("text") or row.get("Msg") or row.get("sms"))
    return exact_set, skel_set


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

    norm = text.translate(INDIC_TO_ASCII)
    best: tuple[int, int] | None = None
    acct_before_re = re.compile(r"(?i)(?:[xX*]{1,6}|ending\s*(?:with\s*)?|a/c\s*(?:no\.?\s*)?|card\s*(?:no\.?\s*)?)\s*$")
    for m in re.finditer(r"(?<![0-9,])(\d{1,3}(?:,\d{2,3})+|\d+)(?:\.(\d{1,2}))?(?![0-9.,])", norm):
        s, e = m.span()
        if s >= 2 and norm[s - 1] == "." and norm[s - 2].isdigit():
            continue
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
    source_tag: str = "external",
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
    return {"text": text.strip(), "intent": intent, "spans": entities, "src": source_tag}


def load_finnai_v4(train_dir: Path) -> tuple[list[dict], list[dict]]:
    """Load Apache-2.0 finndot/finnai-slm-data-v4 clean Indian non-parser SMS.
    CRITICAL SCHEMA RULE: `gold.type == 'CREDIT'` in finndot means Credit Card SPEND -> PaySpeak DEBIT (1)!
    `INCOME` -> GENUINE_CREDIT (0), `EXPENSE` -> DEBIT (1), `{}` -> OTP_OR_INFO (3) or SPAM_OR_PROMO (4)."""
    out_train: list[dict] = []
    out_val: list[dict] = []
    for fname, target in (("finnai_v4_train_sms.jsonl", out_train), ("finnai_v4_val_sms.jsonl", out_val)):
        p = train_dir / fname
        if not p.is_file():
            continue
        for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
            if not line.strip():
                continue
            r = json.loads(line)
            tmpl = str(r.get("template_id") or "")
            if tmpl.lower().startswith("parser/"):
                continue
            text = (r.get("sms") or "").strip()
            if not (10 <= len(text) <= 380) or FOREIGN_CURR_RE.search(text):
                continue
            gold = r.get("gold") or {}
            gtype = str(gold.get("type") or "").upper().strip()

            if not gold or not gtype:
                tl = tmpl.lower()
                if COLLECT_RE.search(text):
                    target.append(_build_row(text, 2, source_tag="finnai_v4"))
                elif "promo" in tl or PROMO_HINT_RE.search(text):
                    target.append(_build_row(text, 4, source_tag="finnai_v4"))
                else:
                    target.append(_build_row(text, 3, source_tag="finnai_v4"))
                continue

            # Map finndot 5 types accurately
            if gtype == "INCOME":
                intent = 0
            elif gtype in ("EXPENSE", "CREDIT"):
                # CREDIT in finndot = Credit Card SPEND (DEBIT)!
                intent = 1
            elif gtype in ("TRANSFER", "INVESTMENT"):
                # Keep only if explicit past-tense debit/credit verb without ambiguity
                low = text.lower()
                if re.search(r"\b(?:debited|deducted|spent|paid|sent|withdrawn|dr\.?\s+from)\b", low) and not re.search(r"\bcredited\s+to\s+your\b", low):
                    intent = 1
                elif re.search(r"\b(?:credited\s+to\s+(?:your\s+)?a/c|received\s+(?:rs|inr|₹)|salary\s+credited)\b", low):
                    intent = 0
                else:
                    continue
            else:
                continue

            if NON_COMPLETED_RE.search(text):
                target.append(_build_row(text, 3, source_tag="finnai_v4"))
                continue
            amt_sp = _find_amount_span(text, gold.get("amount"))
            if amt_sp is None:
                continue
            snd_sp = _find_entity_span(text, gold.get("merchant"))
            app_sp = _find_entity_span(text, r.get("bank"))
            target.append(_build_row(text, intent, amt_sp, snd_sp, app_sp, None, source_tag="finnai_v4"))
    return out_train, out_val


def load_tarizvi(train_dir: Path) -> tuple[list[dict], list[dict]]:
    out_train: list[dict] = []
    out_val: list[dict] = []
    for fname, target in (("tarizvi_train.jsonl", out_train), ("tarizvi_val.jsonl", out_val)):
        p = train_dir / fname
        if not p.is_file():
            continue
        for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
            if not line.strip():
                continue
            r = json.loads(line)
            text = (r.get("text") or "").strip()
            meta = r.get("meta") or {}
            lbl = r.get("label") or {}
            if not (12 <= len(text) <= 360) or FOREIGN_CURR_RE.search(text):
                continue
            direction = (lbl.get("direction") or "").lower()
            if direction not in ("credit", "debit"):
                continue
            if NON_COMPLETED_RE.search(text):
                continue
            amt_sp = _find_amount_span(text, lbl.get("amount"))
            if amt_sp is None:
                continue
            intent = 0 if direction == "credit" else 1
            snd_sp = _find_entity_span(text, lbl.get("counterparty"))
            utr_sp = _find_entity_span(text, lbl.get("reference"))
            if meta.get("source") == "sms" or len(text) <= 140:
                target.append(_build_row(text, intent, amt_sp, snd_sp, None, utr_sp, source_tag="tarizvi"))
    return out_train, out_val


def load_meowniece_stage1(train_dir: Path) -> tuple[list[dict], list[dict]]:
    out_train: list[dict] = []
    out_val: list[dict] = []
    for fname, target in (("meowniece_train_curated.jsonl", out_train), ("meowniece_dev.jsonl", out_val)):
        p = train_dir / fname
        if not p.is_file():
            continue
        for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
            if not line.strip():
                continue
            r = json.loads(line)
            text = (r.get("sms") or "").strip()
            family = (r.get("family") or "").lower()
            gold = r.get("gold") or {}
            if not (10 <= len(text) <= 360) or FOREIGN_CURR_RE.search(text):
                continue
            if family in ("failed_txn", "otp", "bill_due", "scheduled_debit", "balance_info"):
                target.append(_build_row(text, 3, source_tag="meowniece"))
                continue
            if family == "promo":
                target.append(_build_row(text, 4, source_tag="meowniece"))
                continue
            if COLLECT_RE.search(text):
                target.append(_build_row(text, 2, source_tag="meowniece"))
                continue
            is_txn = bool(gold.get("is_transaction"))
            ttype = (gold.get("type") or "").lower()
            if is_txn and ttype in ("credit", "debit"):
                if NON_COMPLETED_RE.search(text) and family != "refund_reversal":
                    target.append(_build_row(text, 3, source_tag="meowniece"))
                    continue
                amt_sp = _find_amount_span(text, gold.get("amount"))
                if amt_sp is None:
                    continue
                intent = 0 if ttype == "credit" else 1
                snd_sp = _find_entity_span(text, gold.get("counterparty"))
                utr_sp = _find_entity_span(text, gold.get("reference"))
                target.append(_build_row(text, intent, amt_sp, snd_sp, None, utr_sp, source_tag="meowniece"))
            else:
                target.append(_build_row(text, 3, source_tag="meowniece"))
    return out_train, out_val


def load_finee(train_dir: Path, max_train: int = 24000, seed: int = 42) -> tuple[list[dict], list[dict]]:
    rng = random.Random(seed)

    def parse_file(p: Path) -> tuple[list[dict], list[dict], list[dict]]:
        credits, debits, infos = [], [], []
        if not p.is_file():
            return credits, debits, infos
        for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
            if not line.strip():
                continue
            try:
                obj = json.loads(line)
                msgs = obj.get("messages") or []
                if len(msgs) < 3:
                    continue
                user_msg = msgs[1].get("content") or ""
                text = user_msg.split("\n\n", 1)[-1].strip()
                if not (12 <= len(text) <= 360) or FOREIGN_CURR_RE.search(text):
                    continue
                lbl = json.loads(msgs[2].get("content") or "{}")
            except Exception:
                continue
            status = str(lbl.get("status") or "").lower()
            if status in ("failed", "declined", "pending", "cancelled", "reversed"):
                infos.append(_build_row(text, 3, source_tag="finee"))
                continue
            if COLLECT_RE.search(text):
                continue
            if NON_COMPLETED_RE.search(text):
                if not (str(lbl.get("type") or "").lower() == "credit" and "refund" in text.lower() and "will be refunded" not in text.lower()):
                    infos.append(_build_row(text, 3, source_tag="finee"))
                    continue
            ttype = str(lbl.get("type") or "").lower()
            if ttype not in ("credit", "debit"):
                continue
            # Upstream Ranjit0034/finee-dataset has ~840 P2P transfer rows saying "debited from A/c"
            # mislabeled as type="credit" (and occasional inverse). Enforce strict lexical direction sanity!
            has_clear_dr = bool(CLEAR_DEBIT_TEXT_RE.search(text))
            has_clear_cr = bool(CLEAR_CREDIT_TEXT_RE.search(text))
            if ttype == "credit" and has_clear_dr and not has_clear_cr:
                ttype = "debit"
            elif ttype == "debit" and has_clear_cr and not has_clear_dr:
                ttype = "credit"
            amt_sp = _find_amount_span(text, lbl.get("amount"))
            if amt_sp is None:
                continue
            intent = 0 if ttype == "credit" else 1
            snd_sp = _find_entity_span(text, lbl.get("beneficiary") or lbl.get("merchant") or lbl.get("vpa"))
            utr_sp = _find_entity_span(text, lbl.get("reference"))
            app_sp = _find_entity_span(text, lbl.get("bank"))
            row = _build_row(text, intent, amt_sp, snd_sp, app_sp, utr_sp, source_tag="finee")
            (credits if intent == 0 else debits).append(row)
        return credits, debits, infos

    tr_c, tr_d, tr_i = parse_file(train_dir / "finee_train_sample.jsonl")
    rng.shuffle(tr_c); rng.shuffle(tr_d); rng.shuffle(tr_i)
    half = max_train // 2
    out_train = tr_c[:half] + tr_d[:half] + tr_i[:2000]

    va_c, va_d, va_i = parse_file(train_dir / "finee_valid.jsonl")
    rng.shuffle(va_c); rng.shuffle(va_d); rng.shuffle(va_i)
    out_val = va_c[:1500] + va_d[:1500] + va_i[:400]
    return out_train, out_val


def load_cashbuddy_train(train_dir: Path, max_rows: int = 24000, seed: int = 42) -> list[dict]:
    """Load Apache-2.0 CashBuddy train split (29 UPI tray formats + 17 negative classes)."""
    p = train_dir / "cashbuddy_train.jsonl"
    if not p.is_file():
        return []
    rng = random.Random(seed)
    pos_rows: list[dict] = []
    neg_rows: list[dict] = []
    for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
        if not line.strip():
            continue
        r = json.loads(line)
        text = (r.get("text") or "").strip()
        title = (r.get("title") or "").strip()
        if not text:
            continue
        # Preserve multi-line title + text framing for UPI/bank app notifications when title adds context
        full_text = text
        if title and title.lower() not in text.lower() and r.get("source_type") in ("UPI_APP", "APP_NOTIFICATION", "BANK_APP"):
            full_text = f"{title}\n{text}"
        if not (8 <= len(full_text) <= 380) or FOREIGN_CURR_RE.search(full_text):
            continue

        is_txn = bool(r.get("is_transaction"))
        if not is_txn:
            nt = str(r.get("negative_type") or "").upper()
            if nt == "COLLECT_REQUEST" or COLLECT_RE.search(full_text):
                neg_rows.append(_build_row(full_text, 2, source_tag="cashbuddy"))
            elif nt in ("OTP", "BALANCE_ONLY", "FAILED_TXN", "PENDING_TXN", "REVERSED", "MANDATE", "STATEMENT", "CREDIT_SCORE"):
                neg_rows.append(_build_row(full_text, 3, source_tag="cashbuddy"))
            else:
                # PROMO, BANK_PROMO, REWARD, ORDER_STATUS, CHAT_SUMMARY, SOCIAL, NEWS_JOB, GENERIC
                neg_rows.append(_build_row(full_text, 4, source_tag="cashbuddy"))
            continue

        # Skip ambiguous consumer order receipts that say "Payment of ₹X received for your Amazon order"
        if CONSUMER_ORDER_RECEIPT_RE.search(full_text):
            continue
        if NON_COMPLETED_RE.search(full_text):
            neg_rows.append(_build_row(full_text, 3, source_tag="cashbuddy"))
            continue
        ttype = str(r.get("txn_type") or "").upper()
        if ttype not in ("CREDIT", "DEBIT"):
            continue
        amt_sp = _find_amount_span(full_text, r.get("amount"))
        if amt_sp is None:
            continue
        intent = 0 if ttype == "CREDIT" else 1
        snd_sp = _find_entity_span(full_text, r.get("merchant_canonical"))
        utr_sp = _find_entity_span(full_text, r.get("utr"))
        app_sp = _find_entity_span(full_text, title if title not in ("Card Alert", "SMS") else r.get("bank"))
        pos_rows.append(_build_row(full_text, intent, amt_sp, snd_sp, app_sp, utr_sp, source_tag="cashbuddy"))

    rng.shuffle(pos_rows)
    rng.shuffle(neg_rows)
    half = max_rows // 2
    return pos_rows[:half] + neg_rows[:half]


def load_indian_promo_and_scam_negatives(train_dir: Path, seed: int = 42) -> list[dict]:
    """Load real Indian telecom promo SMS + verified scam/Bangla promo negatives (MIT/Apache-2.0/CC-BY-4.0)."""
    rng = random.Random(seed)
    rows: list[dict] = []

    # 1. junioralive_train.jsonl (MIT — REAL Indian telecom promo SMS!)
    for r in _iter_jsonl(train_dir / "junioralive_train.jsonl"):
        txt = (r.get("text") or "").strip()
        if not (10 <= len(txt) <= 360):
            continue
        if r.get("label") == "spam":
            # Upweight real Indian telecom promos 4x because they are gold-standard real FP traps!
            for _ in range(4):
                rows.append(_build_row(txt, 4, source_tag="junioralive_real_promo"))
        elif not GENUINE_TXN_GUARD_RE.search(txt):
            rows.append(_build_row(txt, 4, source_tag="junioralive_ham"))

    # 2. anmol_scam_ham_india.csv (Apache-2.0)
    p_anm = train_dir / "anmol_scam_ham_india.csv"
    if p_anm.is_file():
        with p_anm.open(encoding="utf-8", errors="ignore") as fh:
            for r in csv.DictReader(fh):
                txt = (r.get("text") or "").strip()
                lbl = (r.get("label") or "").strip().lower()
                if not (10 <= len(txt) <= 360):
                    continue
                if lbl == "spam":
                    rows.append(_build_row(txt, 4, source_tag="anmol_spam"))
                elif lbl == "ham" and not GENUINE_TXN_GUARD_RE.search(txt):
                    rows.append(_build_row(txt, 4, source_tag="anmol_ham"))

    # 3. ysangam_indian_cyber_scam.csv (Apache-2.0 — strictly concise non-voice-dialogue scams!)
    p_ysa = train_dir / "ysangam_indian_cyber_scam.csv"
    if p_ysa.is_file():
        ysa_kept = []
        with p_ysa.open(encoding="utf-8", errors="ignore") as fh:
            for r in csv.DictReader(fh):
                if str(r.get("label") or "").strip() != "1":
                    continue
                txt = (r.get("text") or "").strip()
                if not (15 <= len(txt) <= 280):
                    continue
                if VOICE_DIALOGUE_RE.search(txt):
                    continue
                ysa_kept.append(_build_row(txt, 4, source_tag="ysangam_scam"))
        rng.shuffle(ysa_kept)
        rows.extend(ysa_kept[:1200])

    # 4. ridham_groq_scam.jsonl (CC-BY-4.0 — groq/openai/gpt-oss-120b scam rows)
    for r in _iter_jsonl(train_dir / "ridham_groq_scam.jsonl"):
        txt = (r.get("text") or "").strip()
        if 10 <= len(txt) <= 360:
            intent = 3 if str(r.get("scam_type") or "").lower() == "fake_bank_otp" else 4
            for _ in range(3):
                rows.append(_build_row(txt, intent, source_tag="ridham_groq"))

    # 5. bttc_bangla_promo_spam.jsonl (CC-BY-4.0 — Bangla SMS PROMO & SPAM)
    p_bttc = train_dir / "bttc_bangla_promo_spam.jsonl"
    if p_bttc.is_file():
        bttc_kept = []
        with p_bttc.open(encoding="utf-8", errors="ignore") as fh:
            for ln in fh:
                if not ln.strip():
                    continue
                try:
                    r = json.loads(ln)
                except Exception:
                    continue
                txt = (r.get("text") or "").strip()
                if 10 <= len(txt) <= 340 and not GENUINE_TXN_GUARD_RE.search(txt):
                    bttc_kept.append(_build_row(txt, 4, source_tag="bttc_bangla_promo"))
        rng.shuffle(bttc_kept)
        rows.extend(bttc_kept[:1500])

    return rows


def load_wide_oss_and_real_indian_sms(train_dir: Path, seed: int = 42) -> list[dict]:
    """Load newly harvested MIT/Apache-2.0 datasets & wide OSS bank SMS parser fixtures (v11):
    - gandharvbakshi/SMS-dataset-sample-10k (MIT, 80% skeleton-disjoint real Indian inbox SMS)
    - shariul-islam/bengali-sms-smishing-dataset (MIT, BN/Banglish/CodeMix smish/promo/normal)
    - alusci/sms-otp-spam-dataset (MIT, diverse OTP SMS)
    - avksr/PhishLens (MIT, benchmark_60 Indian scams & legit bank SMS)
    - 10 verified MIT/Apache-2.0 GitHub bank/UPI SMS parser test suites (upweighted 4x for multi-bank coverage)"""
    rows: list[dict] = []

    def _ground_row(txt: str, intent: int, src: str) -> dict | None:
        if not (10 <= len(txt) <= 380) or FOREIGN_CURR_RE.search(txt):
            return None
        if intent in (0, 1):
            if NON_COMPLETED_RE.search(txt):
                return _build_row(txt, 3, source_tag=src)
            # Locate first verified currency amount span (not inside balance clause)
            m = re.search(r"(?i)(?:₹|rs\.?|inr\.?)\s*(\d{1,3}(?:,\d{2,3})+|\d+)(?:\.(\d{1,2}))?", txt)
            if not m:
                return None
            amt_val = m.group(1) + (f".{m.group(2)}" if m.group(2) else "")
            amt_sp = _find_amount_span(txt, amt_val)
            if amt_sp is None:
                return None
            return _build_row(txt, intent, amount_span=amt_sp, source_tag=src)
        return _build_row(txt, intent, source_tag=src)

    # 1. gandharv_real_indian_sms_train.jsonl (MIT — REAL Indian inbox SMS with DLT headers!)
    for r in _iter_jsonl(train_dir / "gandharv_real_indian_sms_train.jsonl"):
        built = _ground_row((r.get("text") or "").strip(), int(r.get("intent", 3)), "gandharv_10k_mit")
        if built:
            rows.append(built)

    # 2. shariul_bengali_smish_train.jsonl (MIT — balanced sample of 1,200 so Bengali script prior stays balanced!)
    sh_kept = []
    for r in _iter_jsonl(train_dir / "shariul_bengali_smish_train.jsonl"):
        built = _ground_row((r.get("text") or "").strip(), int(r.get("intent", 4)), "shariul_bengali_mit")
        if built:
            sh_kept.append(built)
    rng = random.Random(seed)
    rng.shuffle(sh_kept)
    rows.extend(sh_kept[:1200])

    # 3. alusci_otp_train.jsonl (MIT — diverse OTP SMS)
    for r in _iter_jsonl(train_dir / "alusci_otp_train.jsonl"):
        built = _ground_row((r.get("text") or "").strip(), 3, "alusci_otp_mit")
        if built:
            rows.append(built)

    # 4. phishlens_benchmark_60.jsonl (MIT — upweighted 3x)
    for r in _iter_jsonl(train_dir / "phishlens_benchmark_60.jsonl"):
        built = _ground_row((r.get("text") or "").strip(), int(r.get("intent", 4)), "phishlens_mit")
        if built:
            for _ in range(3):
                rows.append(built)

    # 5. wide_oss_bank_sms_train.jsonl (10 MIT/Apache-2.0 Indian bank SMS parser test suites — upweighted 4x!)
    for r in _iter_jsonl(train_dir / "wide_oss_bank_sms_train.jsonl"):
        built = _ground_row((r.get("text") or "").strip(), int(r.get("intent", 3)), r.get("src") or "wide_oss_sms")
        if built:
            for _ in range(4):
                rows.append(built)

    # 6. wide_oss_wave2_train.jsonl (Wave 2: 10 more MIT/Apache-2.0 repos + DarkNeuronAI MIT spam!)
    for r in _iter_jsonl(train_dir / "wide_oss_wave2_train.jsonl"):
        src = r.get("src") or "wide_oss_wave2"
        built = _ground_row((r.get("text") or "").strip(), int(r.get("intent", 3)), src)
        if built:
            mult = 3 if src.startswith("oss2_") else 1
            for _ in range(mult):
                rows.append(built)

    return rows


def load_all_external_splits(ext_root: Path, seed: int = 42) -> tuple[list[dict], list[dict]]:
    """Return `(external_train_rows, external_val_rows)` strictly deduplicated against `ood_eval_holdout/`."""
    train_dir = ext_root / "train_pool"
    ood_dir = ext_root / "ood_eval_holdout"
    if not train_dir.is_dir():
        return [], []

    holdout_exact, holdout_skel = load_holdout_fingerprints(ood_dir)
    print(f"Loaded {len(holdout_exact)} exact / {len(holdout_skel)} skeleton OOD holdout fingerprints for leakage guard.")

    f_tr, f_va = load_finnai_v4(train_dir)
    t_tr, t_va = load_tarizvi(train_dir)
    m_tr, m_va = load_meowniece_stage1(train_dir)
    fe_tr, fe_va = load_finee(train_dir, max_train=24000, seed=seed)
    cb_tr = load_cashbuddy_train(train_dir, max_rows=24000, seed=seed)
    pr_tr = load_indian_promo_and_scam_negatives(train_dir, seed=seed)
    wo_tr = load_wide_oss_and_real_indian_sms(train_dir, seed=seed)

    raw_train = f_tr + t_tr + m_tr + fe_tr + cb_tr + pr_tr + wo_tr
    raw_val = f_va + t_va + m_va + fe_va

    # Strictly strip ANY row matching an exact or skeleton fingerprint in ood_eval_holdout/!
    dropped_leak = 0
    seen_val_exact: set[str] = set()
    clean_val: list[dict] = []
    for row in raw_val:
        ek = _norm_key(row["text"])
        sk = _skel_key(row["text"])
        if ek in holdout_exact or sk in holdout_skel:
            dropped_leak += 1
            continue
        seen_val_exact.add(ek)
        clean_val.append(row)

    clean_train: list[dict] = []
    for row in raw_train:
        ek = _norm_key(row["text"])
        sk = _skel_key(row["text"])
        if ek in holdout_exact or sk in holdout_skel or ek in seen_val_exact:
            dropped_leak += 1
            continue
        clean_train.append(row)

    tr_counts = Counter(r["src"] for r in clean_train)
    tr_intents = Counter(r["intent"] for r in clean_train)
    print(f"External TRAIN ingested: {len(clean_train)} rows (dropped {dropped_leak} holdout/val collisions)")
    print("  By source :", dict(tr_counts))
    print("  By intent :", dict(sorted(tr_intents.items())))
    print(f"External VAL   ingested: {len(clean_val)} rows | intents={dict(sorted(Counter(r['intent'] for r in clean_val).items()))}")
    return clean_train, clean_val


if __name__ == "__main__":
    ext_root = Path(__file__).resolve().parent / "data" / "external_datasets"
    load_all_external_splits(ext_root)
