#!/usr/bin/env python3
"""Generate a balanced Indian UPI notification & bank SMS dataset with Intent + BIO character spans.

Intent classes:
  0 = GENUINE_CREDIT
  1 = DEBIT
  2 = COLLECT_REQUEST
  3 = OTP_OR_INFO
  4 = SPAM_OR_PROMO

Entity spans: AMOUNT, SENDER, APP, UTR
"""

from __future__ import annotations

import argparse
import json
import random
from pathlib import Path

NAMES = [
    "Rahul Sharma", "Priya Patel", "Amit Verma", "Sneha Joshi", "Vikram Singh",
    "Neha Gupta", "Rohan Deshmukh", "Ananya Iyer", "Suresh Yadav", "Kavita Nair",
    "Deepak Kumar", "Pooja Mehta", "Kiran Traders", "Sai Kirana", "Arjun Reddy",
]

APPS = [
    "PhonePe", "Google Pay", "Paytm", "BHIM", "Amazon Pay", "CRED", "WhatsApp",
    "MobiKwik", "HDFC Bank", "SBI Pay", "ICICI iMobile", "Axis Pay", "Kotak Bank",
]

BANKS = ["HDFC Bank", "SBI", "ICICI Bank", "Axis Bank", "Kotak Bank", "BOB", "PNB", "Canara Bank"]


def _rand_amount(rng: random.Random) -> str:
    choices = [
        str(rng.choice([10, 20, 25, 30, 50, 75, 100, 150, 200, 250, 500, 1000, 2500])),
        f"{rng.randint(10, 9999)}.{rng.choice(['00', '50', '25', '75', '99'])}",
        f"{rng.randint(1, 9)},{rng.randint(100, 999)}.00",
        f"{rng.randint(1, 5)},{rng.randint(10, 99)},{rng.randint(100, 999)}",
    ]
    return rng.choice(choices)


def _rand_utr(rng: random.Random) -> str:
    return "".join(str(rng.randint(0, 9)) for _ in range(12))


def _span_of(text: str, sub: str, label: str, start_from: int = 0) -> dict | None:
    idx = text.find(sub, start_from)
    if idx < 0:
        return None
    return {"start": idx, "end": idx + len(sub), "label": label}


def make_credit(rng: random.Random) -> dict:
    amt = _rand_amount(rng)
    sender = rng.choice(NAMES)
    app = rng.choice(APPS)
    bank = rng.choice(BANKS)
    utr = _rand_utr(rng)
    bal = _rand_amount(rng)
    acct = f"XX{rng.randint(1000, 9999)}"
    curr = rng.choice(["₹", "Rs. ", "Rs.", "INR "])

    template = rng.randint(0, 5)
    spans = []
    if template == 0:
        text = f"{app}: Received {curr}{amt} from {sender}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif template == 1:
        text = f"{app}: {sender} paid you {curr}{amt}. UPI Ref {utr}"
        spans += [
            _span_of(text, app, "APP"),
            _span_of(text, sender, "SENDER"),
            _span_of(text, amt, "AMOUNT"),
            _span_of(text, utr, "UTR"),
        ]
    elif template == 2:
        text = f"{bank}: A/c {acct} credited by {curr}{amt} on 12-12-26 from {sender} (UPI Ref No {utr}). Avl Bal Rs.{bal}"
        spans += [
            _span_of(text, bank, "APP"),
            _span_of(text, amt, "AMOUNT", text.find("credited")),
            _span_of(text, sender, "SENDER"),
            _span_of(text, utr, "UTR"),
        ]
    elif template == 3:
        text = f"Dear UPI user A/C {acct} credited by {curr}{amt} debited to VPA {sender.split()[0].lower()}@okaxis Refno {utr}"
        spans += [
            _span_of(text, amt, "AMOUNT"),
            _span_of(text, f"{sender.split()[0].lower()}@okaxis", "SENDER"),
            _span_of(text, utr, "UTR"),
        ]
    elif template == 4:
        text = f"{sender} sent you {curr}{amt} on {app}"
        spans += [_span_of(text, sender, "SENDER"), _span_of(text, amt, "AMOUNT"), _span_of(text, app, "APP")]
    else:
        text = f"Payment of {curr}{amt} received from {sender} via {app}. Txn ID {utr}"
        spans += [
            _span_of(text, amt, "AMOUNT"),
            _span_of(text, sender, "SENDER"),
            _span_of(text, app, "APP"),
            _span_of(text, utr, "UTR"),
        ]

    return {"text": text, "intent": 0, "spans": [s for s in spans if s is not None]}


def make_debit(rng: random.Random) -> dict:
    amt = _rand_amount(rng)
    rcpt = rng.choice(NAMES)
    app = rng.choice(APPS)
    acct = f"XX{rng.randint(1000, 9999)}"
    curr = rng.choice(["₹", "Rs. ", "INR "])
    templates = [
        f"{app}: You paid {curr}{amt} to {rcpt}",
        f"A/c {acct} debited by {curr}{amt} to {rcpt} via UPI. Avl Bal Rs. 15,240.00",
        f"Sent {curr}{amt} from your account to {rcpt} on {app}",
        f"AutoPay mandate of {curr}{amt} deducted for subscription",
        f"Payment of {curr}{amt} to {rcpt} failed. Money not deducted.",
    ]
    return {"text": rng.choice(templates), "intent": 1, "spans": []}


def make_collect(rng: random.Random) -> dict:
    amt = _rand_amount(rng)
    sender = rng.choice(NAMES)
    app = rng.choice(APPS)
    curr = rng.choice(["₹", "Rs. "])
    templates = [
        f"{app}: {sender} requested {curr}{amt} from you. Tap to approve.",
        f"Collect request of {curr}{amt} received from {sender}. Approve to pay.",
        f"{sender} has sent a payment request for {curr}{amt}. Pay now.",
    ]
    return {"text": rng.choice(templates), "intent": 2, "spans": []}


def make_otp_or_info(rng: random.Random) -> dict:
    otp = rng.randint(100000, 999999)
    amt = _rand_amount(rng)
    templates = [
        f"Your OTP is {otp} for transaction of Rs. {amt}. Do not share with anyone.",
        f"Available balance in A/c XX4321 is Rs. {amt} as on 12-12-26.",
        f"Your Credit Card statement is generated. Total due Rs. {amt}, Min due Rs. 500.",
    ]
    return {"text": rng.choice(templates), "intent": 3, "spans": []}


def make_spam(rng: random.Random) -> dict:
    amt = rng.choice(["500", "1,000", "5,000", "25,000", "1,00,000"])
    templates = [
        f"Congratulations! You won ₹{amt} cashback offer! Click bit.ly/claim-now",
        f"Rs. {amt} credited to your Rummy wallet! Play now and win big!",
        f"Pre-approved instant loan of Rs. {amt} ready for you. Apply today!",
        f"Get up to ₹{amt} bonus received on first recharge via our app!",
    ]
    return {"text": rng.choice(templates), "intent": 4, "spans": []}


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out-dir", type=Path, default=Path("./data"))
    parser.add_argument("--samples", type=int, default=8000)
    parser.add_argument("--seed", type=int, default=42)
    args = parser.parse_args()

    rng = random.Random(args.seed)
    args.out_dir.mkdir(parents=True, exist_ok=True)

    generators = [make_credit, make_credit, make_debit, make_collect, make_otp_or_info, make_spam]
    rows = [rng.choice(generators)(rng) for _ in range(args.samples)]
    rng.shuffle(rows)

    split = int(len(rows) * 0.85)
    for name, subset in [("train.jsonl", rows[:split]), ("val.jsonl", rows[split:])]:
        out_path = args.out_dir / name
        with out_path.open("w", encoding="utf-8") as fh:
            for row in subset:
                fh.write(json.dumps(row, ensure_ascii=False) + "\n")
        print(f"Wrote {len(subset)} samples -> {out_path}")


if __name__ == "__main__":
    main()
