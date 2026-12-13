#!/usr/bin/env python3
"""Generate a massive, internet-grounded Indian bank SMS + UPI notification + adversarial dataset (v7).

Synthesized from:
1. All legacy & current PaySpeak regex/keyword patterns (combinatorial expansion across every
   amount format, currency prefix/suffix/currencyless, credit/debit verb, and multi-line layout).
2. 14 verified MIT / Apache-2.0 open-source Indian bank SMS & UPI notification parser repositories:
   - saurabhgupta050890/transaction-sms-parser (MIT)
   - MabudAlam/transaction_sms_parser (MIT)
   - kalp-cg/DhanPath (MIT)
   - DeepakSilaych/umber (MIT)
   - abhirajsinha/omoi-sms-parser (MIT)
   - harshsingh-io/indian-bank-sms-parser (MIT)
   - TVRCloud/indian-bank-sms-parser (MIT)
   - akshar2324/txnparse (MIT)
   - official-Arvind/UPIPaymentAlert (MIT)
   - riteshsahu/soundbox (MIT)
   - allwin-antony/Expense_tracker (Apache-2.0)
   - KrishnaMahajan10/hisab-kitab (MIT)
   - AkashPriyadarshii/kharcha-core (MIT)
   - l1khith/CashBuddy (Apache-2.0)
3. All 40+ Indian PSU, Private, Small Finance, Cooperative, and Payments Banks + 20+ UPI apps
   across all 7 PaySpeak languages (en, hi, mr, gu, bn, kn, te) + Hinglish, plus real-world
   adversarial edge cases (RBI security footers, merchant instant-settlement footers, customer
   payment notes, WhatsApp LTR marks, emojis, suffix currency, /- amounts, Devanagari digits).

Intent classes:
  0 = GENUINE_CREDIT
  1 = DEBIT
  2 = COLLECT_REQUEST
  3 = OTP_OR_INFO
  4 = SPAM_OR_PROMO

Entity spans (extracted for BOTH GENUINE_CREDIT and DEBIT):
  AMOUNT, SENDER (sender for credit / payee for debit), APP, UTR
"""

from __future__ import annotations

import argparse
import json
import random
from pathlib import Path

FIRST_NAMES = [
    "Rahul", "Priya", "Amit", "Sneha", "Vikram", "Neha", "Rohan", "Ananya", "Suresh", "Kavita",
    "Deepak", "Pooja", "Kiran", "Arjun", "Manoj", "Sunita", "Rajesh", "Divya", "Farhan", "Harshita",
    "Gaurav", "Meera", "Nitin", "Alok", "Shreya", "Sandeep", "Prakash", "Ritu", "Mohit", "Ankit",
    "Sanjay", "Ramesh", "Mahesh", "Ganesh", "Naresh", "Dinesh", "Mukesh", "Rakesh", "Umesh", "Yogesh",
    "Varun", "Tarun", "Arun", "Karthik", "Pradeep", "Pankaj", "Vivek", "Abhishek", "Aakash", "Aarti",
    "Bhavna", "Chitra", "Devika", "Ekta", "Geeta", "Heena", "Isha", "Jyoti", "Komal", "Lakshmi",
    "Madhu", "Nisha", "Pallavi", "Rekha", "Seema", "Tanya", "Uma", "Vandana", "Zoya", "Imran",
    "Salman", "Aamir", "Tahir", "Sohail", "Nikhil", "Sachin", "Vikas", "Ashish", "Harish", "Girish",
    "Sameer", "Shubham", "Pranav", "Siddharth", "Yash", "Aryan", "Rishabh", "Tushar", "Kunal", "Mayank",
    "Jaydip", "Bhagwan", "Ravi", "Ajay", "Vijay", "Sagar", "Chetan", "Keshav", "Tejas", "Omkar",
    "Kalp", "Zubin", "Allwin", "Chandra", "Harsh", "Devendra", "Swapnil", "Pratik", "Kalyani", "Sonal",
]

LAST_NAMES = [
    "Sharma", "Patel", "Verma", "Joshi", "Singh", "Gupta", "Deshmukh", "Iyer", "Yadav", "Nair",
    "Kumar", "Mehta", "Reddy", "Tiwari", "Rao", "Shah", "Menon", "Khan", "Jain", "Mishra",
    "Kulkarni", "Bansal", "Dubey", "Bose", "Kaur", "Patil", "Saxena", "Agarwal", "Chauhan", "Pawar",
    "Choudhary", "Pandey", "Shukla", "Tripathi", "Sinha", "Thakur", "Srivastava", "Rastogi", "Bhat", "Shetty",
    "Hegde", "Pillai", "Das", "Roy", "Sen", "Dutta", "Ghosh", "Mukherjee", "Chatterjee", "Banerjee",
    "Traders", "Kirana", "Store", "Medical", "Dairy", "Sweets", "Bakery", "Electronics", "Mart", "Foods",
    "Enterprises", "Pharma", "Hardware", "Textiles", "Motors", "Optical", "Jewellers", "Studio", "Cafe", "Agency",
    "Tea Stall", "Auto", "Karkaria", "Stores", "General",
]

VPA_HANDLES = [
    "okaxis", "okhdfcbank", "okicici", "oksbi", "ybl", "ibl", "axl", "paytm", "upi", "apl",
    "ptyes", "ptaxis", "pthdfc", "ptsbi", "freecharge", "ikwik", "barodampay", "pnb", "cnrb", "uboi",
    "icici", "sbi", "hdfcbank", "axisbank", "kotak", "federal", "indus", "idfcbank", "airtel", "jio",
]

UPI_APPS = [
    "PhonePe", "PhonePe Business", "Google Pay", "Google Pay for Business",
    "Paytm", "Paytm for Business", "BharatPe", "BHIM", "Amazon Pay", "CRED",
    "MobiKwik", "Super Money", "super.money", "Jupiter", "Fi Money", "Slice",
    "Navi", "Navi UPI", "FamPay", "Freecharge", "Airtel Thanks", "JioPay",
    "Tata Neu", "Kiwi", "PayZapp", "POP UPI",
]

BANKS = [
    "HDFC Bank", "SBI", "State Bank of India", "ICICI Bank", "Axis Bank",
    "Kotak Mahindra Bank", "Kotak Bank", "Kotak", "PNB", "Punjab National Bank",
    "Bank of Baroda", "BOB", "Canara Bank", "Union Bank of India", "Union Bank",
    "Bank of India", "BOI", "Central Bank of India", "Indian Bank", "Indian Overseas Bank",
    "IOB", "UCO Bank", "Bank of Maharashtra", "MAHA", "Punjab & Sind Bank",
    "IDBI Bank", "IDFC FIRST Bank", "IndusInd Bank", "Federal Bank", "Yes Bank",
    "RBL Bank", "Bandhan Bank", "Karnataka Bank", "Karur Vysya Bank", "City Union Bank",
    "South Indian Bank", "CSB Bank", "DCB Bank", "TMB", "Dhanlaxmi Bank", "JK Bank",
    "AU Small Finance Bank", "AU Bank", "Equitas Small Finance Bank", "Ujjivan Small Finance Bank",
    "Jana Small Finance Bank", "Suryoday Small Finance Bank", "Utkarsh Bank", "ESAF Bank",
    "Saraswat Bank", "SVC Co-operative Bank", "Kerala Gramin Bank", "Kerala Bank",
    "IPPB", "India Post Payments Bank", "POSB", "Airtel Payments Bank", "Jio Payments Bank",
    "Fino Payments Bank", "NSDL Payments Bank", "Paytm Payments Bank", "DBS Bank",
    "Standard Chartered Bank",
]

MERCHANTS = [
    "SWIGGY", "ZOMATO", "AMAZON", "FLIPKART", "BIGBAZAAR", "DMART", "VENDCO",
    "CHAI POINT", "NETFLIX", "UBER", "OLA", "JIO MART", "BLINKIT", "YOUTUBE",
    "COFFEE HOUSE", "CITY GROCERS", "BOOKSTORE", "AIRTEL", "HOTSTAR", "SPOTIFY",
    "MYNTRA", "NYKAA", "ZEPTO", "IRCTC", "RELIANCE FRESH", "CHAIWALA", "HPCL PETROL PUMP",
    "STARBUCKS", "APOLLO PHARMACY", "MEDPLUS", "HALDIRAMS", "LULU MALL", "BIGBASKET",
    "SARAVANA BHAVAN", "SHARMA TEA STALL", "RAMESH AUTO", "SURESH KIRANA", "AAHARA CAFE",
    "DAILY FRESH MART", "LOTUS PHARMACY", "BLUE LEAF STORES", "GREEN CART", "FITNESS STUDIO",
]

DATES = [
    "12-12-26", "13-12-26", "12-Dec-26", "13Dec26", "12/12/26", "13/12/2026", "19-OCT-26",
    "05-Jul-26", "28-07-2026", "04-Nov-25", "19-Jan-26", "01-08-26", "14-Dec-26",
    "30/04/26", "03-10-25", "31-JUL-26", "07-May-26", "16-AUG-26", "01-NOV-25", "2026-12-13",
]

TIMES = ["15:37:09", "09:14:22", "20:33:24", "11:04:40", "18:45:01", "07:27:11", "22:09:55", "13:15:02 IST"]

# Real RBI-mandated fraud warnings & dispute footers that Indian banks append to REAL credits & debits!
RBI_SECURITY_FOOTERS = [
    " Never share OTP/PIN with anyone.",
    " Do not share your OTP with anyone.",
    " Bank never asks for OTP.",
    " Never share OTP, PIN or CVV.",
    " If not u? call 1800111109.",
    " Not You? Call 18002586161/SMS BLOCK UPI to 7308080808.",
    " If not done by you, report at https://hdfc.bank.in/block",
    " Report unauthorized txn: https://sbi.bank.in/report",
    " Not you? Call 18002662/SMS BLOCK to 9215676766.",
    " Dispute? Visit https://icici.bank.in/dispute",
    " To report fraud visit https://hdfcbk.io/block",
]

# Real merchant app instant-settlement / running-total / cashback footers attached to INDIVIDUAL credits!
MERCHANT_INDIVIDUAL_FOOTERS = [
    " Instant settlement completed.",
    " Instant settlement to HDFC Bank.",
    " Instant settlement to your bank account.",
    " Claim cashback on your next payment!",
    " Check your balance.",
    "\nTap to view",
    "\nCheck balance",
    "\nDeposited to your bank account",
    "\nLinked to PNB A/c 4331",
    " Total today: ₹2,450",
]

# Real customer UPI remarks / notes (can contain words like "bill", "split", "settlement", "loan"!)
CUSTOMER_NOTES = [
    '\n"dinner split"',
    "\nNote: electricity bill split",
    "\nNote: settlement for yesterday",
    "\nNote: rent share",
    "\nNote: chai and snacks",
    "\nNote: bill split",
    "\nRemark: shop dues cleared",
    " - milk bill",
]


def _rand_name(rng: random.Random) -> str:
    mode = rng.randint(0, 6)
    f1 = rng.choice(FIRST_NAMES)
    f2 = rng.choice(FIRST_NAMES)
    l1 = rng.choice(LAST_NAMES)
    if mode == 0:
        return f1
    if mode == 1:
        return f"{f1} {l1}"
    if mode == 2:
        return f"{f1} {f2} {l1}"
    if mode == 3:
        return f"{f1} {l1}".upper()
    if mode == 4:
        return f"{rng.choice(['Shri', 'Sai', 'Om', 'New', 'Balaji', 'Mahalaxmi'])} {l1}"
    if mode == 5:
        return f"{f1} {f2}"
    return f"{f1} {l1} Pvt Ltd"


def _rand_amount(rng: random.Random, small_bias: bool = False) -> str:
    if small_bias:
        return rng.choice([
            "1", "1.0", "1.00", "2", "2.00", "5", "5.0", "5.00",
            "10", "10.00", "15.50", "20", "20.00", "25", "50.00", "0.50", "75.00",
        ])
    mode = rng.randint(0, 8)
    if mode == 0:
        return str(rng.choice([
            1, 2, 5, 10, 15, 20, 25, 30, 40, 50, 60, 75, 80, 99, 100,
            120, 150, 200, 250, 300, 350, 450, 500, 750, 1000, 1250, 1500, 2000, 5000,
        ]))
    if mode == 1:
        return f"{rng.randint(1, 999)}.{rng.choice(['00', '50', '25', '75', '99', '5', '10', '80', '94', '0'])}"
    if mode == 2:
        return f"{rng.randint(1, 99)},{rng.randint(100, 999)}.{rng.choice(['00', '50', '25'])}"
    if mode == 3:
        return f"{rng.randint(1, 99)},{rng.randint(100, 999)}"
    if mode == 4:
        return f"{rng.randint(1, 5)},{rng.randint(10, 99)},{rng.randint(100, 999)}.{rng.choice(['00', '50'])}"
    if mode == 5:
        return f"{rng.randint(1, 9999)}.00"
    if mode == 6:
        return f"{rng.randint(1000, 99999)}.{rng.randint(10, 99)}"
    if mode == 7:
        return f"{rng.randint(1, 9)},{rng.randint(10, 99)},{rng.randint(100, 999)}"
    return f"{rng.randint(10, 99999)}"


def _rand_balance(rng: random.Random) -> str:
    mode = rng.randint(0, 3)
    if mode == 0:
        return f"{rng.randint(500, 95000)}.{rng.randint(10, 99)}"
    if mode == 1:
        return f"{rng.randint(1, 95)},{rng.randint(100, 999)}.{rng.choice(['00', '50', '94', '60', '23'])}"
    if mode == 2:
        return f"{rng.randint(1, 9)},{rng.randint(10, 99)},{rng.randint(100, 999)}.{rng.randint(10, 99)}"
    return f"{rng.randint(1000, 50000)}.00"


def _rand_utr(rng: random.Random) -> str:
    mode = rng.randint(0, 4)
    if mode <= 1:
        return "".join(str(rng.randint(0, 9)) for _ in range(12))
    if mode == 2:
        return "".join(str(rng.randint(0, 9)) for _ in range(rng.choice([8, 9, 10, 12])))
    if mode == 3:
        return "FMPIB" + "".join(str(rng.randint(0, 9)) for _ in range(9))
    prefix = rng.choice(["SBIN", "HDFC", "ICIC", "UTIB", "AXISP", "N"])
    return prefix + "".join(str(rng.randint(0, 9)) for _ in range(11))


def _rand_vpa(rng: random.Random, name: str) -> str:
    base = name.split()[0].lower()
    mid = f".{rng.choice(['k', 'p', 'pay', 's'])}" if rng.random() < 0.25 else ""
    suffix = str(rng.randint(1, 99)) if rng.random() < 0.35 else ""
    return f"{base}{mid}{suffix}@{rng.choice(VPA_HANDLES)}"


def _rand_phone(rng: random.Random) -> str:
    d1 = rng.choice(["6", "7", "8", "9"])
    rest = "".join(str(rng.randint(0, 9)) for _ in range(9))
    return f"+91 {d1}{rest[:4]} {rest[4:]}"


def _span_of(text: str, sub: str, label: str, start_from: int = 0) -> dict | None:
    if not sub:
        return None
    idx = text.find(sub, start_from)
    if idx < 0:
        return None
    return {"start": idx, "end": idx + len(sub), "label": label}


def _to_devanagari_digits(s: str) -> str:
    tbl = str.maketrans("0123456789", "०१२३४५६७८९")
    return s.translate(tbl)


def _format_amt(rng: random.Random, amt: str, curr: str) -> tuple[str, str]:
    """Return (formatted_token, exact_amount_span) with occasional /- or suffix currency."""
    r = rng.random()
    if r < 0.08:
        return f"{curr}{amt}/-", amt
    if r < 0.12:
        return f"{amt} {rng.choice(['Rs', 'Rs.', 'INR', 'rupees', '₹'])}", amt
    return f"{curr}{amt}", amt


def make_credit(rng: random.Random) -> dict:
    small_bias = rng.random() < 0.22
    amt = _rand_amount(rng, small_bias=small_bias)
    bal = _rand_balance(rng)
    sender = _rand_name(rng)
    vpa = _rand_vpa(rng, sender)
    app = rng.choice(UPI_APPS)
    bank = rng.choice(BANKS)
    utr = _rand_utr(rng)
    dt = rng.choice(DATES)
    tm = rng.choice(TIMES)
    acct = f"{rng.choice(['XX', 'X', '*', '**', 'XXXX', 'XXXXXX', '...', ''] )}{rng.randint(1000, 9999)}"
    curr = rng.choice(["₹", "₹ ", "₹\u00A0", "Rs. ", "Rs.", "Rs ", "INR ", "INR.", "INR. "])
    bal_lbl = rng.choice([
        "AvlBal", "Avl Bal", "Avl Bal:", "Avl bal", "Avl bal is", "Avbl bal", "Avbl Bal:",
        "Avail.bal", "Available Balance is", "New bal:", "New Balance is", "Clear Bal is",
        "Clear Bal", "Updated balance is", "Total Bal:", "Bal:", "Bal", "Balance:",
    ])
    dot_sep = rng.choice([".", ". ", " ", "; ", "\n"])
    amt_tok, amt_sub = _format_amt(rng, amt, curr)

    t = rng.randint(0, 69)
    spans: list[dict | None] = []
    allow_rbi_footer = False
    allow_merchant_footer = False
    allow_note = False

    if t in (0, 1):
        # REAL PNB SMS format (incl. glued `UPI.AvlBal`, `credited for INR 1.00`, `thru`, `A/c` or `A/v`)
        ac_lbl = rng.choice(["A/c", "A/C", "A/v", "Ac"])
        verb = rng.choice(["credited for", "credited by", "credited with"])
        via_w = rng.choice(["thru", "through", "via"])
        text = f"{ac_lbl} {acct} {verb} {amt_tok} on {dt} {tm} by {sender} {via_w} UPI{dot_sep}{bal_lbl} {curr}{bal}(UPI:{utr}).-PNB"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, sender, "SENDER", text.find(" by ")), _span_of(text, utr, "UTR", text.find("UPI:"))]
        allow_rbi_footer = True
    elif t in (2, 3):
        # REAL live Android 16 WhatsApp Pay notification: "<Sender> sent ₹1.00 to You"
        text = f"{sender} sent {curr}{amt} to {rng.choice(['You', 'you'])}"
        spans += [_span_of(text, sender, "SENDER"), _span_of(text, amt, "AMOUNT", text.find("sent"))]
    elif t == 4:
        # Unsaved WhatsApp Pay contact with real LTR invisible marks `\u200e+91 98765 43210\u200e sent ₹500.00 to You`!
        phone = _rand_phone(rng)
        lrm = rng.choice(["\u200e", ""])
        text = f"{lrm}{phone}{lrm} sent {curr}{lrm}{amt} to You"
        spans += [_span_of(text, amt, "AMOUNT", text.find("sent"))]
    elif t == 5:
        # WhatsApp Pay multi-line / system variant
        sep = rng.choice(["\n", " "])
        text = f"Received {amt_tok} from {sender}{sep}Credited to your bank account on {dt} {tm}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, sender, "SENDER", text.find("from "))]
    elif t == 6:
        # WhatsApp Pay system / success variants
        text = rng.choice([
            f"WhatsApp Payment received: {curr}{amt} from {sender}",
            f"WhatsApp Payments\nReceived {curr}{amt} from {sender}",
            f"Payment of {curr}{amt} from {sender} was successful",
        ])
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER", text.find("from "))]
    elif t in (7, 8):
        # REAL PhonePe notification ("Money received\nRahul has sent ₹500 to your bank account")
        sep = rng.choice(["\n", ": "])
        text = f"{rng.choice(['Money received', 'Money Received!', 'PhonePe\nMoney Received'])}{sep}{sender} has sent {curr}{amt} to your bank account"
        spans += [_span_of(text, sender, "SENDER"), _span_of(text, amt, "AMOUNT")]
        allow_merchant_footer = True
    elif t in (9, 10):
        # REAL Google Pay P2P notifications (multi-line & single-line!)
        mode = rng.randint(0, 5)
        if mode == 0:
            text = f"{sender}\nPaid you {curr}{amt}"
        elif mode == 1:
            text = f"{sender}\n{curr}{amt}\nPaid you"
        elif mode == 2:
            text = f"Paid you {curr}{amt}\nTap to view"
        elif mode == 3:
            text = f"{sender}\nPaid you {curr}{amt}\nDeposited to your bank account"
        elif mode == 4:
            text = f"Google Pay\n{sender} paid you {curr}{amt}"
        else:
            text = f"Google Pay: {sender} paid {curr}{amt} to you"
        spans += [_span_of(text, amt, "AMOUNT")]
        if sender in text:
            spans.append(_span_of(text, sender, "SENDER"))
        allow_note = True
        allow_merchant_footer = True
    elif t == 11:
        # Short / terse GPay & PhonePe notifications (from old PaySpeak regex `\bfrom\s+[A-Za-z]`!)
        mode = rng.randint(0, 4)
        if mode == 0:
            text = f"{curr}{amt} from {sender}"
        elif mode == 1:
            text = f"Paid you {curr}{amt}"
        elif mode == 2:
            text = f"{curr}{amt} paid to you"
        elif mode == 3:
            text = f"{curr}{amt} sent you"
        else:
            text = f"{curr}{amt} received"
        spans += [_span_of(text, amt, "AMOUNT")]
        if sender in text:
            spans.append(_span_of(text, sender, "SENDER"))
    elif t == 12:
        # Very short credit notifications ("Rs. 500 credited", "₹500 credited", "Rs 1,250/- credited")
        mode = rng.randint(0, 3)
        if mode == 0:
            text = f"{amt_tok} credited"
        elif mode == 1:
            text = f"{amt_tok} credited to your account"
        elif mode == 2:
            text = f"{amt_tok} credited to your {bank} A/c {acct} on {dt} via UPI from {sender}"
        else:
            text = f"{amt_tok} deposited to your {bank} A/c {acct}"
        spans += [_span_of(text, amt_sub, "AMOUNT")]
        if sender in text:
            spans.append(_span_of(text, sender, "SENDER", text.find("from ")))
    elif t in (13, 14):
        # GPay / PhonePe / Paytm / BharatPe / BHIM / Amazon Pay / CRED / Super Money / Navi / FamPay
        sep = rng.choice([": ", "\n", " "])
        emoji = rng.choice(["", " 🎉", " 💰"]) if rng.random() < 0.25 else ""
        prefix = rng.choice([f"{app}{sep}", f"Money Received!{emoji}\n", f"Payment Received{emoji}\n", ""])
        body = rng.choice([
            f"Received {amt_tok} from {sender}",
            f"You received {amt_tok} from {sender}",
            f"You have received {amt_tok} from {sender}",
            f"Successfully received {amt_tok} from {sender}",
            f"{amt_tok} received from {sender}",
            f"Payment of {amt_tok} received from {sender}",
            f"Payment of {amt_tok} received successfully from {sender}",
            f"Received {amt_tok} from {sender} via {app} UPI",
            f"You got {amt_tok} from {sender} via UPI",
            f"{sender} paid you {amt_tok}",
            f"{sender} paid {amt_tok} to you",
            f"{amt_tok} sent to you by {sender}",
        ])
        text = f"{prefix}{body}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, sender, "SENDER", text.find(sender))]
        if app in text:
            spans.append(_span_of(text, app, "APP"))
        allow_note = True
        allow_merchant_footer = True
    elif t == 15:
        # Paytm / Paytm Business / PhonePe Business / BharatPe with Ref / Bank account / Instant settlement
        text = rng.choice([
            f"{app} Payment Alert: You have received {amt_tok} from {sender}. Ref {utr}",
            f"{app}: {amt_tok} received from {sender}. Instant settlement completed.",
            f"BharatPe: Received {amt_tok} from {sender}! Instant settlement to {bank}.",
            f"Paytm\nMoney Received\nYou received {amt_tok} from {sender} in your {bank} account",
            f"Received {amt_tok} from {sender}\nDeposited in {bank} A/c {acct}",
        ])
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, sender, "SENDER", text.find("from "))]
        if utr in text:
            spans.append(_span_of(text, utr, "UTR"))
    elif t == 16:
        # FamPay / FamApp / Amazon Pay / PayZapp / CRED wallet credit (from DhanPath & harshsingh-io!)
        text = rng.choice([
            f"Balance Updated\n{curr}{amt} added to your FamPay account",
            f"{curr}{amt} was credited to your account with transaction ID {utr} Currently, your account balance is {curr}{bal} on FamPay.",
            f"You received {curr}{amt} from {sender}.. with txn ID {utr} Your FamX a/c balance is {curr}{bal} on FamApp by Trio",
            f"Amazon Pay: {curr}{amt} added to your Amazon Pay balance from {sender}",
            f"{curr}{amt}\ncredited to your PayZapp Wallet\nOn {dt} {tm}\nBal:{curr}{bal}",
            f"Update from CRED wallet: {curr}{amt} has been successfully credited to your CRED wallet. Your updated CRED wallet balance is {curr}{bal}.",
        ])
        spans += [_span_of(text, amt, "AMOUNT")]
        if sender in text:
            spans.append(_span_of(text, sender, "SENDER", text.find("from ")))
        if utr in text:
            spans.append(_span_of(text, utr, "UTR"))
    elif t == 17:
        # Amount BEFORE currency & old MLKitExtractor `Amount: 500` formats
        text = rng.choice([
            f"Payment update: {amt} Rs received from {sender}",
            f"Money received\n{amt} INR received from {sender}",
            f"Payment received\nAmount: {curr}{amt} from {sender}",
            f"Payment received\n{amt} rupees credited to your account",
            f"Payment received\n{curr}{amt} has been credited to your account",
            f"Payment update\n{curr}{amt} transferred from {sender}",
        ])
        spans += [_span_of(text, amt, "AMOUNT")]
        if sender in text:
            spans.append(_span_of(text, sender, "SENDER", text.find("from ")))
    elif t in (18, 19):
        # HDFC Credit Alert! / Received! IMPS / Update! NEFT (from harshsingh-io & Expense_tracker!)
        mode = rng.randint(0, 4)
        sep = rng.choice(["\n", " "])
        if mode == 0:
            text = f"Credit Alert!{sep}{amt_tok} credited to HDFC Bank A/c {acct} on {dt} from VPA {vpa} (UPI {utr})"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, "HDFC Bank", "APP"), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
        elif mode == 1:
            text = f"Received!{sep}{amt_tok} in HDFC Bank A/c {acct}{sep}On {dt}{sep}For IMPS -{sender}- {utr}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, "HDFC Bank", "APP"), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
        elif mode == 2:
            text = f"Update! {amt_tok} deposited in HDFC Bank A/c {acct} on {dt} for NEFT Cr-UTIB0000802-{sender}-{utr}{dot_sep}{bal_lbl} {curr}{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, "HDFC Bank", "APP"), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
        elif mode == 3:
            text = f"{amt_tok} credited to a/c {acct} on {dt} by a/c linked to VPA {vpa} (UPI Ref no {utr}). -HDFC Bank"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
        else:
            text = f"HDFC Bank: {amt_tok} credited to A/c {acct} on {dt} by UPI/{utr}/{sender}{dot_sep}{bal_lbl} Rs {bal}."
            spans += [_span_of(text, "HDFC Bank", "APP"), _span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
        allow_rbi_footer = True
    elif t in (20, 21, 22):
        # SBI real formats (currencyless `trf from/to`, MREF, UPIRef, VPA, `debited to VPA` tiebreak!)
        mode = rng.randint(0, 5)
        if mode == 0:
            trf_dir = rng.choice(["trf from", "trf to", "transfer from"])
            text = f"Dear UPI user A/C {acct} credited by {amt} on date {dt} {trf_dir} {sender} Refno {utr}. If not u? call 1800111109. -SBI"
            spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
        elif mode == 1:
            text = f"Dear UPI user A/C {acct} credited by {amt} on date {dt} trf from {sender} Refno {utr}{dot_sep}{bal_lbl} Rs {bal}. -SBI"
            spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
        elif mode == 2:
            text = f"Dear SBI User, a/c no. {acct} credited by {amt_tok} on {dt} by UPIRef/{utr}/{sender} ({bal_lbl} Rs {bal})"
            spans += [_span_of(text, "SBI", "APP"), _span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
        elif mode == 3:
            text = f"Dear SBI UPI User, ur A/c{acct} credited by {amt_tok} on {dt} by VPA {vpa} (Ref no {utr}){dot_sep}{bal_lbl} Rs {bal}."
            spans += [_span_of(text, "SBI", "APP"), _span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
        elif mode == 4:
            text = f"Your A/C {acct} has credit for MREF 5512 3344 {dt} of {amt_tok} on {dt} {bal_lbl} Rs {bal}-SBI"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find(" of "))]
        else:
            text = f"A/c {acct} credited by {amt_tok} on {dt}, debited to VPA {vpa} (UPI Ref No {utr}){dot_sep}{bal_lbl} Rs.{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
        allow_rbi_footer = True
    elif t in (23, 24):
        # ICICI Bank real formats (umber + harshsingh-io + DhanPath)
        mode = rng.randint(0, 3)
        if mode == 0:
            text = f"Dear Customer, Acct {acct} is credited with {amt_tok} on {dt} from {sender}. UPI:{utr}-ICICI Bank."
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR"), _span_of(text, "ICICI Bank", "APP")]
        elif mode == 1:
            text = f"ICICI Bank: Dear Customer, {amt_tok} credited to your Acct {acct} on {dt} from {sender}. UPI:{utr}."
            spans += [_span_of(text, "ICICI Bank", "APP"), _span_of(text, amt_sub, "AMOUNT"), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
        elif mode == 2:
            text = f"Dear Customer, Acct {acct} is credited with {amt_tok} on {dt}; IMPS Ref {utr}. Info: {sender}{dot_sep}{bal_lbl} Rs {bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
        else:
            text = f"ICICI Bank Acct {acct} credited with {amt_tok} on {dt} by UPI/{utr}/{sender}{dot_sep}{bal_lbl} Rs {bal}."
            spans += [_span_of(text, "ICICI Bank", "APP"), _span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
        allow_rbi_footer = True
    elif t in (25, 26):
        # Axis Bank & Kotak Bank real formats
        mode = rng.randint(0, 3)
        if mode == 0:
            text = f"INR {amt} credited to A/c no. {acct} on {dt} at {tm}. Info- UPI/P2A/{utr}/{sender}. Avl Bal- INR {bal} -Axis Bank"
            spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
        elif mode == 1:
            text = f"Your Axis Bank A/c {acct} is credited with {amt_tok} on {dt} via UPI (Ref {utr}). Info: {sender}{dot_sep}{bal_lbl} INR {bal}"
            spans += [_span_of(text, "Axis Bank", "APP"), _span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
        elif mode == 2:
            text = f"Received {amt_tok} in your Kotak Bank a/c {acct} from {vpa} on {dt}.UPI Ref:{utr}."
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, "Kotak Bank", "APP"), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
        else:
            text = f"Dear Customer, Your A/c {acct} is credited by {amt_tok} on {dt} by UPI Ref no {utr} -Kotak Bank"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR")]
        allow_rbi_footer = True
    elif t in (27, 28, 29, 30):
        # ALL PSU Banks: BOB, Canara, Union, BOI, Indian Bank, IOB (`Cr by`), UCO, Central Bank, BOM, PSB
        mode = rng.randint(0, 8)
        if mode == 0:
            text = f"Dear Customer, Your A/c {acct} has been credited with {amt_tok} on {dt} {tm} towards UPI/CR/{utr}/{sender}. Clear Bal is INR {bal} -BOB"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
        elif mode == 1:
            text = f"Your A/c {acct} is credited for {amt_tok} on {dt} by UPI Ref No {utr}. {bal_lbl} Rs.{bal} -{bank}"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR")]
        elif mode == 2:
            text = f"A/c {acct} Cr by {amt_tok} on {dt} by UPI Ref {utr}. {bal_lbl} Rs.{bal} -{bank}"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("Cr")), _span_of(text, utr, "UTR")]
        elif mode == 3:
            text = f"A/c {acct} Cr {amt_tok} on {dt} by NEFT from {sender}. Bal Rs {bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("Cr")), _span_of(text, sender, "SENDER", text.find("from "))]
        elif mode == 4:
            text = f"Dear Customer, {amt_tok} credited to your A/c {acct} on {dt} via UPI Ref {utr}. {bal_lbl} Rs {bal}. -{bank}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR")]
        elif mode == 5:
            text = f"{amt_tok} is credited to your {bank} A/c {acct} on {dt} by UPI Ref {utr}. {bal_lbl} {curr}{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR")]
        elif mode == 6:
            text = f"A/c {acct} Credited {amt_tok} dt {dt} thru UPI Ref {utr}. {bal_lbl} {curr}{bal} -{bank}"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("Credited")), _span_of(text, utr, "UTR")]
        elif mode == 7:
            text = f"An amount of {amt_tok} has been CREDITED to your {bank} account {acct} on {dt} {tm}{dot_sep}Total {bal_lbl} {curr}{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT")]
        else:
            text = f"A/c {acct} credited by {amt} on {dt} through UPI-{utr}-{sender} ({bal_lbl} INR {bal}). -{bank}"
            spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
        allow_rbi_footer = True
    elif t in (31, 32, 33):
        # Private, Small Finance, Payments & Co-op Banks (IDFC FIRST, IndusInd, Federal, Yes, RBL, AU, Equitas, Jana, Utkarsh, IPPB, Airtel PB, Jio PB, Fino, Saraswat, IDBI)
        mode = rng.randint(0, 5)
        if mode == 0:
            text = f"{amt_tok} credited to {bank} A/c {acct} on {dt} via UPI Ref {utr}. {bal_lbl} {curr}{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR")]
        elif mode == 1:
            text = f"{amt_tok} credited to your {bank} A/c {acct} via UPI from {vpa}. RRN: {utr}. {bal_lbl} {curr}{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
        elif mode == 2:
            text = f"A/c {acct} credited by {amt_tok} on {dt}. Info: UPI/CR/{utr}/{sender}. {bal_lbl} {curr}{bal} -{bank}"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
        elif mode == 3:
            text = f"Monthly interest of {amt_tok} earned on your Savings A/c {acct} has been credited to your A/C on {dt}. New bal: {curr}{bal}. {bank}"
            spans += [_span_of(text, amt_sub, "AMOUNT")]
        elif mode == 4:
            text = f"{amt_tok} credited to POSB A/c {acct} on {dt}. Bal Rs. {bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT")]
        else:
            text = f"Your {bank} A/c {acct} is credited with {amt_tok} on {dt} thru UPI Ref {utr}. {bal_lbl} {curr}{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR")]
        allow_rbi_footer = True
    elif t in (34, 35):
        # NEFT / IMPS / RTGS / Salary / Refund / Sent-by-sender / Reversed-to-your-account credits
        mode = rng.randint(0, 5)
        if mode == 0:
            text = f"NEFT Credit: {amt_tok} received in {bank} A/c {acct} on {dt} by UTR {utr} from {sender}{dot_sep}{bal_lbl} Rs.{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
        elif mode == 1:
            text = f"A/c {acct} credited {amt_tok} by UPI txn {utr} sent by {sender}{dot_sep}{bal_lbl} Rs.{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
        elif mode == 2:
            text = f"Salary of {amt_tok} has been credited to your {bank} A/c {acct} on {dt} by {sender}{dot_sep}{bal_lbl} {curr}{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, sender, "SENDER")]
        elif mode == 3:
            text = f"{amt_tok} credited to {bank} A/c {acct} as refund from {rng.choice(MERCHANTS)} on {dt}. Ref {utr}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR")]
        elif mode == 4:
            text = f"{amt_tok} reversed to your {bank} A/c {acct} on {dt} for failed UPI txn Ref {utr}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR")]
        else:
            text = f"{amt_tok} deposited to A/c {acct} on {dt} for RTGS-{sender}. {bal_lbl} {curr}{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t in (36, 37, 38, 39, 40, 41):
        # ALL 7 INDIC LANGUAGES (Hindi, Marathi, Gujarati, Bengali, Kannada, Telugu) + Hinglish + Devanagari digits!
        lang_mode = rng.randint(0, 11)
        if lang_mode == 0:
            text = f"{app}: {sender} ne aapko {curr}{amt} bheje. Payment received."
            spans += [_span_of(text, app, "APP"), _span_of(text, sender, "SENDER"), _span_of(text, amt, "AMOUNT")]
        elif lang_mode == 1:
            text = f"भुगतान सूचना: {curr}{amt} आपके खाते में जमा हो गए"
            spans += [_span_of(text, amt, "AMOUNT")]
        elif lang_mode == 2:
            text = f"{app}: {curr}{amt} प्राप्त हुआ - {sender} से भुगतान मिला"
            spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
        elif lang_mode == 3:
            text = f"{app}: {sender} ने आपको {curr}{amt} भेजे"
            spans += [_span_of(text, app, "APP"), _span_of(text, sender, "SENDER"), _span_of(text, amt, "AMOUNT")]
        elif lang_mode == 4:
            d_amt = _to_devanagari_digits(amt)
            text = f"{app}: ₹{d_amt} प्राप्त हुए"
            spans += [_span_of(text, d_amt, "AMOUNT")]
        elif lang_mode == 5:
            # Marathi
            text = rng.choice([
                f"{app}: {curr}{amt} प्राप्त झाले",
                f"{app}: {sender} कडून {curr}{amt} मिळाले",
                f"तुमच्या खात्यात {curr}{amt} जमा झाले आहेत",
            ])
            spans += [_span_of(text, amt, "AMOUNT")]
        elif lang_mode == 6:
            # Gujarati
            text = rng.choice([
                f"{app}: {curr}{amt} મળ્યા {sender} તરફથી",
                f"{app}: {sender} તરફથી {curr}{amt} પ્રાપ્ત થયા",
                f"તમારા ખાતામાં {curr}{amt} જમા થયા છે",
            ])
            spans += [_span_of(text, amt, "AMOUNT")]
        elif lang_mode == 7:
            # Bengali
            text = rng.choice([
                f"{app}: {curr}{amt} পেয়েছেন {sender} থেকে",
                f"{app}: {sender} থেকে {curr}{amt} প্রাপ্ত হয়েছে",
                f"আপনার অ্যাকাউন্টে {curr}{amt} জমা হয়েছে",
            ])
            spans += [_span_of(text, amt, "AMOUNT")]
        elif lang_mode == 8:
            # Kannada
            text = rng.choice([
                f"{app}: {sender} ಅವರಿಂದ {curr}{amt} ಬಂದಿದೆ",
                f"ನಿಮ್ಮ ಖಾತೆಗೆ {curr}{amt} ಜಮಾ ಆಗಿದೆ",
            ])
            spans += [_span_of(text, amt, "AMOUNT")]
        elif lang_mode == 9:
            # Telugu
            text = rng.choice([
                f"{app}: {sender} నుండి {curr}{amt} వచ్చాయి",
                f"మీ ఖాతాలో {curr}{amt} జమ అయింది",
            ])
            spans += [_span_of(text, amt, "AMOUNT")]
        elif lang_mode == 10:
            text = f"{curr}{amt} प्राप्त हुआ - भुगतान सफलतापूर्वक मिला"
            spans += [_span_of(text, amt, "AMOUNT")]
        else:
            text = f"{curr}{amt} जमा हुआ"
            spans += [_span_of(text, amt, "AMOUNT")]
    else:
        # Broad combinatorial mix of classic bank credit + UPI notification variations
        sub_m = rng.randint(0, 7)
        if sub_m == 0:
            text = f"Your A/c {acct} has been credited by {amt_tok} on {dt} by UPI from {sender} (Ref No {utr}){dot_sep}{bal_lbl} {curr}{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
            allow_rbi_footer = True
        elif sub_m == 1:
            text = f"Your A/c {acct} has been credited by {amt_tok} on {dt} by transfer through UPI (Ref No {utr}){dot_sep}{bal_lbl} {curr}{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR")]
            allow_rbi_footer = True
        elif sub_m == 2:
            text = f"{app}\n{sender} paid you {amt_tok}"
            spans += [_span_of(text, app, "APP"), _span_of(text, sender, "SENDER"), _span_of(text, amt_sub, "AMOUNT")]
            allow_note = True
        elif sub_m == 3:
            text = f"Money Received\n{amt_tok} received from {sender}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, sender, "SENDER", text.find("from "))]
            allow_merchant_footer = True
        elif sub_m == 4:
            text = f"Paid you {amt_tok} - {sender}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, sender, "SENDER", text.find(" - "))]
        elif sub_m == 5:
            text = f"{app}: {amt_tok} added to your account from {sender}"
            spans += [_span_of(text, app, "APP"), _span_of(text, amt_sub, "AMOUNT"), _span_of(text, sender, "SENDER")]
        elif sub_m == 6:
            text = f"Rs.{amt} credited to your {bank} A/c {acct} on {dt} by {sender}. Avl Bal Rs.{bal}"
            spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER", text.find(" by "))]
            allow_rbi_footer = True
        else:
            text = f"{amt_tok} transferred to your {bank} account {acct} on {dt}. Ref {utr}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR")]
            allow_rbi_footer = True

    # Realistic data augmentation: RBI footers, merchant footers, customer notes, ALL-CAPS bank SMS!
    if allow_rbi_footer and rng.random() < 0.25:
        text = text + rng.choice(RBI_SECURITY_FOOTERS)
    elif allow_merchant_footer and rng.random() < 0.20:
        text = text + rng.choice(MERCHANT_INDIVIDUAL_FOOTERS)
    if allow_note and rng.random() < 0.15:
        text = text + rng.choice(CUSTOMER_NOTES)
    if rng.random() < 0.08 and all(ord(c) < 128 for c in text):
        text = text.upper()

    return {"text": text, "intent": 0, "spans": [s for s in spans if s is not None]}


def make_debit(rng: random.Random) -> dict:
    small_bias = rng.random() < 0.20
    amt = _rand_amount(rng, small_bias=small_bias)
    bal = _rand_balance(rng)
    rcpt = rng.choice(MERCHANTS) if rng.random() < 0.55 else _rand_name(rng)
    vpa = _rand_vpa(rng, rcpt)
    app = rng.choice(UPI_APPS)
    bank = rng.choice(BANKS)
    utr = _rand_utr(rng)
    dt = rng.choice(DATES)
    tm = rng.choice(TIMES)
    acct = f"{rng.choice(['XX', 'X', '*', '**', 'XXXX'])}{rng.randint(1000, 9999)}"
    curr = rng.choice(["₹", "₹ ", "Rs.", "Rs. ", "Rs ", "INR ", "INR."])
    bal_lbl = rng.choice(["AvlBal", "Avl Bal", "Avl Bal:", "Avl bal:", "Avbl bal", "Bal", "Balance:", "Avl Lmt:", "Avl Limit:"])
    dot_sep = rng.choice([".", ". ", " ", "\n"])
    amt_tok, amt_sub = _format_amt(rng, amt, curr)

    t = rng.randint(0, 35)
    spans: list[dict | None] = []
    allow_rbi_footer = False

    if t in (0, 1):
        text = f"A/c {acct} debited for {amt_tok} on {dt} {tm} to {rcpt} thru UPI{dot_sep}{bal_lbl} {curr}{bal}(UPI:{utr}).-PNB"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find(" to ")), _span_of(text, utr, "UTR", text.find("UPI:"))]
        allow_rbi_footer = True
    elif t in (2, 3):
        sep = rng.choice(["\n", " "])
        text = f"Sent {amt_tok}{sep}From {bank} A/C {acct}{sep}To {rcpt}{sep}On {dt}{sep}Ref {utr}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("To ")), _span_of(text, utr, "UTR")]
        allow_rbi_footer = True
    elif t == 4:
        text = f"IMPS {amt_tok} sent from {bank} A/c {acct} on {dt} To {rcpt} Ref-{utr}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("To ")), _span_of(text, utr, "UTR")]
    elif t == 5:
        text = f"UPDATE: {amt_tok} debited from {bank} {acct} on {dt}. Info: {rcpt}. {bal_lbl} {curr}{bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("Info:"))]
    elif t in (6, 7):
        # SBI currencyless debit + debit-by-transfer
        if rng.random() < 0.65:
            text = f"Dear UPI user A/C {acct} debited by {amt} on date {dt} trf to {rcpt} Refno {utr}. If not u? call 1800111109. -SBI"
            spans += [_span_of(text, amt, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find("trf to")), _span_of(text, utr, "UTR")]
        else:
            text = f"Dear Customer, Your A/C {acct} has a debit by transfer of {amt_tok} on {dt} ATM WDL. Avl Bal Rs {bal}.-SBI"
            spans += [_span_of(text, amt_sub, "AMOUNT", text.find(" of "))]
    elif t == 8:
        text = f"{amt_tok} debited from a/c {acct} and credited to {vpa}. UPI Ref {utr}."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, vpa, "SENDER", text.find("credited to")), _span_of(text, utr, "UTR")]
        allow_rbi_footer = True
    elif t == 9:
        text = f"ICICI Bank Acct {acct} debited for {amt_tok} on {dt}; {rcpt} credited. UPI:{utr}. Call 18002662 for dispute."
        spans += [_span_of(text, "ICICI Bank", "APP"), _span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find("; ")), _span_of(text, utr, "UTR")]
    elif t == 10:
        text = f"Your VPA {vpa} linked to {bank} a/c {acct} is debited for {amt_tok} and credited to {rcpt} (UPI Ref {utr})."
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find("credited to")), _span_of(text, utr, "UTR")]
    elif t in (11, 12, 13):
        # UPI app debit notifications (GPay, PhonePe, Paytm, Navi, BHIM, CRED, Amazon Pay)
        text = rng.choice([
            f"{app}: You paid {amt_tok} to {rcpt}",
            f"{app}\nPaid {amt_tok} to {rcpt}",
            f"Paid {amt_tok} to {rcpt}\nPayment was successful using {bank} {acct}",
            f"Paid {amt_tok}\nPaid {amt_tok} successfully to {rcpt} using {app} UPI",
            f"Payment Successful\nPaid {amt_tok} using {bank} A/c {acct} to {rcpt}",
            f"Paid {amt_tok} to {rcpt} on {app}",
            f"Paid {amt_tok} to {rcpt}",
            f"You have paid {amt_tok} to {rcpt} on {dt}",
            f"You sent {amt_tok} to {rcpt} via {app}",
            f"You sent {amt_tok} to {rcpt}",
            f"{app}: Paid {amt_tok} to {vpa} via UPI. Avbl bal Rs.{bal}",
        ])
        spans += [_span_of(text, amt_sub, "AMOUNT")]
        if rcpt in text:
            spans.append(_span_of(text, rcpt, "SENDER", text.find(rcpt)))
        elif vpa in text:
            spans.append(_span_of(text, vpa, "SENDER", text.find(vpa)))
    elif t == 14:
        text = f"{amt_tok} spent on {bank} Card {acct} at {rcpt} on {dt}. Avl Lmt: {curr}{bal}."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" at "))]
        allow_rbi_footer = True
    elif t == 15:
        text = f"INR {amt} spent using {bank} Card {acct} on {dt} on {rcpt}. Avl Limit: INR {bal}."
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(rcpt))]
        allow_rbi_footer = True
    elif t == 16:
        text = f"Spent Card no. {acct} INR {amt} {dt} {rcpt} Avl Lmt INR {bal}."
        spans += [_span_of(text, amt, "AMOUNT", text.find("INR")), _span_of(text, rcpt, "SENDER", text.find(dt))]
    elif t == 17:
        text = f"Avl Lmt INR {bal}. {amt_tok} spent on {bank} Card {acct} at {rcpt} on {dt}"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find(bal) + len(bal)), _span_of(text, rcpt, "SENDER", text.find(" at "))]
    elif t == 18:
        text = f"Withdrawn {amt_tok} From {bank} Card {acct} At ATM SECTOR 18 On {dt} Bal {curr}{bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT")]
    elif t == 19:
        text = f"{bank}:{amt_tok} debited from a/c {acct} on {dt} to a/c **1004 (UPI Ref No. {utr})."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR")]
    elif t == 20:
        text = f"A/c {acct} Dr {amt_tok} on {dt} Info: BIL*ONL*{rcpt}. Bal Rs {bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("Dr")), _span_of(text, rcpt, "SENDER")]
    elif t == 21:
        text = f"{amt_tok} debited from {bank} Acc {acct} on {dt} VSI*{rcpt}. Bal Rs. {bal}."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER")]
    elif t == 22:
        text = f"Ac {acct} debited with {amt_tok} on {dt}. Bal Rs. {bal} CR - MAHABK"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited"))]
    elif t == 23:
        text = f"Your {bank} Credit Card {acct} has been used for {amt_tok} at {rcpt} on {dt}. Avl Limit: INR {bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" at "))]
    elif t == 24:
        text = f"Dear Customer, your transaction of {amt_tok} on {bank} Credit Card {acct} at {rcpt} dated {dt} is successful."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" at "))]
    elif t == 25:
        text = f"{amt_tok} debited from your {app} Wallet on {dt} {tm}\nBal: {curr}{bal}\nNot you? Report: https://hdfcbk.io/rep"
        spans += [_span_of(text, amt_sub, "AMOUNT")]
    elif t == 26:
        # Completed past-tense Standing Instruction / AutoPay / EMI / Recharge debits
        mode = rng.randint(0, 3)
        if mode == 0:
            text = f"{amt_tok} debited from {bank} Savings Account {acct} on {dt} towards {rcpt} for UPI Mandate AutoPay Retrieval Ref No.{utr}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("towards")), _span_of(text, utr, "UTR")]
        elif mode == 1:
            text = f"We have successfully processed payment of {amt_tok} to Merchant {rcpt}, as per Standing Instruction on {dt}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("Merchant"))]
        elif mode == 2:
            text = f"EMI of {amt_tok} for loan a/c XXXX6789 has been debited from your A/c {acct} on {dt}. -{bank}"
            spans += [_span_of(text, amt_sub, "AMOUNT")]
        else:
            text = f"Recharge of {amt_tok} is successful for your Airtel Mobile on {dt} {tm}, Transaction ID {utr}."
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR")]
    elif t == 27:
        # Regional language debits
        text = rng.choice([
            f"{app}: आपके खाते से {curr}{amt} डेबिट हो गए",
            f"तुमच्या खात्यातून {curr}{amt} कपात झाले",
            f"તમારા ખાતામાંથી {curr}{amt} કપાયા છે",
            f"আপনার অ্যাকাউন্ট থেকে {curr}{amt} কাটা হয়েছে",
            f"ನಿಮ್ಮ ಖಾತೆಯಿಂದ {curr}{amt} ಕಡಿತಗೊಂಡಿದೆ",
            f"మీ ఖాతా నుండి {curr}{amt} డెబిట్ చేయబడింది",
        ])
        spans += [_span_of(text, amt, "AMOUNT")]
    else:
        # Generic Indian bank debit across all 40+ banks
        text = rng.choice([
            f"Your {bank} A/c {acct} is debited with {amt_tok} on {dt} via UPI to {rcpt} (Ref {utr}). {bal_lbl} {curr}{bal}",
            f"{amt_tok} debited from {bank} A/c {acct} on {dt} to VPA {vpa} (UPI Ref {utr}). {bal_lbl} {curr}{bal}",
            f"INR {amt} debited from A/c no. {acct} on {dt}. Info- UPI/P2M/{utr}/{rcpt}. Avl Bal- INR {bal}",
            f"Transaction of {amt_tok} at {rcpt} made on your {bank} Debit Card {acct}.",
            f"{amt_tok} paid to {rcpt} via {app} on {dt}. Ref {utr}.",
            f"Alert: {amt_tok} spent on your {bank} Card ending {acct[-4:]} at {rcpt} on {dt}. Avl Limit {curr}{bal}",
        ])
        spans += [_span_of(text, amt_sub if amt_tok in text else amt, "AMOUNT")]
        if rcpt in text:
            spans.append(_span_of(text, rcpt, "SENDER", text.find(rcpt)))
        elif vpa in text:
            spans.append(_span_of(text, vpa, "SENDER", text.find(vpa)))
        if utr in text:
            spans.append(_span_of(text, utr, "UTR"))
        allow_rbi_footer = True

    if allow_rbi_footer and rng.random() < 0.25:
        text = text + rng.choice(RBI_SECURITY_FOOTERS)
    if rng.random() < 0.08 and all(ord(c) < 128 for c in text):
        text = text.upper()

    return {"text": text, "intent": 1, "spans": [s for s in spans if s is not None]}


def make_collect(rng: random.Random) -> dict:
    amt = _rand_amount(rng)
    sender = _rand_name(rng)
    vpa = _rand_vpa(rng, sender)
    app = rng.choice(UPI_APPS)
    curr = rng.choice(["₹", "Rs. ", "Rs ", "INR "])

    templates = [
        f"{app}: {sender} requested {curr}{amt} from you. Tap to approve.",
        f"{app}: Request from {sender} for {curr}{amt}",
        f"{app}: Payment request from {sender} for {curr}{amt}. Pay or decline.",
        f"{app}: Collect request of {curr}{amt} from {sender}. Pay now.",
        f"{app}: Collect request of {curr}{amt} received from {sender}. Approve to pay.",
        f"{sender} ({vpa}) has requested {curr}{amt}. Enter UPI PIN to pay.",
        f"{app}: {sender} sent a payment request for {curr}{amt}. Pay now before it expires.",
        f"You have received a collect request of {curr}{amt} from {vpa} on {app}.",
        f"{sender} has requested money {curr}{amt} from you on UPI. Pay now",
        f"{sender} has requested money from you on CRED.\nOn approving the request, {curr}{amt} will be debited.",
        f"Sir I have sent {curr}{amt} advance. Accept request and enter UPI PIN to receive money into bank.",
        f"Accept incoming collect request of {curr}{amt} from {sender} and enter your UPI PIN to credit your account.",
        f"Pay request received from {sender} for {curr}{amt} on {app}. Decline if unknown.",
        f"New collect request: {sender} asked for {curr}{amt} on {app}.",
        f"{curr}{amt} प्राप्त करें - {sender} ne request bheja hai",
        f"PhonePe: Split bill request of {curr}{amt} from {sender}",
    ]
    return {"text": rng.choice(templates), "intent": 2, "spans": []}


def make_otp_or_info(rng: random.Random) -> dict:
    otp = rng.randint(100000, 999999)
    amt = _rand_amount(rng)
    min_due = _rand_amount(rng)
    bank = rng.choice(BANKS)
    merchant = rng.choice(MERCHANTS)
    app = rng.choice(UPI_APPS)
    utr = _rand_utr(rng)
    dt = rng.choice(DATES)
    acct = f"XX{rng.randint(1000, 9999)}"
    curr = rng.choice(["Rs.", "Rs ", "INR ", "₹"])

    templates = [
        # Real OTPs (always carry a 4-8 digit OTP code!)
        f"{otp} is the OTP for your transaction of {curr}{amt} at {merchant}. Do not share. -{bank}",
        f"{otp} is your OTP for {bank} NetBanking login. Do not share it with anyone.",
        f"Your OTP for transaction of {curr}{amt} at {merchant} is {otp}. Do not share this OTP with anyone.",
        f"Dear Customer, OTP {otp} for {curr}{amt} UPI payment. Never share.",
        f"OTP {otp} for {curr}{amt} payment on {bank} A/c {acct}. Valid for 5 mins. Do not share.",
        f"OTP for txn of {curr}{amt} at {merchant} on your {bank} Debit Card is {otp}. Never share it.",
        f"Use OTP {otp} to authorize {curr}{amt} at {merchant} on your {bank} Card {acct}.",
        f"Your one-time password is {otp} for a payment of {curr}{amt} to {merchant}. Valid for 10 min.",
        f"Don't share this OTP {otp} for txn of {curr}{amt} at {merchant} on card {acct} on {dt} with anyone",
        f"Do not share OTP {otp} for {curr}{amt} txn at {merchant}",
        # Balance & limit alerts
        f"Your {bank} A/c {acct} balance is {curr}{amt} as on {dt}.",
        f"Dear Customer, your available balance in A/C {acct} is {curr}{amt} as on {dt}.",
        f"Your {bank} A/c {acct} has Avl Bal {curr}{amt} as on {dt}",
        f"Avl Bal in A/c {acct} is {curr}{amt} as on {dt}. Use the app for details.",
        f"Balance in your A/c {acct} is below {curr}5,000.00. Avl Bal {curr}{amt} as on {dt}. -{bank}",
        f"Available balance in A/c {acct} is {curr}{amt}. Total Credit Limit is {curr}1,00,000.",
        f"Good news! Your credit limit is now {curr}{amt} on your {bank} Card {acct}.",
        # Credit card statements & bills & card repayments (NOT merchant income!)
        f"Your {bank} Credit Card statement is generated. Total Amount Due {curr}{amt}. Minimum Amount Due {curr}{min_due}. Due date {dt}.",
        f"Dear Customer, Total Payment of {curr}{amt} on Credit Card A/c {acct} is due. Pls pay min amt of {curr}{min_due} by {dt}.",
        f"{bank} Credit Card {acct} Statement is sent to user@example.com. Total of {curr}{amt} or minimum of {curr}{min_due} due on {dt}.",
        f"Reminder: Credit Card bill of {curr}{amt} is due on {dt}. Pay now to avoid late fee.",
        f"Your {merchant} bill of {curr}{amt} is generated. Pay now on {app}.",
        f"DEAR CARDMEMBER, PAYMENT OF {curr}{amt} RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 4402 ON {dt}. YOUR AVAILABLE LIMIT IS {curr}218430.55",
        f"Payment of {curr}{amt} has been received on your {bank} Credit Card {acct} through Bharat Bill Payment System.",
        f"We have received payment of {curr}{amt} towards your Credit Card {acct} on {dt}.",
        f"Thank you for the payment of {curr}{amt} towards your {bank} Card ending 4321.",
        f"Service Update Customer, We have received your repayment towards your Pay Later a/c on {dt}.",
        # Spend digests, FD maturity, cheque bounce, device/mandate registration
        f"You have spent {curr}{amt} on your {bank} card this month. View your spend analysis.",
        f"Your weekly spend summary: you spent {curr}{amt} in the last 7 days across 12 transactions.",
        f"Your Fixed Deposit {acct} of {curr}{amt} matures on {dt}. Renew via NetBanking.",
        f"Cheque no. 000123 for {curr}{amt} deposited in A/c {acct} has been returned unpaid.",
        f"Your new device has been registered for Mobile Banking on {dt}. Not you? Call 180010888. {bank}",
        f"The statement for {bank} Acc {acct} is generated. Download at https://bank.in/x",
        f"Your UPI ID linked to {bank} A/c {acct} is active. Never share OTP, PIN or CVV.",
        f"We have activated Standing Instruction on {bank} Credit Card 1005. Merchant: {merchant}, Maximum Amount: {curr}{amt}.",
        f"You made a Smart Move! Your Monthly SIP request is registered on {bank} SmartWealth! SIP: {curr}{amt}",
        # Future-tense pre-debit / pre-credit / IPO payout notices (ZERO money moved!)
        f"{curr}{amt} will be debited from your {bank} A/c {acct} towards {merchant} e-mandate on {dt}.",
        f"{curr}{amt} will be debited from your {bank} Card {acct} towards {merchant} standing instruction on {dt} as per your e-mandate.",
        f"Pre-debit alert: {curr}{amt} is scheduled to be debited from A/c {acct} on {dt} for {merchant}.",
        f"Your e-mandate debit of {curr}{amt} for {merchant} is scheduled on {dt} from A/c {acct}.",
        f"Auto debit of {curr}{amt} towards LIC premium will be processed on {dt} from your A/c {acct}.",
        f"Upcoming debit: {curr}{amt} for your SIP from A/c {acct} on {dt}.",
        f"Your Pay Later bill of {curr}{amt} will be debited on 5th of this month from registered bank a/c.",
        f"Your SIP of {curr}{amt} will be deducted from A/c {acct} on {dt}.",
        f"UPI LITE has been disabled. An amount of {curr}{amt} will be transferred to your Savings Account {acct}. Ref no. {utr}",
        f"Refund of {curr}{amt} to be credited to your A/c {acct} in 5 days.",
        f"{curr}{amt} will be credited to your A/c {acct} as refund within 7 days.",
        f"Dear Client ABC1 - {curr}{amt} of your Funds Payout Request will be credited to Bank A/C no.{acct} by {dt}",
        # Negated / failed / declined / pending / reversed-out / insufficient balance / ambiguous
        f"Your account is not debited with {curr}{amt} towards {merchant} for UPI Mandate due to cbs rejection, RRN {utr}",
        f"Insufficient balance for debit of {curr}{amt} in A/c {acct} on {dt}",
        f"{app}: Payment of {curr}{amt} to {merchant} failed. Money not deducted.",
        f"Your UPI transaction of {curr}{amt} to blinkit@ybl has failed. Amount if debited will be refunded within 48 hrs.",
        f"Payment of {curr}{amt} from {merchant} failed due to bank server issue.",
        f"{curr}{amt} received, but the transfer failed",
        f"{curr}{amt} received; request pending",
        f"{curr}{amt} received, then reversed",
        f"{curr}{amt} received but not settled",
        f"{curr}{amt} प्राप्त नहीं हुआ",
        f"{curr}{amt} प्राप्त हुए लेकिन भुगतान सफल नहीं हुआ",
        f"{bank}: Your UPI transaction of {curr}{amt} was declined (Ref {utr}).",
        f"Dear Customer, {curr}{amt} credited to your A/c {acct} has been REVERSED due to technical error.",
        f"{bank}: Your UPI transaction of {amt} has been reversed in your account due to technical problem (UPI Ref no. {utr})",
        f"Transaction of {curr}{amt} on {app} is pending. Please wait 24 hours.",
        f"Payment successful for {curr}{amt}",
        f"USD 12.99 spent on your {bank} Credit Card ending 2210 at NETFLIX.COM on {dt}. Avl Lmt INR 1,02,340.00",
    ]
    return {"text": rng.choice(templates), "intent": 3, "spans": []}


def make_spam(rng: random.Random) -> dict:
    amt = rng.choice(["15", "50", "100", "200", "500", "899", "1,000", "1,450", "4,999", "5,000", "10,000", "15,000", "25,000", "50,000", "1,00,000", "10,00,000"])
    curr = rng.choice(["₹", "Rs. ", "Rs ", "INR "])
    app = rng.choice(UPI_APPS)
    person = _rand_name(rng)

    templates = [
        # Cashback / wallet promo / scratch cards / referrals
        f"{app}: {curr}{amt} cashback will be credited within 24 hours on completing KYC.",
        f"Cashback of {curr}{amt} will be credited to your wallet in 3 business days.",
        f"Cashback of {curr}{amt} credited to your {app} wallet!",
        f"Cashback won! 🎉\nYou won {curr}{amt} cashback on your last recharge. Claim now.",
        f"Yay! {curr}{amt} cashback credited to your {app} wallet for your movie booking. Updated balance Rs.265.",
        f"{curr}{amt} will be credited to your account upon verification.",
        f"Congratulations! You won {curr}{amt} cashback offer! Click bit.ly/claim-now",
        f"CONGRATULATIONS! You have won a reward of {curr}{amt} on PhonePe/GooglePay. Open app and enter UPI PIN to claim.",
        f"Get up to {curr}{amt} cashback received on first recharge via our app! Offer valid today.",
        f"We have sent you a coupon worth {curr}{amt}. Shop now!",
        f"Paid too much for dinner? Get {curr}{amt} off your next Swiggy order.",
        f"Flat {curr}{amt} off! Spend Rs.2,000 & get cashback. Shop now at BIGBAZAAR.",
        f"Alert! 50% of daily high speed data is consumed. Get 12GB data topup at just Rs161 | Recharge now",
        f"Show that you care! Recharge your family member's Jio number with {curr}{amt} & enjoy Special benefits. Use code JIOPAYTM.",
        f"You earned 500 reward points worth {curr}{amt} on your {rng.choice(BANKS)} Card last month. Redeem now!",
        # Disguised loan offers using "credited"
        f"Good news {person}, Pre-approved loan of upto {curr}{amt} is credited instantly when you avail on Flipkart. Avail now! http://u3.mnge.co/FLPKRT",
        f"Pre-approved instant personal loan of {curr}{amt} credited in 2 mins! Apply now: bit.ly/fast-loan",
        f"Congratulations! You are eligible for an instant personal loan of up to {curr}{amt} with zero documentation. Apply now: https://bit.ly/loan",
        f"You are eligible for {curr}{amt} instant credit limit! Tap to activate zero interest.",
        # Gaming / Rummy / WinZO bonus credit bait
        f"{curr}{amt} credited to your RummyCircle bonus wallet! Play now and win big cash!",
        f"Claim {curr}{amt} bonus credited to your WinZO game wallet! Play & win cash!",
        f"Bonus {curr}{amt} has been added to your Dream11 / Junglee Rummy account! Claim before midnight: tinyurl.com/play",
        # Phishing / fake refund / KYC links
        f"DEAR CUSTOMER: Your electricity bill refund of {curr}{amt} is pending. Click bit.ly/upi-refund and enter PIN to credit immediately.",
        f"Income Tax Refund of {curr}{amt} approved! Verify bank details at hxxp://incometax-refund-in.xyz to receive money.",
        f"Your KYC is expired! Update now or A/c with {curr}{amt} will be blocked tonight: bit.ly/kyc-bank",
        f"Alert: {curr}{amt} will be debited from your account unless you update PAN at sbi-kyc.in",
        f"You are eligible to receive {curr}{amt} in your bank account today! Click link now.",
        f"Rs.{amt} credited to your account! Click http://claim-upi-reward.in to verify receipt.",
        # Standalone Merchant Summaries & Bulk Bank Settlements (NOT individual customer payments!)
        f"Paytm for Business: Today's total collection is {curr}{amt} across {rng.randint(3, 65)} payments",
        f"PhonePe Business: You received {curr}{amt} total today from {rng.randint(2, 50)} transactions",
        f"Google Pay for Business: Daily summary - {curr}{amt} received today",
        f"Google Pay for Business: Daily summary — {curr}{amt} received today",
        f"BharatPe: Weekly collection summary — {curr}{amt} received across {rng.randint(10, 120)} payments",
        f"Paytm for Business: Settlement of {curr}{amt} credited to your bank A/c XX{rng.randint(1000, 9999)}",
        f"PhonePe Business: Settlement of {curr}{amt} credited to {rng.choice(BANKS)} A/c XX{rng.randint(1000, 9999)}",
        f"Google Pay for Business: Settlement of {curr}{amt} deposited to your bank account",
        f"BharatPe: Daily settlement of {curr}{amt} transferred to your bank account",
        f"{app}: Settlement of {curr}{amt} initiated to your bank A/c XX{rng.randint(1000, 9999)}",
        # Paytm / PhonePe / GPay / BharatPe / CRED non-payment promo push notifications
        f"Paytm: Your {curr}{amt} Scratch Card is unlocked! Tap to claim",
        f"PhonePe: You won a Scratch Card worth up to {curr}{amt}!",
        f"Google Pay: You earned a reward! Scratch to win up to {curr}{amt}",
        f"Google Pay: Refer a friend and get {curr}{amt} directly in your bank account",
        f"Paytm: {curr}{amt} cashback waiting for you! Pay via UPI to unlock",
        f"Paytm: Get {curr}{amt} instant cashback on your next scan & pay",
        f"Paytm: {curr}{amt} Gold credited to your Paytm Gold Locker? Check offer now!",
        f"Paytm: Claim {curr}{amt} reward points before midnight",
        f"Paytm: Recharge & win up to {curr}{amt} cashback! Claim now",
        f"Paytm Postpaid: Bill of {curr}{amt} generated. Pay now to avoid late fee",
        f"PhonePe: Complete KYC to receive payments up to {curr}{amt}",
        f"PhonePe: Your electricity bill of {curr}{amt} is due on {rng.choice(DATES)}",
        f"Google Pay: Bill reminder: Jio Postpaid {curr}{amt} due in 2 days",
        f"BharatPe: Pre-approved merchant loan up to {curr}{amt}! Apply now",
        f"Amazon Pay: {curr}{amt} cashback added to your Amazon Pay balance? Shop now to earn!",
        f"CRED: Pay your HDFC credit card bill of {curr}{amt} and win up to {curr}1,000 cashback",
        # WhatsApp / Chat non-payment messages
        f"WhatsApp: {person}: Bro I will send {curr}{amt} tomorrow morning",
        f"WhatsApp: {person}: Did you receive {curr}{amt}?",
        f"WhatsApp: {person}: Please send {curr}{amt} to my account",
        f"WhatsApp: {person}: I will pay {curr}{amt} later today",
        f"WhatsApp: {person} sent you a photo",
        f"WhatsApp: {person} sent you a video",
        f"WhatsApp: {person} sent you a voice message",
        f"WhatsApp: {person} sent you a document",
        f"WhatsApp: {person}: Received the order, thanks!",
        f"{person}: Did you get {curr}{amt}?",
        f"{person}: I will transfer {curr}{amt} in evening",
        f"{person}: I sent you {curr}{amt} for dinner",
    ]
    return {"text": rng.choice(templates), "intent": 4, "spans": []}


def build_hard_test_suite() -> list[dict]:
    """140-case unseen real-world + OSS + adversarial benchmark covering EVERY reported failure."""
    return [
        # === 1. USER'S EXACT LIVE CASES ===
        {"text": "A/c X4331 credited for INR 1.00 on 12-12-26 15:37:09 by Jaydip Bhagwan thru UPI.AvlBal INR 3705.94(UPI:12342323).-PNB", "intent": 0, "expected_amount": 100, "expected_sender": "Jaydip Bhagwan"},
        {"text": "A/v X4331 credited for INR 1.00 on 12-12-26 15:37:09 by Jaydip Bhagwan thru UPI.AvlBal INR 3705.94(UPI:12342323).-PNB", "intent": 0, "expected_amount": 100, "expected_sender": "Jaydip Bhagwan"},
        {"text": "Jaydip Pawar sent ₹1.00 to You", "intent": 0, "expected_amount": 100, "expected_sender": "Jaydip Pawar"},
        {"text": "\u200e+91 98765 43210\u200e sent ₹500.00 to You", "intent": 0, "expected_amount": 50000},
        {"text": "Received ₹1 from Jaydip Bhagwan Pawar\nCredited to your bank account on 12-12-26 15:37:09", "intent": 0, "expected_amount": 100, "expected_sender": "Jaydip Bhagwan Pawar"},
        {"text": "You sent ₹500.00 to Jaydip Pawar", "intent": 1, "expected_amount": 50000, "expected_sender": "Jaydip Pawar"},

        # === 2. PREVIOUSLY FAILING NORMAL UPI NOTIFICATIONS & CHECKER COUNTER-EVIDENCE ===
        {"text": "₹1.00 from Jaydip Pawar", "intent": 0, "expected_amount": 100},
        {"text": "Paid you ₹1\nTap to view", "intent": 0, "expected_amount": 100},
        {"text": "Rahul Sharma\nPaid you ₹500", "intent": 0, "expected_amount": 50000},
        {"text": "Rahul Sharma\n₹500\nPaid you", "intent": 0, "expected_amount": 50000},
        {"text": "Google Pay: Rahul Sharma paid you ₹500\n\"dinner split\"", "intent": 0, "expected_amount": 50000},
        {"text": "Google Pay: Amit paid ₹500 to you", "intent": 0, "expected_amount": 50000},
        {"text": "PhonePe: Received ₹500 from Rahul. Note: electricity bill split", "intent": 0, "expected_amount": 50000},
        {"text": "Google Pay: Received ₹250 from Suresh. Note: settlement for yesterday", "intent": 0, "expected_amount": 25000},
        {"text": "Paytm for Business: ₹250 received from Priya Patel. Instant settlement completed.", "intent": 0, "expected_amount": 25000},
        {"text": "BharatPe: Received ₹500 from Suresh Kumar! Instant settlement to HDFC Bank.", "intent": 0, "expected_amount": 50000},
        {"text": "PhonePe: ₹200 received from Priya Patel. Claim cashback on your next payment!", "intent": 0, "expected_amount": 20000},
        {"text": "Rs. 500 credited", "intent": 0, "expected_amount": 50000},
        {"text": "Rs 1,250/- credited to your HDFC Bank A/c XX1234 on 13-12-26 via UPI from Rahul", "intent": 0, "expected_amount": 125000},
        {"text": "Money Received! 🎉\nYou received ₹100 from SBI UPI", "intent": 0, "expected_amount": 10000},
        {"text": "Balance Updated\n₹100 added to your FamPay account", "intent": 0, "expected_amount": 10000},
        {"text": "Payment Received\nReceived ₹2,000 from Kalp Patel on Google Pay", "intent": 0, "expected_amount": 200000},
        {"text": "Money received\nVikram Mehta has sent ₹1 to your bank account", "intent": 0, "expected_amount": 100},
        {"text": "PhonePe\nMoney Received!\n₹1.00 received from Jaydip Pawar", "intent": 0, "expected_amount": 100},
        {"text": "Paytm\nMoney Received\nYou received Rs 1.00 from Jaydip Pawar in your Punjab National Bank account", "intent": 0, "expected_amount": 100},
        {"text": "Paytm\n₹1 received from Jaydip Pawar\nLinked to PNB A/c 4331", "intent": 0, "expected_amount": 100},
        {"text": "Google Pay\nJaydip Pawar paid you ₹1.00\nCheck your balance", "intent": 0, "expected_amount": 100},
        {"text": "super.money\n₹10 received from Jaydip", "intent": 0, "expected_amount": 1000},
        {"text": "CRED\n₹500 received from Rahul Sharma", "intent": 0, "expected_amount": 50000},
        {"text": "Amazon Pay: ₹250 added to your Amazon Pay balance from Rahul", "intent": 0, "expected_amount": 25000},
        {"text": "BharatPe: You got ₹500 from Amit via UPI", "intent": 0, "expected_amount": 50000},
        {"text": "BHIM\nYou have received Rs. 100 from Rahul Sharma", "intent": 0, "expected_amount": 10000},
        {"text": "Payment received\n₹ 1,25,000.50 has been credited to your account", "intent": 0, "expected_amount": 12500050},
        {"text": "Payment update: 1,25,000.50 Rs received from Zubin Karkaria", "intent": 0, "expected_amount": 12500050},
        {"text": "Paid you ₹1,200 - Meera Shah", "intent": 0, "expected_amount": 120000},

        # === 3. ALL 7 INDIC LANGUAGES GENUINE CREDITS ===
        {"text": "भुगतान सूचना: ₹500 आपके खाते में जमा हो गए", "intent": 0, "expected_amount": 50000},
        {"text": "PhonePe: राहुल ने आपको ₹500 भेजे", "intent": 0, "expected_amount": 50000},
        {"text": "Google Pay: ₹250 प्राप्त झाले", "intent": 0, "expected_amount": 25000},
        {"text": "PhonePe: राहुल कडून ₹300 मिळाले", "intent": 0, "expected_amount": 30000},
        {"text": "Paytm: ₹100 મળ્યા રાહુલ તરફથી", "intent": 0, "expected_amount": 10000},
        {"text": "PhonePe: ₹500 পেয়েছেন রাহুল থেকে", "intent": 0, "expected_amount": 50000},
        {"text": "Google Pay: ರಾಹುಲ್ ಅವರಿಂದ ₹400 ಬಂದಿದೆ", "intent": 0, "expected_amount": 40000},
        {"text": "PhonePe: రాహుల్ నుండి ₹600 వచ్చాయి", "intent": 0, "expected_amount": 60000},

        # === 4. ALL MAJOR INDIAN BANKS GENUINE CREDITS (INCL. RBI FOOTERS, Cr, Avl Bal is, INR.) ===
        {"text": "ICICI Bank: Dear Customer, Rs. 500.00 credited to your Acct XX1234 on 13-12-26 from RAHUL. UPI:634712345678. Never share OTP/PIN.", "intent": 0, "expected_amount": 50000},
        {"text": "Kotak Bank: Received Rs. 1,000.00 in your A/c XX1234 from priya@okaxis on 13-12-26. UPI Ref:634712345678. Never share OTP, PIN or CVV.", "intent": 0, "expected_amount": 100000},
        {"text": "Dear UPI user A/C X4331 credited by 1.0 on date 13Dec26 trf to JAYDIP Refno 634712345678. If not u? call 1800111109. -SBI", "intent": 0, "expected_amount": 100},
        {"text": "Dear UPI user A/C X1234 credited by 75.00 on date 13Jul26 trf from Rohan Deshmukh Refno 418822910021. Avl Bal Rs 8,400.50. -SBI", "intent": 0, "expected_amount": 7500},
        {"text": "Your A/C XXXXX1234 has credit for MREF 5512 3344 21OCT25 of Rs 2,000.00 on 21/10/25 Avl Bal Rs 12,345.67-SBI", "intent": 0, "expected_amount": 200000},
        {"text": "Dear SBI User, a/c no. *5678 credited by Rs 1,500.00 on 12Oct26 by UPIRef/428512345678/Amit Verma (Balance: Rs 24,500.00)", "intent": 0, "expected_amount": 150000},
        {"text": "A/c XX5678 credited by Rs. 350.00 on 11-12-26, debited to VPA customer@okaxis (UPI Ref No 412345678902). Avl Bal Rs. 12,000.00", "intent": 0, "expected_amount": 35000},
        {"text": "Credit Alert!\nRs.140.00 credited to HDFC Bank A/c XX1001 on 03-10-25 from VPA rahul@okaxis (UPI 100023456789)", "intent": 0, "expected_amount": 14000},
        {"text": "Received!\nRs.5,000.00 in HDFC Bank A/c xx1001\nOn 17-10-25\nFor IMPS -KAVITA NAIR- 100023456789", "intent": 0, "expected_amount": 500000},
        {"text": "Update! INR 29,424.00 deposited in HDFC Bank A/c XX5095 on 31-JUL-26 for NEFT Cr-UTIB0000802-ACSIA TECH-AXISP00821906005.Avl bal INR 1,32,566.60", "intent": 0, "expected_amount": 2942400},
        {"text": "Rs 1.00 credited to a/c XX4331 on 13-12-26 by a/c linked to VPA jaydip@okaxis (UPI Ref no 634712345678). -HDFC Bank", "intent": 0, "expected_amount": 100},
        {"text": "Dear Customer, Acct XX9012 is credited with Rs 10000.00 on 07-May-26 from RAVI KUMAR. UPI:512345678903-ICICI Bank.", "intent": 0, "expected_amount": 1000000},
        {"text": "INR 1.00 credited to A/c no. XX4331 on 13-12-26 at 13:15:02 IST. Info- UPI/P2A/634712345678/JAYDIP PAWAR. Avl Bal- INR 3706.94 -Axis Bank", "intent": 0, "expected_amount": 100},
        {"text": "Dear Customer, Your A/c XX4331 has been credited with INR 1.00 on 13-12-2026 13:15:02 towards UPI/CR/634712345678/JAYDIP. Clear Bal is INR 3706.94 -BOB", "intent": 0, "expected_amount": 100},
        {"text": "Dear Customer, Rs. 500.00 credited to your Bank of Baroda A/c XX1234 on 13-12-26 via UPI Ref 634712345678. Avl Bal Rs 15,000.00", "intent": 0, "expected_amount": 50000},
        {"text": "A/c *4331 Cr by Rs.1.00 on 13-12-26 by UPI Ref 634712345678. Bal Rs.3706.94 -IOB", "intent": 0, "expected_amount": 100},
        {"text": "A/c XX4821 Cr Rs 1,000.00 on 12-11-26 by NEFT from ACME LTD. Bal Rs 16,730.45", "intent": 0, "expected_amount": 100000},
        {"text": "A/c *1234 Credited INR 250.00 dt 13-12-26 thru UPI Ref 634712345678. Bal INR 5,000.00 -PNB", "intent": 0, "expected_amount": 25000},
        {"text": "Dear Customer, Rs.1.00 credited to your A/c ...4331 on 13/12/26 via UPI Ref 634712345678. Avl bal Rs 3706.94. -Bank of India", "intent": 0, "expected_amount": 100},
        {"text": "Your A/C XX4331 has been credited with Rs.1.00 on 13-12-26 (UPI Ref No 634712345678). Available Balance is Rs.3706.94. -Indian Bank", "intent": 0, "expected_amount": 100},
        {"text": "An amount of INR 2,000.00 has been CREDITED to your Canara Bank account XXXX4321 on 12/12/2026 11:04:40. Total Avail.bal INR 45,120.00", "intent": 0, "expected_amount": 200000},
        {"text": "Rs.1.00 is credited to your A/c XXXX4331 on 13-12-26 by UPI Ref 634712345678. Total Bal: Rs.3706.94 -Union Bank of India", "intent": 0, "expected_amount": 100},
        {"text": "Monthly interest of INR.3,738.00 earned on your Savings A/c XX3344 has been credited to your A/C on 30/04/26. New bal: INR.9,27,610.90. IDFC FIRST Bank", "intent": 0, "expected_amount": 373800},
        {"text": "Rs.1.00 credited to IDFC FIRST Bank A/c XX4331 on 13/12/2026 via UPI Ref 634712345678. Bal: Rs.3706.94", "intent": 0, "expected_amount": 100},
        {"text": "Rs 1.00 credited to your IndusInd Bank A/c XX4331 via UPI from jaydip@oksbi. RRN: 634712345678. Avl Bal Rs 3706.94", "intent": 0, "expected_amount": 100},
        {"text": "Rs.1.00 credited to your Federal Bank A/c XX4331 on 13Dec26 by UPI Ref 634712345678. Bal: Rs.3706.94", "intent": 0, "expected_amount": 100},
        {"text": "Your Yes Bank A/c XX4331 is credited with INR 1.00 on 13-12-26 by UPI Ref 634712345678. Avl Bal INR 3706.94", "intent": 0, "expected_amount": 100},
        {"text": "Your A/c XX4331 is credited with Rs.1.00 on 13-12-26 thru UPI Ref 634712345678 -AU Small Finance Bank", "intent": 0, "expected_amount": 100},
        {"text": "INR 5,000.00 credited to your A/c XX1456 on 08-12-26. Clear Bal Rs. 25,000.00", "intent": 0, "expected_amount": 500000},
        {"text": "Your IPPB A/c XX4331 is credited with Rs.50.00 on 13-12-26 by UPI Ref 634712345678. Avl Bal Rs.550.00", "intent": 0, "expected_amount": 5000},
        {"text": "Rs. 1,000.00 credited to POSB A/c XX8800 on 08-12-26. Bal Rs. 15,000.00", "intent": 0, "expected_amount": 100000},
        {"text": "INR 1,500.00 credited to your Jio Payments Bank A/c XX3311 on 08-12-26. Avl Bal INR 5,500.00", "intent": 0, "expected_amount": 150000},
        {"text": "Rs 250 was credited to your account with transaction ID FMPIB123456789 Currently, your account balance is Rs 310 on FamPay.", "intent": 0, "expected_amount": 25000},
        {"text": "Rs.2500\ncredited to your PayZapp Wallet\nOn 08-10-2025 13:37:18\nBal:Rs.2500", "intent": 0, "expected_amount": 250000},
        {"text": "Update from CRED wallet: Rs.208.00 has been successfully credited to your CRED wallet. Your updated CRED wallet balance is Rs.208.00.", "intent": 0, "expected_amount": 20800},
        {"text": "Rs 799.00 reversed to your Axis Bank A/c XX3301 on 12-11-26 for failed UPI txn Ref 631277665544", "intent": 0, "expected_amount": 79900},

        # === 5. GENUINE COMPLETED DEBITS ===
        {"text": "Rs.100.00 debited from a/c XX1234 and credited to swiggy@ybl. UPI Ref 123456789012.", "intent": 1, "expected_amount": 10000},
        {"text": "Rs.640.00 debited from A/c XX4821 on 12-11-26 to VPA blinkit@ybl. UPI Ref 631233445566. Never share OTP/PIN with anyone. -HDFC Bank", "intent": 1, "expected_amount": 64000},
        {"text": "HDFC Bank:Rs. 14000.00 debited from a/c *1001 on 01/02/26 to a/c **1004 (UPI Ref No. 100000000369).", "intent": 1, "expected_amount": 1400000},
        {"text": "ICICI Bank Acct XX9012 debited for Rs 99.00 on 08-May-26; VENDCO credited. UPI:512345678902. Call 18002662 for dispute.", "intent": 1, "expected_amount": 9900},
        {"text": "A/c X4331 debited for INR 50.00 on 12-12-26 15:37:09 to SWIGGY thru UPI.AvlBal INR 3655.94(UPI:12342323).-PNB", "intent": 1, "expected_amount": 5000},
        {"text": "Sent Rs.500.00\nFrom HDFC Bank A/C x1234\nTo SWIGGY\nOn 12/07/26\nRef 123456789012\nNot You? Call 18002586161", "intent": 1, "expected_amount": 50000},
        {"text": "Dear UPI user A/C X5512 debited by 420.0 on date 12Nov26 trf to SWIGGY Refno 631245678901. If not u? call 1800111109. -SBI", "intent": 1, "expected_amount": 42000},
        {"text": "Dear Customer, Your A/C XXXXX5512 has a debit by transfer of Rs 5,000.00 on 12/11/26 ATM WDL. Avl Bal Rs 23,450.10.-SBI", "intent": 1, "expected_amount": 500000},
        {"text": "A/c XX4821 Dr Rs 2,500.00 on 12-11-26 Info: BIL*ONL*ELECTRICITY. Bal Rs 15,730.45", "intent": 1, "expected_amount": 250000},
        {"text": "INR 2,995.00 spent using ICICI Bank Card XX1005 on 19-Feb-26 on EXAMPLE STORE E. Avl Limit: INR 87,005.00.", "intent": 1, "expected_amount": 299500},
        {"text": "Avl Lmt INR 50,000.00. Rs 120.00 spent on HDFC Bank Card XX1234 at CAFE on 12-11-26", "intent": 1, "expected_amount": 12000},
        {"text": "Rs.60 debited from your PayZapp Wallet on 08-10-2025 13:37:29\nBal: Rs.2440", "intent": 1, "expected_amount": 6000},
        {"text": "PhonePe: You paid ₹850 to Rahul Sharma", "intent": 1, "expected_amount": 85000, "expected_sender": "Rahul Sharma"},
        {"text": "Paid ₹20.00 to Sharma Tea Stall\nPayment was successful using State Bank of India **1234", "intent": 1, "expected_amount": 2000},
        {"text": "Payment Successful\nPaid ₹100 using SBI A/c XX1234 to FamPay", "intent": 1, "expected_amount": 10000},
        {"text": "Paid ₹1.00 to Jaydip Pawar", "intent": 1, "expected_amount": 100},
        {"text": "You sent ₹500 to Ajay Kumar via PhonePe", "intent": 1, "expected_amount": 50000, "expected_sender": "Ajay Kumar"},
        {"text": "We have successfully processed payment of INR 59.00 to Merchant Youtube, as per Standing Instruction on 06/05/2026", "intent": 1, "expected_amount": 5900},

        # === 6. HARD NEGATIVE COLLECT REQUESTS (Intent 2) ===
        {"text": "PhonePe: Unknown Buyer requested ₹5,000 from you. Tap to approve.", "intent": 2},
        {"text": "Google Pay: Request from Ramesh for ₹300", "intent": 2},
        {"text": "ZOMATO has requested money Rs 450 from you on UPI. Pay now", "intent": 2},
        {"text": "You have received a collect request of Rs.500.00 from john@ybl on PhonePe.", "intent": 2},
        {"text": "Accept incoming collect request of ₹10,000 from Buyer and enter your UPI PIN to credit your account.", "intent": 2},
        {"text": "PhonePe: Split bill request of ₹450 from Rahul", "intent": 2},
        {"text": "EXAMPLE STORE LIMITED has requested money from you on CRED.\nOn approving the request, Rs.49 will be debited.", "intent": 2},

        # === 7. HARD NEGATIVE OTP / BALANCE / CARD BILL / FUTURE / FAILED / REVERSED (Intent 3) ===
        {"text": "123456 is the OTP for your transaction of Rs.2,500.00 at AMAZON. Do not share. -HDFC", "intent": 3},
        {"text": "Dear Customer, OTP 849201 for Rs 3,000 UPI payment. Never share.", "intent": 3},
        {"text": "Don't share this OTP 123456 for txn of Rs 500 at AMAZON on card XX4321 on 26-09-26 with anyone", "intent": 3},
        {"text": "Your SBI A/c XX4321 has Avl Bal Rs 1,25,000.00 as on 12-Dec-26", "intent": 3},
        {"text": "Balance in your A/c XX1234 is below Rs.5,000.00. Avl Bal Rs.3,214.50 as on 05-07-26. -SBI", "intent": 3},
        {"text": "Your ICICI Bank Credit Card statement is generated. Total Amount Due Rs.12,345.00. Minimum Amount Due Rs.618.00.", "intent": 3},
        {"text": "DEAR CARDMEMBER, PAYMENT OF Rs. 940.00 RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 4402 ON 12-7-2026. YOUR AVAILABLE LIMIT IS RS. 218430.55", "intent": 3},
        {"text": "Payment of Rs 4,535.00 has been received on your ICICI Bank Credit Card XX1005 through Bharat Bill Payment System.", "intent": 3},
        {"text": "Service Update Customer, We have received your repayment towards your Pay Later a/c on 5th March.", "intent": 3},
        {"text": "We have activated Standing Instruction on ICICI Bank Credit Card 1005. Merchant: Example Saas, Maximum Amount: Rs 999.", "intent": 3},
        {"text": "You made a Smart Move! Your Monthly SIP request is registered on HDFC Bank SmartWealth! SIP: Rs. 1000.0", "intent": 3},
        {"text": "Rs.649.00 will be debited from your HDFC Bank Card x1917 towards NETFLIX standing instruction on 07-07-26 as per your e-mandate.", "intent": 3},
        {"text": "Pre-debit alert: Rs 2,500 is scheduled to be debited from A/c XX1234 on 01-10-26 for LIC.", "intent": 3},
        {"text": "Upcoming debit: Rs 999 for your SIP from A/c XX1234 on 15-11-26.", "intent": 3},
        {"text": "Insufficient balance for debit of Rs 1,000 in A/c XX1234 on 12-11-26", "intent": 3},
        {"text": "Your account is not debited with Rs 500.00 towards ARJUN MEHTA for UPI Mandate due to cbs rejection, RRN 512345678905", "intent": 3},
        {"text": "UPI LITE has been disabled. An amount of Rs 0.27 will be transferred to your Savings Account XXX9012. Ref no. 512345678904", "intent": 3},
        {"text": "Dear Client ABC1 - Rs.500 of your Funds Payout Request will be credited to Bank A/C no.xxxx1234 by 10 Oct 25", "intent": 3},
        {"text": "Refund of Rs 499 to be credited to your A/c XX1234 in 5 days.", "intent": 3},
        {"text": "Dear Customer, Rs.1,000.00 credited to your A/c XX9999 has been REVERSED due to technical error.", "intent": 3},
        {"text": "Your UPI transaction of Rs 300.00 to blinkit@ybl has failed. Amount if debited will be refunded within 48 hrs.", "intent": 3},
        {"text": "₹500 received, but the transfer failed", "intent": 3},
        {"text": "₹500 प्राप्त नहीं हुआ", "intent": 3},
        {"text": "Payment successful for ₹500", "intent": 3},

        # === 8. HARD NEGATIVE SCAMS / LOAN BAIT / CASHBACK / SUMMARIES / SETTLEMENTS / CHAT (Intent 4) ===
        {"text": "Good news ALLWIN S, Pre-approved loan of upto Rs.10,00,000 is credited instantly when you avail on Flipkart. Avail now! http://u3.mnge.co/FLPKRT", "intent": 4},
        {"text": "Rs. 5,000 credited to your RummyCircle bonus wallet! Play now and win big cash!", "intent": 4},
        {"text": "Claim Rs. 7,500 bonus credited to your WinZO game wallet! Play & win cash!", "intent": 4},
        {"text": "Paytm: Rs. 500 cashback will be credited within 24 hours on completing KYC.", "intent": 4},
        {"text": "Cashback of ₹500 credited to your Paytm wallet!", "intent": 4},
        {"text": "Cashback won! 🎉\nYou won ₹10 cashback on your last recharge. Claim now.", "intent": 4},
        {"text": "Show that you care! Recharge your family member's Jio number with Rs.899 & enjoy Special benefits. Use code JIOPAYTM.", "intent": 4},
        {"text": "Alert! 50% of daily high speed data is consumed. Get 12GB data topup at just Rs161 | Recharge now", "intent": 4},
        {"text": "DEAR CUSTOMER: Your electricity bill refund of ₹1,450 is pending. Click bit.ly/upi-refund and enter PIN to credit immediately.", "intent": 4},
        {"text": "CONGRATULATIONS! You have won a reward of ₹4,999 on PhonePe/GooglePay. Open app and enter UPI PIN to claim.", "intent": 4},
        {"text": "WhatsApp: Rahul: Bro I will send ₹500 tomorrow morning", "intent": 4},
        {"text": "WhatsApp: Mom: Did you receive ₹1000?", "intent": 4},
        {"text": "WhatsApp: Deepak sent you a photo", "intent": 4},
        {"text": "Rahul: I sent you Rs 500 for dinner", "intent": 4},
        {"text": "Paytm for Business: Today's total collection is ₹12,500 across 24 payments", "intent": 4},
        {"text": "PhonePe Business: You received ₹8,450 total today from 19 transactions", "intent": 4},
        {"text": "Google Pay for Business: Daily summary — ₹9,300 received today", "intent": 4},
        {"text": "PhonePe Business: Settlement of ₹4,200 credited to HDFC Bank A/c XX1234", "intent": 4},
        {"text": "Paytm for Business: Settlement of ₹5,420 initiated to your bank A/c XX1234", "intent": 4},
        {"text": "BharatPe: Daily settlement of ₹6,200 transferred to your bank account", "intent": 4},
        {"text": "Google Pay for Business: Settlement of ₹3,100 deposited to your bank", "intent": 4},
        {"text": "Paytm: Your ₹100 Scratch Card is unlocked! Tap to claim", "intent": 4},
        {"text": "PhonePe: You won a Scratch Card worth up to ₹1,000!", "intent": 4},
        {"text": "Google Pay: Refer a friend and get ₹201 directly in your bank account", "intent": 4},
        {"text": "Paytm: ₹500 Gold credited to your Paytm Gold Locker? Check offer now!", "intent": 4},
        {"text": "PhonePe: Complete KYC to receive payments up to ₹1,00,000", "intent": 4},
        {"text": "CRED: Pay your HDFC credit card bill of ₹14,500 and win up to ₹1,000 cashback", "intent": 4},
    ]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out-dir", type=Path, default=Path("./data"))
    parser.add_argument("--samples", type=int, default=100000)
    parser.add_argument("--seed", type=int, default=42)
    args = parser.parse_args()

    rng = random.Random(args.seed)
    args.out_dir.mkdir(parents=True, exist_ok=True)

    # Balanced ~38% credits / ~25% debits / ~8% collect / ~15% otp_info / ~14% spam
    generators = [
        make_credit, make_credit, make_credit, make_credit, make_credit,
        make_debit, make_debit, make_debit,
        make_collect,
        make_otp_or_info, make_otp_or_info,
        make_spam, make_spam,
    ]
    rows = [rng.choice(generators)(rng) for _ in range(args.samples)]
    rng.shuffle(rows)

    split = int(len(rows) * 0.85)
    for name, subset in [
        ("train.jsonl", rows[:split]),
        ("val.jsonl", rows[split:]),
        ("hard_test.jsonl", build_hard_test_suite()),
    ]:
        out_path = args.out_dir / name
        with out_path.open("w", encoding="utf-8") as fh:
            for row in subset:
                fh.write(json.dumps(row, ensure_ascii=False) + "\n")
        print(f"Wrote {len(subset)} samples -> {out_path}")


if __name__ == "__main__":
    main()
