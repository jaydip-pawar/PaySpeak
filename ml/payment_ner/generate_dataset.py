#!/usr/bin/env python3
"""Generate a massive, internet-grounded Indian bank SMS + UPI notification + adversarial dataset (v3).

Synthesized from 7 MIT/Apache-2.0 open-source Indian payment parsers & real-world device inboxes:
- DeepakSilaych/umber (MIT)
- abhirajsinha/omoi-sms-parser (MIT)
- harshsingh-io/indian-bank-sms-parser (MIT)
- allwin-antony/Expense_tracker (Apache-2.0)
- riteshsahu/soundbox (MIT)
- KrishnaMahajan10/hisab-kitab (MIT)
- official-Arvind/UPIPaymentAlert (MIT)
Plus real Indian bank alerts (PNB, SBI, HDFC, ICICI, Axis, Kotak, BOB, Canara, Union, Indian Bank,
BOI, Central Bank, IOB, UCO, IDFC FIRST, IndusInd, Yes Bank, Federal, RBL, AU SFB, Equitas,
Paytm/Airtel/Jio Payments Bank) and real Android notification formats (WhatsApp Pay, PhonePe,
PhonePe Business, Google Pay, Google Pay for Business, Paytm, Paytm for Business, BharatPe, BHIM,
Amazon Pay, CRED, Navi, Super Money, Slice, FamPay, MobiKwik — English + Hindi + Hinglish).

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
]

LAST_NAMES = [
    "Sharma", "Patel", "Verma", "Joshi", "Singh", "Gupta", "Deshmukh", "Iyer", "Yadav", "Nair",
    "Kumar", "Mehta", "Reddy", "Tiwari", "Rao", "Shah", "Menon", "Khan", "Jain", "Mishra",
    "Kulkarni", "Bansal", "Dubey", "Bose", "Kaur", "Patil", "Saxena", "Agarwal", "Chauhan", "Pawar",
    "Choudhary", "Pandey", "Shukla", "Tripathi", "Sinha", "Thakur", "Srivastava", "Rastogi", "Bhat", "Shetty",
    "Hegde", "Pillai", "Das", "Roy", "Sen", "Dutta", "Ghosh", "Mukherjee", "Chatterjee", "Banerjee",
    "Traders", "Kirana", "Store", "Medical", "Dairy", "Sweets", "Bakery", "Electronics", "Mart", "Foods",
    "Enterprises", "Pharma", "Hardware", "Textiles", "Motors", "Optical", "Jewellers", "Studio", "Cafe", "Agency",
]

VPA_HANDLES = [
    "okaxis", "okhdfcbank", "okicici", "oksbi", "ybl", "ibl", "axl", "paytm", "upi", "apl",
    "ptyes", "ptaxis", "pthdfc", "ptsbi", "freecharge", "ikwik", "barodampay", "pnb", "cnrb", "uboi",
]

UPI_APPS = [
    "PhonePe", "PhonePe Business", "Google Pay", "Google Pay for Business",
    "Paytm", "Paytm for Business", "BharatPe", "BHIM", "Amazon Pay", "CRED",
    "MobiKwik", "Super Money", "Jupiter", "Fi Money", "Slice", "Navi", "FamPay",
]

BANKS = [
    "HDFC Bank", "SBI", "ICICI Bank", "Axis Bank", "Kotak Bank", "Kotak", "PNB",
    "Punjab National Bank", "Bank of Baroda", "BOB", "Canara Bank", "Union Bank",
    "Bank of India", "Central Bank", "Indian Bank", "IOB", "UCO Bank", "IDFC FIRST Bank",
    "IndusInd Bank", "Federal Bank", "Yes Bank", "RBL Bank", "AU Bank", "Equitas Bank",
    "Karnataka Bank", "Saraswat Bank", "Airtel Payments Bank", "Paytm Payments Bank",
]

MERCHANTS = [
    "SWIGGY", "ZOMATO", "AMAZON", "FLIPKART", "BIGBAZAAR", "DMART", "VENDCO",
    "CHAI POINT", "NETFLIX", "UBER", "OLA", "JIO MART", "BLINKIT", "YOUTUBE",
    "COFFEE HOUSE", "CITY GROCERS", "BOOKSTORE", "AIRTEL", "HOTSTAR",
    "MYNTRA", "NYKAA", "ZEPTO", "IRCTC", "RELIANCE FRESH", "CHAIWALA", "HPCL PETROL PUMP",
]

DATES = [
    "12-12-26", "12-Dec-26", "12Dec26", "12/12/26", "12-10-2026", "19-OCT-26",
    "05-Jul-26", "28-07-2026", "04-Nov-25", "19-Jan-26", "01-08-26", "14-Dec-26",
    "30/04/26", "03-10-25", "31-JUL-26", "07-May-26", "16-AUG-26", "01-NOV-25",
]

TIMES = ["15:37:09", "09:14:22", "20:33:24", "11:04:40", "18:45:01", "07:27:11", "22:09:55"]


def _rand_name(rng: random.Random) -> str:
    mode = rng.randint(0, 5)
    f1 = rng.choice(FIRST_NAMES)
    f2 = rng.choice(FIRST_NAMES)
    l1 = rng.choice(LAST_NAMES)
    if mode == 0:
        return f1
    if mode == 1:
        return f"{f1} {l1}"
    if mode == 2:
        return f"{f1} {f2} {l1}"  # 3-word Indian full name (e.g. Jaydip Bhagwan Pawar)
    if mode == 3:
        return f"{f1} {l1}".upper()
    if mode == 4:
        return f"{rng.choice(['Shri', 'Sai', 'Om', 'New', 'Balaji', 'Mahalaxmi'])} {l1}"
    return f"{f1} {f2}"


def _rand_amount(rng: random.Random, small_bias: bool = False) -> str:
    if small_bias:
        return rng.choice(["1", "1.00", "2", "2.00", "5", "5.00", "10", "10.00", "15.50", "20", "20.00", "25", "50.00", "0.50"])
    mode = rng.randint(0, 7)
    if mode == 0:
        return str(rng.choice([1, 2, 5, 10, 15, 20, 25, 30, 40, 50, 60, 75, 80, 99, 100, 120, 150, 200, 250, 300, 350, 450, 500, 750, 1000, 1500, 2000, 5000]))
    if mode == 1:
        return f"{rng.randint(1, 999)}.{rng.choice(['00', '50', '25', '75', '99', '5', '10', '80', '94'])}"
    if mode == 2:
        return f"{rng.randint(1, 99)},{rng.randint(100, 999)}.{rng.choice(['00', '50', '25'])}"
    if mode == 3:
        return f"{rng.randint(1, 9)},{rng.randint(100, 999)}"
    if mode == 4:
        return f"{rng.randint(1, 5)},{rng.randint(10, 99)},{rng.randint(100, 999)}.{rng.choice(['00', '50'])}"
    if mode == 5:
        return f"{rng.randint(1, 9999)}.00"
    if mode == 6:
        return f"{rng.randint(1000, 99999)}.{rng.randint(10, 99)}"
    return f"{rng.randint(10, 99999)}"


def _rand_balance(rng: random.Random) -> str:
    # Balances are often large 4-6 digit decimal numbers (e.g. 3705.94, 1,32,566.60)
    mode = rng.randint(0, 3)
    if mode == 0:
        return f"{rng.randint(500, 95000)}.{rng.randint(10, 99)}"
    if mode == 1:
        return f"{rng.randint(1, 95)},{rng.randint(100, 999)}.{rng.choice(['00', '50', '94', '60', '23'])}"
    if mode == 2:
        return f"{rng.randint(1, 9)},{rng.randint(10, 99)},{rng.randint(100, 999)}.{rng.randint(10, 99)}"
    return f"{rng.randint(1000, 50000)}.00"


def _rand_utr(rng: random.Random) -> str:
    mode = rng.randint(0, 3)
    if mode <= 1:
        return "".join(str(rng.randint(0, 9)) for _ in range(12))
    if mode == 2:
        return "".join(str(rng.randint(0, 9)) for _ in range(rng.choice([8, 9, 10, 12])))
    prefix = rng.choice(["SBIN", "HDFC", "ICIC", "UTIB", "AXISP", "N"])
    return prefix + "".join(str(rng.randint(0, 9)) for _ in range(11))


def _rand_vpa(rng: random.Random, name: str) -> str:
    base = name.split()[0].lower()
    suffix = str(rng.randint(1, 99)) if rng.random() < 0.4 else ""
    return f"{base}{suffix}@{rng.choice(VPA_HANDLES)}"


def _span_of(text: str, sub: str, label: str, start_from: int = 0) -> dict | None:
    if not sub:
        return None
    idx = text.find(sub, start_from)
    if idx < 0:
        return None
    return {"start": idx, "end": idx + len(sub), "label": label}


def make_credit(rng: random.Random) -> dict:
    # 25% small-amount (₹1–₹50) vs huge-balance stress cases so model NEVER picks AvlBal!
    small_bias = rng.random() < 0.25
    amt = _rand_amount(rng, small_bias=small_bias)
    bal = _rand_balance(rng)
    sender = _rand_name(rng)
    vpa = _rand_vpa(rng, sender)
    app = rng.choice(UPI_APPS)
    bank = rng.choice(BANKS)
    utr = _rand_utr(rng)
    dt = rng.choice(DATES)
    tm = rng.choice(TIMES)
    acct = f"{rng.choice(['XX', 'X', '*', 'XXXX', 'XXXXXX'])}{rng.randint(1000, 9999)}"
    curr = rng.choice(["₹", "₹ ", "Rs. ", "Rs.", "Rs ", "INR ", "INR."])
    bal_lbl = rng.choice(["AvlBal", "Avl Bal", "Avl Bal:", "Avl bal", "Avail.bal", "New bal:", "Clear Bal", "Bal:", "Bal", "Balance:"])
    dot_sep = rng.choice([".", ". ", " ", "; "])

    t = rng.randint(0, 41)
    spans: list[dict | None] = []

    if t in (0, 1):
        # REAL PNB SMS format (incl. glued `UPI.AvlBal`, `credited for INR 1.00`, `thru`, `A/c` or `A/v`)
        ac_lbl = rng.choice(["A/c", "A/C", "A/v", "Ac"])
        verb = rng.choice(["credited for", "credited by", "credited with"])
        via_w = rng.choice(["thru", "through", "via"])
        text = f"{ac_lbl} {acct} {verb} {curr}{amt} on {dt} {tm} by {sender} {via_w} UPI{dot_sep}{bal_lbl} {curr}{bal}(UPI:{utr}).-PNB"
        spans += [
            _span_of(text, amt, "AMOUNT", text.find("credited")),
            _span_of(text, sender, "SENDER", text.find(" by ")),
            _span_of(text, utr, "UTR", text.find("UPI:")),
        ]
    elif t in (2, 3):
        # REAL live Android 16 WhatsApp Pay notification: "<Sender> sent ₹1.00 to You"
        text = f"{sender} sent {curr}{amt} to You"
        spans += [
            _span_of(text, sender, "SENDER"),
            _span_of(text, amt, "AMOUNT", text.find("sent")),
        ]
    elif t == 4:
        # WhatsApp Pay multi-line / system variant
        sep = rng.choice(["\n", " "])
        text = f"Received {curr}{amt} from {sender}{sep}Credited to your bank account on {dt} {tm}"
        spans += [
            _span_of(text, amt, "AMOUNT"),
            _span_of(text, sender, "SENDER", text.find("from ")),
        ]
    elif t == 5:
        # WhatsApp Pay variant 3
        text = f"WhatsApp Payment received: {curr}{amt} from {sender}"
        spans += [_span_of(text, "WhatsApp", "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 6:
        # PhonePe real notification (from riteshsahu/soundbox)
        sep = rng.choice(["\n", ": "])
        text = f"Money received{sep}{sender} has sent {curr}{amt} to your bank account"
        spans += [_span_of(text, sender, "SENDER"), _span_of(text, amt, "AMOUNT")]
    elif t == 7:
        # GPay / GPay Business notification
        sep = rng.choice([": ", "\n", " "])
        text = f"{app}{sep}Received {curr}{amt} from {sender}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 8:
        # PhonePe / PhonePe Business notification
        text = f"{app}: Successfully received {curr}{amt} from {sender}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 9:
        # Paytm / Paytm Business notification
        text = f"{app} Payment Alert: You have received {curr}{amt} from {sender}. Ref {utr}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 10:
        # GPay / PhonePe P2P "paid you"
        text = f"{app}: {sender} paid you {curr}{amt}"
        spans += [_span_of(text, app, "APP"), _span_of(text, sender, "SENDER"), _span_of(text, amt, "AMOUNT")]
    elif t == 11:
        # Money Received notification without app prefix
        sep = rng.choice(["\n", ": "])
        text = f"Money Received{sep}You have received {curr}{amt} from {sender}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 12:
        # Payment of Rs. X received from Y on App
        text = f"Payment of {curr}{amt} received from {sender} on {app}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER"), _span_of(text, app, "APP")]
    elif t == 13:
        # Paid you ₹X - Sender
        text = f"Paid you {curr}{amt} - {sender}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 14:
        # App: ₹X received from Sender
        text = f"{app}: {curr}{amt} received from {sender}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 15:
        # Payment received + credited to your account (from soundbox tests)
        sep = rng.choice(["\n", ": "])
        text = f"Payment received{sep}{curr}{amt} has been credited to your account"
        spans += [_span_of(text, amt, "AMOUNT")]
    elif t == 16:
        # Amount BEFORE currency (from soundbox tests!)
        text = f"Payment update: {amt} Rs received from {sender}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 17:
        # GPay "₹X sent to you by Sender"
        text = f"{app}: {curr}{amt} sent to you by {sender}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 18:
        # Paytm / BharatPe added / got
        text = f"{app}: {curr}{amt} added to your account from {sender}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 19:
        # BharatPe "You got ₹X from Sender via UPI"
        text = f"{app}: You got {curr}{amt} from {sender} via UPI"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 20:
        # HDFC Credit Alert! (real format from indian-bank-sms-parser)
        sep = rng.choice(["\n", " "])
        text = f"Credit Alert!{sep}{curr}{amt} credited to HDFC Bank A/c {acct} on {dt} from VPA {vpa} (UPI {utr})"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, "HDFC Bank", "APP"), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 21:
        # HDFC IMPS Received! (real format from indian-bank-sms-parser)
        sep = rng.choice(["\n", " "])
        text = f"Received!{sep}{curr}{amt} in HDFC Bank A/c {acct}{sep}On {dt}{sep}For IMPS -{sender}- {utr}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, "HDFC Bank", "APP"), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 22:
        # HDFC NEFT Update! deposited (real format from Expense_tracker & indian-bank-sms-parser)
        text = f"Update! {curr}{amt} deposited in HDFC Bank A/c {acct} on {dt} for NEFT Cr-UTIB0000802-{sender}-{utr}{dot_sep}{bal_lbl} {curr}{bal}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, "HDFC Bank", "APP"), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 23:
        # HDFC UPI credit SMS
        text = f"Your A/c {acct} has been credited by {curr}{amt} on {dt} by UPI from {sender} (Ref No {utr}){dot_sep}{bal_lbl} {curr}{bal}"
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 24:
        # HDFC UPI credit by transfer through UPI
        text = f"Your A/c {acct} has been credited by {curr}{amt} on {dt} by transfer through UPI (Ref No {utr}){dot_sep}{bal_lbl} {curr}{bal}"
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR")]
    elif t == 25:
        # HDFC Bank prefix UPI/ref/SENDER
        text = f"HDFC Bank: {curr}{amt} credited to A/c {acct} on {dt} by UPI/{utr}/{sender}{dot_sep}{bal_lbl} Rs {bal}."
        spans += [_span_of(text, "HDFC Bank", "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 26:
        # SBI UPI Credit SMS (UPIRef/...)
        text = f"Dear SBI User, a/c no. {acct} credited by {curr}{amt} on {dt} by UPIRef/{utr}/{sender} (Balance: Rs {bal})"
        spans += [_span_of(text, "SBI", "APP"), _span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 27:
        # SBI UPI User ur A/cX... by VPA
        text = f"Dear SBI UPI User, ur A/c{acct} credited by {curr}{amt} on {dt} by VPA {vpa} (Ref no {utr}){dot_sep}{bal_lbl} Rs {bal}."
        spans += [_span_of(text, "SBI", "APP"), _span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 28:
        # SBI currencyless credit + Avl Bal WITH currency (classic trap!)
        text = f"Dear UPI user A/C {acct} credited by {amt} on date {dt} trf from {sender} Refno {utr}{dot_sep}{bal_lbl} Rs {bal}. -SBI"
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 29:
        # SBI / UPI Credit with "debited to VPA" sender phrasing (direction tiebreak!)
        text = f"A/c {acct} credited by {curr}{amt} on {dt}, debited to VPA {vpa} (UPI Ref No {utr}){dot_sep}{bal_lbl} Rs.{bal}"
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 30:
        # ICICI Bank real template from umber (from RAVI KUMAR. UPI:512345678903-ICICI Bank)
        text = f"Dear Customer, Acct {acct} is credited with {curr}{amt} on {dt} from {sender}. UPI:{utr}-ICICI Bank."
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR"), _span_of(text, "ICICI Bank", "APP")]
    elif t == 31:
        # ICICI Bank IMPS / Info template
        text = f"Dear Customer, Acct {acct} is credited with {curr}{amt} on {dt}; IMPS Ref {utr}. Info: {sender}{dot_sep}{bal_lbl} Rs {bal}"
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 32:
        # ICICI Bank Acct UPI/ref/sender
        text = f"ICICI Bank Acct {acct} credited with {curr}{amt} on {dt} by UPI/{utr}/{sender}{dot_sep}{bal_lbl} Rs {bal}."
        spans += [_span_of(text, "ICICI Bank", "APP"), _span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 33:
        # Axis Bank UPI Credit SMS (with Info: UPI/CR/... or plain Info: Sender)
        text = f"Your Axis Bank A/c {acct} is credited with INR {amt} on {dt} via UPI (Ref {utr}). Info: {sender}{dot_sep}{bal_lbl} INR {bal}"
        spans += [_span_of(text, "Axis Bank", "APP"), _span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 34:
        # Kotak Bank Credit SMS
        text = f"Your Kotak A/c {acct} has been credited with {curr}{amt} on {dt} via UPI: {utr} from {vpa}{dot_sep}{bal_lbl} Rs {bal}."
        spans += [_span_of(text, "Kotak", "APP"), _span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, vpa, "SENDER")]
    elif t == 35:
        # IDFC FIRST / Multi-bank interest & savings credit (from umber RealTemplatesTest)
        text = f"Monthly interest of {curr}{amt} earned on your Savings A/c {acct} has been credited to your A/C on {dt}. New bal: {curr}{bal}. {bank}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, bank, "APP")]
    elif t == 36:
        # BOB / Canara / Union / Indian Bank / BOI / Federal / IndusInd generic bank credit
        text = f"An amount of {curr}{amt} has been CREDITED to your {bank} account {acct} on {dt} {tm}{dot_sep}Total {bal_lbl} {curr}{bal}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, bank, "APP")]
    elif t == 37:
        # BOB / Canara / PNB currencyless credit SMS
        text = f"A/c {acct} credited by {amt} on {dt} through UPI-{utr}-{sender} ({bal_lbl} INR {bal}). -{bank}"
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 38:
        # NEFT / IMPS / Salary Bank Credit SMS
        text = f"NEFT Credit: {curr}{amt} received in {bank} A/c {acct} on {dt} by UTR {utr} from {sender}{dot_sep}{bal_lbl} Rs.{bal}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, bank, "APP"), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 39:
        # Incoming UPI credit where "sent by" is the sender NAME (from omoi-sms-parser)
        text = f"A/c {acct} credited {curr}{amt} by UPI txn {utr} sent by {sender}{dot_sep}{bal_lbl} Rs.{bal}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 40:
        # Salary credit (from Expense_tracker & hisab-kitab)
        text = f"Salary of {curr}{amt} has been credited to your {bank} A/c {acct} on {dt} by {sender}{dot_sep}{bal_lbl} {curr}{bal}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, bank, "APP"), _span_of(text, sender, "SENDER")]
    else:
        # Hindi / Hinglish UPI notification (from riteshsahu/soundbox!)
        hindi_mode = rng.randint(0, 2)
        if hindi_mode == 0:
            text = f"{app}: {sender} ne aapko {curr}{amt} bheje. Payment received."
            spans += [_span_of(text, app, "APP"), _span_of(text, sender, "SENDER"), _span_of(text, amt, "AMOUNT")]
        elif hindi_mode == 1:
            text = f"भुगतान सूचना: {curr}{amt} आपके खाते में जमा हो गए"
            spans += [_span_of(text, amt, "AMOUNT")]
        else:
            text = f"{curr}{amt} प्राप्त हुआ - भुगतान सफलतापूर्वक मिला"
            spans += [_span_of(text, amt, "AMOUNT")]

    return {"text": text, "intent": 0, "spans": [s for s in spans if s is not None]}


def make_debit(rng: random.Random) -> dict:
    # 20% small-amount vs large AvlBal stress cases so Debit NEVER picks AvlBal either!
    small_bias = rng.random() < 0.20
    amt = _rand_amount(rng, small_bias=small_bias)
    bal = _rand_balance(rng)
    rcpt = rng.choice(MERCHANTS) if rng.random() < 0.5 else _rand_name(rng)
    vpa = _rand_vpa(rng, rcpt)
    app = rng.choice(UPI_APPS)
    bank = rng.choice(BANKS)
    utr = _rand_utr(rng)
    dt = rng.choice(DATES)
    tm = rng.choice(TIMES)
    acct = f"{rng.choice(['XX', 'X', 'XXXX'])}{rng.randint(1000, 9999)}"
    curr = rng.choice(["₹", "₹ ", "Rs.", "Rs. ", "Rs ", "INR "])
    bal_lbl = rng.choice(["AvlBal", "Avl Bal", "Avl Bal:", "Avl bal:", "Bal", "Balance:"])
    dot_sep = rng.choice([".", ". ", " "])

    t = rng.randint(0, 25)
    spans: list[dict | None] = []

    if t in (0, 1):
        # Real PNB debit SMS (mirror of user's PNB format with glued .AvlBal!)
        text = f"A/c {acct} debited for {curr}{amt} on {dt} {tm} to {rcpt} thru UPI{dot_sep}{bal_lbl} {curr}{bal}(UPI:{utr}).-PNB"
        spans += [
            _span_of(text, amt, "AMOUNT", text.find("debited")),
            _span_of(text, rcpt, "SENDER", text.find(" to ")),
            _span_of(text, utr, "UTR", text.find("UPI:")),
        ]
    elif t == 2:
        text = f"Sent {curr}{amt} From {bank} A/C {acct} To {rcpt} On {dt} Ref {utr} Not You? Call 18002586161"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, bank, "APP"), _span_of(text, rcpt, "SENDER", text.find("To ")), _span_of(text, utr, "UTR")]
    elif t == 3:
        text = f"IMPS {curr}{amt} sent from {bank} A/c {acct} on {dt} To {rcpt} Ref-{utr}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, bank, "APP"), _span_of(text, rcpt, "SENDER", text.find("To ")), _span_of(text, utr, "UTR")]
    elif t == 4:
        text = f"UPDATE: {curr}{amt} debited from {bank} {acct} on {dt}. Info: {rcpt}. {bal_lbl} {curr}{bal}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, bank, "APP"), _span_of(text, rcpt, "SENDER", text.find("Info:"))]
    elif t == 5:
        text = f"Dear UPI user A/C {acct} debited by {amt} on date {dt} trf to {rcpt} Refno {utr}. {bal_lbl} Rs {bal}. -SBI"
        spans += [_span_of(text, amt, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find("trf to")), _span_of(text, utr, "UTR")]
    elif t == 6:
        text = f"{curr}{amt} debited from a/c {acct} and credited to {vpa}. UPI Ref {utr}."
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, vpa, "SENDER", text.find("credited to")), _span_of(text, utr, "UTR")]
    elif t == 7:
        text = f"ICICI Bank Acct {acct} debited for {curr}{amt} on {dt}; {rcpt} credited. UPI:{utr}. Call 18002662 for dispute."
        spans += [_span_of(text, "ICICI Bank", "APP"), _span_of(text, amt, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find("; ")), _span_of(text, utr, "UTR")]
    elif t == 8:
        text = f"Your VPA {vpa} linked to {bank} a/c {acct} is debited for {curr}{amt} and credited to {rcpt} (UPI Ref {utr})."
        spans += [_span_of(text, bank, "APP"), _span_of(text, amt, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find("credited to")), _span_of(text, utr, "UTR")]
    elif t in (9, 10):
        text = f"{app}: You paid {curr}{amt} to {rcpt}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT", text.find("paid")), _span_of(text, rcpt, "SENDER", text.find(" to "))]
    elif t == 11:
        text = f"{app}: Paid {curr}{amt} to {vpa} via UPI. Avbl bal Rs.{bal}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT", text.find("Paid")), _span_of(text, vpa, "SENDER", text.find(" to "))]
    elif t == 12:
        text = f"Paid {curr}{amt} to {rcpt} on {app}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" to ")), _span_of(text, app, "APP")]
    elif t == 13:
        text = f"Payment successful — {curr}{amt} paid to {rcpt}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("paid to"))]
    elif t == 14:
        text = f"{curr}{amt} paid to {rcpt} — Paid with {bank}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("paid to")), _span_of(text, bank, "APP")]
    elif t == 15:
        text = f"You have paid {curr}{amt} to {rcpt} on {dt}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" to "))]
    elif t == 16:
        text = f"You sent {curr}{amt} to {rcpt} via {app}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" to ")), _span_of(text, app, "APP")]
    elif t in (17, 18):
        # Live WhatsApp Pay outgoing debit notification
        text = f"You sent {curr}{amt} to {rcpt}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" to "))]
    elif t == 19:
        text = f"Sent {curr}{amt} from your account to {rcpt} on {app}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" to ")), _span_of(text, app, "APP")]
    elif t == 20:
        text = f"{curr}{amt} spent on {bank} Card {acct} at {rcpt} on {dt}. Avl Lmt: Rs {bal}."
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, bank, "APP"), _span_of(text, rcpt, "SENDER", text.find(" at "))]
    elif t == 21:
        text = f"Spent Card no. {acct} INR {amt} {dt} {rcpt} Avl Lmt INR {bal}."
        spans += [_span_of(text, amt, "AMOUNT", text.find("INR")), _span_of(text, rcpt, "SENDER", text.find(dt))]
    elif t == 22:
        text = f"Withdrawn {curr}{amt} From {bank} Card {acct} At ATM SECTOR 18 On {dt} Bal {curr}{bal}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, bank, "APP")]
    elif t == 23:
        text = f"{curr}{amt} debited from A/c {acct} towards {rcpt} AutoPay on {dt}."
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("towards"))]
    elif t == 24:
        text = f"Your {bank} A/c {acct} is debited with {curr}{amt} on {dt} via UPI to {rcpt} (Ref {utr}). {bal_lbl} {curr}{bal}"
        spans += [_span_of(text, bank, "APP"), _span_of(text, amt, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find(" to ")), _span_of(text, utr, "UTR")]
    else:
        mode = rng.randint(0, 2)
        if mode == 0:
            text = f"Rs {amt} debited from {bank} Savings Account {acct} on {dt} towards {rcpt} for UPI Mandate AutoPay Retrieval Ref No.{utr}"
            spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, bank, "APP"), _span_of(text, rcpt, "SENDER", text.find("towards")), _span_of(text, utr, "UTR")]
        elif mode == 1:
            text = f"We have successfully processed payment of {curr}{amt} to Merchant {rcpt}, as per Standing Instruction on {dt}"
            spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("Merchant"))]
        else:
            text = f"Recharge of {curr}{amt} is successful for your Airtel Mobile on {dt} {tm}, Transaction ID {utr}."
            spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, utr, "UTR")]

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
        f"Sir I have sent {curr}{amt} advance. Accept request and enter UPI PIN to receive money into bank.",
        f"Accept incoming collect request of {curr}{amt} from {sender} and enter your UPI PIN to credit your account.",
        f"Pay request received from {sender} for {curr}{amt} on {app}. Decline if unknown.",
        f"New collect request: {sender} asked for {curr}{amt} on {app}.",
        f"{curr}{amt} प्राप्त करें - {sender} ne request bheja hai",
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
        f"{otp} is the OTP for your transaction of {curr}{amt} at {merchant}. Do not share. -{bank}",
        f"Your OTP for transaction of {curr}{amt} at {merchant} is {otp}. Do not share this OTP with anyone.",
        f"Dear Customer, OTP {otp} for {curr}{amt} UPI payment. Never share.",
        f"OTP {otp} for {curr}{amt} payment on {bank} A/c {acct}. Valid for 5 mins. Do not share.",
        f"OTP for txn of {curr}{amt} at {merchant} on your {bank} Debit Card is {otp}. Never share it.",
        f"Use OTP {otp} to authorize {curr}{amt} at {merchant} on your {bank} Card {acct}.",
        f"Your one-time password is {otp} for a payment of {curr}{amt} to {merchant}. Valid for 10 min.",
        f"Your {bank} A/c {acct} balance is {curr}{amt} as on {dt}.",
        f"Dear Customer, your available balance in A/C {acct} is {curr}{amt} as on {dt}.",
        f"Your {bank} A/c {acct} has Avl Bal {curr}{amt} as on {dt}",
        f"Avl Bal in A/c {acct} is {curr}{amt} as on {dt}. Use the app for details.",
        f"Balance in your A/c {acct} is below {curr}5,000.00. Avl Bal {curr}{amt} as on {dt}. -{bank}",
        f"Available balance in A/c {acct} is {curr}{amt}. Total Credit Limit is {curr}1,00,000.",
        f"Good news! Your credit limit is now {curr}{amt} on your {bank} Card {acct}.",
        f"Your {bank} Credit Card statement is generated. Total Amount Due {curr}{amt}. Minimum Amount Due {curr}{min_due}. Due date {dt}.",
        f"Dear Customer, Total Payment of {curr}{amt} on Credit Card A/c {acct} is due. Pls pay min amt of {curr}{min_due} by {dt}.",
        f"Reminder: Credit Card bill of {curr}{amt} is due on {dt}. Pay now to avoid late fee.",
        f"DEAR CARDMEMBER, PAYMENT OF {curr}{amt} RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 4402 ON {dt}. YOUR AVAILABLE LIMIT IS {curr}218430.55",
        f"You have spent {curr}{amt} on your {bank} card this month. View your spend analysis.",
        f"Your Fixed Deposit {acct} of {curr}{amt} matures on {dt}. Renew via NetBanking.",
        f"Cheque no. 000123 for {curr}{amt} deposited in A/c {acct} has been returned unpaid.",
        f"Your new device has been registered for Mobile Banking on {dt}. Not you? Call 180010888. {bank}",
        f"The statement for {bank} Acc {acct} is generated. Download at https://bank.in/x",
        f"Your UPI ID linked to {bank} A/c {acct} is active. Never share OTP, PIN or CVV.",
        # Future-tense e-mandate / SIP pre-notices & negated debits (NEVER track as Debit!)
        f"{curr}{amt} will be debited from your {bank} A/c {acct} towards {merchant} e-mandate on {dt}.",
        f"{curr}{amt} will be debited from your {bank} Card {acct} towards {merchant} standing instruction on {dt} as per your e-mandate.",
        f"Your SIP of {curr}{amt} will be deducted from A/c {acct} on {dt}.",
        f"UPI LITE has been disabled. An amount of {curr}{amt} will be transferred to your Savings Account {acct}. Ref no. {utr}",
        f"Your account is not debited with {curr}{amt} towards {merchant} for UPI Mandate due to cbs rejection, RRN {utr}",
        # Failed / declined / pending / reversed / ambiguous alerts (NEVER track as Credit or Debit!)
        f"{app}: Payment of {curr}{amt} to {merchant} failed. Money not deducted.",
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
    ]
    return {"text": rng.choice(templates), "intent": 3, "spans": []}


def make_spam(rng: random.Random) -> dict:
    amt = rng.choice(["15", "50", "100", "200", "500", "1,000", "1,450", "4,999", "5,000", "10,000", "15,000", "25,000", "50,000", "1,00,000", "10,00,000"])
    curr = rng.choice(["₹", "Rs. ", "Rs ", "INR "])
    app = rng.choice(UPI_APPS)
    person = _rand_name(rng)

    templates = [
        # Future-tense & wallet cashback / promo
        f"{app}: {curr}{amt} cashback will be credited within 24 hours on completing KYC.",
        f"Cashback of {curr}{amt} will be credited to your wallet in 3 business days.",
        f"Cashback of {curr}{amt} credited to your {app} wallet!",
        f"Yay! {curr}{amt} cashback credited to your {app} wallet for your movie booking. Updated balance Rs.265.",
        f"{curr}{amt} will be credited to your account upon verification.",
        f"Congratulations! You won {curr}{amt} cashback offer! Click bit.ly/claim-now",
        f"CONGRATULATIONS! You have won a reward of {curr}{amt} on PhonePe/GooglePay. Open app and enter UPI PIN to claim.",
        f"Get up to {curr}{amt} cashback received on first recharge via our app! Offer valid today.",
        f"We have sent you a coupon worth {curr}{amt}. Shop now!",
        f"Paid too much for dinner? Get {curr}{amt} off your next Swiggy order.",
        f"Alert! 50% of daily high speed data is consumed. Get 12GB data topup at just Rs161 | Recharge now",
        # Disguised loan offers using "credited" (from Expense_tracker!)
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
        # Paytm / PhonePe / GPay / BharatPe / CRED / Amazon Pay look-alike non-payment alerts (CRITICAL!)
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
        f"PhonePe: Split bill request of {curr}{amt} from {person}",
        f"BharatPe: Pre-approved merchant loan up to {curr}{amt}! Apply now",
        f"Amazon Pay: {curr}{amt} cashback added to your Amazon Pay balance? Shop now to earn!",
        f"CRED: Pay your HDFC credit card bill of {curr}{amt} and win up to {curr}1,000 cashback",
        # WhatsApp / Chat non-payment messages (CRITICAL!)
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
    ]
    return {"text": rng.choice(templates), "intent": 4, "spans": []}


def build_hard_test_suite() -> list[dict]:
    """50-case unseen real-world + OOD adversarial benchmark (includes user's exact PNB + WhatsApp cases!)."""
    return [
        # === USER'S EXACT LIVE CASES ===
        {
            "text": "A/c X4331 credited for INR 1.00 on 12-12-26 15:37:09 by Jaydip Bhagwan thru UPI.AvlBal INR 3705.94(UPI:12342323).-PNB",
            "intent": 0,
            "expected_amount": 100,
            "expected_sender": "Jaydip Bhagwan",
        },
        {
            "text": "A/v X4331 credited for INR 1.00 on 12-12-26 15:37:09 by Jaydip Bhagwan thru UPI.AvlBal INR 3705.94(UPI:12342323).-PNB",
            "intent": 0,
            "expected_amount": 100,
            "expected_sender": "Jaydip Bhagwan",
        },
        {
            "text": "Jaydip Pawar sent ₹1.00 to You",
            "intent": 0,
            "expected_amount": 100,
            "expected_sender": "Jaydip Pawar",
        },
        {
            "text": "Received ₹1 from Jaydip Bhagwan Pawar\nCredited to your bank account on 12-12-26 15:37:09",
            "intent": 0,
            "expected_amount": 100,
            "expected_sender": "Jaydip Bhagwan Pawar",
        },
        {
            "text": "You sent ₹500.00 to Jaydip Pawar",
            "intent": 1,
            "expected_amount": 50000,
            "expected_sender": "Jaydip Pawar",
        },
        # === REAL-WORLD GENUINE CREDITS (ALL BANKS & APPS) ===
        {"text": "Google Pay: Received ₹450 from Suresh Kirana", "intent": 0, "expected_amount": 45000, "expected_sender": "Suresh Kirana"},
        {"text": "PhonePe Business: Successfully received ₹1,250.50 from Priya Patel", "intent": 0, "expected_amount": 125050, "expected_sender": "Priya Patel"},
        {"text": "Money received\nVikram Mehta has sent ₹1 to your bank account", "intent": 0, "expected_amount": 100},
        {"text": "Payment received\n₹ 1,25,000.50 has been credited to your account", "intent": 0, "expected_amount": 12500050},
        {"text": "भुगतान सूचना: ₹500 आपके खाते में जमा हो गए", "intent": 0, "expected_amount": 50000},
        {"text": "Payment update: 1,25,000.50 Rs received from Zubin Karkaria", "intent": 0, "expected_amount": 12500050},
        {"text": "Credit Alert!\nRs.140.00 credited to HDFC Bank A/c XX1001 on 03-10-25 from VPA rahul@okaxis (UPI 100023456789)", "intent": 0, "expected_amount": 14000},
        {"text": "Received!\nRs.5,000.00 in HDFC Bank A/c xx1001\nOn 17-10-25\nFor IMPS -KAVITA NAIR- 100023456789", "intent": 0, "expected_amount": 500000},
        {"text": "Update! INR 29,424.00 deposited in HDFC Bank A/c XX5095 on 31-JUL-26 for NEFT Cr-UTIB0000802-ACSIA TECH-AXISP00821906005.Avl bal INR 1,32,566.60", "intent": 0, "expected_amount": 2942400},
        {"text": "Dear Customer, Acct XX9012 is credited with Rs 10000.00 on 07-May-26 from RAVI KUMAR. UPI:512345678903-ICICI Bank.", "intent": 0, "expected_amount": 1000000},
        {"text": "Dear SBI User, a/c no. *5678 credited by Rs 1,500.00 on 12Oct26 by UPIRef/428512345678/Amit Verma (Balance: Rs 24,500.00)", "intent": 0, "expected_amount": 150000},
        {"text": "Dear UPI user A/C X1234 credited by 75.00 on date 13Jul26 trf from Rohan Deshmukh Refno 418822910021. Avl Bal Rs 8,400.50. -SBI", "intent": 0, "expected_amount": 7500},
        {"text": "A/c XX5678 credited by Rs. 350.00 on 11-12-26, debited to VPA customer@okaxis (UPI Ref No 412345678902). Avl Bal Rs. 12,000.00", "intent": 0, "expected_amount": 35000},
        {"text": "Your Axis Bank A/c X3456 is credited with INR 3,500.00 on 12-OCT-26 via UPI (Ref 428512345678). Avl Bal INR 92,000.00", "intent": 0, "expected_amount": 350000},
        {"text": "Monthly interest of INR.3,738.00 earned on your Savings A/c XX3344 has been credited to your A/C on 30/04/26. New bal: INR.9,27,610.90. IDFC FIRST Bank", "intent": 0, "expected_amount": 373800},
        {"text": "Your A/c XX1234 has been credited by Rs.500.00 on 12-12-26 by UPI from Rahul Sharma (Ref No 428512345678). Avl Bal Rs.15000.00", "intent": 0, "expected_amount": 50000},
        {"text": "An amount of INR 2,000.00 has been CREDITED to your Canara Bank account XXXX4321 on 12/12/2026 11:04:40. Total Avail.bal INR 45,120.00", "intent": 0, "expected_amount": 200000},
        {"text": "Payment of Rs. 80 received from ANKIT KUMAR on Paytm", "intent": 0, "expected_amount": 8000},
        {"text": "BharatPe: Received ₹150.00 from Sanjay Gupta via UPI", "intent": 0, "expected_amount": 15000},
        {"text": "Paid you ₹1,200 - Meera Shah", "intent": 0, "expected_amount": 120000},
        # === GENUINE COMPLETED DEBITS (Intent 1 — with exact amount & payee!) ===
        {"text": "Rs.100.00 debited from a/c XX1234 and credited to swiggy@ybl. UPI Ref 123456789012.", "intent": 1, "expected_amount": 10000},
        {"text": "ICICI Bank Acct XX9012 debited for Rs 99.00 on 08-May-26; VENDCO credited. UPI:512345678902. Call 18002662 for dispute.", "intent": 1, "expected_amount": 9900},
        {"text": "A/c X4331 debited for INR 50.00 on 12-12-26 15:37:09 to SWIGGY thru UPI.AvlBal INR 3655.94(UPI:12342323).-PNB", "intent": 1, "expected_amount": 5000},
        {"text": "Sent Rs.500.00 From HDFC Bank A/C x1234 To SWIGGY On 12/07/26 Ref 123456789012", "intent": 1, "expected_amount": 50000},
        {"text": "PhonePe: You paid ₹850 to Rahul Sharma", "intent": 1, "expected_amount": 85000, "expected_sender": "Rahul Sharma"},
        {"text": "You sent ₹500 to Ajay Kumar via PhonePe", "intent": 1, "expected_amount": 50000, "expected_sender": "Ajay Kumar"},
        {"text": "Paid ₹20 to Chaiwala on Google Pay", "intent": 1, "expected_amount": 2000},
        # === HARD NEGATIVE UPCOMING MANDATES, FAILED, REVERSED, AMBIGUOUS (Intent 3) ===
        {"text": "Rs.649.00 will be debited from your HDFC Bank Card x1917 towards NETFLIX standing instruction on 07-07-26 as per your e-mandate.", "intent": 3},
        {"text": "Your account is not debited with Rs 500.00 towards ARJUN MEHTA for UPI Mandate due to cbs rejection, RRN 512345678905", "intent": 3},
        {"text": "UPI LITE has been disabled. An amount of Rs 0.27 will be transferred to your Savings Account XXX9012. Ref no. 512345678904", "intent": 3},
        {"text": "Dear Customer, Rs.1,000.00 credited to your A/c XX9999 has been REVERSED due to technical error.", "intent": 3},
        {"text": "₹500 received, but the transfer failed", "intent": 3},
        {"text": "₹500 प्राप्त नहीं हुआ", "intent": 3},
        {"text": "Payment successful for ₹500", "intent": 3},
        # === HARD NEGATIVE COLLECT REQUESTS (Intent 2) ===
        {"text": "PhonePe: Unknown Buyer requested ₹5,000 from you. Tap to approve.", "intent": 2},
        {"text": "Google Pay: Request from Ramesh for ₹300", "intent": 2},
        {"text": "Accept incoming collect request of ₹10,000 from Buyer and enter your UPI PIN to credit your account.", "intent": 2},
        # === HARD NEGATIVE OTP / BALANCE / CARD BILL (Intent 3) ===
        {"text": "123456 is the OTP for your transaction of Rs.2,500.00 at AMAZON. Do not share. -HDFC", "intent": 3},
        {"text": "Dear Customer, OTP 849201 for Rs 3,000 UPI payment. Never share.", "intent": 3},
        {"text": "Your SBI A/c XX4321 has Avl Bal Rs 1,25,000.00 as on 12-Dec-26", "intent": 3},
        {"text": "Your ICICI Bank Credit Card statement is generated. Total Amount Due Rs.12,345.00. Minimum Amount Due Rs.618.00.", "intent": 3},
        {"text": "DEAR CARDMEMBER, PAYMENT OF Rs. 940.00 RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 4402 ON 12-7-2026. YOUR AVAILABLE LIMIT IS RS. 218430.55", "intent": 3},
        # === HARD NEGATIVE SCAMS / LOAN BAIT / CASHBACK / WHATSAPP CHAT (Intent 4) ===
        {"text": "Good news ALLWIN S, Pre-approved loan of upto Rs.10,00,000 is credited instantly when you avail on Flipkart. Avail now! http://u3.mnge.co/FLPKRT", "intent": 4},
        {"text": "Rs. 5,000 credited to your RummyCircle bonus wallet! Play now and win big cash!", "intent": 4},
        {"text": "Claim Rs. 7,500 bonus credited to your WinZO game wallet! Play & win cash!", "intent": 4},
        {"text": "Paytm: Rs. 500 cashback will be credited within 24 hours on completing KYC.", "intent": 4},
        {"text": "Cashback of ₹500 credited to your Paytm wallet!", "intent": 4},
        {"text": "DEAR CUSTOMER: Your electricity bill refund of ₹1,450 is pending. Click bit.ly/upi-refund and enter PIN to credit immediately.", "intent": 4},
        {"text": "CONGRATULATIONS! You have won a reward of ₹4,999 on PhonePe/GooglePay. Open app and enter UPI PIN to claim.", "intent": 4},
        {"text": "WhatsApp: Rahul: Bro I will send ₹500 tomorrow morning", "intent": 4},
        {"text": "WhatsApp: Mom: Did you receive ₹1000?", "intent": 4},
        {"text": "WhatsApp: Deepak sent you a photo", "intent": 4},
        # === HARD NEGATIVE PAYTM / PHONEPE / GPAY / BHARATPE / CRED LOOK-ALIKES (Intent 4) ===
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
    parser.add_argument("--samples", type=int, default=48000)
    parser.add_argument("--seed", type=int, default=42)
    args = parser.parse_args()

    rng = random.Random(args.seed)
    args.out_dir.mkdir(parents=True, exist_ok=True)

    # Balanced ~36% genuine credits / ~64% hard negatives to crush false positives across all banks & apps
    generators = [
        make_credit, make_credit, make_credit, make_credit,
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
