#!/usr/bin/env python3
"""Train PaySpeak ONNX NER v10: 100% MIT-licensed Joint Intent + BIO NER neural model in pure NumPy,
export directly to ONNX (opset 17), quantize to INT8, fit post-quantization temperature calibration,
and verify accuracy via onnxruntime across held-out OOD benchmarks.

Exact ONNX Graph Contract matching Android `OnnxPaymentNerEngine.kt`:
  Inputs:
    - input_ids      : int64 [batch, seq]
    - attention_mask : int64 [batch, seq]
  Outputs:
    - intent_logits  : float32 [batch, 5]       (GENUINE_CREDIT, DEBIT, COLLECT, OTP_INFO, SPAM)
    - ner_logits     : float32 [batch, seq, 9]  (O, B/I-AMOUNT, B/I-SENDER, B/I-APP, B/I-UTR)

v10 Upgrades:
  1. Expanded Class-Balanced Structural + Subword WordPiece Vocab (max_vocab=4000) with all 5 Indic digit
     sets (Devanagari, Gujarati, Bengali, Kannada, Telugu) and frequent English/domain suffixes (`##ing`,
     `##ed`, `##s`, `##back`, `##card`, etc.) — 100% parity with Kotlin `WordPieceTokenizer.kt`.
  2. Per-Epoch Aligned OOV / Char-Shatter Dropout (12%) across all 5 intent classes (protecting amounts/
     currency/digits) so unseen promo words never shortcut-trigger GENUINE_CREDIT.
  3. Asymmetric Cost-Weighted Cross-Entropy Loss penalizing non-txn -> CREDIT/DEBIT false positives.
  4. Post-Quantization Scalar Temperature Calibration (`Div(intent_logits_raw, c_temp)`) fitted directly on
     INT8-quantized logits over template-disjoint `cal.jsonl`.
  5. Integrated 11-suite held-out OOD evaluation (`eval_ood_benchmarks.py`) with realistic OOD quality gates.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import time
import unicodedata
import zipfile
from collections import Counter
from pathlib import Path

import numpy as np
import onnx
from onnx import TensorProto, helper
import onnxruntime as ort
from onnxruntime.quantization import QuantType, quantize_dynamic

INTENT_LABELS = ["GENUINE_CREDIT", "DEBIT", "COLLECT_REQUEST", "OTP_OR_INFO", "SPAM_OR_PROMO"]
NER_LABELS = ["O", "B-AMOUNT", "I-AMOUNT", "B-SENDER", "I-SENDER", "B-APP", "I-APP", "B-UTR", "I-UTR"]
NER_TO_ID = {label: idx for idx, label in enumerate(NER_LABELS)}

MAX_SEQ_LEN = 192
RES_SCALE = np.float32(0.70710678)

# Core structural banking/UPI/action/footer words that MUST NEVER be excluded by entity_words!
CORE_STRUCTURAL_WHITELIST = {
    "upi", "neft", "imps", "rtgs", "nach", "ecs", "atm", "pos", "vpa", "utr", "rrn", "ref", "refno",
    "txn", "txnid", "mref", "ifsc", "kyc", "otp", "pin", "mpin", "cvv", "emi", "sip", "fd", "rd",
    "rs", "inr", "rupees", "rupee", "cr", "dr", "dt", "ac", "acct", "account", "card", "wallet", "bank",
    "credited", "credit", "debited", "debit", "received", "receive", "paid", "pay", "payment", "payments",
    "sent", "send", "transferred", "transfer", "trf", "deposited", "deposit", "withdrawn", "withdrawal",
    "spent", "deducted", "added", "got", "refund", "refunded", "reversed", "reversal", "failed", "declined",
    "pending", "expired", "cancelled", "canceled", "rejected", "unsuccessful", "successful", "successfully",
    "requested", "request", "collect", "approve", "approving", "bill", "due", "min", "minimum", "statement",
    "generated", "balance", "bal", "avl", "avlbal", "avbl", "available", "avail", "clear", "new", "updated",
    "total", "limit", "lmt", "outstanding", "settlement", "settled", "instant", "summary", "daily", "weekly",
    "cashback", "scratch", "reward", "rewards", "bonus", "offer", "loan", "approved", "pre", "win", "won",
    "claim", "unlock", "click", "tap", "apply", "recharge", "topup", "mandate", "autopay", "standing",
    "instruction", "scheduled", "upcoming", "will", "not", "never", "share", "dispute", "block", "call",
    "report", "sms", "note", "remark", "remarks", "split", "dinner", "from", "to", "by", "for", "with",
    "via", "thru", "through", "into", "in", "on", "at", "of", "is", "has", "been", "was", "have", "you",
    "your", "ur", "dear", "customer", "user", "alert", "update", "info", "money", "amount", "salary",
    "interest", "paytm", "phonepe", "google", "gpay", "bharatpe", "bhim", "amazon", "cred", "whatsapp",
    "mobikwik", "fampay", "famapp", "navi", "slice", "jupiter", "payzapp", "freecharge", "super", "business",
    "hdfc", "sbi", "icici", "axis", "kotak", "pnb", "bob", "canara", "union", "boi", "iob", "uco", "idbi",
    "idfc", "first", "indusind", "federal", "yes", "rbl", "bandhan", "equitas", "au", "ippb", "posb",
    "airtel", "jio", "fino", "nsdl", "saraswat", "mahabk", "maha", "rummy", "rummycircle", "winzo", "dream11",
    "flipkart", "swiggy", "zomato", "netflix", "uber", "ola", "myntra", "blinkit", "zepto", "dmart",
    "razorpay", "cashfree", "payu", "ccavenue", "billdesk", "instamojo", "juspay", "easebuzz", "stripe", "paypal",
    "bharatqr", "bbps", "aeps", "gramin", "grameen", "cooperative", "sahakari", "ujjivan", "jana", "suryoday",
    "utkarsh", "esaf", "shivalik", "unity", "capital", "fincare", "karur", "kvb", "sib", "cub", "csb", "dcb",
    "tmb", "jkbank", "dhanlaxmi", "psb", "groww", "khatabook", "moneyview", "shriram", "bajaj", "pop", "cheq",
    "indmoney", "onecard", "niyo", "scapia", "tide", "link", "secure", "paylater", "simpl", "lazypay",
    "प्राप्त", "जमा", "हुआ", "हुए", "मिला", "मिले", "भेजे", "खाते", "भुगतान", "नहीं", "डेबिट", "कटे",
    "मिळाले", "झाले", "कडून", "मळ्यात", "મળ્યા", "જમા", "পেয়েছেন", "জমা", "ಬಂದಿದೆ", "ಜಮಾ", "వచ్చాయి", "జమ",
    "bheje", "aapko", "ne", "mile", "mahanagar", "gsmcbl", "blockupi", "fwd", "complete", "completed",
    "virtual", "address", "mob", "bk", "fastag", "toll", "biller", "autodebit", "umrn", "dr", "cr",
    # v10 promo / non-txn / multi-bank / Indic structural coverage
    "discount", "voucher", "vouchers", "coupon", "coupons", "flight", "flights", "train", "movie", "movies",
    "nfo", "ipo", "asba", "supercoins", "neucoins", "coins", "points", "grab", "deal", "deals", "borrow",
    "save", "saving", "savings", "free", "flat", "off", "extra", "upto", "up", "redeem", "exclusive",
    "limited", "hurry", "expires", "expiring", "expire", "expired", "congratulations", "congrats", "eligible",
    "activate", "upgrade", "invite", "refer", "referral", "streak", "wishlist", "cart", "shop", "shopping",
    "store", "ticket", "tickets", "insurance", "renew", "renewal", "cibil", "score", "report", "invest",
    "investment", "mutual", "fund", "funds", "shares", "portfolio", "gold", "postpaid", "jumbo", "disbursal",
    "collateral", "commission", "smartemi", "convert", "max", "trxn", "repayment", "bobcard", "amex",
    "charged", "charge", "charges", "purchase", "purchased", "hsbc", "scb", "standard", "chartered", "dbs",
    "karnataka", "pluxee", "cheque", "chq", "tds", "fee", "fees", "blocked", "circle", "sanctioned",
    "enhanced", "internship", "job", "jobs", "ctc", "lpa", "sucessful", "credt", "used", "using", "made",
    "today", "monthly", "yearly", "zero", "down", "percent", "starting", "start", "earn", "earned", "earning",
    "assured", "chance", "worth", "waiting", "ready", "away", "clicks", "click", "mins", "seconds", "sec",
    "instant", "personal", "business", "credit", "card", "debit", "lite", "supercash", "xtra", "insights",
    "collection", "collected", "transactions", "order", "confirmed", "initiated", "delivery", "delivered",
    "shipped", "pack", "plan", "data", "weekend", "festive", "season", "sale", "store", "code", "apply",
    "tonight", "midnight", "tomorrow", "beneficiary", "towards", "ending", "end", "no", "number", "txns",
    "लोन", "पर्सनल", "छूट", "ऑफर", "कैशबैक", "अर्ज", "मंजूर", "शुरू", "सुरू", "परतावा", "શિક્ષણ",
    "લોન", "ડિસ્કાઉન્ટ", "ઓફર", "અરજી", "ખાતા", "ઉધાર", "બેલેન્સ", "शिल्लक", "लোন", "আবেদন",
    "ಲೋನ್", "ಅರ್ಜಿ", "లోన్", "దరఖాస్తు",
    # v12 credit card & multi-currency structural vocabulary
    "usd", "eur", "gbp", "aed", "sgd", "aud", "cad", "jpy", "dhs", "dollar", "dollars",
    "euro", "euros", "pound", "pounds", "dirham", "dirhams", "yen", "forex", "international",
    "visa", "mastercard", "rupay", "diners", "swipe", "contactless", "tap", "merchant",
    "cardholder", "back", "wire", "payout", "wise", "upwork", "paypal", "openai", "anthropic",
    "github", "cloudflare", "spotify", "airbnb", "booking", "emirates", "unauthorized", "authorized",
    "approved", "usage", "disabled", "increased", "hotel", "hotels", "croma", "tanishq", "starbucks",
}

COMMON_SUBWORD_SUFFIXES = [
    "##ing", "##ed", "##s", "##es", "##er", "##ers", "##ly", "##tion", "##ation", "##ment",
    "##al", "##able", "##ful", "##less", "##ness", "##ity", "##ive", "##ous", "##ary", "##ory",
    "##back", "##pay", "##card", "##bank", "##coin", "##coins", "##loan", "##emi", "##upi", "##bill",
    "##cash", "##free", "##off", "##sale", "##deal", "##shop", "##app", "##lite", "##now", "##day",
]


def is_ignored_format_char(ch: str) -> bool:
    """Invisible Unicode format controls (Cf: LRM, RLM, ZWSP, ZWNJ, ZWJ, BOM) skipped identically in Kotlin."""
    return unicodedata.category(ch) == "Cf"


def is_punct_or_symbol(ch: str) -> bool:
    if ch == "₹":
        return True
    cat = unicodedata.category(ch)
    return cat.startswith(("P", "S"))


def basic_tokenize_with_spans(text: str) -> list[tuple[str, tuple[int, int]]]:
    """Exact mirror of Kotlin WordPieceTokenizer.basicTokenizeWithSpans()."""
    out: list[tuple[str, tuple[int, int]]] = []
    i, n = 0, len(text)
    while i < n:
        ch = text[i]
        if ch.isspace() or is_ignored_format_char(ch):
            i += 1
        elif is_punct_or_symbol(ch):
            out.append((ch, (i, i + 1)))
            i += 1
        else:
            start = i
            while i < n and not text[i].isspace() and not is_ignored_format_char(text[i]) and not is_punct_or_symbol(text[i]):
                i += 1
            out.append((text[start:i], (start, i)))
    return out


def build_structural_vocab(train_rows: list[dict], max_vocab: int = 4000) -> dict[str, int]:
    """Build a class-balanced structural + subword WordPiece vocab excluding dynamic person names
    while ALWAYS preserving CORE_STRUCTURAL_WHITELIST, frequent suffixes, and all 7 Indian scripts
    including all 5 PaySpeak native Indic digit ranges."""
    entity_words: set[str] = set()
    class_counts: list[Counter[str]] = [Counter() for _ in range(len(INTENT_LABELS))]
    total_counts: Counter[str] = Counter()

    for row in train_rows:
        text = row["text"]
        intent = int(row.get("intent", 0))
        spans = row.get("spans", [])
        for tok, (s, e) in basic_tokenize_with_spans(text):
            low = tok.lower()
            if any(ch.isdigit() for ch in low):
                continue
            in_dynamic_span = any(
                sp["label"] in ("SENDER", "AMOUNT", "UTR") and s >= sp["start"] and e <= sp["end"]
                for sp in spans
            )
            if in_dynamic_span and low not in CORE_STRUCTURAL_WHITELIST:
                entity_words.add(low)
                continue
            if len(low) >= 2:
                class_counts[intent][low] += 1
                total_counts[low] += 1

    vocab = {"[PAD]": 0, "[UNK]": 1, "[CLS]": 2, "[SEP]": 3}

    # All ASCII digits/letters/punctuation + international currency symbols + all 7 PaySpeak Indian scripts!
    ascii_chars = "0123456789abcdefghijklmnopqrstuvwxyz₹$€£¥.,;:/-@()*?!%+'\"&_#—–=[]|\\"
    devanagari = "अआइईउऊएऐओऔकखगघङचछजझञटठडढणतथदधनपफबभमयरलळवशषसहॉािीुूृेैोौ्ंँः़०१२३४५६७८९ॲ"
    gujarati = "અઆઇઈઉઊએઐઓઔકખગઘચછજઝટઠડઢણતથદધનપફબભમયરલળવશષસહાિીુૂૃેૈોૌ્ંઃઁઍઑ૦૧૨૩૪૫૬૭૮૯"
    bengali = "অআইঈউঊএঐওঔকখগঘচছজঝটঠডঢণতথদধনপফবভমযরলশষসহািীুূৃেৈোৌ্ংঃঁ০১২৩৪৫৬৭৮৯\u09df\u09dc\u09dd\u09bc"
    kannada = "ಅಆಇಈಉಊಎಏಐಒಓಔಕಖಗಘಚಛಜಝಟಠಡಢಣತಥದಧನಪಫಬಭಮಯರಲಳವಶಷಸಹಾಿೀುೂೃೆೇೈೊೋೌ್ಂಃ೦೧೨೩೪೫೬೭೮೯"
    telugu = "అఆఇఈఉఊఎఏఐఒఓఔకఖగఘచఛజఝటఠడఢణతథదధనపఫబభమయరలళవశషసహాిీుూృెేైొోౌ్ంః౦౧౨౩౪౫౬౭౮౯"
    tamil = "அஆஇஈஉஊஎஏஐஒஓஔகஙசஞடணதநனபமயரறலளழவஶஷஸஹாிீுூெேைொோௌ்"

    for ch in ascii_chars + devanagari + gujarati + bengali + kannada + telugu + tamil:
        if ch not in vocab:
            vocab[ch] = len(vocab)
        sub = f"##{ch}"
        if sub not in vocab:
            vocab[sub] = len(vocab)

    # Always reserve frequent WordPiece suffixes & CORE_STRUCTURAL_WHITELIST first!
    for suf in COMMON_SUBWORD_SUFFIXES:
        if len(vocab) >= max_vocab:
            break
        if suf not in vocab:
            vocab[suf] = len(vocab)

    for w in sorted(CORE_STRUCTURAL_WHITELIST):
        if len(vocab) >= max_vocab:
            break
        if w not in vocab:
            vocab[w] = len(vocab)

    # Class-balanced round-robin selection across all 5 intent classes (protects promo/OTP/collect vocab!)
    ranked_per_cls = [
        [w for w, f in c.most_common(max_vocab) if f >= 6 and w not in entity_words and w not in vocab]
        for c in class_counts
    ]
    cursors = [0] * len(INTENT_LABELS)
    # Round-robin giving slightly higher quota to promo/OTP/collect while keeping credit/debit rich
    cls_cycle = [4, 3, 2, 0, 1, 4, 0, 1]
    made_progress = True
    while len(vocab) < max_vocab and made_progress:
        made_progress = False
        for c_idx in cls_cycle:
            if len(vocab) >= max_vocab:
                break
            lst = ranked_per_cls[c_idx]
            while cursors[c_idx] < len(lst):
                w = lst[cursors[c_idx]]
                cursors[c_idx] += 1
                if w not in vocab:
                    vocab[w] = len(vocab)
                    made_progress = True
                    break

    # Backfill any remaining slots by global frequency
    for word, freq in total_counts.most_common(max_vocab * 2):
        if len(vocab) >= max_vocab:
            break
        if freq < 6 or word in entity_words:
            continue
        if word not in vocab:
            vocab[word] = len(vocab)
    return vocab


def wordpiece_tokenize(text: str, vocab: dict[str, int], max_len: int = MAX_SEQ_LEN) -> tuple[list[int], list[tuple[int, int]]]:
    """Exact mirror of Kotlin WordPieceTokenizer.tokenize()."""
    cls_id, sep_id, unk_id = vocab["[CLS]"], vocab["[SEP]"], vocab["[UNK]"]
    ids = [cls_id]
    spans: list[tuple[int, int]] = [(-1, -1)]

    for raw_word, (base_s, base_e) in basic_tokenize_with_spans(text):
        word = raw_word.lower()
        if len(word) > 64:
            if len(ids) < max_len - 1:
                ids.append(unk_id)
                spans.append((base_s, base_e))
            continue

        len_changed = len(word) != len(raw_word)
        start = 0
        sub_out: list[tuple[int, tuple[int, int]]] = []
        is_bad = False
        while start < len(word):
            end = len(word)
            matched = None
            while start < end:
                sub = f"##{word[start:end]}" if start > 0 else word[start:end]
                if sub in vocab:
                    matched = vocab[sub]
                    break
                end -= 1
            if matched is None:
                is_bad = True
                break
            sp = (base_s, base_e) if len_changed else (base_s + start, base_s + end)
            sub_out.append((matched, sp))
            start = end

        if is_bad:
            sub_out = [(unk_id, (base_s, base_e))]

        for sid, sp in sub_out:
            if len(ids) >= max_len - 1:
                break
            ids.append(sid)
            spans.append(sp)
        if len(ids) >= max_len - 1:
            break

    ids.append(sep_id)
    spans.append((-1, -1))
    return ids, spans


PROTECTED_SHATTER_WORDS = {"₹", "rs", "inr", "rupees", "rupee"}


def _wordpiece_tokenize_with_dropout(
    text: str,
    vocab: dict[str, int],
    max_len: int = MAX_SEQ_LEN,
    oov_shatter_prob: float = 0.0,
    amount_spans: list[tuple[int, int]] | None = None,
    rng: np.random.Generator | None = None,
) -> tuple[list[int], list[tuple[int, int]]]:
    """Tokenize with optional aligned OOV char-shatter dropout during training.
    Protects currency symbols, digits, and AMOUNT spans so numeric extraction stays sharp while
    breaking the v9 shortcut that treated any char-shattered OOV word as a dynamic sender name."""
    if oov_shatter_prob <= 0.0 or rng is None:
        return wordpiece_tokenize(text, vocab, max_len=max_len)

    cls_id, sep_id, unk_id = vocab["[CLS]"], vocab["[SEP]"], vocab["[UNK]"]
    ids = [cls_id]
    spans: list[tuple[int, int]] = [(-1, -1)]
    amt_spans = amount_spans or []

    for raw_word, (base_s, base_e) in basic_tokenize_with_spans(text):
        word = raw_word.lower()
        if len(word) > 64:
            if len(ids) < max_len - 1:
                ids.append(unk_id)
                spans.append((base_s, base_e))
            continue

        len_changed = len(word) != len(raw_word)
        in_amt = any(base_s >= a_s and base_e <= a_e for a_s, a_e in amt_spans)
        can_shatter = (
            len(word) >= 3
            and word not in PROTECTED_SHATTER_WORDS
            and not in_amt
            and not any(ch.isdigit() for ch in word)
            and not is_punct_or_symbol(word[0])
        )
        force_char = can_shatter and float(rng.random()) < oov_shatter_prob

        sub_out: list[tuple[int, tuple[int, int]]] = []
        if force_char:
            is_bad = False
            for idx_c, ch in enumerate(word):
                tok = f"##{ch}" if idx_c > 0 else ch
                tid = vocab.get(tok)
                if tid is None:
                    is_bad = True
                    break
                sp = (base_s, base_e) if len_changed else (base_s + idx_c, base_s + idx_c + 1)
                sub_out.append((tid, sp))
            if is_bad:
                sub_out = [(unk_id, (base_s, base_e))]
        else:
            start = 0
            is_bad = False
            while start < len(word):
                end = len(word)
                matched = None
                while start < end:
                    sub = f"##{word[start:end]}" if start > 0 else word[start:end]
                    if sub in vocab:
                        matched = vocab[sub]
                        break
                    end -= 1
                if matched is None:
                    is_bad = True
                    break
                sp = (base_s, base_e) if len_changed else (base_s + start, base_s + end)
                sub_out.append((matched, sp))
                start = end
            if is_bad:
                sub_out = [(unk_id, (base_s, base_e))]

        for sid, sp in sub_out:
            if len(ids) >= max_len - 1:
                break
            ids.append(sid)
            spans.append(sp)
        if len(ids) >= max_len - 1:
            break

    ids.append(sep_id)
    spans.append((-1, -1))
    return ids, spans


def encode_dataset(
    rows: list[dict],
    vocab: dict[str, int],
    max_len: int = MAX_SEQ_LEN,
    oov_shatter_prob: float = 0.0,
    rng: np.random.Generator | None = None,
    keep_text: bool = False,
):
    encoded = []
    for row in rows:
        row_spans = row.get("spans", [])
        amt_spans = [(sp["start"], sp["end"]) for sp in row_spans if sp.get("label") == "AMOUNT"]
        ids, spans = _wordpiece_tokenize_with_dropout(
            row["text"],
            vocab,
            max_len=max_len,
            oov_shatter_prob=oov_shatter_prob,
            amount_spans=amt_spans,
            rng=rng,
        )
        ner_tags = [0] * len(ids)
        for ti, (s, e) in enumerate(spans):
            if s < 0:
                ner_tags[ti] = -100
                continue
            for sp in row_spans:
                if s >= sp["start"] and e <= sp["end"]:
                    prefix = "B-" if s == sp["start"] else "I-"
                    ner_tags[ti] = NER_TO_ID[f"{prefix}{sp['label']}"]
                    break
        if keep_text:
            encoded.append((ids, row["intent"], ner_tags, spans, row["text"]))
        else:
            encoded.append((ids, row["intent"], ner_tags, None, None))
    return encoded


def make_batch(items, pad_id: int = 0):
    bsz = len(items)
    max_t = max(len(x[0]) for x in items)
    input_ids = np.full((bsz, max_t), pad_id, dtype=np.int64)
    mask = np.zeros((bsz, max_t), dtype=np.float32)
    intents = np.zeros(bsz, dtype=np.int64)
    ner_tags = np.full((bsz, max_t), -100, dtype=np.int64)
    for b, (ids, intent, tags, _, _) in enumerate(items):
        L = len(ids)
        input_ids[b, :L] = ids
        mask[b, :L] = 1.0
        intents[b] = intent
        ner_tags[b, :L] = tags
    return input_ids, mask, intents, ner_tags


def conv1d_dilated_forward(x: np.ndarray, W: np.ndarray, b: np.ndarray, dilation: int) -> tuple[np.ndarray, np.ndarray]:
    B, T, C_in = x.shape
    pad = 2 * dilation
    x_pad = np.pad(x, ((0, 0), (pad, pad), (0, 0)), mode="constant")
    win = np.stack([x_pad[:, k * dilation : k * dilation + T, :] for k in range(5)], axis=2)
    win_flat = win.reshape(B * T, 5 * C_in)
    W_mat = W.transpose(2, 1, 0).reshape(5 * C_in, -1)
    out = (win_flat @ W_mat).reshape(B, T, -1) + b
    return out, win_flat


def conv1d_dilated_backward(
    dout: np.ndarray, win_flat: np.ndarray, W: np.ndarray, dilation: int
) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    B, T, C_out = dout.shape
    C_in = W.shape[1]
    pad = 2 * dilation
    dout_flat = dout.reshape(B * T, C_out)
    db = dout_flat.sum(axis=0)
    dW_mat = win_flat.T @ dout_flat
    dW = dW_mat.reshape(5, C_in, C_out).transpose(2, 1, 0)
    W_mat = W.transpose(2, 1, 0).reshape(5 * C_in, C_out)
    dwin = (dout_flat @ W_mat.T).reshape(B, T, 5, C_in)
    dx_pad = np.zeros((B, T + 2 * pad, C_in), dtype=np.float32)
    for k in range(5):
        dx_pad[:, k * dilation : k * dilation + T, :] += dwin[:, :, k, :]
    return dx_pad[:, pad : pad + T, :], dW, db


def softmax_ce(
    logits: np.ndarray,
    targets: np.ndarray,
    ignore_index: int = -100,
    label_smooth: float = 0.0,
    class_weights: np.ndarray | None = None,
    asymmetric_fp_boost: float = 0.0,
):
    valid = targets != ignore_index
    shifted = logits - logits.max(axis=-1, keepdims=True)
    exp_l = np.exp(shifted)
    probs = exp_l / exp_l.sum(axis=-1, keepdims=True)
    n_cls = logits.shape[-1]

    dlogits = np.zeros_like(logits)
    loss = 0.0
    if valid.any():
        v_probs = probs[valid]
        v_targets = targets[valid]
        sample_w = np.ones(len(v_targets), dtype=np.float32)
        if class_weights is not None:
            sample_w = class_weights[v_targets].astype(np.float32)
        if asymmetric_fp_boost > 0.0 and n_cls == len(INTENT_LABELS):
            # Penalize non-transaction samples (COLLECT=2, OTP=3, SPAM=4) that leak >0.12 mass onto CREDIT/DEBIT
            non_txn = v_targets >= 2
            txn_mass = v_probs[:, 0] + v_probs[:, 1]
            fp_leak = non_txn & (txn_mass > 0.12)
            if fp_leak.any():
                sample_w = sample_w.copy()
                sample_w[fp_leak] *= (1.0 + asymmetric_fp_boost * np.clip(txn_mass[fp_leak], 0.12, 1.0))
        w_sum = float(max(1e-6, sample_w.sum()))

        if label_smooth > 0.0:
            one_hot = np.full_like(v_probs, label_smooth / n_cls)
            one_hot[np.arange(len(v_targets)), v_targets] += 1.0 - label_smooth
            per_loss = -(one_hot * np.log(np.clip(v_probs, 1e-9, 1.0))).sum(axis=-1)
            loss = float((per_loss * sample_w).sum() / w_sum)
            dlogits[valid] = (v_probs - one_hot) * (sample_w[:, None] / w_sum)
        else:
            per_loss = -np.log(np.clip(v_probs[np.arange(len(v_targets)), v_targets], 1e-9, 1.0))
            loss = float((per_loss * sample_w).sum() / w_sum)
            grad = v_probs.copy()
            grad[np.arange(len(v_targets)), v_targets] -= 1.0
            dlogits[valid] = grad * (sample_w[:, None] / w_sum)
    return loss, dlogits


class AttentionDilatedJointModel:
    """v7 Architecture: 4-Layer Scaled Dilated Residual Conv1D + 2-Head Masked Attention + Mean Pooling."""

    def __init__(self, vocab_size: int, dim: int = 128, hidden: int = 128, seed: int = 42):
        rng = np.random.default_rng(seed)
        self.vocab_size = vocab_size
        self.dim = dim
        self.hidden = hidden
        self.num_att_heads = 2

        def xavier(shape):
            fan_in = shape[0] if len(shape) == 2 else shape[1] * shape[2]
            scale = np.sqrt(2.0 / fan_in)
            return (rng.standard_normal(shape) * scale).astype(np.float32)

        glob_dim = dim * (1 + self.num_att_heads)  # mean + 2 attention heads = 3*D
        self.params: dict[str, np.ndarray] = {
            "emb": (rng.standard_normal((vocab_size, dim)) * 0.05).astype(np.float32),
            "conv1_w": xavier((dim, dim, 5)),
            "conv1_b": np.zeros(dim, dtype=np.float32),
            "conv2_w": xavier((dim, dim, 5)),
            "conv2_b": np.zeros(dim, dtype=np.float32),
            "conv3_w": xavier((dim, dim, 5)),
            "conv3_b": np.zeros(dim, dtype=np.float32),
            "conv4_w": xavier((dim, dim, 5)),
            "conv4_b": np.zeros(dim, dtype=np.float32),
            "att_w": xavier((dim, self.num_att_heads)),
            "att_b": np.zeros(self.num_att_heads, dtype=np.float32),
            "int_w1": xavier((glob_dim, hidden)),
            "int_b1": np.zeros(hidden, dtype=np.float32),
            "int_w2": xavier((hidden, len(INTENT_LABELS))),
            "int_b2": np.zeros(len(INTENT_LABELS), dtype=np.float32),
            "ner_w1": xavier((dim + glob_dim, hidden)),
            "ner_b1": np.zeros(hidden, dtype=np.float32),
            "ner_w2": xavier((hidden, len(NER_LABELS))),
            "ner_b2": np.zeros(len(NER_LABELS), dtype=np.float32),
        }
        self.m = {k: np.zeros_like(v) for k, v in self.params.items()}
        self.v = {k: np.zeros_like(v) for k, v in self.params.items()}
        self.step_num = 0

    def forward(self, input_ids: np.ndarray, mask: np.ndarray, rng: np.random.Generator | None = None, dropout: float = 0.0):
        B, T = input_ids.shape
        mask3 = mask[:, :, None]
        x0 = self.params["emb"][input_ids] * mask3

        c1_pre, c1_win = conv1d_dilated_forward(x0, self.params["conv1_w"], self.params["conv1_b"], dilation=1)
        h1 = np.maximum(0.0, c1_pre) * mask3

        c2_pre, c2_win = conv1d_dilated_forward(h1, self.params["conv2_w"], self.params["conv2_b"], dilation=2)
        h2 = ((np.maximum(0.0, c2_pre) + h1) * RES_SCALE) * mask3

        c3_pre, c3_win = conv1d_dilated_forward(h2, self.params["conv3_w"], self.params["conv3_b"], dilation=4)
        h3 = ((np.maximum(0.0, c3_pre) + h2) * RES_SCALE) * mask3

        c4_pre, c4_win = conv1d_dilated_forward(h3, self.params["conv4_w"], self.params["conv4_b"], dilation=8)
        h4 = ((np.maximum(0.0, c4_pre) + h3) * RES_SCALE) * mask3

        drop_mask = None
        if dropout > 0.0 and rng is not None:
            keep = 1.0 - dropout
            drop_mask = (rng.random(h4.shape) < keep).astype(np.float32) / keep
            h4_out = h4 * drop_mask
        else:
            h4_out = h4

        lengths = np.maximum(mask.sum(axis=1, keepdims=True), 1.0)
        mean_pool = h4_out.sum(axis=1) / lengths

        # 2-Head Masked Learned Attention Pooling (no unbounded raw max_pool hijack!)
        att_logits = (h4_out.reshape(B * T, self.dim) @ self.params["att_w"] + self.params["att_b"]).reshape(B, T, 2)
        att_masked = att_logits + (1.0 - mask3) * (-1e4)
        att_shift = att_masked - att_masked.max(axis=1, keepdims=True)
        att_exp = np.exp(att_shift)
        att_probs = att_exp / np.maximum(att_exp.sum(axis=1, keepdims=True), 1e-9)

        p0 = (h4_out * att_probs[:, :, 0:1]).sum(axis=1)
        p1 = (h4_out * att_probs[:, :, 1:2]).sum(axis=1)
        glob = np.concatenate([mean_pool, p0, p1], axis=-1)  # [B, 3*D]

        int_pre = glob @ self.params["int_w1"] + self.params["int_b1"]
        int_h = np.maximum(0.0, int_pre)
        intent_logits = int_h @ self.params["int_w2"] + self.params["int_b2"]

        glob_exp = np.broadcast_to(glob[:, None, :], (B, T, self.dim * 3))
        ner_in = np.concatenate([h4_out, glob_exp], axis=-1)
        ner_in_2d = ner_in.reshape(B * T, self.dim * 4)
        ner_pre = ner_in_2d @ self.params["ner_w1"] + self.params["ner_b1"]
        ner_h = np.maximum(0.0, ner_pre)
        ner_logits = (ner_h @ self.params["ner_w2"] + self.params["ner_b2"]).reshape(B, T, len(NER_LABELS))

        cache = (
            input_ids, mask, mask3, drop_mask,
            c1_pre, c1_win, h1, c2_pre, c2_win, h2, c3_pre, c3_win, h3, c4_pre, c4_win, h4_out,
            lengths, att_probs, glob, int_pre, int_h, ner_in_2d, ner_pre, ner_h,
        )
        return intent_logits, ner_logits, cache

    def backward_and_step(self, cache, d_intent: np.ndarray, d_ner: np.ndarray, lr: float):
        (
            input_ids, mask, mask3, drop_mask,
            c1_pre, c1_win, h1, c2_pre, c2_win, h2, c3_pre, c3_win, h3, c4_pre, c4_win, h4_out,
            lengths, att_probs, glob, int_pre, int_h, ner_in_2d, ner_pre, ner_h,
        ) = cache
        B, T = input_ids.shape
        D = self.dim
        grads: dict[str, np.ndarray] = {}

        grads["int_w2"] = int_h.T @ d_intent
        grads["int_b2"] = d_intent.sum(axis=0)
        d_int_pre = (d_intent @ self.params["int_w2"].T) * (int_pre > 0)
        grads["int_w1"] = glob.T @ d_int_pre
        grads["int_b1"] = d_int_pre.sum(axis=0)
        d_glob = d_int_pre @ self.params["int_w1"].T

        d_ner_2d = d_ner.reshape(B * T, len(NER_LABELS))
        grads["ner_w2"] = ner_h.T @ d_ner_2d
        grads["ner_b2"] = d_ner_2d.sum(axis=0)
        d_ner_pre = (d_ner_2d @ self.params["ner_w2"].T) * (ner_pre > 0)
        grads["ner_w1"] = ner_in_2d.T @ d_ner_pre
        grads["ner_b1"] = d_ner_pre.sum(axis=0)
        d_ner_in = (d_ner_pre @ self.params["ner_w1"].T).reshape(B, T, D * 4)

        d_h4_out = d_ner_in[:, :, :D].copy()
        d_glob = d_glob + d_ner_in[:, :, D:].sum(axis=1)

        d_mean = d_glob[:, :D]
        d_p0 = d_glob[:, D : 2 * D]
        d_p1 = d_glob[:, 2 * D :]

        d_h4_out += (d_mean / lengths)[:, None, :] * mask3
        d_h4_out += d_p0[:, None, :] * att_probs[:, :, 0:1]
        d_h4_out += d_p1[:, None, :] * att_probs[:, :, 1:2]

        # Attention softmax backward
        d_prob0 = (h4_out * d_p0[:, None, :]).sum(axis=-1)
        d_prob1 = (h4_out * d_p1[:, None, :]).sum(axis=-1)
        d_probs = np.stack([d_prob0, d_prob1], axis=-1)
        dot = (d_probs * att_probs).sum(axis=1, keepdims=True)
        d_att_logits = att_probs * (d_probs - dot) * mask3
        d_att_2d = d_att_logits.reshape(B * T, 2)
        grads["att_w"] = h4_out.reshape(B * T, D).T @ d_att_2d
        grads["att_b"] = d_att_2d.sum(axis=0)
        d_h4_out += (d_att_2d @ self.params["att_w"].T).reshape(B, T, D) * mask3

        d_h4 = (d_h4_out * drop_mask if drop_mask is not None else d_h4_out) * mask3

        # Residual conv blocks with RES_SCALE
        d_h4_scaled = d_h4 * RES_SCALE
        d_c4_pre = d_h4_scaled * (c4_pre > 0)
        d_h3_c4, grads["conv4_w"], grads["conv4_b"] = conv1d_dilated_backward(d_c4_pre, c4_win, self.params["conv4_w"], dilation=8)
        d_h3 = (d_h3_c4 + d_h4_scaled) * mask3

        d_h3_scaled = d_h3 * RES_SCALE
        d_c3_pre = d_h3_scaled * (c3_pre > 0)
        d_h2_c3, grads["conv3_w"], grads["conv3_b"] = conv1d_dilated_backward(d_c3_pre, c3_win, self.params["conv3_w"], dilation=4)
        d_h2 = (d_h2_c3 + d_h3_scaled) * mask3

        d_h2_scaled = d_h2 * RES_SCALE
        d_c2_pre = d_h2_scaled * (c2_pre > 0)
        d_h1_c2, grads["conv2_w"], grads["conv2_b"] = conv1d_dilated_backward(d_c2_pre, c2_win, self.params["conv2_w"], dilation=2)
        d_h1 = (d_h1_c2 + d_h2_scaled) * mask3

        d_c1_pre = d_h1 * (c1_pre > 0)
        d_x0, grads["conv1_w"], grads["conv1_b"] = conv1d_dilated_backward(d_c1_pre, c1_win, self.params["conv1_w"], dilation=1)
        d_x0 *= mask3

        d_emb = np.zeros_like(self.params["emb"])
        np.add.at(d_emb, input_ids, d_x0)
        grads["emb"] = d_emb

        self.step_num += 1
        beta1, beta2, eps, wd = 0.9, 0.999, 1e-8, 3e-4
        for k, g in grads.items():
            np.clip(g, -5.0, 5.0, out=g)
            self.m[k] = beta1 * self.m[k] + (1.0 - beta1) * g
            self.v[k] = beta2 * self.v[k] + (1.0 - beta2) * (g * g)
            m_hat = self.m[k] / (1.0 - beta1 ** self.step_num)
            v_hat = self.v[k] / (1.0 - beta2 ** self.step_num)
            self.params[k] -= lr * (m_hat / (np.sqrt(v_hat) + eps) + wd * self.params[k])

    def export_onnx(self, path: Path, temperature: float = 1.0) -> None:
        """Build opset 17 ONNX graph (100% onnxruntime-android compatible) with embedded intent temperature scaling."""
        p = self.params
        inits = [
            helper.make_tensor(name, TensorProto.FLOAT, arr.shape, arr.flatten().tolist())
            for name, arr in p.items()
        ]
        inits += [
            helper.make_tensor("c_zero_f", TensorProto.FLOAT, [1], [0.0]),
            helper.make_tensor("c_one_f", TensorProto.FLOAT, [1], [1.0]),
            helper.make_tensor("c_res_scale", TensorProto.FLOAT, [1], [float(RES_SCALE)]),
            helper.make_tensor("c_neginf_f", TensorProto.FLOAT, [1], [-1e4]),
            helper.make_tensor("c_temp", TensorProto.FLOAT, [1], [float(temperature)]),
            helper.make_tensor("axes_1", TensorProto.INT64, [1], [1]),
            helper.make_tensor("axes_2", TensorProto.INT64, [1], [2]),
            helper.make_tensor("split_1_1", TensorProto.INT64, [2], [1, 1]),
        ]

        nodes = [
            helper.make_node("Cast", ["attention_mask"], ["mask_f"], to=TensorProto.FLOAT),
            helper.make_node("Unsqueeze", ["mask_f", "axes_2"], ["mask3"]),
            helper.make_node("Gather", ["emb", "input_ids"], ["x_raw"], axis=0),
            helper.make_node("Mul", ["x_raw", "mask3"], ["x0"]),
            # Conv1 (d=1, pad=2)
            helper.make_node("Transpose", ["x0"], ["x0_nct"], perm=[0, 2, 1]),
            helper.make_node("Conv", ["x0_nct", "conv1_w", "conv1_b"], ["c1_nct"], kernel_shape=[5], dilations=[1], pads=[2, 2]),
            helper.make_node("Transpose", ["c1_nct"], ["c1_pre"], perm=[0, 2, 1]),
            helper.make_node("Relu", ["c1_pre"], ["c1_relu"]),
            helper.make_node("Mul", ["c1_relu", "mask3"], ["h1"]),
            # Conv2 scaled residual (d=2, pad=4)
            helper.make_node("Transpose", ["h1"], ["h1_nct"], perm=[0, 2, 1]),
            helper.make_node("Conv", ["h1_nct", "conv2_w", "conv2_b"], ["c2_nct"], kernel_shape=[5], dilations=[2], pads=[4, 4]),
            helper.make_node("Transpose", ["c2_nct"], ["c2_pre"], perm=[0, 2, 1]),
            helper.make_node("Relu", ["c2_pre"], ["c2_relu"]),
            helper.make_node("Add", ["c2_relu", "h1"], ["h2_add"]),
            helper.make_node("Mul", ["h2_add", "c_res_scale"], ["h2_res"]),
            helper.make_node("Mul", ["h2_res", "mask3"], ["h2"]),
            # Conv3 scaled residual (d=4, pad=8)
            helper.make_node("Transpose", ["h2"], ["h2_nct"], perm=[0, 2, 1]),
            helper.make_node("Conv", ["h2_nct", "conv3_w", "conv3_b"], ["c3_nct"], kernel_shape=[5], dilations=[4], pads=[8, 8]),
            helper.make_node("Transpose", ["c3_nct"], ["c3_pre"], perm=[0, 2, 1]),
            helper.make_node("Relu", ["c3_pre"], ["c3_relu"]),
            helper.make_node("Add", ["c3_relu", "h2"], ["h3_add"]),
            helper.make_node("Mul", ["h3_add", "c_res_scale"], ["h3_res"]),
            helper.make_node("Mul", ["h3_res", "mask3"], ["h3"]),
            # Conv4 scaled residual (d=8, pad=16)
            helper.make_node("Transpose", ["h3"], ["h3_nct"], perm=[0, 2, 1]),
            helper.make_node("Conv", ["h3_nct", "conv4_w", "conv4_b"], ["c4_nct"], kernel_shape=[5], dilations=[8], pads=[16, 16]),
            helper.make_node("Transpose", ["c4_nct"], ["c4_pre"], perm=[0, 2, 1]),
            helper.make_node("Relu", ["c4_pre"], ["c4_relu"]),
            helper.make_node("Add", ["c4_relu", "h3"], ["h4_add"]),
            helper.make_node("Mul", ["h4_add", "c_res_scale"], ["h4_res"]),
            helper.make_node("Mul", ["h4_res", "mask3"], ["h4"]),
            # Masked Mean Pool
            helper.make_node("ReduceSum", ["h4", "axes_1"], ["h4_sum"], keepdims=0),
            helper.make_node("ReduceSum", ["mask_f", "axes_1"], ["mask_sum"], keepdims=1),
            helper.make_node("Max", ["mask_sum", "c_one_f"], ["lengths"]),
            helper.make_node("Div", ["h4_sum", "lengths"], ["mean_pool"]),
            # 2-Head Masked Learned Attention Pool
            helper.make_node("MatMul", ["h4", "att_w"], ["att_mm"]),
            helper.make_node("Add", ["att_mm", "att_b"], ["att_logits"]),
            helper.make_node("Sub", ["c_one_f", "mask3"], ["inv_mask"]),
            helper.make_node("Mul", ["inv_mask", "c_neginf_f"], ["neg_pad"]),
            helper.make_node("Add", ["att_logits", "neg_pad"], ["att_masked"]),
            helper.make_node("Softmax", ["att_masked"], ["att_probs"], axis=1),
            helper.make_node("Split", ["att_probs", "split_1_1"], ["att_p0", "att_p1"], axis=2),
            helper.make_node("Mul", ["h4", "att_p0"], ["w_h4_0"]),
            helper.make_node("ReduceSum", ["w_h4_0", "axes_1"], ["attn_pool_0"], keepdims=0),
            helper.make_node("Mul", ["h4", "att_p1"], ["w_h4_1"]),
            helper.make_node("ReduceSum", ["w_h4_1", "axes_1"], ["attn_pool_1"], keepdims=0),
            helper.make_node("Concat", ["mean_pool", "attn_pool_0", "attn_pool_1"], ["glob"], axis=-1),
            # Intent head with post-quantization scalar temperature scaling
            helper.make_node("MatMul", ["glob", "int_w1"], ["int_mm1"]),
            helper.make_node("Add", ["int_mm1", "int_b1"], ["int_pre"]),
            helper.make_node("Relu", ["int_pre"], ["int_h"]),
            helper.make_node("MatMul", ["int_h", "int_w2"], ["int_mm2"]),
            helper.make_node("Add", ["int_mm2", "int_b2"], ["intent_logits_raw"]),
            helper.make_node("Div", ["intent_logits_raw", "c_temp"], ["intent_logits"]),
            # NER head
            helper.make_node("Unsqueeze", ["glob", "axes_1"], ["glob_3d"]),
            helper.make_node("Concat", ["h4", "h4", "h4"], ["h4_3d"], axis=-1),
            helper.make_node("Mul", ["h4_3d", "c_zero_f"], ["zeros_bt3d"]),
            helper.make_node("Add", ["zeros_bt3d", "glob_3d"], ["glob_exp"]),
            helper.make_node("Concat", ["h4", "glob_exp"], ["ner_in"], axis=-1),
            helper.make_node("MatMul", ["ner_in", "ner_w1"], ["ner_mm1"]),
            helper.make_node("Add", ["ner_mm1", "ner_b1"], ["ner_pre"]),
            helper.make_node("Relu", ["ner_pre"], ["ner_h"]),
            helper.make_node("MatMul", ["ner_h", "ner_w2"], ["ner_mm2"]),
            helper.make_node("Add", ["ner_mm2", "ner_b2"], ["ner_logits"]),
        ]

        graph = helper.make_graph(
            nodes,
            "PaySpeakDilatedConvAttnJointNerV11",
            inputs=[
                helper.make_tensor_value_info("input_ids", TensorProto.INT64, ["batch", "seq"]),
                helper.make_tensor_value_info("attention_mask", TensorProto.INT64, ["batch", "seq"]),
            ],
            outputs=[
                helper.make_tensor_value_info("intent_logits", TensorProto.FLOAT, ["batch", len(INTENT_LABELS)]),
                helper.make_tensor_value_info("ner_logits", TensorProto.FLOAT, ["batch", "seq", len(NER_LABELS)]),
            ],
            initializer=inits,
        )
        model_proto = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 17)])
        model_proto.ir_version = 9
        onnx.checker.check_model(model_proto)
        onnx.save(model_proto, str(path))


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def extract_first_span(raw_text: str, spans: list[tuple[int, int]], tag_ids: list[int], b_id: int, i_id: int) -> str | None:
    s_start, s_end = -1, -1
    for (cs, ce), t in zip(spans, tag_ids):
        if cs < 0 or ce <= cs:
            continue
        if t == b_id:
            if s_start >= 0:
                break
            s_start, s_end = cs, ce
        elif t == i_id and s_start >= 0:
            s_end = ce
        elif s_start >= 0:
            break
    return raw_text[s_start:s_end].strip() if s_start >= 0 else None


INDIC_DIGIT_TRANS = str.maketrans(
    "०१२३४५६७८९૦૧૨૩૪૫૬૭૮૯০১২৩৪৫৬৭৮৯೦೧೨೩೪೫೬೭೮೯౦౧౨౩౪౫౬౭౮౯",
    "0123456789" * 5,
)


def normalize_indic_digits(s: str) -> str:
    return s.translate(INDIC_DIGIT_TRANS)


def _collect_intent_logits(onnx_path: Path, encoded_rows, eval_bs: int = 128) -> tuple[np.ndarray, np.ndarray]:
    sess = ort.InferenceSession(str(onnx_path), providers=["CPUExecutionProvider"])
    all_logits = []
    all_targets = []
    for start in range(0, len(encoded_rows), eval_bs):
        chunk = encoded_rows[start : start + eval_bs]
        max_t = max(len(x[0]) for x in chunk)
        bsz = len(chunk)
        inp_ids = np.zeros((bsz, max_t), dtype=np.int64)
        mask = np.zeros((bsz, max_t), dtype=np.int64)
        for b, (ids, intent, _, _, _) in enumerate(chunk):
            inp_ids[b, : len(ids)] = ids
            mask[b, : len(ids)] = 1
            all_targets.append(int(intent))
        il = sess.run(["intent_logits"], {"input_ids": inp_ids, "attention_mask": mask})[0]
        all_logits.append(il)
    return np.concatenate(all_logits, axis=0), np.array(all_targets, dtype=np.int64)


def compute_nll_and_ece(logits: np.ndarray, targets: np.ndarray, temperature: float = 1.0, n_bins: int = 15) -> tuple[float, float]:
    scaled = logits / float(temperature)
    shifted = scaled - scaled.max(axis=-1, keepdims=True)
    probs = np.exp(shifted)
    probs /= probs.sum(axis=-1, keepdims=True)
    nll = float(-np.log(np.clip(probs[np.arange(len(targets)), targets], 1e-9, 1.0)).mean())
    confs = probs.max(axis=-1)
    preds = probs.argmax(axis=-1)
    correct = (preds == targets).astype(np.float64)
    ece = 0.0
    n = max(1, len(targets))
    edges = np.linspace(0.0, 1.0, n_bins + 1)
    for lo, hi in zip(edges[:-1], edges[1:]):
        in_bin = (confs > lo) & (confs <= hi) if lo > 0.0 else (confs >= lo) & (confs <= hi)
        cnt = int(in_bin.sum())
        if cnt > 0:
            ece += (cnt / n) * abs(float(correct[in_bin].mean()) - float(confs[in_bin].mean()))
    return nll, float(ece)


def fit_int8_temperature(int8_onnx: Path, cal_enc) -> tuple[float, float, float]:
    """Fit post-quantization scalar temperature T in [0.5, 5.0] directly on INT8-quantized logits."""
    logits, targets = _collect_intent_logits(int8_onnx, cal_enc)
    raw_nll, raw_ece = compute_nll_and_ece(logits, targets, temperature=1.0)
    grid = np.linspace(0.5, 5.0, 91)
    best_t = 1.0
    best_nll = float("inf")
    for t in grid:
        nll, _ = compute_nll_and_ece(logits, targets, temperature=float(t))
        if nll < best_nll:
            best_nll = nll
            best_t = float(t)
    # Fine refinement around best_t
    lo, hi = max(0.5, best_t - 0.1), min(5.0, best_t + 0.1)
    for t in np.linspace(lo, hi, 41):
        nll, _ = compute_nll_and_ece(logits, targets, temperature=float(t))
        if nll < best_nll:
            best_nll = nll
            best_t = float(t)
    cal_nll, cal_ece = compute_nll_and_ece(logits, targets, temperature=best_t)
    print(f"[Calibration on {len(targets)} cal samples] raw NLL={raw_nll:.4f} ECE={raw_ece:.4f} -> T={best_t:.3f} cal NLL={cal_nll:.4f} ECE={cal_ece:.4f}")
    return round(best_t, 4), cal_nll, cal_ece


def evaluate_onnx(onnx_path: Path, vocab: dict[str, int], val_encoded, hard_rows: list[dict]):
    sess = ort.InferenceSession(str(onnx_path), providers=["CPUExecutionProvider"])
    intent_correct = 0
    ner_correct = 0
    ner_total = 0
    credit_fp = 0
    credit_fn = 0
    debit_fp = 0
    debit_fn = 0
    conf_mat = [[0] * len(INTENT_LABELS) for _ in range(len(INTENT_LABELS))]

    # Batched ONNX validation (50x faster on 30k+ validation sets)
    eval_bs = 128
    for start in range(0, len(val_encoded), eval_bs):
        chunk = val_encoded[start : start + eval_bs]
        max_t = max(len(x[0]) for x in chunk)
        bsz = len(chunk)
        inp_ids = np.zeros((bsz, max_t), dtype=np.int64)
        mask = np.zeros((bsz, max_t), dtype=np.int64)
        for b, (ids, _, _, _, _) in enumerate(chunk):
            inp_ids[b, : len(ids)] = ids
            mask[b, : len(ids)] = 1
        il, nl = sess.run(["intent_logits", "ner_logits"], {"input_ids": inp_ids, "attention_mask": mask})
        pred_intents = il.argmax(axis=-1)
        pred_tags_batch = nl.argmax(axis=-1)
        for b, (ids, true_intent, true_tags, _, _) in enumerate(chunk):
            pred_intent = int(pred_intents[b])
            conf_mat[true_intent][pred_intent] += 1
            if pred_intent == true_intent:
                intent_correct += 1
            if pred_intent == 0 and true_intent != 0:
                credit_fp += 1
            if pred_intent != 0 and true_intent == 0:
                credit_fn += 1
            if pred_intent == 1 and true_intent != 1:
                debit_fp += 1
            if pred_intent != 1 and true_intent == 1:
                debit_fn += 1
            ptags = pred_tags_batch[b]
            for j, tt in enumerate(true_tags):
                if tt != -100:
                    ner_total += 1
                    if int(ptags[j]) == tt:
                        ner_correct += 1

    # Compute macro-F1 across all 5 intent classes
    f1s = []
    for c in range(len(INTENT_LABELS)):
        tp = conf_mat[c][c]
        fp = sum(conf_mat[r][c] for r in range(len(INTENT_LABELS)) if r != c)
        fn = sum(conf_mat[c][k] for k in range(len(INTENT_LABELS)) if k != c)
        denom = 2 * tp + fp + fn
        f1s.append((2.0 * tp / denom) if denom > 0 else 1.0)
    val_macro_f1 = 100.0 * sum(f1s) / len(f1s)

    print(f"\n[ONNX Eval on {len(val_encoded)} val samples]")
    print(f"  Intent Accuracy : {intent_correct}/{len(val_encoded)} ({100.0 * intent_correct / len(val_encoded):.2f}%) | Macro-F1: {val_macro_f1:.2f}%")
    print(f"  Credit FP / FN  : FP={credit_fp} | FN={credit_fn}")
    print(f"  Debit  FP / FN  : FP={debit_fp} | FN={debit_fn}")
    print(f"  BIO Token Acc   : {ner_correct}/{ner_total} ({100.0 * ner_correct / max(1, ner_total):.2f}%)")
    print("  Confusion Matrix (rows=true, cols=pred [CR, DR, COL, OTP, SPAM]):")
    for r_idx, row in enumerate(conf_mat):
        print(f"    {INTENT_LABELS[r_idx]:15s}: {row}")

    hard_ok = 0
    hard_fails = []
    print(f"\n[ONNX Hard Adversarial & Real-World Benchmark ({len(hard_rows)} cases)]")
    for row in hard_rows:
        ids, spans = wordpiece_tokenize(row["text"], vocab)
        inp_ids = np.array([ids], dtype=np.int64)
        mask = np.ones_like(inp_ids)
        t0 = time.perf_counter()
        il, nl = sess.run(["intent_logits", "ner_logits"], {"input_ids": inp_ids, "attention_mask": mask})
        ms = (time.perf_counter() - t0) * 1000.0
        probs = np.exp(il[0] - il[0].max())
        probs /= probs.sum()
        pred_intent = int(probs.argmax())
        conf = float(probs[pred_intent])
        pred_tags = [int(x) for x in nl[0].argmax(axis=-1)]
        amt_span = extract_first_span(row["text"], spans, pred_tags, 1, 2)
        snd_span = extract_first_span(row["text"], spans, pred_tags, 3, 4)
        passed = pred_intent == row["intent"]
        if passed and row["intent"] in (0, 1) and "expected_amount" in row:
            cleaned = re.sub(r"(?i)rs\.?|inr\.?|₹|/-|[,\s\u00A0]", "", normalize_indic_digits(amt_span or ""))
            try:
                paise = round(float(cleaned) * 100)
                passed = paise == row["expected_amount"]
            except ValueError:
                passed = False
        if passed and row["intent"] in (0, 1) and "expected_sender" in row:
            passed = (snd_span or "").lower() == row["expected_sender"].lower()
        if passed:
            hard_ok += 1
        else:
            hard_fails.append((ms, conf, pred_intent, row["intent"], amt_span, snd_span, row["text"]))
    for ms, conf, pi, ti, amt_s, snd_s, txt in hard_fails:
        print(f"  [FAIL] ({ms:.2f}ms, p={conf:.2f}) pred={INTENT_LABELS[pi]} true={INTENT_LABELS[ti]} amt={amt_s!r} snd={snd_s!r} | {txt.replace(chr(10),' / ')[:80]}")
    print(f"  HARD BENCHMARK  : {hard_ok}/{len(hard_rows)} passed")
    return {
        "val_total": len(val_encoded),
        "val_correct": intent_correct,
        "val_accuracy_pct": round(100.0 * intent_correct / max(1, len(val_encoded)), 3),
        "val_macro_f1_pct": round(val_macro_f1, 3),
        "false_positives": credit_fp,
        "false_negatives": credit_fn,
        "debit_false_positives": debit_fp,
        "debit_false_negatives": debit_fn,
        "bio_accuracy_pct": round(100.0 * ner_correct / max(1, ner_total), 3),
        "hard_passed": hard_ok,
        "hard_total": len(hard_rows),
    }


def _load_jsonl(path: Path) -> list[dict]:
    rows = []
    with path.open(encoding="utf-8") as fh:
        for ln in fh:
            if ln.strip():
                rows.append(json.loads(ln))
    return rows


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--data-dir", type=Path, default=Path("./data"))
    parser.add_argument("--out-dir", type=Path, default=Path("./dist"))
    parser.add_argument("--epochs", type=int, default=12)
    parser.add_argument("--batch-size", type=int, default=160)
    parser.add_argument("--lr", type=float, default=3e-3)
    parser.add_argument("--dim", type=int, default=128)
    parser.add_argument("--hidden", type=int, default=128)
    parser.add_argument("--max-vocab", type=int, default=4000)
    parser.add_argument("--oov-shatter-prob", type=float, default=0.12)
    parser.add_argument("--num-views", type=int, default=4)
    parser.add_argument("--version", type=str, default="v11")
    args = parser.parse_args()

    train_rows = _load_jsonl(args.data_dir / "train.jsonl")
    val_rows = _load_jsonl(args.data_dir / "val.jsonl")
    cal_path = args.data_dir / "cal.jsonl"
    cal_rows = _load_jsonl(cal_path) if cal_path.is_file() else val_rows
    hard_rows = _load_jsonl(args.data_dir / "hard_test.jsonl")

    vocab = build_structural_vocab(train_rows, max_vocab=args.max_vocab)
    print(f"Built Class-Balanced Structural+Subword MIT WordPiece vocab: {len(vocab)} tokens (whitelist={len(CORE_STRUCTURAL_WHITELIST)}, max_len={MAX_SEQ_LEN})")
    for w in ("upi", "paytm", "amazon", "pnb", "new", "airtel", "cr", "dr", "otp", "discount", "loan", "voucher", "##ing"):
        assert w in vocab, f"Structural token missing from vocab: {w}"

    enc_t0 = time.perf_counter()
    # Pre-encode clean view 0 + (num_views - 1) aligned OOV char-shatter views rotated across epochs
    train_views = [encode_dataset(train_rows, vocab, oov_shatter_prob=0.0)]
    for v_idx in range(1, max(2, args.num_views)):
        view_rng = np.random.default_rng(100 + v_idx)
        train_views.append(
            encode_dataset(train_rows, vocab, oov_shatter_prob=args.oov_shatter_prob, rng=view_rng)
        )
    val_enc = encode_dataset(val_rows, vocab, oov_shatter_prob=0.0)
    cal_enc = encode_dataset(cal_rows, vocab, oov_shatter_prob=0.0)
    print(f"Encoded {len(train_rows)} train x {len(train_views)} aligned OOV views + {len(val_enc)} val + {len(cal_enc)} cal in {time.perf_counter() - enc_t0:.1f}s", flush=True)

    model = AttentionDilatedJointModel(vocab_size=len(vocab), dim=args.dim, hidden=args.hidden, seed=42)
    rng = np.random.default_rng(42)
    # Asymmetric class weights favoring non-transaction rejection (CR, DR, COL, OTP, SPAM)
    intent_class_weights = np.array([1.0, 1.0, 1.8, 1.8, 2.2], dtype=np.float32)

    t_start = time.perf_counter()
    for epoch in range(1, args.epochs + 1):
        # Rotate aligned OOV char-shatter views; use clean view on final 2 fine-tuning epochs
        if epoch >= args.epochs - 1:
            train_enc = train_views[0]
            shatter_tag = "clean"
        else:
            v_idx = (epoch - 1) % (len(train_views) - 1) + 1
            train_enc = train_views[v_idx]
            shatter_tag = f"shatter_v{v_idx}"
        lengths_arr = np.array([len(x[0]) for x in train_enc], dtype=np.int32)
        jitter = rng.integers(0, 6, size=len(train_enc))
        order = np.argsort(lengths_arr + jitter, kind="mergesort")
        batches = [order[start : start + args.batch_size] for start in range(0, len(train_enc), args.batch_size)]
        rng.shuffle(batches)
        lr = args.lr * (0.5 * (1.0 + np.cos(np.pi * (epoch - 1) / args.epochs)))
        lr = max(lr, 2e-4)
        loss_sum = 0.0
        steps = 0
        for batch_idx in batches:
            batch_items = [train_enc[int(i)] for i in batch_idx]
            ids, mask, intents, ner_tags = make_batch(batch_items)
            il, nl, cache = model.forward(ids, mask, rng=rng, dropout=0.10)
            l_int, d_int = softmax_ce(
                il,
                intents,
                label_smooth=0.02,
                class_weights=intent_class_weights,
                asymmetric_fp_boost=1.5,
            )
            l_ner, d_ner = softmax_ce(nl.reshape(-1, len(NER_LABELS)), ner_tags.reshape(-1), label_smooth=0.01)
            d_ner = d_ner.reshape(nl.shape)
            model.backward_and_step(cache, d_int, d_ner * 2.0, lr=lr)
            loss_sum += l_int + 2.0 * l_ner
            steps += 1
        print(f"Epoch {epoch:2d}/{args.epochs} [{shatter_tag:10s}] lr={lr:.5f} loss={loss_sum / max(1, steps):.4f} elapsed={time.perf_counter() - t_start:.1f}s", flush=True)

    args.out_dir.mkdir(parents=True, exist_ok=True)
    fp32_onnx = args.out_dir / "payment_ner.fp32.onnx"
    int8_onnx = args.out_dir / "payment_ner.int8.onnx"

    # Pass 1: Export & quantize uncalibrated (T=1.0), then fit scalar T directly on INT8 logits over cal.jsonl!
    model.export_onnx(fp32_onnx, temperature=1.0)
    quantize_dynamic(str(fp32_onnx), str(int8_onnx), weight_type=QuantType.QInt8)
    best_temp, _, _ = fit_int8_temperature(int8_onnx, cal_enc)

    # Pass 2: Re-export & re-quantize final INT8 ONNX with embedded Div(intent_logits_raw, c_temp)
    model.export_onnx(fp32_onnx, temperature=best_temp)
    quantize_dynamic(str(fp32_onnx), str(int8_onnx), weight_type=QuantType.QInt8)
    final_cal_logits, final_cal_targets = _collect_intent_logits(int8_onnx, cal_enc)
    final_cal_nll, final_cal_ece = compute_nll_and_ece(final_cal_logits, final_cal_targets, temperature=1.0)
    print(f"[Final Calibrated INT8 Check] T={best_temp:.4f} -> final INT8 cal NLL={final_cal_nll:.4f}, ECE={final_cal_ece:.4f}")

    id_to_tok = [None] * len(vocab)
    for tok, idx in vocab.items():
        id_to_tok[idx] = tok
    vocab_path = args.out_dir / "vocab.txt"
    vocab_path.write_text("\n".join(id_to_tok) + "\n", encoding="utf-8")

    labels_path = args.out_dir / "labels.json"
    labels_path.write_text(
        json.dumps(
            {
                "architecture": f"PaySpeakDilatedConvAttnJointNer{args.version.upper()}",
                "license": "MIT",
                "max_seq_len": MAX_SEQ_LEN,
                "intents": INTENT_LABELS,
                "ner_tags": NER_LABELS,
                "vocab_size": len(vocab),
                "temperature": best_temp,
                "cal_ece": round(final_cal_ece, 5),
            },
            indent=2,
        ),
        encoding="utf-8",
    )

    print(f"\nExported FP32 ONNX: {fp32_onnx.stat().st_size / 1024:.1f} KB")
    print(f"Exported INT8 ONNX: {int8_onnx.stat().st_size / 1024:.1f} KB")
    metrics = evaluate_onnx(int8_onnx, vocab, val_enc, hard_rows)

    # Evaluate ALL held-out OOD benchmarks
    ood_results = {}
    try:
        from eval_ood_benchmarks import evaluate_all_ood
        ood_results = evaluate_all_ood(int8_onnx, vocab_path, verbose=True)
    except Exception as exc:
        print(f"[WARN] OOD benchmark runner failed: {exc}")

    zip_path = args.out_dir / "ner_payment_intent_v1.zip"
    with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.write(int8_onnx, arcname="payment_ner.int8.onnx")
        zf.write(vocab_path, arcname="vocab.txt")
        zf.write(labels_path, arcname="labels.json")
    fp32_onnx.unlink(missing_ok=True)
    digest = sha256_file(zip_path)

    base50_fpr = ood_results.get("baseline_50_promos", {}).get("fpr_pct", 100.0)
    ext50_fpr = ood_results.get("extended_50_promos", {}).get("fpr_pct", 100.0)
    mb50_acc = ood_results.get("multibank_50_txns", {}).get("accuracy_pct", 0.0)
    zip_kb = round(zip_path.stat().st_size / 1024.0, 1)

    quality_gate_passed = (
        metrics["hard_passed"] >= metrics["hard_total"] - 2
        and metrics["val_macro_f1_pct"] >= 95.0
        and final_cal_ece <= 0.05
        and base50_fpr <= 2.0
        and ext50_fpr <= 2.0
        and mb50_acc >= 95.0
        and zip_kb <= 1200.0
    )
    eval_report = {
        "version": args.version,
        "architecture": f"PaySpeakDilatedConvAttnJointNer{args.version.upper()}",
        "dim": args.dim,
        "hidden": args.hidden,
        "max_seq_len": MAX_SEQ_LEN,
        "vocab_size": len(vocab),
        "temperature": best_temp,
        "cal_nll": round(final_cal_nll, 5),
        "cal_ece": round(final_cal_ece, 5),
        "int8_size_kb": round(int8_onnx.stat().st_size / 1024.0, 1),
        "zip_size_kb": zip_kb,
        "sha256": digest,
        "quality_gate_passed": quality_gate_passed,
        **metrics,
        "ood_benchmarks": ood_results,
    }
    (args.out_dir / "eval_report.json").write_text(json.dumps(eval_report, indent=2), encoding="utf-8")
    print(f"\nPackaged ZIP: {zip_path} ({zip_kb:.1f} KB) sha256={digest} gate={quality_gate_passed}")


if __name__ == "__main__":
    main()
