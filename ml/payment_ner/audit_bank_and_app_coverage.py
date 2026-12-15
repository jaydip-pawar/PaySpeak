#!/usr/bin/env python3
"""Count exact training & held-out OOD sample coverage per Indian Bank, Card/BNPL issuer, and UPI/Super-App."""
from __future__ import annotations

import json
import re
from collections import Counter
from pathlib import Path

DATA_DIR = Path(__file__).resolve().parent / "data"

BANKS: dict[str, str] = {
    # PSU Banks (12/12 scheduled PSBs)
    "SBI (State Bank of India)": r"\b(?:sbi|state\s+bank\s+of\s+india|sbipsg|cbssbi|sbyono|sbicard|sbicrd)\b",
    "HDFC Bank": r"\b(?:hdfc|hdfcbk|hdfcbn)\b",
    "ICICI Bank": r"\b(?:icici|icicib)\b",
    "Axis Bank": r"\b(?:axis\s*bank|axisbk|\baxis\b)\b",
    "Kotak Mahindra Bank / 811": r"\b(?:kotak|kotakb|811)\b",
    "Punjab National Bank (PNB)": r"\b(?:pnb|punjab\s+national|pnbsms)\b",
    "Bank of Baroda (BOB / BOBCARD)": r"\b(?:bank\s+of\s+baroda|\bbob\b|bobcard|bobtxn|bobcrd)\b",
    "Canara Bank": r"\b(?:canara|canbnk)\b",
    "Union Bank of India": r"\b(?:union\s+bank|uboi|unionb)\b",
    "Bank of India (BOI)": r"\b(?:bank\s+of\s+india|\bboi\b|boiind)\b",
    "Indian Bank": r"\b(?:indian\s+bank|indbnk)\b",
    "Indian Overseas Bank (IOB)": r"\b(?:indian\s+overseas|\biob\b|iobchn)\b",
    "Central Bank of India (CBI)": r"\b(?:central\s+bank|\bcbi\b|centbk)\b",
    "UCO Bank": r"\b(?:uco\s*bank|ucobnk)\b",
    "Bank of Maharashtra (BOM)": r"\b(?:bank\s+of\s+maharashtra|mahabk|mahabank)\b",
    "Punjab & Sind Bank (PSB)": r"\b(?:punjab\s*(?:&|and)\s*sind|\bpsb\b|psbind)\b",
    # Private Sector Banks
    "IDFC FIRST Bank": r"\b(?:idfc|idfc\s*first)\b",
    "IndusInd Bank": r"\b(?:indusind|indusb)\b",
    "Yes Bank": r"\b(?:yes\s*bank|yesbnk)\b",
    "Federal Bank": r"\b(?:federal\s*bank|fedbnk|fedscp)\b",
    "RBL Bank": r"\b(?:rbl\s*bank|rblbnk|rblccc)\b",
    "IDBI Bank": r"\b(?:idbi|idbibk)\b",
    "Bandhan Bank": r"\b(?:bandhan|bandhn)\b",
    "South Indian Bank (SIB)": r"\b(?:south\s+indian\s+bank|\bsib\b|sibsms)\b",
    "Karur Vysya Bank (KVB)": r"\b(?:karur\s+vysya|\bkvb\b|kvbnk)\b",
    "City Union Bank (CUB)": r"\b(?:city\s+union|\bcub\b|cubank)\b",
    "Karnataka Bank": r"\b(?:karnataka\s+bank|kblbnk)\b",
    "DCB Bank": r"\b(?:dcb\s*bank|dcbbnk)\b",
    "Tamilnad Mercantile Bank (TMB)": r"\b(?:tamilnad\s+mercantile|\btmb\b|tmbbnk)\b",
    "CSB Bank": r"\b(?:csb\s*bank|csbbnk)\b",
    "J&K Bank": r"\b(?:j\s*&\s*k\s*bank|jkbank|jammu\s+and\s+kashmir)\b",
    "Dhanlaxmi Bank": r"\b(?:dhanlaxmi|dlxbank)\b",
    # Small Finance & Payments Banks
    "AU Small Finance Bank": r"\b(?:au\s*(?:small\s+finance\s+)?bank|aubank|aubln)\b",
    "Equitas Small Finance Bank": r"\b(?:equitas)\b",
    "Ujjivan Small Finance Bank": r"\b(?:ujjivan)\b",
    "Jana Small Finance Bank": r"\b(?:jana\s*(?:small\s+finance\s+)?bank|janasfb)\b",
    "Suryoday / Utkarsh / ESAF / Unity / Shivalik SFB": r"\b(?:suryoday|utkarsh|esaf|unity\s*sfb|shivalik|fincare|capital\s+sfb)\b",
    "India Post Payments Bank (IPPB / POSB)": r"\b(?:ippb|posb|india\s+post\s+payments)\b",
    "Airtel Payments Bank": r"\b(?:airtel\s+payments?\s+bank|airbnk)\b",
    "Jio Payments Bank": r"\b(?:jio\s+payments?\s+bank|jiopay)\b",
    "Fino / NSDL / Paytm Payments Bank": r"\b(?:fino\s+payments|nsdl\s+payments|paytm\s+payments\s+bank)\b",
    # Co-op & Regional Rural Banks
    "Co-op & Gramin Banks (Saraswat/Cosmos/GS Mahanagar/TJSB/MGB)": r"\b(?:saraswat|cosmos|mahanagar|gsmcbl|tjsb|gramin|grameen|sahakari|co-?op)\b",
    # Foreign Banks & Card / BNPL Issuers
    "American Express (Amex)": r"\b(?:amex|american\s+express)\b",
    "HSBC India": r"\b(?:hsbc)\b",
    "Standard Chartered (SCB)": r"\b(?:standard\s+chartered|\bscb\b)\b",
    "DBS Bank India": r"\b(?:dbs\s*bank|\bdbs\b)\b",
    "Citibank": r"\b(?:citibank|\bciti\b)\b",
    "OneCard / SBM Bank": r"\b(?:onecard|sbm\s+one|sbm\s+bank|1crd\.in)\b",
    "Slice / Jupiter / Fi / Scapia": r"\b(?:slice|jupiter|fi\s*money|scapia)\b",
    "Bajaj Finserv / Simpl / LazyPay / Pluxee": r"\b(?:bajaj\s+finserv|simpl|lazypay|pluxee|sodexo)\b",
}

UPI_APPS: dict[str, str] = {
    "PhonePe / PhonePe Business": r"\b(?:phonepe)\b",
    "Google Pay (GPay) / GPay Business": r"\b(?:google\s*pay|gpay)\b",
    "Paytm / Paytm for Business": r"\b(?:paytm)\b",
    "BHIM UPI": r"\b(?:bhim)\b",
    "Amazon Pay": r"\b(?:amazon\s*pay)\b",
    "BharatPe": r"\b(?:bharatpe)\b",
    "CRED": r"\b(?:cred)\b",
    "WhatsApp Pay": r"\b(?:whatsapp)\b",
    "MobiKwik": r"\b(?:mobikwik)\b",
    "super.money": r"(?i)\bsuper\.?money\b|money\.super\.payments",
    "Navi": r"\b(?:navi)\b",
    "FamPay / FamX": r"\b(?:fampay|famapp|famx)\b",
    "Slice UPI": r"\b(?:slice)\b",
    "Jupiter": r"\b(?:jupiter)\b",
    "Fi Money": r"\b(?:fi\s*money)\b",
    "Freecharge": r"\b(?:freecharge)\b",
    "PayZapp": r"\b(?:payzapp)\b",
    "Airtel Thanks": r"\b(?:airtel\s+thanks)\b",
    "MyJio / JioFinance / JioPay": r"\b(?:myjio|jiofinance|jiopay)\b",
    "Groww": r"\b(?:groww)\b",
    "Tata Neu": r"\b(?:tata\s*neu|neucoins)\b",
    "Flipkart / SuperCoins": r"\b(?:flipkart|supercoins)\b",
    "Pop / CheQ / Kiwi / INDmoney / Khatabook / Moneyview": r"\b(?:cheq|indmoney|khatabook|moneyview|kiwi|\bpop\b)\b",
}

bank_res = {k: re.compile(v, re.I) for k, v in BANKS.items()}
app_res = {k: re.compile(v, re.I) for k, v in UPI_APPS.items()}

bank_pos, bank_neg = Counter(), Counter()
app_pos, app_neg = Counter(), Counter()

for ln in (DATA_DIR / "train.jsonl").open(encoding="utf-8"):
    r = json.loads(ln)
    txt = r["text"]
    is_pos = r["intent"] in (0, 1)
    for name, rx in bank_res.items():
        if rx.search(txt):
            (bank_pos if is_pos else bank_neg)[name] += 1
    for name, rx in app_res.items():
        if rx.search(txt):
            (app_pos if is_pos else app_neg)[name] += 1

print("=== BANK & CARD ISSUER TRAINING COVERAGE (270k v11 train.jsonl) ===")
for name in BANKS:
    p, n = bank_pos[name], bank_neg[name]
    print(f"  {name:56s} | txn={p:6d} | neg={n:6d} | total={p+n:6d}")

print("\n=== UPI & SUPER-APP NOTIFICATION TRAINING COVERAGE (270k v11 train.jsonl) ===")
for name in UPI_APPS:
    p, n = app_pos[name], app_neg[name]
    print(f"  {name:56s} | txn={p:6d} | neg={n:6d} | total={p+n:6d}")
