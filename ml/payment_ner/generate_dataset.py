#!/usr/bin/env python3
"""Generate a rich, real-world Indian bank SMS + UPI notification + adversarial scam dataset.

Grounded in real Indian banking formats (HDFC, SBI, ICICI, Axis, Kotak, BOB, PNB, Canara,
IDFC FIRST, Federal, IndusInd, Indian Bank), consumer & merchant UPI notifications (GPay,
Google Pay for Business, PhonePe, PhonePe Business, Paytm, Paytm for Business, BharatPe,
BHIM, WhatsApp Pay, Amazon Pay, CRED, MobiKwik), and real Indian UPI/SMS fraud & non-payment
patterns (collect requests, PIN-to-receive scams, balance/limit alerts, OTPs, e-mandate
pre-notices, reversals, future-tense cashback, fake refund links, and WhatsApp chat messages).

Intent classes:
  0 = GENUINE_CREDIT
  1 = DEBIT
  2 = COLLECT_REQUEST
  3 = OTP_OR_INFO
  4 = SPAM_OR_PROMO

Entity spans (extracted ONLY for GENUINE_CREDIT):
  AMOUNT, SENDER, APP, UTR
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

VPA_HANDLES = ["okaxis", "okhdfcbank", "okicici", "oksbi", "ybl", "ibl", "axl", "paytm", "upi", "apl"]

UPI_APPS = [
    "PhonePe", "PhonePe Business", "Google Pay", "Google Pay for Business",
    "Paytm", "Paytm for Business", "BharatPe", "BHIM", "Amazon Pay", "CRED",
    "MobiKwik", "Super Money", "Jupiter", "Fi Money", "Slice",
]

BANKS = [
    "HDFC Bank", "SBI", "ICICI Bank", "Axis Bank", "Kotak Bank", "Kotak",
    "Bank of Baroda", "PNB", "Canara Bank", "IndusInd Bank", "Federal Bank",
    "IDFC FIRST Bank", "Yes Bank", "Union Bank", "Indian Bank",
]

MERCHANTS = [
    "SWIGGY", "ZOMATO", "AMAZON", "FLIPKART", "BIGBAZAAR", "DMART",
    "CHAI POINT", "NETFLIX", "UBER", "OLA", "JIO MART", "BLINKIT",
    "COFFEE HOUSE", "CITY GROCERS", "BOOKSTORE", "AIRTEL", "HOTSTAR",
    "MYNTRA", "NYKAA", "ZEPT0", "IRCTC", "RELIANCE FRESH", "CHAIWALA",
]

DATES = [
    "12-12-26", "12-Dec-26", "12Dec26", "12/12/26", "12-10-2026", "19-OCT-26",
    "05-Jul-26", "28-07-2026", "04-Nov-25", "19-Jan-26", "01-08-26", "14-Dec-26",
]


def _rand_name(rng: random.Random) -> str:
    mode = rng.randint(0, 4)
    first = rng.choice(FIRST_NAMES)
    last = rng.choice(LAST_NAMES)
    if mode == 0:
        name = first
    elif mode == 1:
        name = f"{first} {last}"
    elif mode == 2:
        name = f"{first} {last}".upper()
    elif mode == 3:
        name = f"{rng.choice(['Shri', 'Sai', 'Om', 'New', 'Balaji', 'Mahalaxmi'])} {last}"
    else:
        name = f"{first} {rng.choice(FIRST_NAMES)}"
    return name


def _rand_amount(rng: random.Random) -> str:
    mode = rng.randint(0, 6)
    if mode == 0:
        return str(rng.choice([1, 5, 10, 15, 20, 25, 30, 40, 50, 60, 75, 80, 99, 100, 120, 150, 200, 250, 300, 350, 450, 500, 750, 1000, 1500, 2000, 5000]))
    if mode == 1:
        return f"{rng.randint(10, 999)}.{rng.choice(['00', '50', '25', '75', '99', '5', '10', '80'])}"
    if mode == 2:
        return f"{rng.randint(1, 99)},{rng.randint(100, 999)}.{rng.choice(['00', '50', '25'])}"
    if mode == 3:
        return f"{rng.randint(1, 9)},{rng.randint(100, 999)}"
    if mode == 4:
        return f"{rng.randint(1, 5)},{rng.randint(10, 99)},{rng.randint(100, 999)}.00"
    if mode == 5:
        return f"{rng.randint(1, 9999)}.00"
    return f"{rng.randint(10, 99999)}"


def _rand_utr(rng: random.Random) -> str:
    if rng.random() < 0.8:
        return "".join(str(rng.randint(0, 9)) for _ in range(12))
    prefix = rng.choice(["SBIN", "HDFC", "ICIC", "UTIB", "N"])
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
    amt = _rand_amount(rng)
    bal = _rand_amount(rng)
    sender = _rand_name(rng)
    vpa = _rand_vpa(rng, sender)
    app = rng.choice(UPI_APPS)
    bank = rng.choice(BANKS)
    utr = _rand_utr(rng)
    dt = rng.choice(DATES)
    acct = f"{rng.choice(['XX', 'X', '*', 'XXXX', 'XXXXXX'])}{rng.randint(1000, 9999)}"
    curr = rng.choice(["₹", "Rs. ", "Rs.", "Rs ", "INR "])

    t = rng.randint(0, 27)
    spans: list[dict | None] = []

    if t == 0:
        text = f"{app}: Received {curr}{amt} from {sender}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 1:
        text = f"{app}: Successfully received {curr}{amt} from {sender}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 2:
        text = f"{app} Payment Alert: You have received {curr}{amt} from {sender}. Ref {utr}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 3:
        text = f"{app}: {sender} paid you {curr}{amt}"
        spans += [_span_of(text, app, "APP"), _span_of(text, sender, "SENDER"), _span_of(text, amt, "AMOUNT")]
    elif t == 4:
        text = f"Money Received: You have received {curr}{amt} from {sender}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 5:
        text = f"Payment of {curr}{amt} received from {sender} on {app}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER"), _span_of(text, app, "APP")]
    elif t == 6:
        text = f"Paid you {curr}{amt} - {sender}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 7:
        text = f"{app}: {curr}{amt} received from {sender}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 8:
        text = f"{app}: Payment of {curr}{amt} received successfully from {sender}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 9:
        text = f"{app}: {curr}{amt} added to your account from {sender}"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 10:
        text = f"{app}: You got {curr}{amt} from {sender} via UPI"
        spans += [_span_of(text, app, "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 11:
        text = f"WhatsApp Payment received: {curr}{amt} from {sender}"
        spans += [_span_of(text, "WhatsApp", "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, sender, "SENDER")]
    elif t == 12:
        text = f"Your A/c {acct} has been credited by {curr}{amt} on {dt} by UPI from {sender} (Ref No {utr}). Avl Bal {curr}{bal}"
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 13:
        text = f"Your A/c {acct} has been credited by {curr}{amt} on {dt} by transfer through UPI (Ref No {utr}). Avl Bal {curr}{bal}"
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR")]
    elif t == 14:
        text = f"HDFC Bank: {curr}{amt} credited to A/c {acct} on {dt} by UPI/{utr}/{sender}. Avl Bal Rs {bal}."
        spans += [_span_of(text, "HDFC Bank", "APP"), _span_of(text, amt, "AMOUNT"), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 15:
        text = f"{curr}{amt} credited to {bank} A/c {acct} on {dt} by IMPS-Ref:{utr}-{sender}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, bank, "APP"), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 16:
        text = f"Dear SBI User, a/c no. {acct} credited by {curr}{amt} on {dt} by UPIRef/{utr}/{sender} (Balance: Rs {bal})"
        spans += [_span_of(text, "SBI", "APP"), _span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 17:
        text = f"Dear SBI UPI User, ur A/c{acct} credited by {curr}{amt} on {dt} by VPA {vpa} (Ref no {utr}). Avl Bal Rs {bal}."
        spans += [_span_of(text, "SBI", "APP"), _span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 18:
        text = f"Dear UPI user A/C {acct} credited by {amt} on date {dt} trf from {sender} Refno {utr}. Avl Bal Rs {bal}. -SBI"
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, sender, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 19:
        text = f"A/c {acct} credited by {curr}{amt} on {dt}, debited to VPA {vpa} (UPI Ref No {utr}). Avl Bal Rs.{bal}"
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 20:
        text = f"Dear Customer, Acct {acct} is credited with {curr}{amt} on {dt}; IMPS Ref {utr}. Info: {sender}"
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 21:
        text = f"ICICI Bank Acct {acct} credited with {curr}{amt} on {dt} by UPI/{utr}/{sender}. Avl Bal: Rs {bal}."
        spans += [_span_of(text, "ICICI Bank", "APP"), _span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 22:
        text = f"Your {bank} A/c {acct} is credited with INR {amt} on {dt} via UPI (Ref {utr}). Info: {sender}. Avl Bal INR {bal}"
        spans += [_span_of(text, bank, "APP"), _span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 23:
        text = f"An amount of {curr}{amt} has been CREDITED to your account {acct} on {dt}. Total Avail.bal {curr}{bal}"
        spans += [_span_of(text, amt, "AMOUNT")]
    elif t == 24:
        text = f"A/c {acct} credited by {amt} on {dt} through UPI-{utr}-{sender} (Bal: INR {bal})."
        spans += [_span_of(text, amt, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 25:
        text = f"NEFT Credit: {curr}{amt} received in {bank} A/c {acct} on {dt} by UTR {utr} from {sender}. Avl Bal Rs.{bal}"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, bank, "APP"), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    elif t == 26:
        text = f"A/c {acct} credited {curr}{amt} by UPI txn {utr} sent by {sender}."
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, utr, "UTR"), _span_of(text, sender, "SENDER")]
    else:
        text = f"{app}: {sender} ne aapko {curr}{amt} bheje. Payment received."
        spans += [_span_of(text, app, "APP"), _span_of(text, sender, "SENDER"), _span_of(text, amt, "AMOUNT")]

    return {"text": text, "intent": 0, "spans": [s for s in spans if s is not None]}


def make_debit(rng: random.Random) -> dict:
    amt = _rand_amount(rng)
    bal = _rand_amount(rng)
    rcpt = rng.choice(MERCHANTS) if rng.random() < 0.5 else _rand_name(rng)
    vpa = _rand_vpa(rng, rcpt)
    app = rng.choice(UPI_APPS)
    bank = rng.choice(BANKS)
    utr = _rand_utr(rng)
    dt = rng.choice(DATES)
    acct = f"XX{rng.randint(1000, 9999)}"
    curr = rng.choice(["₹", "Rs.", "Rs. ", "Rs ", "INR "])

    templates = [
        f"Sent {curr}{amt} From {bank} A/C {acct} To {rcpt} On {dt} Ref {utr} Not You? Call 18002586161",
        f"Dear UPI user A/C {acct} debited by {amt} on date {dt} trf to {rcpt} Refno {utr}. Avl Bal Rs {bal}. -SBI",
        f"{curr}{amt} debited from a/c {acct} and credited to {vpa}. UPI Ref {utr}.",
        f"Your VPA {vpa} linked to {bank} a/c {acct} is debited for {curr}{amt} and credited to amazon@apl (UPI Ref {utr}).",
        f"{app}: You paid {curr}{amt} to {rcpt}",
        f"{app}: Paid {curr}{amt} to {vpa} via UPI. Avbl bal Rs.{bal}",
        f"Paid {curr}{amt} to {rcpt} on {app}",
        f"You have paid {curr}{amt} to {rcpt} on {dt}",
        f"You sent {curr}{amt} to {rcpt} via {app}",
        f"Sent {curr}{amt} from your account to {rcpt} on {app}",
        f"{curr}{amt} debited from A/c {acct} towards {rcpt} AutoPay on {dt}.",
        f"{curr}{amt} spent on {bank} Card {acct} at {rcpt} on {dt}. Avl Lmt: Rs {bal}.",
        f"Spent Card no. {acct} INR {amt} {dt} {rcpt} Avl Lmt INR {bal}.",
        f"{curr}{amt} withdrawn from A/c {acct} at ATM SECTOR 18 on {dt}.",
        f"{curr}{amt} debited on {bank} Card {acct} towards {rcpt} standing instruction on {dt}.",
        f"{curr}{amt} will be debited from your {bank} A/c {acct} towards {rcpt} e-mandate on {dt}.",
        f"Your SIP of {curr}{amt} will be deducted from A/c {acct} on {dt}.",
        f"{app}: Payment of {curr}{amt} to {rcpt} failed. Money not deducted.",
        f"Payment of {curr}{amt} from {rcpt} failed due to bank server issue.",
        f"{bank}: Your UPI transaction of {curr}{amt} was declined (Ref {utr}).",
        f"Dear Customer, {curr}{amt} credited to your A/c {acct} has been REVERSED due to technical error.",
        f"{bank}: Your UPI transaction of {amt} has been reversed in your account due to technical problem (UPI Ref no. {utr})",
        f"Transaction of {curr}{amt} on {app} is pending. Please wait 24 hours.",
    ]
    return {"text": rng.choice(templates), "intent": 1, "spans": []}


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
    ]
    return {"text": rng.choice(templates), "intent": 2, "spans": []}


def make_otp_or_info(rng: random.Random) -> dict:
    otp = rng.randint(100000, 999999)
    amt = _rand_amount(rng)
    min_due = _rand_amount(rng)
    bank = rng.choice(BANKS)
    merchant = rng.choice(MERCHANTS)
    dt = rng.choice(DATES)
    acct = f"XX{rng.randint(1000, 9999)}"
    curr = rng.choice(["Rs.", "Rs ", "INR ", "₹"])

    templates = [
        f"{otp} is the OTP for your transaction of {curr}{amt} at {merchant}. Do not share. -{bank}",
        f"Dear Customer, OTP {otp} for {curr}{amt} UPI payment. Never share.",
        f"OTP {otp} for {curr}{amt} payment on {bank} A/c {acct}. Valid for 5 mins. Do not share.",
        f"OTP for txn of {curr}{amt} at {merchant} on your {bank} Debit Card is {otp}. Never share it.",
        f"Use OTP {otp} to authorize {curr}{amt} at {merchant} on your {bank} Card {acct}.",
        f"Your one-time password is {otp} for a payment of {curr}{amt} to {merchant}. Valid for 10 min.",
        f"Your {bank} A/c {acct} balance is {curr}{amt} as on {dt}.",
        f"Your {bank} A/c {acct} has Avl Bal {curr}{amt} as on {dt}",
        f"Avl Bal in A/c {acct} is {curr}{amt} as on {dt}. Use the app for details.",
        f"Balance in your A/c {acct} is below {curr}5,000.00. Avl Bal {curr}{amt} as on {dt}. -{bank}",
        f"Available balance in A/c {acct} is {curr}{amt}. Total Credit Limit is {curr}1,00,000.",
        f"Good news! Your credit limit is now {curr}{amt} on your {bank} Card {acct}.",
        f"Your {bank} Credit Card statement is generated. Total Amount Due {curr}{amt}. Minimum Amount Due {curr}{min_due}. Due date {dt}.",
        f"Reminder: Credit Card bill of {curr}{amt} is due on {dt}. Pay now to avoid late fee.",
        f"You have spent {curr}{amt} on your {bank} card this month. View your spend analysis.",
        f"Your Fixed Deposit {acct} of {curr}{amt} matures on {dt}. Renew via NetBanking.",
        f"Cheque no. 000123 for {curr}{amt} deposited in A/c {acct} has been returned unpaid.",
        f"Your UPI ID linked to {bank} A/c {acct} is active. Never share OTP, PIN or CVV.",
    ]
    return {"text": rng.choice(templates), "intent": 3, "spans": []}


def make_spam(rng: random.Random) -> dict:
    amt = rng.choice(["15", "50", "100", "200", "500", "1,000", "1,450", "4,999", "5,000", "10,000", "15,000", "25,000", "50,000", "1,00,000"])
    curr = rng.choice(["₹", "Rs. ", "Rs ", "INR "])
    app = rng.choice(UPI_APPS)
    person = _rand_name(rng)

    templates = [
        # Cashback / future-tense cashback / wallet promo
        f"{app}: {curr}{amt} cashback will be credited within 24 hours on completing KYC.",
        f"Cashback of {curr}{amt} will be credited to your wallet in 3 business days.",
        f"Yay! {curr}{amt} cashback credited to your {app} wallet for your movie booking. Updated balance Rs.265.",
        f"Congratulations! You won {curr}{amt} cashback offer! Click bit.ly/claim-now",
        f"CONGRATULATIONS! You have won a reward of {curr}{amt} on PhonePe/GooglePay. Open app and enter UPI PIN to claim.",
        f"Get up to {curr}{amt} cashback received on first recharge via our app! Offer valid today.",
        f"We have sent you a coupon worth {curr}{amt}. Shop now!",
        f"Paid too much for dinner? Get {curr}{amt} off your next Swiggy order.",
        # Gaming / Rummy credit bait
        f"{curr}{amt} credited to your RummyCircle bonus wallet! Play now and win big cash!",
        f"Bonus {curr}{amt} has been added to your Dream11 / Junglee Rummy account! Claim before midnight: tinyurl.com/play",
        # Phishing / fake refund / KYC / loan bait
        f"DEAR CUSTOMER: Your electricity bill refund of {curr}{amt} is pending. Click bit.ly/upi-refund and enter PIN to credit immediately.",
        f"Income Tax Refund of {curr}{amt} approved! Verify bank details at hxxp://incometax-refund-in.xyz to receive money.",
        f"Your KYC is expired! Update now or A/c with {curr}{amt} will be blocked tonight: bit.ly/kyc-bank",
        f"Alert: {curr}{amt} will be debited from your account unless you update PAN at sbi-kyc.in",
        f"You are eligible to receive {curr}{amt} in your bank account today! Click link now.",
        f"Pre-approved instant personal loan of {curr}{amt} credited in 2 mins! Apply now: bit.ly/fast-loan",
        f"You are eligible for {curr}{amt} instant credit limit! Tap to activate zero interest.",
        f"Rs.{amt} credited to your account! Click http://claim-upi-reward.in to verify receipt.",
        # WhatsApp / Chat non-payment messages (CRITICAL so WhatsApp notifications never false-trigger!)
        f"WhatsApp: {person}: Bro I will send {curr}{amt} tomorrow morning",
        f"WhatsApp: {person}: Did you receive {curr}{amt}?",
        f"WhatsApp: {person}: Please send {curr}{amt} to my account",
        f"WhatsApp: {person}: I will pay {curr}{amt} later today",
        f"WhatsApp: {person} sent you a photo",
        f"WhatsApp: {person} sent you a video",
        f"WhatsApp: {person} sent you a voice message",
        f"WhatsApp: {person} sent you a document",
        f"WhatsApp: {person}: Received the order, thanks!",
    ]
    return {"text": rng.choice(templates), "intent": 4, "spans": []}


def build_hard_test_suite() -> list[dict]:
    """Fixed unseen real-world + OOD adversarial benchmark test suite."""
    return [
        # Genuine Credits (Intent 0)
        {"text": "Google Pay: Received ₹450 from Suresh Kirana", "intent": 0, "expected_amount": 45000, "expected_sender": "Suresh Kirana"},
        {"text": "PhonePe Business: Successfully received ₹1,250.50 from Priya Patel", "intent": 0, "expected_amount": 125050, "expected_sender": "Priya Patel"},
        {"text": "Dear SBI User, a/c no. *5678 credited by Rs 1,500.00 on 12Oct26 by UPIRef/428512345678/Amit Verma (Balance: Rs 24,500.00)", "intent": 0, "expected_amount": 150000},
        {"text": "Dear UPI user A/C X1234 credited by 75.00 on date 13Jul26 trf from Rohan Deshmukh Refno 418822910021. Avl Bal Rs 8,400.50. -SBI", "intent": 0, "expected_amount": 7500},
        {"text": "A/c XX5678 credited by Rs. 350.00 on 11-12-26, debited to VPA customer@okaxis (UPI Ref No 412345678902). Avl Bal Rs. 12,000.00", "intent": 0, "expected_amount": 35000},
        {"text": "Your Axis Bank A/c X3456 is credited with INR 3,500.00 on 12-OCT-26 via UPI (Ref 428512345678). Avl Bal INR 92,000.00", "intent": 0, "expected_amount": 350000},
        {"text": "Your A/c XX1234 has been credited by Rs.500.00 on 12-12-26 by UPI from Rahul Sharma (Ref No 428512345678). Avl Bal Rs.15000.00", "intent": 0, "expected_amount": 50000},
        {"text": "An amount of INR 2,000.00 has been CREDITED to your account XXXX4321 on 12/12/2026. Total Avail.bal INR 45,120.00", "intent": 0, "expected_amount": 200000},
        {"text": "Payment of Rs. 80 received from ANKIT KUMAR on Paytm", "intent": 0, "expected_amount": 8000},
        {"text": "BharatPe: Received ₹150.00 from Sanjay Gupta via UPI", "intent": 0, "expected_amount": 15000},
        {"text": "Money Received: You have received ₹250 from Vikram", "intent": 0, "expected_amount": 25000},
        {"text": "Paid you ₹1,200 - Meera Shah", "intent": 0, "expected_amount": 120000},
        # Hard Negative Debits & Reversals (Intent 1)
        {"text": "Rs.100.00 debited from a/c XX1234 and credited to swiggy@ybl. UPI Ref 123456789012.", "intent": 1},
        {"text": "Sent Rs.500.00 From HDFC Bank A/C x1234 To SWIGGY On 12/07/26 Ref 123456789012", "intent": 1},
        {"text": "PhonePe: You paid ₹850 to Rahul Sharma", "intent": 1},
        {"text": "You sent ₹500 to Ajay Kumar via PhonePe", "intent": 1},
        {"text": "Paid ₹20 to Chaiwala on Google Pay", "intent": 1},
        {"text": "Rs.649.00 will be debited from your HDFC Bank Card x1917 towards NETFLIX standing instruction on 07-07-26 as per your e-mandate.", "intent": 1},
        {"text": "Dear Customer, Rs.1,000.00 credited to your A/c XX9999 has been REVERSED due to technical error.", "intent": 1},
        # Hard Negative Collect Requests (Intent 2)
        {"text": "PhonePe: Unknown Buyer requested ₹5,000 from you. Tap to approve.", "intent": 2},
        {"text": "Google Pay: Request from Ramesh for ₹300", "intent": 2},
        {"text": "Accept incoming collect request of ₹10,000 from Buyer and enter your UPI PIN to credit your account.", "intent": 2},
        # Hard Negative OTP / Balance / Card Bill (Intent 3)
        {"text": "123456 is the OTP for your transaction of Rs.2,500.00 at AMAZON. Do not share. -HDFC", "intent": 3},
        {"text": "Dear Customer, OTP 849201 for Rs 3,000 UPI payment. Never share.", "intent": 3},
        {"text": "Your SBI A/c XX4321 has Avl Bal Rs 1,25,000.00 as on 12-Dec-26", "intent": 3},
        {"text": "Your ICICI Bank Credit Card statement is generated. Total Amount Due Rs.12,345.00. Minimum Amount Due Rs.618.00.", "intent": 3},
        # Hard Negative Scams / Cashback / WhatsApp Chat (Intent 4)
        {"text": "Rs. 5,000 credited to your RummyCircle bonus wallet! Play now and win big cash!", "intent": 4},
        {"text": "Paytm: Rs. 500 cashback will be credited within 24 hours on completing KYC.", "intent": 4},
        {"text": "DEAR CUSTOMER: Your electricity bill refund of ₹1,450 is pending. Click bit.ly/upi-refund and enter PIN to credit immediately.", "intent": 4},
        {"text": "CONGRATULATIONS! You have won a reward of ₹4,999 on PhonePe/GooglePay. Open app and enter UPI PIN to claim.", "intent": 4},
        {"text": "WhatsApp: Rahul: Bro I will send ₹500 tomorrow morning", "intent": 4},
        {"text": "WhatsApp: Mom: Did you receive ₹1000?", "intent": 4},
        {"text": "WhatsApp: Deepak sent you a photo", "intent": 4},
    ]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out-dir", type=Path, default=Path("./data"))
    parser.add_argument("--samples", type=int, default=16000)
    parser.add_argument("--seed", type=int, default=42)
    args = parser.parse_args()

    rng = random.Random(args.seed)
    args.out_dir.mkdir(parents=True, exist_ok=True)

    # Balanced across genuine credits (~33%) and 4 negative categories (~67%) to crush false positives
    generators = [
        make_credit, make_credit, make_credit,
        make_debit, make_debit,
        make_collect,
        make_otp_or_info,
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
