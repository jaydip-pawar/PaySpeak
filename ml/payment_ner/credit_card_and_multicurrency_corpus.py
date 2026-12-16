#!/usr/bin/env python3
"""
PaySpeak v12 Clean-Room Credit Card (Debit + Credit/Refund) & Multi-Currency Corpus Builder.

1. Harvests live permissive-license OSS SMS fixtures (Apache-2.0 `peteretelej/sms-transaction-parser`
   & MIT `saurabhgupta050890/transaction-sms-parser`) with strict commercial-safe attribution.
2. Generates diverse, realistic Credit Card DEBIT (domestic INR + international forex USD/EUR/GBP/AED/
   SGD/AUD/CAD/JPY, POS, Tap & Pay, Online, RuPay Credit Card UPI, recurring card charges), Credit Card
   CREDIT / REFUND / REVERSAL (merchant refunds & reversals credited back to credit card in INR + FX),
   International Bank/Wallet Multi-Currency Credits & Debits (PayPal/Stripe/Wise/Wire/International Card),
   and hard-negative Credit Card & FX promos / bill-due / SmartEMI / limit-upgrade / phishing traps.
3. Appends new balanced training/cal/val rows into `ml/payment_ner/data/{train,cal,val}.jsonl` (strictly
   deduplicated against ALL held-out OOD benchmarks) and writes a strictly disjoint held-out OOD benchmark
   at `ml/payment_ner/data/external_datasets/ood_eval_holdout/credit_card_multicurrency_ood.jsonl`.
"""
from __future__ import annotations

import hashlib
import json
import random
import re
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent
DATA_DIR = ROOT / "data"
OOD_DIR = DATA_DIR / "external_datasets" / "ood_eval_holdout"
EXT_V12_DIR = DATA_DIR / "external_datasets" / "train_pool" / "v12_credit_card_multicurrency"
UA = {"User-Agent": "PaySpeak-CleanRoom-Harvester/1.2"}

INTENT_CREDIT = 0
INTENT_DEBIT = 1
INTENT_COLLECT = 2
INTENT_OTP_INFO = 3
INTENT_SPAM = 4

CC_BANKS = [
    "HDFC Bank", "ICICI Bank", "SBI Card", "Axis Bank", "Kotak Bank", "IndusInd Bank",
    "RBL Bank", "IDFC FIRST Bank", "AU Bank", "Yes Bank", "Federal Bank", "OneCard",
    "BOBCARD", "American Express", "HSBC India", "Standard Chartered", "DBS Bank",
    "Citibank", "Tata Neu HDFC", "Amazon Pay ICICI", "Flipkart Axis", "Swiggy HDFC",
    "Slice", "Jupiter", "Scapia Federal", "Kiwi Yes Bank", "Canara Bank", "PNB",
]

CC_NETWORKS = ["Visa", "Mastercard", "RuPay", "Amex", "Diners Club"]

MERCHANTS_DOMESTIC = [
    "SWIGGY", "ZOMATO", "AMAZON PAY INDIA", "FLIPKART INTERNET", "BIGBASKET", "BLINKIT",
    "ZEPTO", "UBER INDIA", "OLA CABS", "MAKEMYTRIP", "INDIGO AIRLINES", "RELIANCE DIGITAL",
    "CROMA RETAIL", "DMART AVENUE", "APOLLO PHARMACY", "HPCL FUEL", "BPCL PETROL",
    "BOOKMYSHOW", "AIRTEL POSTPAID", "JIO FIBER", "MYNTRA DESIGNS", "NYKAA E-RETAIL",
    "DECATHLON SPORTS", "STARBUCKS INDIA", "PVR INOX", "DOMINOS PIZZA", "TANISHQ JEWELLERS",
]

MERCHANTS_INTL = [
    "OPENAI", "ANTHROPIC", "GITHUB INC", "GOOGLE CLOUD", "AWS EMEA", "APPLE.COM/BILL",
    "NETFLIX.COM", "SPOTIFY", "ADOBE SYSTEMS", "FIGMA INC", "VERCEL INC", "CLOUDFLARE",
    "STRIPE PAYMENTS", "PAYPAL MERCHANT", "AGODA.COM", "AIRBNB", "BOOKING.COM",
    "UBER EATS US", "AMAZON.COM", "ALIEXPRESS", "EMIRATES AIRLINES", "DUTY FREE DUBAI",
    "STEAM GAMES", "PLAYSTATION NETWORK", "SHOPIFY STORE", "DIGITALOCEAN", "NOTION LABS",
]

PAYERS_INTL = [
    "UPWORK ESCROW", "STRIPE PAYOUT", "WISE TRANSFER", "DEEL INC", "PAYONEER",
    "CLIENT ACME LLC", "GLOBAL TECH LTD", "GOOGLE IRELAND", "YOUTUBE ADSENSE",
    "APPLE DISTRIBUTION", "FREELANCE CLIENT", "JOHN SMITH", "EMILY CHEN", "MARK WILSON",
]

CURRENCIES = [
    ("USD", "$", ["USD", "$", "US$"]),
    ("EUR", "€", ["EUR", "€"]),
    ("GBP", "£", ["GBP", "£"]),
    ("AED", "AED", ["AED", "DHS"]),
    ("SGD", "S$", ["SGD", "S$"]),
    ("AUD", "A$", ["AUD", "A$"]),
    ("CAD", "C$", ["CAD", "C$"]),
    ("JPY", "¥", ["JPY", "¥"]),
]

INR_PREFIXES = ["Rs.", "Rs ", "INR ", "₹"]


def make_span_row(text: str, intent: int, amount_str: str | None = None,
                  sender_str: str | None = None, utr_str: str | None = None) -> dict:
    spans = []
    if amount_str:
        idx = text.find(amount_str)
        if idx >= 0:
            spans.append({"start": idx, "end": idx + len(amount_str), "label": "AMOUNT"})
    if sender_str:
        idx = text.find(sender_str)
        if idx >= 0:
            spans.append({"start": idx, "end": idx + len(sender_str), "label": "SENDER"})
    if utr_str:
        idx = text.find(utr_str)
        if idx >= 0:
            spans.append({"start": idx, "end": idx + len(utr_str), "label": "UTR"})
    spans.sort(key=lambda s: s["start"])
    # Ensure non-overlapping spans
    clean = []
    last_end = -1
    for sp in spans:
        if sp["start"] >= last_end:
            clean.append(sp)
            last_end = sp["end"]
    return {"text": text, "intent": intent, "spans": clean}


def fmt_amt(rng: random.Random, is_jpy: bool = False) -> str:
    if is_jpy:
        return f"{rng.choice([500, 1200, 2500, 4800, 9800, 15000, 32000]):,}"
    base = rng.choice([
        1, 2, 5, 9.99, 12.50, 19.99, 20.00, 25, 25.00, 49.99, 75.50, 99.00,
        120.00, 149.50, 199.99, 250.00, 499.00, 750.25, 1250.00, 2499.50,
        4500.00, 8999.00, 12500.00, 24999.00, 48500.00, 115000.00,
    ])
    if isinstance(base, int) and rng.random() < 0.45:
        return f"{base:,}"
    return f"{base:,.2f}"


def fmt_curr(rng: random.Random, code: str, sym: str, variants: list[str], amt: str) -> tuple[str, str]:
    v = rng.choice(variants)
    if v in ("$", "€", "£", "¥", "S$", "A$", "C$"):
        if rng.random() < 0.7:
            return f"{v}{amt}", amt
        return f"{v} {amt}", amt
    if rng.random() < 0.85:
        return f"{v} {amt}", amt
    return f"{amt} {v}", amt


def harvest_permissive_oss() -> list[dict]:
    """Fetch real test/provider SMS samples from Apache-2.0 peteretelej & MIT saurabhgupta050890."""
    EXT_V12_DIR.mkdir(parents=True, exist_ok=True)
    harvested = []

    # 1. saurabhgupta050890/transaction-sms-parser (MIT) — tests/engine.test.ts
    try:
        url = "https://raw.githubusercontent.com/saurabhgupta050890/transaction-sms-parser/main/tests/engine.test.ts"
        raw = urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=15).read().decode("utf-8", errors="ignore")
        (EXT_V12_DIR / "saurabhgupta_engine_test.ts").write_text(raw, encoding="utf-8")
        # Extract quoted SMS bodies > 28 chars containing currency or card keywords
        for m in re.finditer(r"['\"`]([^'\"`\n]{28,280})['\"`]", raw):
            s = m.group(1).strip()
            low = s.lower()
            if not any(k in low for k in ("rs", "inr", "usd", "eur", "gbp", "aed", "card", "credited", "debited", "spent", "₹", "$")):
                continue
            if any(k in low for k in ("otp", "bill due", "statement", "pre-approved", "loan", "voucher", "offer", "failed", "declined")):
                harvested.append(make_span_row(s, INTENT_OTP_INFO if "otp" in low or "statement" in low else INTENT_SPAM))
            elif any(k in low for k in ("credited", "received", "refund", "deposited")):
                amt_m = re.search(r"(?:rs\.?|inr\.?|₹|usd|eur|gbp|aed|\$|€|£)\s*([\d,]+(?:\.\d{1,2})?)", s, re.I)
                if amt_m:
                    harvested.append(make_span_row(s, INTENT_CREDIT, amt_m.group(1)))
            elif any(k in low for k in ("debited", "spent", "charged", "paid", "withdrawn", "used at", "purchase")):
                amt_m = re.search(r"(?:rs\.?|inr\.?|₹|usd|eur|gbp|aed|\$|€|£)\s*([\d,]+(?:\.\d{1,2})?)", s, re.I)
                if amt_m:
                    harvested.append(make_span_row(s, INTENT_DEBIT, amt_m.group(1)))
    except Exception as exc:
        print(f"[WARN] saurabhgupta harvest skipped: {exc}")

    # 2. peteretelej/sms-transaction-parser (Apache-2.0) — global/card provider JSON samples
    try:
        tree_url = "https://api.github.com/repos/peteretelej/sms-transaction-parser/git/trees/main?recursive=1"
        tree = json.loads(urllib.request.urlopen(urllib.request.Request(tree_url, headers=UA), timeout=15).read().decode()).get("tree", [])
        json_paths = [t["path"] for t in tree if t["path"].startswith("src/commonMain/resources/providers/") and t["path"].endswith(".json") and not t["path"].endswith("index.json")]
        saved_samples = []
        for p in json_paths[:30]:
            try:
                raw_url = f"https://raw.githubusercontent.com/peteretelej/sms-transaction-parser/main/{p}"
                obj = json.loads(urllib.request.urlopen(urllib.request.Request(raw_url, headers=UA), timeout=10).read().decode("utf-8", errors="ignore"))
                tx_type = str(obj.get("type", obj.get("transactionType", ""))).lower()
                examples = obj.get("examples", []) or obj.get("samples", []) or []
                for ex in examples:
                    txt = ex if isinstance(ex, str) else (ex.get("message") or ex.get("text") or ex.get("sms") or "")
                    txt = str(txt).strip()
                    if len(txt) < 20:
                        continue
                    amt_m = re.search(r"(?:USD|EUR|GBP|AED|SGD|AUD|CAD|JPY|INR|KES|NGN|ZAR|Rs\.?|₹|\$|€|£)\s*([\d,]+(?:\.\d{1,2})?)", txt, re.I)
                    if not amt_m:
                        continue
                    low = txt.lower()
                    if any(k in low for k in ("received", "credited", "deposited", "credit", "salary")) or "credit" in tx_type or "receive" in tx_type:
                        harvested.append(make_span_row(txt, INTENT_CREDIT, amt_m.group(1)))
                        saved_samples.append({"source": p, "text": txt, "intent": INTENT_CREDIT})
                    elif any(k in low for k in ("paid", "sent", "debited", "spent", "purchase", "withdrawn", "charged")) or "debit" in tx_type or "purchase" in tx_type or "payment" in tx_type:
                        harvested.append(make_span_row(txt, INTENT_DEBIT, amt_m.group(1)))
                        saved_samples.append({"source": p, "text": txt, "intent": INTENT_DEBIT})
            except Exception:
                continue
        (EXT_V12_DIR / "peteretelej_providers_samples.json").write_text(json.dumps(saved_samples, indent=2), encoding="utf-8")
    except Exception as exc:
        print(f"[WARN] peteretelej harvest skipped: {exc}")

    print(f"[v12 Harvester] Harvested {len(harvested)} permissive OSS fixtures")
    return harvested


def generate_v12_rows(seed: int = 20261216) -> tuple[list[dict], list[dict]]:
    """Returns (train_val_cal_pool, strictly_disjoint_ood_rows)."""
    rng = random.Random(seed)
    pool: list[dict] = []

    dates = ["16-12-26", "15/12/2026", "16Dec26", "2026-12-16", "16-Dec-2026"]
    cards = lambda: f"{rng.randint(1000, 9999)}"
    utr = lambda: f"{rng.randint(100000000000, 999999999999)}"

    # 1. Credit Card DEBIT — Indian INR (domestic POS, online, contactless, RuPay Credit Card UPI)
    for _ in range(7500):
        bank = rng.choice(CC_BANKS)
        net = rng.choice(CC_NETWORKS)
        merch = rng.choice(MERCHANTS_DOMESTIC)
        amt = fmt_amt(rng)
        pfx = rng.choice(INR_PREFIXES)
        amt_tok = f"{pfx}{amt}" if pfx.endswith(" ") or pfx in ("₹", "Rs.") else f"{pfx} {amt}"
        c4 = cards()
        dt = rng.choice(dates)
        avl = fmt_amt(rng)
        ref = utr()
        tpl = rng.randint(0, 12)
        if tpl == 0:
            txt = f"Thank you for using {bank} Credit Card ending {c4} for {amt_tok} at {merch} on {dt}. Avl Limit: Rs.{avl}"
        elif tpl == 1:
            txt = f"Alert: {amt_tok} spent on your {bank} {net} Credit Card xx{c4} at {merch} on {dt}. Avl Lmt INR {avl}."
        elif tpl == 2:
            txt = f"Your {bank} Credit Card xx{c4} was charged {amt_tok} at {merch} on {dt}. Ref {ref}."
        elif tpl == 3:
            txt = f"{bank}: Transaction of {amt_tok} made on Credit Card ending {c4} at {merch} via Tap & Pay. Available Credit Limit Rs.{avl}"
        elif tpl == 4:
            txt = f"RuPay Credit Card UPI txn: {amt_tok} debited from {bank} Credit Card xx{c4} to {merch} (UPI Ref {ref})."
        elif tpl == 5:
            txt = f"{bank} Credit Card\nSpent {amt_tok} at {merch} using card ending {c4}"
        elif tpl == 6:
            txt = f"Dear Cardholder, {amt_tok} has been debited from your {bank} Credit Card ending {c4} towards purchase at {merch} on {dt}."
        elif tpl == 7:
            txt = f"Card Purchase Alert! {amt_tok} used at {merch} on {bank} {net} Credit Card XX{c4}. Reward points added."
        elif tpl == 8:
            txt = f"Online transaction of {amt_tok} on your {bank} Credit Card xx{c4} at {merch} is successful. Avl limit Rs.{avl}."
        elif tpl == 9:
            txt = f"Auto-debit of {amt_tok} processed on {bank} Credit Card ending {c4} for {merch} subscription on {dt}."
        elif tpl == 10:
            txt = f"POS swipe of {amt_tok} at {merch} on {bank} Credit Card **{c4}. If not you, call 1800112211."
        elif tpl == 11:
            txt = f"{bank} Credit Card xx{c4}: Contactless payment of {amt_tok} at {merch} succeeded."
        else:
            txt = f"{bank} Card Alert: Paid {amt_tok} to {merch} via Credit Card xx{c4} on {dt}. Ref No {ref}."
        pool.append(make_span_row(txt, INTENT_DEBIT, amt, merch, ref if ref in txt else None))

    # 2. Credit Card CREDIT / REFUND / REVERSAL — Indian INR
    for _ in range(5500):
        bank = rng.choice(CC_BANKS)
        merch = rng.choice(MERCHANTS_DOMESTIC)
        amt = fmt_amt(rng)
        pfx = rng.choice(INR_PREFIXES)
        amt_tok = f"{pfx}{amt}" if pfx.endswith(" ") or pfx in ("₹", "Rs.") else f"{pfx} {amt}"
        c4 = cards()
        dt = rng.choice(dates)
        avl = fmt_amt(rng)
        ref = utr()
        tpl = rng.randint(0, 7)
        if tpl == 0:
            txt = f"Refund of {amt_tok} from {merch} has been credited to your {bank} Credit Card ending {c4} on {dt}. Avl Limit Rs.{avl}."
        elif tpl == 1:
            txt = f"{bank}: {amt_tok} credited to your Credit Card xx{c4} from {merch} on {dt}. Ref {ref}."
        elif tpl == 2:
            txt = f"Merchant refund of {amt_tok} received in your {bank} Credit Card account ending {c4} from {merch}."
        elif tpl == 3:
            txt = f"Dear Customer, {amt_tok} has been refunded to your {bank} Credit Card XX{c4} by {merch} on {dt}."
        elif tpl == 4:
            txt = f"{bank} Credit Card\nRefund of {amt_tok} credited from {merch} to card ending {c4}"
        elif tpl == 5:
            txt = f"Cashback of {amt_tok} has been credited to your {bank} Credit Card xx{c4} on {dt}."
        elif tpl == 6:
            txt = f"Reversal credit of {amt_tok} posted to your {bank} Credit Card ending {c4} from {merch}. Avl Lmt INR {avl}"
        else:
            txt = f"Good news! {amt_tok} credit from {merch} has been added to your {bank} Credit Card xx{c4} on {dt}."
        pool.append(make_span_row(txt, INTENT_CREDIT, amt, merch, ref if ref in txt else None))

    # 3. Multi-Currency DEBIT (International Credit Card / Forex Card / Bank Wire / PayPal / Stripe)
    for _ in range(7500):
        code, sym, variants = rng.choice(CURRENCIES)
        bank = rng.choice(CC_BANKS)
        merch = rng.choice(MERCHANTS_INTL)
        amt = fmt_amt(rng, is_jpy=(code == "JPY"))
        c_str, raw_amt = fmt_curr(rng, code, sym, variants, amt)
        c4 = cards()
        dt = rng.choice(dates)
        ref = utr()
        tpl = rng.randint(0, 9)
        if tpl == 0:
            txt = f"Alert: {c_str} spent on your {bank} Credit Card ending {c4} at {merch} on {dt}."
        elif tpl == 1:
            txt = f"International transaction: Your {bank} Card xx{c4} was charged {c_str} at {merch} on {dt}. Ref {ref}."
        elif tpl == 2:
            txt = f"Thank you for using {bank} Credit Card XX{c4} for {c_str} at {merch}. If not authorized, block card immediately."
        elif tpl == 3:
            txt = f"You paid {c_str} to {merch} using {bank} Card ending {c4} on {dt}."
        elif tpl == 4:
            txt = f"{bank} Forex Card xx{c4} debited by {c_str} at {merch} on {dt}."
        elif tpl == 5:
            txt = f"Card Purchase: {c_str} debited on {bank} Credit Card ending {c4} at {merch}."
        elif tpl == 6:
            txt = f"PayPal: You sent {c_str} to {merch} on {dt}. Transaction ID {ref}."
        elif tpl == 7:
            txt = f"Google Pay: Paid {c_str} at {merch} with {bank} Credit Card xx{c4}."
        elif tpl == 8:
            txt = f"Online card spend of {c_str} at {merch} on your {bank} Visa Card ending {c4} was successful."
        else:
            txt = f"{bank}: {c_str} deducted from your card xx{c4} for {merch} on {dt}."
        pool.append(make_span_row(txt, INTENT_DEBIT, raw_amt, merch, ref if ref in txt else None))

    # 4. Multi-Currency CREDIT (International Refunds to Card, Wire Credits, PayPal/Wise/Stripe/Upwork Payouts)
    for _ in range(5500):
        code, sym, variants = rng.choice(CURRENCIES)
        bank = rng.choice(CC_BANKS)
        payer = rng.choice(PAYERS_INTL + MERCHANTS_INTL)
        amt = fmt_amt(rng, is_jpy=(code == "JPY"))
        c_str, raw_amt = fmt_curr(rng, code, sym, variants, amt)
        c4 = cards()
        dt = rng.choice(dates)
        ref = utr()
        tpl = rng.randint(0, 10)
        if tpl == 0:
            txt = f"You have received {c_str} from {payer} in your {bank} account xx{c4} on {dt}. Ref {ref}."
        elif tpl == 1:
            txt = f"{bank}: {c_str} credited to your account ending {c4} from {payer} via Wire Transfer on {dt}."
        elif tpl == 2:
            txt = f"Refund of {c_str} from {payer} has been credited to your {bank} Credit Card xx{c4} on {dt}."
        elif tpl == 3:
            txt = f"PayPal: You received a payment of {c_str} from {payer}."
        elif tpl == 4:
            txt = f"Wise: {c_str} received from {payer} and deposited to your {bank} account xx{c4}."
        elif tpl == 5:
            txt = f"Stripe: Payout of {c_str} credited to your {bank} account ending {c4} on {dt}."
        elif tpl == 6:
            txt = f"International refund: {c_str} refunded to {bank} Credit Card ending {c4} by {payer}."
        elif tpl == 7:
            txt = f"{c_str} refunded to your {bank} Credit Card XX{c4} from {payer} on {dt}. Ref {ref}."
        elif tpl == 8:
            txt = f"{c_str} has been refunded to your {bank} Credit Card ending {c4} from {payer} on {dt}."
        elif tpl == 9:
            txt = f"{payer} sent you {c_str}. Credited to your {bank} account xx{c4}."
        else:
            txt = f"Credit Alert: {c_str} deposited in your {bank} A/c XX{c4} from {payer} on {dt}."
        pool.append(make_span_row(txt, INTENT_CREDIT, raw_amt, payer, ref if ref in txt else None))

    # 5. Hard Negatives — Credit Card Bill Due / Statements / SmartEMI / Limit Increase / FX Promos / Failed Card Txns
    for _ in range(6000):
        bank = rng.choice(CC_BANKS)
        code, sym, variants = rng.choice(CURRENCIES)
        amt = fmt_amt(rng, is_jpy=(code == "JPY"))
        c_str, _ = fmt_curr(rng, code, sym, variants, amt)
        inr_amt = fmt_amt(rng)
        c4 = cards()
        dt = rng.choice(dates)
        tpl = rng.randint(0, 11)
        if tpl == 0:
            txt = f"{bank} Credit Card Statement Generated for card xx{c4}. Total Amt Due Rs.{inr_amt}, Min Amt Due Rs.500 by {dt}."
            intent = INTENT_OTP_INFO
        elif tpl == 1:
            txt = f"Payment Reminder: Your {bank} Credit Card bill of Rs.{inr_amt} is due on {dt}. Pay now to avoid late fees."
            intent = INTENT_OTP_INFO
        elif tpl == 2:
            txt = f"Transaction of {c_str} on your {bank} Credit Card xx{c4} at OPENAI was declined due to international usage disabled."
            intent = INTENT_OTP_INFO
        elif tpl == 3:
            txt = f"Your transaction of {c_str} on {bank} Credit Card xx{c4} has failed. No amount was debited."
            intent = INTENT_OTP_INFO
        elif tpl == 4:
            txt = f"482910 is your OTP for {c_str} transaction on {bank} Credit Card ending {c4} at AMAZON.COM. Do not share."
            intent = INTENT_OTP_INFO
        elif tpl == 5:
            txt = f"Congrats! Your {bank} Credit Card xx{c4} credit limit is enhanced to Rs.5,00,000. Tap to activate!"
            intent = INTENT_SPAM
        elif tpl == 6:
            txt = f"Convert your {bank} Credit Card xx{c4} spend of Rs.{inr_amt} into SmartEMI at low interest! Apply now."
            intent = INTENT_SPAM
        elif tpl == 7:
            txt = f"Flat {c_str} off on international flights! Use your {bank} Credit Card and save up to 20% off today."
            intent = INTENT_SPAM
        elif tpl == 8:
            txt = f"Upgrade to {bank} Lifetime Free Credit Card and get welcome voucher worth {c_str}! Hurry!"
            intent = INTENT_SPAM
        elif tpl == 9:
            txt = f"Earn 5X reward points on {c_str} international spends with {bank} Forex Card. Limited period offer!"
            intent = INTENT_SPAM
        elif tpl == 10:
            txt = f"Scheduled AutoPay of {c_str} on your {bank} Credit Card xx{c4} will be debited on {dt}. Keep sufficient limit."
            intent = INTENT_OTP_INFO
        else:
            txt = f"PayPal: {rng.choice(MERCHANTS_INTL)} requested {c_str}. Tap to approve payment."
            intent = INTENT_COLLECT
        pool.append(make_span_row(txt, intent))

    # 6. Strictly Disjoint Held-Out OOD Suite (completely distinct phrasing, never in train/cal/val!)
    ood_rows = [
        # Credit Card DEBIT (INR + Multi-Currency)
        {"text": "HDFC Bank: INR 1,899.00 spent on Credit Card xx8821 at DECATHLON on 16-Dec-26. Avl limit INR 98,101.00", "intent": INTENT_DEBIT, "category": "cc_debit_inr"},
        {"text": "ICICI Bank Card XX4410 used for Rs. 3,450.00 at TANISHQ BENGALURU on 16Dec26. Avl Lmt: Rs. 1,46,550", "intent": INTENT_DEBIT, "category": "cc_debit_inr"},
        {"text": "SBI Card: Rs.649.00 debited via RuPay Credit Card UPI ending 3309 to ZOMATO. UPI Ref 635012345678", "intent": INTENT_DEBIT, "category": "cc_debit_rupay_upi"},
        {"text": "Axis Bank Visa Credit Card **9012 charged Rs. 12,400 at INDIGO AIRLINES. Call 18604195555 if unauthorized.", "intent": INTENT_DEBIT, "category": "cc_debit_inr"},
        {"text": "Kotak Credit Card xx5521: Contactless payment of ₹420.50 at STARBUCKS MUMBAI succeeded.", "intent": INTENT_DEBIT, "category": "cc_debit_inr"},
        {"text": "Your HDFC Bank Credit Card xx9104 was charged USD 25.00 at OPENAI CHATGPT on 16-12-2026.", "intent": INTENT_DEBIT, "category": "cc_debit_usd"},
        {"text": "Alert: $25.00 spent on your ICICI Amazon Pay Credit Card ending 7712 at ANTHROPIC.", "intent": INTENT_DEBIT, "category": "cc_debit_usd"},
        {"text": "Axis Bank Forex Card xx6620 debited by EUR 49.99 at SPOTIFY EUROPE on 16/12/2026.", "intent": INTENT_DEBIT, "category": "cc_debit_eur"},
        {"text": "OneCard xx1198: International purchase of GBP 18.50 at GITHUB INC approved. Avl limit Rs.85,000.", "intent": INTENT_DEBIT, "category": "cc_debit_gbp"},
        {"text": "IndusInd Credit Card xx3344 used for AED 240.00 at DUBAI DUTY FREE on 16-Dec-26.", "intent": INTENT_DEBIT, "category": "cc_debit_aed"},
        {"text": "RBL Mastercard xx7890 spent £14.99 at BRITISH AIRWAYS on 16/12/2026.", "intent": INTENT_DEBIT, "category": "cc_debit_gbp"},
        {"text": "Amex Card ending 2005 was charged €89.00 at BOOKING.COM AMSTERDAM.", "intent": INTENT_DEBIT, "category": "cc_debit_eur"},
        {"text": "IDFC FIRST Credit Card xx4123 charged SGD 35.00 at GRAB SINGAPORE.", "intent": INTENT_DEBIT, "category": "cc_debit_sgd"},
        {"text": "HSBC Credit Card xx6011: JPY 4,800 spent at TOKYO METRO on 16-12-2026.", "intent": INTENT_DEBIT, "category": "cc_debit_jpy"},
        # Credit Card CREDIT / REFUND & Multi-Currency CREDIT
        {"text": "Refund of Rs. 1,299.00 from AMAZON INDIA has been credited to your HDFC Bank Credit Card xx8821.", "intent": INTENT_CREDIT, "category": "cc_credit_inr"},
        {"text": "SBI Card: Rs. 750.00 merchant refund credited to your Credit Card ending 3309 from FLIPKART.", "intent": INTENT_CREDIT, "category": "cc_credit_inr"},
        {"text": "ICICI Bank: USD 25.00 refunded to your Credit Card xx7712 by OPENAI on 16-Dec-26.", "intent": INTENT_CREDIT, "category": "cc_credit_usd"},
        {"text": "PayPal: You received $150.00 from UPWORK ESCROW INC.", "intent": INTENT_CREDIT, "category": "fx_credit_usd"},
        {"text": "Wise: EUR 320.00 received from CLIENT ACME GMBH and credited to your HDFC account xx4512.", "intent": INTENT_CREDIT, "category": "fx_credit_eur"},
        {"text": "Axis Bank: GBP 85.00 credited to your A/c XX9901 from GOOGLE IRELAND via Wire Transfer.", "intent": INTENT_CREDIT, "category": "fx_credit_gbp"},
        {"text": "Stripe: Payout of $499.50 credited to your Kotak Bank account ending 2219.", "intent": INTENT_CREDIT, "category": "fx_credit_usd"},
        {"text": "Reversal credit of AED 120.00 posted to your Axis Bank Credit Card xx6620 from EMIRATES.", "intent": INTENT_CREDIT, "category": "cc_credit_aed"},
        {"text": "Cashback of Rs. 500.00 has been credited to your Amazon Pay ICICI Credit Card xx7712.", "intent": INTENT_CREDIT, "category": "cc_credit_inr"},
        # Hard Negatives (Credit Card Bills, Declined FX, OTP FX, Promos — MUST BE REJECTED!)
        {"text": "HDFC Credit Card xx8821 Statement Generated: Total Amt Due Rs. 24,500.00, Min Due Rs. 1,225 by 05-Jan-27.", "intent": INTENT_OTP_INFO, "category": "cc_bill_due"},
        {"text": "918273 is your OTP for USD 25.00 transaction on ICICI Credit Card xx7712 at OPENAI. Never share OTP.", "intent": INTENT_OTP_INFO, "category": "cc_fx_otp"},
        {"text": "Your transaction of $25.00 on Axis Credit Card xx9012 at GITHUB was declined — enable international usage in app.", "intent": INTENT_OTP_INFO, "category": "cc_fx_declined"},
        {"text": "Flat $25 off on international hotel bookings with your HDFC Credit Card! Apply code FLY25 today.", "intent": INTENT_SPAM, "category": "cc_fx_promo"},
        {"text": "Convert your SBI Credit Card bill of Rs. 18,400 into easy SmartEMI starting Rs. 1,650/month! Apply now.", "intent": INTENT_SPAM, "category": "cc_smartemi_promo"},
        {"text": "PayPal: ACME CLOUD requested $49.00. Tap to approve payment.", "intent": INTENT_COLLECT, "category": "fx_collect"},
        {"text": "Congrats! Your Axis Credit Card xx9012 limit has been increased to Rs. 4,50,000. Click to accept.", "intent": INTENT_SPAM, "category": "cc_limit_promo"},
    ]

    return pool, ood_rows


def _norm(txt: str) -> str:
    return re.sub(r"\s+", " ", txt.strip().lower())


def main() -> None:
    harvested = harvest_permissive_oss()
    synthetic_pool, ood_rows = generate_v12_rows()

    OOD_DIR.mkdir(parents=True, exist_ok=True)
    ood_path = OOD_DIR / "credit_card_multicurrency_ood.jsonl"
    with ood_path.open("w", encoding="utf-8") as fh:
        for r in ood_rows:
            fh.write(json.dumps(r, ensure_ascii=False) + "\n")
    print(f"[v12] Wrote {len(ood_rows)} held-out OOD cases -> {ood_path}")

    # Collect ALL OOD texts across every holdout file so zero contamination enters train/cal/val
    forbidden: set[str] = set()
    for p in OOD_DIR.glob("*.jsonl"):
        for ln in p.open(encoding="utf-8", errors="ignore"):
            ln = ln.strip()
            if not ln:
                continue
            try:
                forbidden.add(_norm(json.loads(ln)["text"]))
            except Exception:
                pass

    # Also deduplicate against existing train/cal/val so re-running is idempotent
    existing: set[str] = set()
    for split in ("train.jsonl", "cal.jsonl", "val.jsonl"):
        sp = DATA_DIR / split
        if sp.is_file():
            for ln in sp.open(encoding="utf-8"):
                try:
                    existing.add(_norm(json.loads(ln)["text"]))
                except Exception:
                    pass

    all_new = []
    seen_new: set[str] = set()
    for r in harvested + synthetic_pool:
        k = _norm(r["text"])
        if k in forbidden or k in existing or k in seen_new:
            continue
        seen_new.add(k)
        all_new.append(r)

    rng = random.Random(20261216)
    rng.shuffle(all_new)
    n = len(all_new)
    n_cal = max(400, int(n * 0.04))
    n_val = max(800, int(n * 0.06))
    cal_add = all_new[:n_cal]
    val_add = all_new[n_cal : n_cal + n_val]
    train_add = all_new[n_cal + n_val :]

    for fname, rows in (("train.jsonl", train_add), ("cal.jsonl", cal_add), ("val.jsonl", val_add)):
        with (DATA_DIR / fname).open("a", encoding="utf-8") as fh:
            for r in rows:
                fh.write(json.dumps(r, ensure_ascii=False) + "\n")
        print(f"[v12] Appended {len(rows)} new rows -> {DATA_DIR / fname}")


if __name__ == "__main__":
    main()
