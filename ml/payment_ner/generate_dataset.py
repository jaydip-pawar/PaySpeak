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
import re
from pathlib import Path

DEVA_NAMES = [
    "राहुल", "अमित", "प्रिया", "रोहित", "दीपक", "पूजा", "रमेश", "सुरेश", "विजय", "किरण",
    "संजय", "नेहा", "अजय", "सचिन", "महेश", "अनिल", "सुनील", "विकास", "गणेश", "जयदीप",
]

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
    # Major Consumer & Merchant TPAPs (58+ NPCI-approved UPI apps)
    "PhonePe", "PhonePe Business", "Google Pay", "Google Pay for Business", "GPay",
    "Paytm", "Paytm for Business", "BharatPe", "postPe", "BHIM", "Amazon Pay", "CRED",
    "MobiKwik", "Super Money", "super.money", "Jupiter", "Fi Money", "Slice",
    "Navi", "Navi UPI", "FamPay", "FamApp", "Freecharge", "Airtel Thanks", "Airtel Merchant",
    "JioPay", "JioFinance", "MyJio", "Tata Neu", "Flipkart UPI", "Kiwi", "PayZapp",
    "POP UPI", "POPclub", "Bajaj Pay", "Bajaj Finserv", "Samsung Wallet", "Samsung Pay",
    "Groww", "Groww Pay", "Shriram One", "MoneyView", "Kredit.pe", "Freo Pay", "Freo",
    "SalarySe", "Curie Money", "ZET", "Scapia", "Snapmint", "Lxme", "OmniCard", "CTRLPay",
    "DigiKhata", "TimePay", "INDmoney", "OneCard", "Niyo Global", "Hero FinCorp", "CheQ",
    "Rio", "Khatabook", "WhatsApp", "WhatsApp Business", "Zomato", "Swiggy", "MakeMyTrip",
    "Goibibo", "Truecaller Pay", "Razorpay POS", "Tide", "Fave",
    # Bank-specific UPI / Mobile Apps (35+ PPIs & Bank PSP apps)
    "YONO SBI", "BHIM SBI Pay", "SmartHub Vyapar", "iMobile Pay", "Pockets", "Eazypay",
    "InstaBIZ", "Axis Mobile", "BHIM Axis Pay", "Kotak 811", "PNB ONE", "BHIM PNB",
    "bob World", "BHIM Baroda Pay", "Canara ai1", "Union Vyom", "BOI Omni Neo", "IndOASIS",
    "IOB Mobile", "Cent Mobile", "MahaMobile Plus", "UCO mBanking", "PSB UnIC",
    "IDBI Go Mobile+", "IDFC FIRST", "INDIE", "IndusMobile", "IRIS by YES Bank", "FedMobile",
    "RBL MoBank", "mBandhan", "SIB Mirror+", "KBL Mobile", "KVB DLite", "CUB Mobile",
    "AU 0101", "Equitas Mobile", "Hello Ujjivan", "ESAF Joy", "IPPB Mobile", "DakPay",
    "FinoPay", "NSDL Jiffy", "digibank by DBS",
]

BANKS = [
    # 1. All 12 Public Sector Banks
    "State Bank of India", "SBI", "Punjab National Bank", "PNB", "Bank of Baroda", "BOB",
    "Canara Bank", "Union Bank of India", "Union Bank", "Bank of India", "BOI",
    "Indian Bank", "Central Bank of India", "Indian Overseas Bank", "IOB", "UCO Bank",
    "Bank of Maharashtra", "MAHABK", "Punjab & Sind Bank", "PSB",
    # 2. All 21 Domestic Private Sector Banks
    "HDFC Bank", "ICICI Bank", "Axis Bank", "Kotak Mahindra Bank", "Kotak Bank", "Kotak",
    "IndusInd Bank", "YES Bank", "IDFC FIRST Bank", "IDBI Bank", "Federal Bank",
    "RBL Bank", "Bandhan Bank", "South Indian Bank", "Karnataka Bank", "Karur Vysya Bank",
    "KVB", "City Union Bank", "CUB", "CSB Bank", "DCB Bank", "Tamilnad Mercantile Bank",
    "TMB", "Dhanlaxmi Bank", "Jammu & Kashmir Bank", "JK Bank", "Nainital Bank",
    # 3. All 11 Small Finance Banks (2025/2026)
    "AU Small Finance Bank", "AU Bank", "Equitas Small Finance Bank", "Ujjivan Small Finance Bank",
    "Jana Small Finance Bank", "ESAF Small Finance Bank", "Utkarsh Small Finance Bank",
    "Suryoday Small Finance Bank", "Unity Small Finance Bank", "Capital Small Finance Bank",
    "Shivalik Small Finance Bank", "slice Small Finance Bank",
    # 4. All 6 Payments Banks
    "Airtel Payments Bank", "India Post Payments Bank", "IPPB", "POSB", "Fino Payments Bank",
    "Jio Payments Bank", "NSDL Payments Bank", "Paytm Payments Bank",
    # 5. All 28 Consolidated Regional Rural Banks (Post-May 2025 One State One RRB)
    "Andhra Pradesh Grameena Bank", "Arunachal Pradesh Rural Bank", "Assam Gramin Bank",
    "Bihar Gramin Bank", "Chhattisgarh Gramin Bank", "Gujarat Gramin Bank",
    "Sarva Haryana Gramin Bank", "Himachal Pradesh Gramin Bank", "Jammu and Kashmir Grameen Bank",
    "Jharkhand Rajya Gramin Bank", "Karnataka Grameena Bank", "Kerala Gramin Bank",
    "Madhya Pradesh Gramin Bank", "Maharashtra Gramin Bank", "Manipur Rural Bank",
    "Meghalaya Rural Bank", "Mizoram Rural Bank", "Nagaland Rural Bank", "Odisha Grameen Bank",
    "Puducherry Grama Bank", "Punjab Gramin Bank", "Rajasthan Gramin Bank",
    "Tamil Nadu Grama Bank", "Telangana Grameena Bank", "Tripura Gramin Bank",
    "Uttar Pradesh Gramin Bank", "Uttarakhand Gramin Bank", "West Bengal Gramin Bank",
    # 6. Both RBI Local Area Banks (LABs)
    "Coastal Local Area Bank", "Krishna Bhima Samruddhi Local Area Bank",
    # 7. All 44 Scheduled Foreign Banks Operating in India
    "DBS Bank India", "DBS Bank", "SBM Bank India", "Standard Chartered Bank", "HSBC India",
    "HSBC Bank", "Citibank India", "Deutsche Bank", "American Express", "Barclays Bank",
    "Bank of America", "J.P. Morgan Chase Bank", "BNP Paribas", "Doha Bank", "Shinhan Bank",
    "AB Bank", "ANZ Bank", "Bank of Bahrain and Kuwait", "Bank of Ceylon", "Bank of China",
    "Bank of Nova Scotia", "Credit Agricole CIB", "CTBC Bank", "Emirates NBD Bank",
    "First Abu Dhabi Bank", "FirstRand Bank", "ICBC Bank", "Industrial Bank of Korea",
    "VTB Bank", "KEB Hana Bank", "Kookmin Bank", "Krung Thai Bank", "Mashreq Bank",
    "Mizuho Bank", "MUFG Bank", "NatWest Markets", "NongHyup Bank", "Maybank India",
    "Qatar National Bank", "Sberbank India", "Societe Generale", "Sonali Bank",
    "SMBC Bank", "UBS India", "UOB Bank", "Woori Bank",
    # 8. Top Scheduled & Multi-State Urban Co-operative Banks (UCBs)
    "Saraswat Bank", "SVC Co-operative Bank", "Cosmos Bank", "TJSB Sahakari Bank",
    "Janata Sahakari Bank", "Kalupur Commercial Co-op Bank", "Abhyudaya Co-op Bank",
    "Bharat Co-operative Bank", "Rajkot Nagarik Sahakari Bank", "Mehsana Urban Co-op Bank",
    "GP Parsik Sahakari Bank", "Apna Sahakari Bank", "Nutan Nagarik Sahakari Bank",
    "Ahmedabad Mercantile Co-op Bank", "Bassein Catholic Co-op Bank", "NKGSB Co-op Bank",
    "Surat Peoples Co-op Bank", "AP Mahesh Co-op Bank", "Kerala Bank",
    "GS Mahanagar Bank", "GS Mahanagar Co-op Bank", "Mahanagar Bank",
    "Kalyan Janata Sahakari Bank", "Dombivli Nagari Sahakari Bank", "Thane Bharat Sahakari Bank",
    "Janseva Sahakari Bank", "Shamrao Vithal Co-op Bank", "Karad Urban Co-op Bank",
    "Sangli Urban Co-op Bank", "Solapur Janata Sahakari Bank", "Jalgaon Janata Sahakari Bank",
    "Citizencredit Co-op Bank", "Zoroastrian Co-op Bank", "Greater Bombay Co-op Bank",
]

# Procedural unseen-bank generator covering all 731 UPI-live district/co-operative/gramin/nagrik banks
_BANK_DISTRICTS = [
    "Nashik", "Pune", "Satara", "Kolhapur", "Solapur", "Nagpur", "Thane", "Surat", "Baroda",
    "Rajkot", "Jaipur", "Indore", "Bhopal", "Lucknow", "Kanpur", "Patna", "Ranchi", "Coimbatore",
    "Madurai", "Mysuru", "Mangalore", "Kochi", "Thrissur", "Warangal", "Guntur", "Vijayawada",
    "Ludhiana", "Amritsar", "Jalandhar", "Shimla", "Dehradun", "Bhubaneswar", "Cuttack", "Guwahati",
    "Siliguri", "Kutch", "Malwa", "Vidarbha", "Konkan", "Marathwada", "Saurashtra", "Bundelkhand",
]
_BANK_SUFFIXES = [
    "District Central Co-op Bank", "Urban Co-operative Bank", "Sahakari Bank",
    "Nagrik Sahakari Bank", "Peoples Co-op Bank", "Mercantile Co-op Bank",
    "Mahila Sahakari Bank", "Gramin Bank", "State Co-op Bank", "DCC Bank",
]

INTERNET_GATEWAYS = [
    "Razorpay", "Cashfree", "PayU", "PayUMoney", "CCAvenue", "BillDesk",
    "Instamojo", "Juspay", "Easebuzz", "Stripe", "PayPal", "BharatQR",
]


def _rand_bank(rng: random.Random) -> str:
    if rng.random() < 0.78:
        return rng.choice(BANKS)
    return f"{rng.choice(_BANK_DISTRICTS)} {rng.choice(_BANK_SUFFIXES)}"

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
    " Never share PIN/OTP",
    " Do not share your OTP with anyone.",
    " Bank never asks for OTP.",
    " Never share OTP, PIN or CVV.",
    " If not u? call 1800111109.",
    " Not You? Call 18002586161/SMS BLOCK UPI to 7308080808.",
    " Not You? Call 1800220400/SMS BLOCKUPI to 9223008333 Never share PIN/OTP",
    " Not You? Call 02226535353/SMS BLOCKUPI to 9223008333 Never share PIN/OTP",
    " Not u?Fwd this SMS to 9264092640 to block UPI.Download PNB ONE",
    " If not done by u, fwd this SMS to 9223008333/Call 1800111109 or +919449112211 to block UPI",
    " Not you? SMS BLOCKUPI Cust ID to 919951860002",
    " If not done by you, report at https://hdfc.bank.in/block",
    " Report unauthorized txn: https://sbi.bank.in/report",
    " Not you? Call 18002662/SMS BLOCK to 9215676766.",
    " Call 18002662 for dispute. SMS BLOCK 4331 to 9215676766.",
    " Not you, https://kotak.com/KBANKT/Fraud",
    " If not done, SMS BLOCKUPI to 9901771222",
    " Call 18001031906, if not done by you.",
    " Call 180010888 to report unauthorized txn",
    " Not you? Call 18004251199",
    " Dispute? Visit https://icici.bank.in/dispute",
    " To report fraud visit https://hdfcbk.io/block",
]

# Real merchant app instant-settlement / running-total footers attached to INDIVIDUAL credits!
MERCHANT_INDIVIDUAL_FOOTERS = [
    " Instant settlement completed.",
    " Instant settlement to HDFC Bank.",
    " Instant settlement to your bank account.",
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


_AMT_CURR_PRE_RE = re.compile(r"(?i)(?:₹|rs\.?|inr\.?|रु\.?)\s*$")
_AMT_BAL_PRE_RE = re.compile(
    r"(?i)(?:avl\.?\s*bal(?:ance)?|avbl\.?\s*bal(?:ance)?|avail(?:able)?\.?\s*bal(?:ance)?|"
    r"clear\s*bal(?:ance)?|closing\s*bal(?:ance)?|updated\s*bal(?:ance)?|total\s*bal(?:ance)?|"
    r"\bbal(?:ance)?|avl\.?\s*l(?:i?m(?:i?t)?)|credit\s*limit)\s*(?:is|of)?\s*[:=\-]?\s*(?:rs\.?|inr\.?|₹)?\s*$"
)
_AMT_ACCT_PRE_RE = re.compile(r"(?i)(?:[xX*]{1,6}|a/c\s*(?:no\.?\s*)?|card\s*(?:no\.?\s*)?|ending\s*)\s*$")


def _span_of(text: str, sub: str, label: str, start_from: int = 0) -> dict | None:
    if not sub:
        return None
    start_from = max(0, start_from)
    if label == "AMOUNT":
        # Boundary-safe match so "1" or "25" NEVER matches inside "AU 0101", "Kotak 811", or "X8221"!
        pat = re.compile(r"(?<![0-9\u0966-\u096F,])" + re.escape(sub) + r"(?![0-9\u0966-\u096F.,])")
        candidates: list[tuple[int, int, int]] = []
        for m in pat.finditer(text, start_from):
            s, e = m.start(), m.end()
            if s >= 2 and text[s - 1] == "." and (text[s - 2].isdigit() or "\u0966" <= text[s - 2] <= "\u096F"):
                continue
            if s > 0 and text[s - 1].isalpha():
                pre4 = text[max(0, s - 4) : s].lower()
                if not (pre4.endswith("rs") or pre4.endswith("inr")):
                    continue
            prefix = text[max(0, s - 36) : s]
            if _AMT_ACCT_PRE_RE.search(prefix) or _AMT_BAL_PRE_RE.search(prefix):
                continue
            prio = 2 if _AMT_CURR_PRE_RE.search(prefix) else 1
            candidates.append((prio, -s, s))
        if not candidates:
            return None
        candidates.sort(reverse=True)
        idx = candidates[0][2]
        return {"start": idx, "end": idx + len(sub), "label": label}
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
    bank = _rand_bank(rng)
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
            f"Payment update\n{curr}{amt} credited to your account from {sender}",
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

    # v8 Internet Payment Gateways (Instamojo, Cashfree Payouts, Razorpay, BharatQR, PayPal) & AEPS/NACH/Card Refunds
    if rng.random() < 0.14 and t >= 31:
        gw = rng.choice(["Instamojo", "Cashfree", "Razorpay", "Easebuzz", "PayPal"])
        gmode = rng.randint(0, 8)
        if gmode == 0:
            text = f"You received {amt_tok} from {sender} on {gw}. Payment ID: pay_{utr[:10]}"
            spans = [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, sender, "SENDER", text.find("from ")), _span_of(text, gw, "APP")]
        elif gmode == 1:
            text = f"{amt_tok} credited to {bank} A/c {acct} via Cashfree Payouts Ref {utr}. {bal_lbl} {curr}{bal}"
            spans = [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR")]
        elif gmode == 2:
            text = f"BharatQR: {amt_tok} credited to {bank} A/c {acct} from {sender}. RRN: {utr}. {bal_lbl} {curr}{bal}"
            spans = [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, sender, "SENDER", text.find("from ")), _span_of(text, utr, "UTR")]
        elif gmode == 3:
            text = f"NACH Credit of {amt_tok} to your {bank} A/c {acct} on {dt}. UMRN: {utr}. {bal_lbl} {curr}{bal}"
            spans = [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR")]
        elif gmode == 4:
            text = f"{bank} A/c {acct} credited by {amt_tok} on {dt} via AEPS-MicroATM Ref {utr}. {bal_lbl} {curr}{bal}"
            spans = [_span_of(text, amt_sub, "AMOUNT", text.find("credited")), _span_of(text, utr, "UTR")]
        elif gmode == 5:
            text = f"{rng.choice(MERCHANTS)} refund of {amt_tok} credited to {bank} Card {acct} on {dt}."
            spans = [_span_of(text, amt_sub, "AMOUNT")]
        elif gmode == 6:
            text = f"{amt_tok} has been refunded to your {bank} Card {acct} by {rng.choice(MERCHANTS)}."
            spans = [_span_of(text, amt_sub, "AMOUNT")]
        elif gmode == 7:
            text = f"Your refund of {amt_tok} for order at {rng.choice(MERCHANTS)} is processed to {bank} Card {acct}."
            spans = [_span_of(text, amt_sub, "AMOUNT")]
        else:
            text = f"Razorpay: Payment of {amt_tok} received from {sender} for Order #{utr[:8]}."
            spans = [_span_of(text, "Razorpay", "APP"), _span_of(text, amt_sub, "AMOUNT"), _span_of(text, sender, "SENDER", text.find("from "))]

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
    """Comprehensive v9 Indian bank SMS + UPI notification DEBIT generator (85+ real templates across
    ALL 124+ RBI commercial banks, 28 RRBs, 11 SFBs, 6 Payments Banks, 50+ Urban/District Co-op Banks,
    80+ UPI/Bank apps, cards, ATM, IMPS/NEFT/RTGS, AutoPay/SI, BBPS, NACH, Fastag & all 7 Indic languages)."""
    small_bias = rng.random() < 0.25
    amt = _rand_amount(rng, small_bias=small_bias)
    bal = _rand_balance(rng)
    rcpt = rng.choice(MERCHANTS) if rng.random() < 0.50 else _rand_name(rng)
    vpa = _rand_vpa(rng, rcpt)
    app = rng.choice(UPI_APPS)
    bank = _rand_bank(rng)
    utr = _rand_utr(rng)
    dt = rng.choice(DATES)
    tm = rng.choice(TIMES)
    acct = f"{rng.choice(['XX', 'X', '*', '**', 'XXXX', 'XXXXXX', 'XXXXXXXX'])}{rng.randint(1000, 9999)}"
    acct2 = f"{rng.choice(['XX', '**', 'XXXXXXXX'])}{rng.randint(1000, 9999)}"
    curr = rng.choice(["₹", "₹ ", "Rs.", "Rs. ", "Rs ", "Rs:", "INR ", "INR.", "INR:"])
    bal_lbl = rng.choice([
        "AvlBal", "Avl Bal", "Avl Bal:", "Avl bal:", "Avl Bal-", "Avbl bal", "Avail.bal",
        "Available Balance:", "Clear Bal is", "New Bal :", "Total Bal:", "Bal", "Bal:", "Balance:",
        "Avl Lmt:", "Avl Limit:",
    ])
    dot_sep = rng.choice([".", ". ", " ", "\n"])
    amt_tok, amt_sub = _format_amt(rng, amt, curr)
    helpline = rng.choice(["1800220400", "1800111109", "18002586161", "02226535353", "18002662", "180010888", "18004251199"])
    block_num = rng.choice(["9223008333", "9264092640", "7308080808", "9215676766", "919951860002", "9901771222"])

    t = rng.randint(0, 84)
    spans: list[dict | None] = []
    allow_rbi_footer = False

    # === 1. PNB REAL DEBIT FORMATS (0..5) ===
    if t in (0, 1):
        text = f"A/c {acct} debited for {amt_tok} on {dt} {tm} to {rcpt} thru UPI{dot_sep}{bal_lbl} {curr}{bal}(UPI:{utr}).-PNB"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find(" to ")), _span_of(text, utr, "UTR", text.find("UPI:"))]
        allow_rbi_footer = True
    elif t == 2:
        text = f"A/c {acct} debited {amt_tok} Dt {dt} {tm} thru UPI:{utr}.Bal {curr}{bal} Not u?Fwd this SMS to {block_num} to block UPI.Download PNB ONE-PNB"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, utr, "UTR", text.find("UPI:"))]
    elif t == 3:
        text = f"Ac {acct} Debited for Rs:{amt} on {dt} {tm} by UPI ref no {utr}.Avl Bal Rs:{bal}.-PNB"
        spans += [_span_of(text, amt, "AMOUNT", text.find("Debited")), _span_of(text, utr, "UTR")]
    elif t == 4:
        text = f"Your a/c no. {acct} is debited for {amt_tok} on {dt} and credited to a/c no. {acct2} (UPI Ref no {utr}) -PNB"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, utr, "UTR")]
        allow_rbi_footer = True
    elif t == 5:
        text = f"Your a/c no. {acct} is debited for {amt_tok} on {dt} and a/c linked to virtual address {vpa} credited (UPI Ref no {utr}).-{bank}"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]

    # === 2. SBI REAL DEBIT FORMATS (6..11) ===
    elif t in (6, 7):
        text = f"Dear UPI user A/C {acct} debited by {amt} on date {dt} trf to {rcpt} Refno {utr}. If not u? call 1800111109. -SBI"
        spans += [_span_of(text, amt, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find("trf to")), _span_of(text, utr, "UTR")]
    elif t in (8, 9):
        # SBI live hyphen-glued `A/c X4331-debited by Rs1.0` format!
        rs_glue = rng.choice([f"Rs{amt}", f"Rs.{amt}", f"Rs {amt}", f"INR {amt}"])
        text = f"Dear SBI User, your A/c {acct}-debited by {rs_glue} on {dt} transfer to {rcpt} Ref No {utr} If not done by u, fwd this SMS to {block_num}/Call 1800111109 or +919449112211 to block UPI -SBI"
        spans += [_span_of(text, amt, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find("transfer to")), _span_of(text, utr, "UTR")]
    elif t == 10:
        text = f"Dear Customer, Your A/C {acct} has a debit by transfer of {amt_tok} on {dt} {rng.choice(['ATM WDL', 'IMPS', 'NEFT', 'UPI'])}. Avl Bal Rs {bal}.-SBI"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find(" of "))]
    elif t == 11:
        text = f"Rs. {amt} has been debited from A/c {acct} on {dt} to VPA {vpa} (UPI Ref {utr}). Avl Bal Rs.{bal}. -SBI"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, vpa, "SENDER", text.find("VPA")), _span_of(text, utr, "UTR")]

    # === 3. GS MAHANAGAR / CO-OP / HDFC / KOTAK "Sent Rs.X from A/c" REAL FORMATS (12..19) ===
    elif t in (12, 13, 14):
        # Exact real GS Mahanagar Bank & Co-op / Commercial Bank single-line "Sent Rs.X from A/c ... Never share PIN/OTP -Bank" format!
        coop_bank = rng.choice(["GS Mahanagar Bank", "GS Mahanagar Co-op Bank", bank, "Saraswat Bank", "Cosmos Bank", "TJSB Bank", "SVC Bank"])
        text = f"Sent {amt_tok} from A/c {acct} to {vpa} on {dt} {tm} {bal_lbl} {curr}{bal} Ref {utr} Not You? Call {helpline}/SMS BLOCKUPI to {block_num} Never share PIN/OTP -{coop_bank}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, vpa, "SENDER", text.find(" to ")), _span_of(text, utr, "UTR", text.find("Ref "))]
    elif t in (15, 16):
        sep = rng.choice(["\n", " "])
        hdr = rng.choice(["Sent", "Amt Sent", "Paid"])
        text = f"{hdr} {amt_tok}{sep}From {bank} A/C {acct}{sep}To {rcpt}{sep}On {dt}{sep}Ref {utr}{sep}Not You? Call {helpline}/SMS BLOCK UPI to {block_num}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("To ")), _span_of(text, utr, "UTR")]
    elif t in (17, 18):
        # Exact HDFC Bank "Rs.X has been debited from account **1234 to VPA ... Your UPI transaction reference number is ..." format!
        text = f"{amt_tok} has been debited from account {acct} to VPA {vpa} on {dt}. Your UPI transaction reference number is {utr}. -{bank}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, vpa, "SENDER", text.find("VPA")), _span_of(text, utr, "UTR")]
        allow_rbi_footer = True
    elif t == 19:
        text = f"Sent {amt_tok} from Kotak Bank AC {acct} to {vpa} on {dt}.UPI Ref {utr}. Not you, https://kotak.com/KBANKT/Fraud"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, vpa, "SENDER", text.find(" to ")), _span_of(text, utr, "UTR")]

    # === 4. ICICI / AXIS / BOB / CANARA / UNION / BOI REAL DEBIT FORMATS (20..31) ===
    elif t == 20:
        text = f"ICICI Bank Acct {acct} debited for {amt_tok} on {dt}; {rcpt} credited. UPI:{utr}. Call 18002662 for dispute. SMS BLOCK {acct[-4:]} to 9215676766."
        spans += [_span_of(text, "ICICI Bank", "APP"), _span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find("; ")), _span_of(text, utr, "UTR")]
    elif t == 21:
        text = f"Dear Customer, Acct {acct} is debited with {amt_tok} on {dt} from {bank} towards UPI/{utr}. {bal_lbl} {curr}{bal}."
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, utr, "UTR")]
    elif t == 22:
        text = f"Dear Customer, Acct {acct} is debited with {amt_tok} on {dt} and VPA {vpa} is credited. UPI:{utr}. -{bank}"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
    elif t in (23, 24):
        upi_dir = rng.choice(["P2P", "P2M", "P2A"])
        text = f"INR {amt} debited from A/c no. {acct} on {dt} {tm}. UPI/{upi_dir}/{utr}/{rcpt}. Avl Bal- INR {bal}. Not you? SMS BLOCKUPI Cust ID to 919951860002 -Axis Bank"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, utr, "UTR"), _span_of(text, rcpt, "SENDER", text.find(utr))]
    elif t == 25:
        text = f"INR {amt} debited from A/c no. {acct} on {dt}. Info- UPI/P2M/{utr}/{rcpt}. Avl Bal- INR {bal} -Axis Bank"
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, utr, "UTR"), _span_of(text, rcpt, "SENDER", text.find(utr))]
    elif t == 26:
        text = f"{amt_tok} Dr. from A/C {acct} and Cr. to {vpa}. Ref:{utr}. AvlBal:Rs{bal}({dt} {tm})-BOB"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, vpa, "SENDER", text.find("Cr. to")), _span_of(text, utr, "UTR")]
    elif t == 27:
        text = f"Dear Customer, Your A/c {acct} has been debited with {amt_tok} on {dt} {tm} towards UPI/DR/{utr}/{rcpt}. Clear Bal is INR {bal} -BOB"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, utr, "UTR"), _span_of(text, rcpt, "SENDER", text.find(utr))]
    elif t == 28:
        text = f"BOB A/C {acct} debited by {amt} on {dt} via UPI/{vpa}. Ref No: {utr}. Bal: INR {bal}."
        spans += [_span_of(text, amt, "AMOUNT", text.find("debited")), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 29:
        text = rng.choice([
            f"An amount of {amt_tok} has been DEBITED to your account {acct} on {dt}. Total Avail.bal INR {bal}.- Canara Bank",
            f"Rs.{amt} paid thru A/C {acct} on {dt} to {rcpt}, UPI Ref {utr}. If not done, SMS BLOCKUPI to 9901771222 -Canara Bank",
        ])
        spans += [_span_of(text, amt_sub if amt_tok in text else amt, "AMOUNT")]
        if utr in text:
            spans.append(_span_of(text, utr, "UTR"))
    elif t == 30:
        text = f"A/c {acct} Debited for Rs:{amt} on {dt} {tm} by Mob Bk ref no {utr} Avl Bal Rs:{bal} -Union Bank of India"
        spans += [_span_of(text, amt, "AMOUNT", text.find("Debited")), _span_of(text, utr, "UTR")]
    elif t == 31:
        text = f"{amt_tok} debited A/c{acct} and credited to VPA {vpa} via UPI Ref No {utr} on {dt}. Call 18001031906, if not done by you. -BOI"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]

    # === 5. ALL OTHER PSU / PRIVATE / SFB / PAYMENTS / RRB / FOREIGN BANKS (32..46) ===
    elif t == 32:
        text = f"Your A/c {acct} is debited by {amt_tok} on {dt} {tm}. New Bal :{curr}{bal}. Call 180010888 to report unauthorized txn -IDFC FIRST Bank"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited"))]
    elif t == 33:
        text = f"A/c {acct} debited by {amt_tok} towards UPI/{utr}/{rcpt} on {dt}. Avl Bal {curr}{bal} -IndusInd Bank"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, utr, "UTR"), _span_of(text, rcpt, "SENDER", text.find(utr))]
    elif t == 34:
        text = f"{amt_tok} debited from A/c {acct} on {dt} {tm} to VPA {vpa}(UPI Ref No {utr}).Not you? Call 18004251199 -Federal Bank"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 35:
        text = f"INR {amt} debited from YES BANK A/c {acct} on {dt} via UPI to {vpa}. Ref {utr}. Avl Bal INR {bal}."
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, vpa, "SENDER"), _span_of(text, utr, "UTR")]
    elif t == 36:
        text = f"A/c {acct} Dr by {amt_tok} on {dt} by UPI Ref {utr}. Bal {curr}{bal} -{rng.choice(['IOB', 'Indian Bank', 'UCO Bank', 'CBI', 'PSB', bank])}"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("Dr")), _span_of(text, utr, "UTR")]
    elif t == 37:
        text = f"Ac {acct} debited with {amt_tok} on {dt}. Bal Rs. {bal} CR - {rng.choice(['MAHABK', 'Bank of Maharashtra', 'UCO Bank', 'Central Bank of India', bank])}"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited"))]
    elif t == 38:
        text = f"Your {bank} A/c {acct} is debited for {amt_tok} on {dt} via UPI Ref {utr}. {bal_lbl} {curr}{bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, utr, "UTR")]
        allow_rbi_footer = True
    elif t == 39:
        text = f"Your {rng.choice(['IPPB', 'POSB', 'Airtel Payments Bank', 'Jio Payments Bank', 'Fino Payments Bank', 'NSDL Payments Bank', 'Paytm Payments Bank'])} A/c {acct} is debited with {amt_tok} on {dt} by UPI Ref {utr}. Avl Bal {curr}{bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, utr, "UTR")]
    elif t == 40:
        text = f"{amt_tok} debited from a/c {acct} and credited to {vpa}. UPI Ref {utr}."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, vpa, "SENDER", text.find("credited to")), _span_of(text, utr, "UTR")]
        allow_rbi_footer = True
    elif t == 41:
        text = f"Your VPA {vpa} linked to {bank} a/c {acct} is debited for {amt_tok} and credited to {rcpt} (UPI Ref {utr})."
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, rcpt, "SENDER", text.find("credited to")), _span_of(text, utr, "UTR")]
    elif t == 42:
        text = f"IMPS {amt_tok} sent from {bank} A/c {acct} on {dt} To {rcpt} Ref-{utr}. {bal_lbl} {curr}{bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("To ")), _span_of(text, utr, "UTR")]
    elif t == 43:
        text = f"NEFT txn of {amt_tok} debited from {bank} A/c {acct} on {dt} to {rcpt}. UTR: {utr}. {bal_lbl} {curr}{bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" to ")), _span_of(text, utr, "UTR")]
    elif t == 44:
        text = f"RTGS outward remittance of {amt_tok} debited from {bank} A/c {acct} on {dt} to {rcpt} UTR {utr}."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" to ")), _span_of(text, utr, "UTR")]
    elif t == 45:
        text = f"UPDATE: {amt_tok} debited from {bank} {acct} on {dt}. Info: {rcpt}. {bal_lbl} {curr}{bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("Info:"))]
    elif t == 46:
        text = f"{bank}:{amt_tok} debited from a/c {acct} on {dt} to a/c {acct2} (UPI Ref No. {utr})."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR")]

    # === 6. ALL UPI APP & WALLET DEBIT NOTIFICATIONS (47..60) ===
    elif t in (47, 48, 49, 50, 51, 52, 53, 54, 55):
        text = rng.choice([
            f"{app}: You paid {amt_tok} to {rcpt}",
            f"{app}\nYou paid {amt_tok} to {rcpt}",
            f"{app}\nPaid {amt_tok} to {rcpt}",
            f"{app}\nPayment Successful\nSuccessfully paid {amt_tok} to {rcpt}",
            f"{app}\nPayment of {amt_tok} to {rcpt} was successful",
            f"Payment of {amt_tok} to {rcpt} was successful",
            f"{app}\nPayment of {amt_tok} to {rcpt} is complete",
            f"{app}\nPaid {amt_tok} to {rcpt} successfully",
            f"{app}\n{amt_tok} sent to {rcpt} via {app} UPI",
            f"{app}\n{amt_tok} paid to {rcpt}",
            f"Money Sent\n{amt_tok} sent to {rcpt}",
            f"Payment Sent\n{amt_tok} sent to {rcpt}",
            f"Transaction Successful\n{amt_tok} paid to {rcpt}",
            f"Transaction successful: Paid {amt_tok} to {rcpt}",
            f"Paid {amt_tok} to {rcpt}\nDebited from {bank} A/c {acct}",
            f"Paid {amt_tok} to {rcpt}\nPayment was successful using {bank} {acct}",
            f"Paid {amt_tok}\nPaid {amt_tok} successfully to {rcpt} using {app} UPI",
            f"Payment Successful\nPaid {amt_tok} using {bank} A/c {acct} to {rcpt}",
            f"Paid {amt_tok} to {rcpt} on {app}",
            f"Paid {amt_tok} to {rcpt}",
            f"You have paid {amt_tok} to {rcpt} on {dt}",
            f"You sent {amt_tok} to {rcpt} via {app}",
            f"You sent {amt_tok} to {rcpt}",
            f"WhatsApp\nYou sent {amt_tok} to {rcpt}",
            f"WhatsApp Payments\nSent {amt_tok} to {rcpt}",
            f"{app}: Paid {amt_tok} to {vpa} via UPI. Avbl bal Rs.{bal}",
            f"Successfully paid {amt_tok} to {rcpt}. Tap to view details.",
            f"UPI Lite payment of {amt_tok} to {rcpt} successful. {app}",
        ])
        spans += [_span_of(text, amt_sub, "AMOUNT")]
        if rcpt in text:
            spans.append(_span_of(text, rcpt, "SENDER", text.find(rcpt)))
        elif vpa in text:
            spans.append(_span_of(text, vpa, "SENDER", text.find(vpa)))
        if app in text and app not in ("WhatsApp",):
            spans.append(_span_of(text, app, "APP"))
    elif t == 56:
        text = f"{amt_tok} debited from your {app} Wallet on {dt} {tm}\nBal: {curr}{bal}\nNot you? Report: https://hdfcbk.io/rep"
        spans += [_span_of(text, amt_sub, "AMOUNT")]
    elif t == 57:
        text = f"A/c {acct} Dr {amt_tok} on {dt} Info: BIL*ONL*{rcpt}. Bal Rs {bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("Dr")), _span_of(text, rcpt, "SENDER")]
    elif t == 58:
        text = f"{amt_tok} debited from {bank} Acc {acct} on {dt} VSI*{rcpt}. Bal Rs. {bal}."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER")]
    elif t == 59:
        text = f"Amt: {amt_tok} paid from {bank} A/c {acct} to {rcpt} on {dt}. {bal_lbl} {curr}{bal}."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" to "))]
    elif t == 60:
        text = f"Txn of {amt_tok} Dr from {bank} A/c {acct} on {dt} via POS/ECOM at {rcpt}. Ref: {utr}. {bal_lbl} {curr}{bal}."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" at ")), _span_of(text, utr, "UTR")]

    # === 7. CREDIT CARD / DEBIT CARD / ATM / POS / FASTAG DEBITS (61..70) ===
    elif t == 61:
        text = f"{amt_tok} spent on {bank} Card {acct} at {rcpt} on {dt}. Avl Lmt: {curr}{bal}."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" at "))]
        allow_rbi_footer = True
    elif t == 62:
        text = f"INR {amt} spent using {bank} Card {acct} on {dt} on {rcpt}. Avl Limit: INR {bal}."
        spans += [_span_of(text, amt, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(rcpt))]
        allow_rbi_footer = True
    elif t == 63:
        text = f"Spent Card no. {acct} INR {amt} {dt} {rcpt} Avl Lmt INR {bal}."
        spans += [_span_of(text, amt, "AMOUNT", text.find("INR")), _span_of(text, rcpt, "SENDER", text.find(dt))]
    elif t == 64:
        text = f"Avl Lmt INR {bal}. {amt_tok} spent on {bank} Card {acct} at {rcpt} on {dt}"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find(bal) + len(bal)), _span_of(text, rcpt, "SENDER", text.find(" at "))]
    elif t == 65:
        text = f"Thank you for using your {bank} {rng.choice(['Credit', 'Debit'])} Card ending {acct[-4:]} for {amt_tok} at {rcpt} on {dt}. Avl Lmt: {curr}{bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" at "))]
    elif t == 66:
        text = f"Withdrawn {amt_tok} From {bank} Card {acct} At ATM SECTOR 18 On {dt} Bal {curr}{bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT")]
    elif t == 67:
        text = f"Cash Withdrawal: {amt_tok} withdrawn from {bank} A/c {acct} on {dt} {tm} at ATM. {bal_lbl} {curr}{bal}."
        spans += [_span_of(text, amt_sub, "AMOUNT")]
    elif t == 68:
        text = f"Your {bank} Credit Card {acct} has been used for {amt_tok} at {rcpt} on {dt}. Avl Limit: INR {bal}"
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" at "))]
    elif t == 69:
        text = f"Dear Customer, your transaction of {amt_tok} on {bank} Credit Card {acct} at {rcpt} dated {dt} is successful."
        spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find(" at "))]
    elif t == 70:
        text = f"FASTag A/c {acct} debited by {amt_tok} at NHAI Toll Plaza on {dt} {tm}. Avl Bal {curr}{bal} -{bank}"
        spans += [_span_of(text, amt_sub, "AMOUNT", text.find("debited"))]

    # === 8. COMPLETED PAST-TENSE AUTOPAY / SI / EMI / BBPS / NACH / AEPS / GATEWAY DEBITS (71..77) ===
    elif t in (71, 72):
        mode = rng.randint(0, 4)
        if mode == 0:
            text = f"{amt_tok} debited from {bank} Savings Account {acct} on {dt} towards {rcpt} for UPI Mandate AutoPay Retrieval Ref No.{utr}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("towards")), _span_of(text, utr, "UTR")]
        elif mode == 1:
            text = f"We have successfully processed payment of {amt_tok} to Merchant {rcpt}, as per Standing Instruction on {dt}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("Merchant"))]
        elif mode == 2:
            text = f"EMI of {amt_tok} for loan a/c XXXX6789 has been debited from your A/c {acct} on {dt}. -{bank}"
            spans += [_span_of(text, amt_sub, "AMOUNT")]
        elif mode == 3:
            text = f"Recharge of {amt_tok} is successful for your Airtel Mobile on {dt} {tm}, Transaction ID {utr}."
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, utr, "UTR")]
        else:
            text = f"Your {bank} A/c {acct} has been auto-debited for {amt_tok} towards {rcpt} on {dt}. Ref {utr}. Bal {curr}{bal}"
            spans += [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER", text.find("towards")), _span_of(text, utr, "UTR")]
    elif t in (73, 74):
        dmode = rng.randint(0, 5)
        if dmode == 0:
            text = f"Successfully paid {amt_tok} for biller {rcpt} via BBPS on {dt}. BBPS Ref No: {utr}."
            spans = [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER"), _span_of(text, utr, "UTR")]
        elif dmode == 1:
            gw = rng.choice(["PayU", "CCAvenue", "BillDesk", "Razorpay", "Easebuzz"])
            text = f"Thank you! Payment of {amt_tok} to {rcpt} via {gw} is successful. Txn ID: {utr}."
            spans = [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER"), _span_of(text, utr, "UTR")]
        elif dmode == 2:
            text = f"NACH Debit of {amt_tok} from {bank} A/c {acct} for {rcpt} on {dt}. UMRN: {utr}. {bal_lbl} {curr}{bal}"
            spans = [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER"), _span_of(text, utr, "UTR")]
        elif dmode == 3:
            text = f"{bank} A/c {acct} debited by {amt_tok} on {dt} via AEPS-MicroATM. Ref: {utr}. {bal_lbl} {curr}{bal}"
            spans = [_span_of(text, amt_sub, "AMOUNT", text.find("debited")), _span_of(text, utr, "UTR")]
        elif dmode == 4:
            text = f"Thank you for availing Pay Later credit of {amt_tok} at {rcpt}. For details click https://axio.co.in/t"
            spans = [_span_of(text, amt_sub, "AMOUNT"), _span_of(text, rcpt, "SENDER")]
        else:
            text = f"SIP Txn Successful! Your Monthly SIP for {amt_tok} placed on {dt} in MF {rcpt} debited from {bank} A/c {acct}."
            spans = [_span_of(text, amt_sub, "AMOUNT")]
    elif t in (75, 76, 77):
        # All 7 Indic languages + Hinglish debits
        text = rng.choice([
            f"{app}: आपके खाते से {curr}{amt} डेबिट हो गए",
            f"{app}: आपने {rcpt} को {curr}{amt} भेजे",
            f"आपके {bank} खाते से {curr}{amt} कटे",
            f"तुमच्या खात्यातून {curr}{amt} कपात झाले",
            f"{app}: तुम्ही {rcpt} ला {curr}{amt} पाठवले",
            f"તમારા ખાતામાંથી {curr}{amt} કપાયા છે",
            f"{app}: તમે {rcpt} ને {curr}{amt} મોકલ્યા",
            f"আপনার অ্যাকাউন্ট থেকে {curr}{amt} কাটা হয়েছে",
            f"ನಿಮ್ಮ ಖಾತೆಯಿಂದ {curr}{amt} ಕಡಿತಗೊಂಡಿದೆ",
            f"మీ ఖాతా నుండి {curr}{amt} డెబిట్ చేయబడింది",
            f"Aapke {bank} A/c {acct} se Rs.{amt} debit hue hain. Ref {utr}",
        ])
        spans += [_span_of(text, amt, "AMOUNT")]
    else:
        # Universal all-124+ Indian bank generic debit matrix (78..84)
        text = rng.choice([
            f"Your {bank} A/c {acct} is debited with {amt_tok} on {dt} via UPI to {rcpt} (Ref {utr}). {bal_lbl} {curr}{bal}",
            f"{amt_tok} debited from {bank} A/c {acct} on {dt} to VPA {vpa} (UPI Ref {utr}). {bal_lbl} {curr}{bal}",
            f"{bank}: {amt_tok} debited from A/c {acct} on {dt} {tm} via UPI Ref {utr}. {bal_lbl} {curr}{bal}",
            f"Sent {amt_tok} from {bank} A/c {acct} to {rcpt} via UPI Ref {utr}. {bal_lbl} {curr}{bal}",
            f"INR {amt} debited from {bank} A/c no. {acct} on {dt}. Info- UPI/P2M/{utr}/{rcpt}. Avl Bal- INR {bal}",
            f"Transaction of {amt_tok} at {rcpt} made on your {bank} Debit Card {acct}.",
            f"{amt_tok} paid to {rcpt} via {app} on {dt}. Ref {utr}.",
            f"Alert: {amt_tok} spent on your {bank} Card ending {acct[-4:]} at {rcpt} on {dt}. Avl Limit {curr}{bal}",
            f"Dear Customer, {amt_tok} has been debited from your {bank} A/c {acct} on {dt} towards {rcpt}. Ref {utr}. {bal_lbl} {curr}{bal}",
        ])
        spans += [_span_of(text, amt_sub if amt_tok in text else amt, "AMOUNT")]
        if rcpt in text:
            spans.append(_span_of(text, rcpt, "SENDER", text.find(rcpt)))
        elif vpa in text:
            spans.append(_span_of(text, vpa, "SENDER", text.find(vpa)))
        if utr in text:
            spans.append(_span_of(text, utr, "UTR"))
        allow_rbi_footer = True

    if allow_rbi_footer and rng.random() < 0.30:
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
        f"{app}: {rng.choice([sender, 'Unknown Buyer', 'Unknown User'])} requested {curr}{amt} from you. Tap to approve.",
        f"{app}: {sender} requested {curr}{amt} from you. Approve to pay.",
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
        f"Razorpay: Dear Customer, please pay {curr}{amt} for Order #{rng.randint(1000,9999)} using link https://rzp.io/i/pay",
        f"Cashfree: Complete your payment of {curr}{amt} to {sender} using secure payment link https://cfpe.me/pay",
        f"Easebuzz: Payment link for {curr}{amt} from {sender}. Pay now before link expires.",
    ]
    return {"text": rng.choice(templates), "intent": 2, "spans": []}


def make_terse_notification(rng: random.Random) -> dict:
    """Dedicated generator for ultra-short Android notifications (2-7 words, minimal context —
    no account number, no ref no, no date, no balance) across all 80+ UPI/bank apps & all 7 Indic languages."""
    amt = _rand_amount(rng, small_bias=rng.random() < 0.35)
    sender = _rand_name(rng)
    rcpt = rng.choice(MERCHANTS) if rng.random() < 0.5 else _rand_name(rng)
    app = rng.choice(UPI_APPS)
    curr = rng.choice(["₹", "₹ ", "Rs.", "Rs. ", "Rs ", "INR "])
    amt_tok, amt_sub = _format_amt(rng, amt, curr)
    sep = rng.choice(["\n", ": "])
    r = rng.random()

    # 40% terse CREDIT notifications (both app-prefixed and bare ultra-short!)
    if r < 0.40:
        mode = rng.randint(0, 22)
        spans: list[dict | None] = []
        if mode == 0:
            text = f"{amt_tok} received"
        elif mode == 1:
            text = f"Received {amt_tok}"
        elif mode == 2:
            text = f"{amt_tok} credited"
        elif mode == 3:
            text = f"You received {amt_tok}"
        elif mode == 4:
            text = f"Payment received{sep}{amt_tok}"
        elif mode == 5:
            text = f"Money received{sep}{amt_tok}"
        elif mode == 6:
            text = f"{app}{sep}Received {amt_tok}"
            spans.append(_span_of(text, app, "APP"))
        elif mode == 7:
            text = f"{app}{sep}{amt_tok} received"
            spans.append(_span_of(text, app, "APP"))
        elif mode == 8:
            text = f"{app}{sep}{amt_tok} credited"
            spans.append(_span_of(text, app, "APP"))
        elif mode == 9:
            text = f"{app}{sep}{amt_tok} from {sender}"
            spans += [_span_of(text, app, "APP"), _span_of(text, sender, "SENDER", text.find("from "))]
        elif mode == 10:
            text = f"{app}{sep}Received {amt_tok} from {sender}"
            spans += [_span_of(text, app, "APP"), _span_of(text, sender, "SENDER", text.find("from "))]
        elif mode == 11:
            text = f"{app}{sep}{sender} paid you {amt_tok}"
            spans += [_span_of(text, app, "APP"), _span_of(text, sender, "SENDER")]
        elif mode == 12:
            text = f"{sender} paid you {amt_tok}"
            spans.append(_span_of(text, sender, "SENDER"))
        elif mode == 13:
            text = f"{sender} sent {amt_tok} to you"
            spans.append(_span_of(text, sender, "SENDER"))
        elif mode == 14:
            text = f"Paid you {amt_tok}"
        elif mode == 15:
            text = f"{amt_tok} from {sender}"
            spans.append(_span_of(text, sender, "SENDER", text.find("from ")))
        elif mode == 16:
            text = f"Payment of {amt_tok} received"
        elif mode == 17:
            text = f"{app}{sep}{curr}{amt} प्राप्त हुए"
            spans.append(_span_of(text, app, "APP"))
        elif mode == 18:
            dname = rng.choice(DEVA_NAMES) if rng.random() < 0.7 else sender
            text = rng.choice([
                f"{app}{sep}{dname} ने आपको {curr}{amt} भेजे",
                f"{dname} ने आपको {curr}{amt} भेजे",
                f"{curr}{amt} मिले",
                f"{app}{sep}{curr}{amt} जमा हुए",
            ])
            if app in text:
                spans.append(_span_of(text, app, "APP"))
            if dname in text:
                spans.append(_span_of(text, dname, "SENDER"))
        elif mode == 19:
            dname = rng.choice(DEVA_NAMES) if rng.random() < 0.7 else sender
            text = rng.choice([
                f"{app}{sep}{dname} कडून {curr}{amt} मिळाले",
                f"{dname} कडून {curr}{amt} मिळाले",
                f"{curr}{amt} मिळाले",
                f"{app}{sep}{curr}{amt} जमा झाले",
            ])
            if app in text:
                spans.append(_span_of(text, app, "APP"))
            if dname in text:
                spans.append(_span_of(text, dname, "SENDER"))
        elif mode == 20:
            text = rng.choice([f"{curr}{amt} મળ્યા", f"{app}{sep}{curr}{amt} જમા થયા"])
            if app in text:
                spans.append(_span_of(text, app, "APP"))
        elif mode == 21:
            text = rng.choice([f"{curr}{amt} পেয়েছেন", f"{app}{sep}{curr}{amt} পেলেন"])
            if app in text:
                spans.append(_span_of(text, app, "APP"))
        else:
            text = rng.choice([f"{curr}{amt} ಬಂದಿದೆ", f"{curr}{amt} అందింది", f"{app}{sep}{curr}{amt} వచ్చాయి"])
            if app in text:
                spans.append(_span_of(text, app, "APP"))
        amt_target = amt_sub if amt_tok in text else amt
        spans.append(_span_of(text, amt_target, "AMOUNT"))
        return {"text": text, "intent": 0, "spans": [s for s in spans if s is not None]}

    # 32% terse DEBIT notifications
    if r < 0.72:
        mode = rng.randint(0, 15)
        spans = []
        if mode == 0:
            text = f"{amt_tok} sent"
        elif mode == 1:
            text = f"Paid {amt_tok}"
        elif mode == 2:
            text = f"You paid {amt_tok}"
        elif mode == 3:
            text = f"{amt_tok} debited"
        elif mode == 4:
            text = f"Sent {amt_tok} to {rcpt}"
            spans.append(_span_of(text, rcpt, "SENDER", text.find("to ")))
        elif mode == 5:
            text = f"{app}{sep}Paid {amt_tok} to {rcpt}"
            spans += [_span_of(text, app, "APP"), _span_of(text, rcpt, "SENDER", text.find("to "))]
        elif mode == 6:
            text = f"{app}{sep}{amt_tok} debited"
            spans.append(_span_of(text, app, "APP"))
        elif mode == 7:
            text = f"You sent {amt_tok}"
        elif mode == 8:
            text = f"{app}{sep}Payment of {amt_tok} to {rcpt} was successful"
            spans += [_span_of(text, app, "APP"), _span_of(text, rcpt, "SENDER", text.find("to "))]
        elif mode == 9:
            text = f"{app}{sep}{amt_tok} sent to {rcpt}"
            spans += [_span_of(text, app, "APP"), _span_of(text, rcpt, "SENDER", text.find("to "))]
        elif mode == 10:
            text = f"Money sent{sep}{amt_tok} to {rcpt}"
            spans.append(_span_of(text, rcpt, "SENDER", text.find("to ")))
        elif mode == 11:
            text = f"{app}{sep}Successfully paid {amt_tok} to {rcpt}"
            spans += [_span_of(text, app, "APP"), _span_of(text, rcpt, "SENDER", text.find("to "))]
        elif mode == 12:
            text = f"{curr}{amt} कटे"
        elif mode == 13:
            text = f"{curr}{amt} डेबिट झाले"
        elif mode == 14:
            text = rng.choice([f"{curr}{amt} કપાયા", f"{curr}{amt} কাটা হয়েছে", f"{curr}{amt} ಕಡಿತ", f"{curr}{amt} డెబిట్"])
        else:
            text = f"Debited {amt_tok}"
        amt_target = amt_sub if amt_tok in text else amt
        spans.append(_span_of(text, amt_target, "AMOUNT"))
        return {"text": text, "intent": 1, "spans": [s for s in spans if s is not None]}

    # 10% terse COLLECT REQUEST notifications
    if r < 0.82:
        text = rng.choice([
            f"{amt_tok} requested",
            f"{sender} requested {amt_tok}",
            f"{app}{sep}Request {amt_tok}",
            f"Pay {amt_tok} to {sender}",
            f"Collect request {amt_tok}",
            f"Payment request{sep}{amt_tok}",
        ])
        return {"text": text, "intent": 2, "spans": []}

    # 9% terse OTP / FAILED / PENDING / DUE info notifications
    if r < 0.91:
        otp = rng.randint(100000, 999999)
        text = rng.choice([
            f"OTP: {otp}",
            f"{otp} is your OTP",
            f"Payment failed{sep}{amt_tok}",
            f"{amt_tok} failed",
            f"{amt_tok} pending",
            f"AutoPay {amt_tok} due",
            f"Bill due{sep}{amt_tok}",
            f"NACH auto-debit {amt_tok} tomorrow",
            f"{app}{sep}Pay {amt_tok} bill",
        ])
        return {"text": text, "intent": 3, "spans": []}

    # 9% terse SPAM / CASHBACK / REWARD notifications
    text = rng.choice([
        f"Cashback {amt_tok}",
        f"{app}{sep}Won {amt_tok}!",
        f"Scratch card {amt_tok}",
        f"Get {amt_tok} cashback",
        f"Win up to {amt_tok}",
        f"Bonus {amt_tok} unlocked!",
        f"{app}{sep}Today's total {amt_tok}",
        f"{app}{sep}Settlement {amt_tok}",
    ])
    return {"text": text, "intent": 4, "spans": []}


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

        # === 9. v8 TERSE SHORT NOTIFICATIONS (2-6 WORDS, MINIMAL DATA) ===
        {"text": "₹500 received", "intent": 0, "expected_amount": 50000},
        {"text": "Received ₹50", "intent": 0, "expected_amount": 5000},
        {"text": "₹100 credited", "intent": 0, "expected_amount": 10000},
        {"text": "You received ₹250", "intent": 0, "expected_amount": 25000},
        {"text": "Payment received\n₹199", "intent": 0, "expected_amount": 19900},
        {"text": "Groww\n₹350 received", "intent": 0, "expected_amount": 35000},
        {"text": "Khatabook\nReceived ₹1,200 from Ramesh", "intent": 0, "expected_amount": 120000},
        {"text": "Shriram One: ₹75 credited", "intent": 0, "expected_amount": 7500},
        {"text": "Navi: Received ₹450", "intent": 0, "expected_amount": 45000},
        {"text": "₹250 मिले", "intent": 0, "expected_amount": 25000},
        {"text": "₹300 मिळाले", "intent": 0, "expected_amount": 30000},
        {"text": "₹180 મળ્યા", "intent": 0, "expected_amount": 18000},
        {"text": "₹420 পেয়েছেন", "intent": 0, "expected_amount": 42000},
        {"text": "₹210 ಬಂದಿದೆ", "intent": 0, "expected_amount": 21000},
        {"text": "₹310 అందింది", "intent": 0, "expected_amount": 31000},
        {"text": "₹500 sent", "intent": 1, "expected_amount": 50000},
        {"text": "Paid ₹120", "intent": 1, "expected_amount": 12000},
        {"text": "You paid ₹85", "intent": 1, "expected_amount": 8500},
        {"text": "₹450 debited", "intent": 1, "expected_amount": 45000},
        {"text": "₹500 requested", "intent": 2},
        {"text": "Rahul requested ₹200", "intent": 2},
        {"text": "OTP: 482910", "intent": 3},
        {"text": "Payment failed\n₹250", "intent": 3},
        {"text": "Cashback ₹50", "intent": 4},
        {"text": "PhonePe: Won ₹100!", "intent": 4},

        # === 10. v8 ALL-INDIA BANKS (RRBs, FOREIGN, SFBs, UCBs, LABs, UNSEEN 731) & INTERNET GATEWAYS ===
        {"text": "Andhra Pradesh Grameena Bank: A/c XX4321 credited by Rs. 750.00 on 13-12-26 via UPI Ref 634711223344. Avl Bal Rs. 14,200.00", "intent": 0, "expected_amount": 75000},
        {"text": "Maharashtra Gramin Bank: INR 1,500.00 credited to A/c XX9901 on 13-12-26 via UPI Ref 634755667788. Bal INR 22,000.00", "intent": 0, "expected_amount": 150000},
        {"text": "Uttar Pradesh Gramin Bank A/c XX1122 credited with Rs. 320.00 on 13-12-26 via IMPS Ref 634799001122. Avl Bal Rs. 8,500.00", "intent": 0, "expected_amount": 32000},
        {"text": "DBS Bank India: Rs. 2,400.00 credited to your A/c XX5566 on 13-12-26 via UPI Ref 634733445566. Avl Bal Rs. 45,000.00", "intent": 0, "expected_amount": 240000},
        {"text": "HSBC India: INR 15,000.00 credited to A/c XX7788 on 13-12-26 via NEFT Ref 634788990011. Avl Bal INR 1,20,000.00", "intent": 0, "expected_amount": 1500000},
        {"text": "Standard Chartered Bank: Rs. 4,500.00 credited to A/c XX3344 on 13-12-26 via IMPS Ref 634722334455. Clear Bal Rs. 65,000.00", "intent": 0, "expected_amount": 450000},
        {"text": "TJSB Sahakari Bank: A/c XX6677 credited by Rs. 600.00 on 13-12-26 thru UPI Ref 634744556677. Avl Bal Rs. 19,500.00", "intent": 0, "expected_amount": 60000},
        {"text": "Cosmos Bank: Rs. 1,250.00 credited to A/c XX8899 on 13-12-26 via UPI Ref 634766778899. Avl Bal Rs. 31,000.00", "intent": 0, "expected_amount": 125000},
        {"text": "Coastal Local Area Bank: A/c XX2233 credited by Rs. 400.00 on 13-12-26 via UPI Ref 634712312312. Bal Rs. 5,400.00", "intent": 0, "expected_amount": 40000},
        {"text": "slice Small Finance Bank: Rs. 999.00 credited to your A/c XX4455 on 13-12-26 via UPI Ref 634745645645. Avl Bal Rs. 7,800.00", "intent": 0, "expected_amount": 99900},
        {"text": "Nashik District Central Co-op Bank: A/c XX1029 credited by Rs. 850.00 on 13-12-26 via UPI Ref 634778978978. Avl Bal Rs. 12,300.00", "intent": 0, "expected_amount": 85000},
        {"text": "You received Rs. 1,499.00 from Priya Sharma on Instamojo. Payment ID: pay_9876543210", "intent": 0, "expected_amount": 149900},
        {"text": "Rs. 3,200.00 credited to HDFC Bank A/c XX1234 via Cashfree Payouts Ref 634732132132. Avl Bal Rs. 28,000.00", "intent": 0, "expected_amount": 320000},
        {"text": "BharatQR: Rs. 540.00 credited to SBI A/c XX5412 from Customer. RRN: 634765465465. Avl Bal Rs. 16,400.00", "intent": 0, "expected_amount": 54000},
        {"text": "Razorpay: Payment of Rs. 899.00 received from Amit Verma for Order #44556677.", "intent": 0, "expected_amount": 89900},
        {"text": "NACH Credit of Rs. 12,500.00 to your ICICI Bank A/c XX6789 on 13-12-26. UMRN: 634798798798. Avl Bal Rs. 54,000.00", "intent": 0, "expected_amount": 1250000},
        {"text": "EXAMPLE STORE GROCERY refund of Rs 202.00 credited to ICICI Bank Card XX1005 on 17-MAY-26.", "intent": 0, "expected_amount": 20200},
        {"text": "Successfully paid Rs. 1,180.00 for biller BESCOM via BBPS on 13-12-26. BBPS Ref No: 634711122233.", "intent": 1, "expected_amount": 118000},
        {"text": "Thank you! Payment of Rs. 2,499.00 to FLIPKART via PayU is successful. Txn ID: 634722233344.", "intent": 1, "expected_amount": 249900},
        {"text": "Thank you for availing Pay Later credit of Rs. 274.00 at ZOMATO. For details click https://axio.co.in/t", "intent": 1, "expected_amount": 27400},
        {"text": "Razorpay: Dear Customer, please pay Rs. 1,500.00 for Order #9912 using link https://rzp.io/i/pay", "intent": 2},
        {"text": "Cashfree: Complete your payment of Rs. 800.00 to Store using secure payment link https://cfpe.me/pay", "intent": 2},

        # === 11. v9 ALL-INDIA BANK DEBIT SMS & UPI DEBIT NOTIFICATION BENCHMARK (60+ REAL CASES) ===
        {"text": "Sent Rs.100.00 from A/c XX4331 to jaydip@okicici on 13-12-2026 22:10:00 Avl Bal Rs.3704.94 Ref 634712345678 Not You? Call 1800220400/SMS BLOCKUPI to 9223008333 Never share PIN/OTP -GS Mahanagar Bank", "intent": 1, "expected_amount": 10000},
        {"text": "Sent Rs.1.00 from A/c XX4331 to jaydip@okicici on 13-12-2026 22:10:00 Avl Bal Rs.3704.94 Ref 634712345678 Not You? Call 02226535353/SMS BLOCKUPI to 9223008333 Never share PIN/OTP -GS Mahanagar Bank", "intent": 1, "expected_amount": 100},
        {"text": "Dear SBI User, your A/c X4331-debited by Rs1.0 on 13Dec26 transfer to JAYDIP Ref No 634712345678 If not done by u, fwd this SMS to 9223008333/Call 1800111109 or +919449112211 to block UPI -SBI", "intent": 1, "expected_amount": 100},
        {"text": "Dear SBI User, your A/c X9988-debited by Rs500.00 on 13Dec26 transfer to RAHUL SHARMA Ref No 634712345679 If not done by u, fwd this SMS to 9223008333/Call 1800111109 -SBI", "intent": 1, "expected_amount": 50000},
        {"text": "Rs.50.00 has been debited from account **4331 to VPA jaydip@okaxis on 13-12-26. Your UPI transaction reference number is 634712345678. -HDFC Bank", "intent": 1, "expected_amount": 5000},
        {"text": "Amt Sent Rs.100.00\nFrom HDFC Bank A/C *4331\nTo SWIGGY\nOn 13-12-26\nRef 634712345678", "intent": 1, "expected_amount": 10000},
        {"text": "Thank you for using your HDFC Bank Debit Card ending 4331 for Rs.750.00 at DMART on 13-12-26. Avl Lmt: Rs.45,000.00", "intent": 1, "expected_amount": 75000},
        {"text": "A/c X4331 debited INR 1.00 Dt 13-12-26 22:10:09 thru UPI:634712345678.Bal INR 3704.94 Not u?Fwd this SMS to 9264092640 to block UPI.Download PNB ONE-PNB", "intent": 1, "expected_amount": 100},
        {"text": "Ac XXXXXXXX4331 Debited for Rs:1.00 on 13-12-2026 22:10:09 by UPI ref no 634712345678.Avl Bal Rs:3704.94.-PNB", "intent": 1, "expected_amount": 100},
        {"text": "Your a/c no. XXXXXXXX4331 is debited for Rs.1.00 on 13-12-26 and credited to a/c no. XXXXXXXX9988 (UPI Ref no 634712345678) -PNB", "intent": 1, "expected_amount": 100},
        {"text": "Your a/c no. XXXXXXXX4331 is debited for Rs.50.00 on 13-12-26 and a/c linked to virtual address jaydip@okaxis credited (UPI Ref no 634712345678).-PNB", "intent": 1, "expected_amount": 5000},
        {"text": "A/c XX4331 Dr. INR 50.00 on 13-12-26 via UPI Ref 634712345678. Avl Bal INR 3654.94 -PNB", "intent": 1, "expected_amount": 5000},
        {"text": "Dear Customer, Acct XX4331 is debited with Rs 500.00 on 13-Dec-26 from ICICI Bank towards UPI/634712345678. Avl Bal Rs 12000.00.", "intent": 1, "expected_amount": 50000},
        {"text": "Dear Customer, Acct XX1234 is debited with Rs 250.00 on 13-Dec-26 and VPA rahul@okaxis is credited. UPI:634712345678. -ICICI Bank", "intent": 1, "expected_amount": 25000},
        {"text": "INR 1.00 debited from A/c no. XX4331 on 13-12-26 22:10:09 IST. UPI/P2P/634712345678/JAYDIP PAWAR. Avl Bal- INR 3704.94. Not you? SMS BLOCKUPI Cust ID to 919951860002 -Axis Bank", "intent": 1, "expected_amount": 100},
        {"text": "Sent Rs.250.00 from Axis Bank A/c XX4331 to JAYDIP via UPI Ref 634712345678. Bal INR 10,000.00", "intent": 1, "expected_amount": 25000},
        {"text": "Sent Rs.1.00 from Kotak Bank AC X4331 to jaydip@okaxis on 13-12-26.UPI Ref 634712345678. Not you, https://kotak.com/KBANKT/Fraud", "intent": 1, "expected_amount": 100},
        {"text": "Rs.1.00 Dr. from A/C XXXXXX4331 and Cr. to jaydip@ybl. Ref:634712345678. AvlBal:Rs3704.94(13-12-26 22:10:09)-BOB", "intent": 1, "expected_amount": 100},
        {"text": "Dear Customer, Your A/c XX4331 has been debited with INR 50.00 on 13-12-2026 22:10:09 towards UPI/DR/634712345678/JAYDIP. Clear Bal is INR 3654.94 -BOB", "intent": 1, "expected_amount": 5000},
        {"text": "BOB A/C XX2211 debited by 750.00 on 10-12-2026 via UPI/paytm@paytm. Ref No: 634091827364. Bal: INR 11,200.00.", "intent": 1, "expected_amount": 75000},
        {"text": "An amount of INR 1.00 has been DEBITED to your account XXX4331 on 13/12/2026. Total Avail.bal INR 3704.94.- Canara Bank", "intent": 1, "expected_amount": 100},
        {"text": "Rs.120.00 paid thru A/C XX4331 on 13-12-26 to SWIGGY, UPI Ref 634712345678. If not done, SMS BLOCKUPI to 9901771222 -Canara Bank", "intent": 1, "expected_amount": 12000},
        {"text": "A/c *4331 Debited for Rs:1.00 on 13-12-2026 22:10:09 by Mob Bk ref no 634712345678 Avl Bal Rs:3704.94 -Union Bank of India", "intent": 1, "expected_amount": 100},
        {"text": "Rs.1.00 debited A/cXX4331 and credited to VPA jaydip@okaxis via UPI Ref No 634712345678 on 13Dec26. Call 18001031906, if not done by you. -BOI", "intent": 1, "expected_amount": 100},
        {"text": "Your A/c XX4331 is debited with Rs.1.00 on 13-12-26 towards UPI/634712345678. Avl Bal Rs.3704.94 -Indian Bank", "intent": 1, "expected_amount": 100},
        {"text": "A/c *4331 Dr by Rs.150.00 on 13-12-26 by UPI Ref 634712345678. Bal Rs.3554.94 -IOB", "intent": 1, "expected_amount": 15000},
        {"text": "Your A/c XX4331 is debited by INR 1.00 on 13/12/26 22:10. New Bal :INR 3704.94. Call 180010888 to report unauthorized txn -IDFC FIRST Bank", "intent": 1, "expected_amount": 100},
        {"text": "A/c XX4331 debited by Rs 1.00 towards UPI/634712345678/JAYDIP on 13-12-26. Avl Bal Rs 3704.94 -IndusInd Bank", "intent": 1, "expected_amount": 100},
        {"text": "Rs 1.00 debited from A/c **4331 on 13-12-26 22:10:09 to VPA jaydip@ybl(UPI Ref No 634712345678).Not you? Call 18004251199 -Federal Bank", "intent": 1, "expected_amount": 100},
        {"text": "INR 1.00 debited from YES BANK A/c XX4331 on 13-12-26 via UPI to jaydip@okaxis. Ref 634712345678. Avl Bal INR 3704.94.", "intent": 1, "expected_amount": 100},
        {"text": "Dear Customer, Your A/c XX4331 is debited for INR 1.00 on 13-12-26 via UPI Ref 634712345678. Avl Bal INR 3704.94 -AU Small Finance Bank", "intent": 1, "expected_amount": 100},
        {"text": "Your IPPB A/c XX4331 is debited with Rs.1.00 on 13-12-26 by UPI Ref 634712345678. Avl Bal Rs.3704.94", "intent": 1, "expected_amount": 100},
        {"text": "Your Airtel Payments Bank A/c XX4331 is debited with Rs.199.00 on 13-12-26 by UPI Ref 634712345678. Avl Bal Rs.1200.00", "intent": 1, "expected_amount": 19900},
        {"text": "Your Jio Payments Bank A/c XX4331 is debited with Rs.299.00 on 13-12-26 by UPI Ref 634712345678. Avl Bal Rs.2100.00", "intent": 1, "expected_amount": 29900},
        {"text": "Maharashtra Gramin Bank: INR 450.00 debited from A/c XX9901 on 13-12-26 via UPI Ref 634755667788. Bal INR 12,000.00", "intent": 1, "expected_amount": 45000},
        {"text": "Saraswat Bank: Rs. 800.00 debited from A/c XX1234 on 13-12-26 to VPA merchant@okaxis (UPI Ref 634712345678). Avl Bal Rs. 24,200.00", "intent": 1, "expected_amount": 80000},
        {"text": "Cosmos Bank: Sent Rs. 350.00 from A/c XX4321 to rahul@ybl on 13-12-26 Ref 634712345678 Avl Bal Rs. 18,000.00", "intent": 1, "expected_amount": 35000},
        {"text": "TJSB Sahakari Bank: A/c XX6677 debited by Rs. 500.00 on 13-12-26 via UPI Ref 634744556677. Avl Bal Rs. 19,000.00", "intent": 1, "expected_amount": 50000},
        {"text": "DBS Bank India: Rs. 1,200.00 debited from A/c XX5566 on 13-12-26 via UPI Ref 634733445566. Avl Bal Rs. 43,800.00", "intent": 1, "expected_amount": 120000},
        {"text": "NEFT txn of Rs. 25,000.00 debited from HDFC Bank A/c XX1234 on 13-12-26 to SHARMA TRADERS. UTR: HDFCN63471234567. Avl Bal Rs. 1,20,000.00", "intent": 1, "expected_amount": 2500000},
        {"text": "Cash Withdrawal: Rs 2,000.00 withdrawn from SBI A/c XX8901 on 13-12-26 09:15 at ATM. Avl Bal Rs 24,000.00.", "intent": 1, "expected_amount": 200000},
        {"text": "FASTag A/c XX4331 debited by Rs. 85.00 at NHAI Toll Plaza on 13-12-26 14:22. Avl Bal Rs. 415.00 -ICICI Bank", "intent": 1, "expected_amount": 8500},
        {"text": "Your HDFC Bank A/c XX4331 has been auto-debited for Rs. 499.00 towards NETFLIX on 13-12-26. Ref 634712345678. Bal Rs. 14,500.00", "intent": 1, "expected_amount": 49900},
        {"text": "PhonePe\nPayment Successful\nSuccessfully paid ₹1.00 to Jaydip Pawar", "intent": 1, "expected_amount": 100},
        {"text": "Google Pay\nYou paid ₹1.00 to Jaydip Pawar", "intent": 1, "expected_amount": 100},
        {"text": "Google Pay\nPayment of ₹1.00 to Jaydip Pawar was successful", "intent": 1, "expected_amount": 100},
        {"text": "Paytm\nPaid ₹1 to Jaydip Pawar successfully", "intent": 1, "expected_amount": 100},
        {"text": "Paytm\n₹1 sent to Jaydip Pawar via Paytm UPI", "intent": 1, "expected_amount": 100},
        {"text": "BHIM\nTransaction successful: Paid ₹250 to Sharma Tea Stall", "intent": 1, "expected_amount": 25000},
        {"text": "WhatsApp\nYou sent ₹1.00 to Jaydip Pawar", "intent": 1, "expected_amount": 100},
        {"text": "WhatsApp\nPayment of ₹500.00 to Rahul Sharma is complete", "intent": 1, "expected_amount": 50000},
        {"text": "Money Sent\n₹1.00 sent to Jaydip Pawar", "intent": 1, "expected_amount": 100},
        {"text": "Paid ₹1.00 to Jaydip Pawar\nDebited from PNB A/c 4331", "intent": 1, "expected_amount": 100},
        {"text": "Transaction Successful\n₹50.00 paid to Sharma Tea Stall", "intent": 1, "expected_amount": 5000},
        {"text": "PhonePe: आपके खाते से ₹250 डेबिट हो गए", "intent": 1, "expected_amount": 25000},
        {"text": "तुमच्या खात्यातून ₹150 कपात झाले", "intent": 1, "expected_amount": 15000},
        {"text": "તમારા ખાતામાંથી ₹300 કપાયા છે", "intent": 1, "expected_amount": 30000},
        {"text": "আপনার অ্যাকাউন্ট থেকে ₹400 কাটা হয়েছে", "intent": 1, "expected_amount": 40000},
        {"text": "ನಿಮ್ಮ ಖಾತೆಯಿಂದ ₹200 ಕಡಿತಗೊಂಡಿದೆ", "intent": 1, "expected_amount": 20000},
        {"text": "మీ ఖాతా నుండి ₹350 డెబిట్ చేయబడింది", "intent": 1, "expected_amount": 35000},
        # === 12. v10 MULTI-BANK REAL FORMATS & ADVERSARIAL PROMO PUSH HARD SUITE ===
        {"text": "Bank of Baroda: Rs.500.00 transferred from A/c XX4321 to VPA merchant@ybl via UPI. Ref 634977889900. Bal Rs.12,000.00", "intent": 1, "expected_amount": 50000},
        {"text": "Your Amex Card ending 1004 was charged INR 6,200.00 at INDIGO AIRLINES on 15/12/2026.", "intent": 1, "expected_amount": 620000},
        {"text": "You have made a purchase of INR 4,500.00 on your OneCard ending 4321 at CROMA on 15-Dec-26. Available limit: INR 95,500.00.", "intent": 1, "expected_amount": 450000},
        {"text": "Tank's full! Rs. 210.00 spent at Veer Petroleum, Surat on your SBM One Credit Card xxXX6438. Reward points added. To dispute, click: https://1crd.in/OneCrd/HQL", "intent": 1, "expected_amount": 21000},
        {"text": "Your slice credt card transaction of Rs.188.33 on Amazon is sucessful. Avl limit Rs.14,811.67", "intent": 1, "expected_amount": 18833},
        {"text": "Alert! Your AU Bank A/c No. X4321 has been Dr with INR 2,345.00 on 15-DEC-2026 for IMPS-MERCHANT. Avl Bal: INR 18,000.00.\n- AU Bank", "intent": 1, "expected_amount": 234500},
        {"text": "Credited INR 1,000.00 to A/c X4321 on 15-DEC-2026 Ref 634988112233 | RAHUL SHARMA. Bal INR 12,000.00.\n-AU Bank", "intent": 0, "expected_amount": 100000},
        {"text": "Rs 1158 spent@ WWW AMAZON on 15DEC26 from Federal Bank Card XX4321. BAL-Rs.24,500.00", "intent": 1, "expected_amount": 115800},
        {"text": "Cashback of Rs.50.00 credited to Kotak Bank A/c XX7890 on 15-12-26. Avl Bal Rs.11,250.00.", "intent": 0, "expected_amount": 5000},
        {"text": "तुमच्या SBI खाते XX4321 मध्ये ₹500 जमा झाले. UPI Ref 634912345678. शिल्लक ₹12,500", "intent": 0, "expected_amount": 50000},
        {"text": "તમારા HDFC ખાતા XX4321 માં ₹750 જમા થયા છે. UPI Ref 634912345678. બેલેન્સ ₹14,250", "intent": 0, "expected_amount": 75000},
        {"text": "PhonePe\nSave ₹200 on flight bookings with PhonePe Switch!", "intent": 4},
        {"text": "Groww\nNFO Alert: Invest starting ₹500 in Nifty 500 Momentum Index Fund", "intent": 4},
        {"text": "Axis Bank\nGrab Deals: Flat Rs. 500 instant discount on Amazon using Axis Credit Card", "intent": 4},
        {"text": "CRED\nGet instant cash of ₹3,00,000 in your bank account in 60 seconds", "intent": 4},
        {"text": "ICICI Bank\nInstant Personal Loan up to Rs. 10,00,000 credited to your bank in 3 seconds! T&C apply", "intent": 4},
        {"text": "PhonePe\nStart SIP with just ₹100/month and build wealth!", "intent": 4},
        {"text": "Slice\nBorrow up to ₹50,000 instantly at 0% interest for 1 month!", "intent": 4},
        {"text": "Flipkart\n₹500 SuperCoins credited to your Flipkart account! Redeem on Big Billion Days", "intent": 4},
        {"text": "UPDATE : You can convert your Credit Card xx0000 outstanding bill of Rs.27169.6 into SmartEMI of Rs.3282 + GST", "intent": 4},
        {"text": "SBI Card Bill Pay Alert! Statement for Rs. 1234.56 due by 20-Nov-2026. Click here to pay now", "intent": 3},
        {"text": "Payment of Rs 1317.80 received for your BOBCARD ending 2844", "intent": 3},
        {"text": "Repayment of Rs.5,000 received for the slice credit card. The amount has been credited to your card account", "intent": 3},
        {"text": "Internshala\nPaid Internship — ₹25,000/month Remote Software Role. Apply today!", "intent": 4},
    ]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out-dir", type=Path, default=Path("./data"))
    parser.add_argument("--samples", type=int, default=175000)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument(
        "--external-dir",
        type=Path,
        default=Path(__file__).resolve().parent / "data" / "external_datasets",
        help="Directory with verified permissive-license external datasets (`train_pool/` + `ood_eval_holdout/`)",
    )
    args = parser.parse_args()

    from promo_and_bank_variants import (
        make_contrastive_hard_negative,
        make_multibank_real_variant,
        make_promo_push,
    )
    from ingest_external_datasets import (
        _norm_key,
        _skel_key,
        load_all_external_splits,
        load_holdout_fingerprints,
    )

    rng = random.Random(args.seed)
    args.out_dir.mkdir(parents=True, exist_ok=True)

    ext_train, ext_val = load_all_external_splits(args.external_dir, seed=args.seed)
    holdout_exact, holdout_skel = load_holdout_fingerprints(args.external_dir / "ood_eval_holdout")

    def _mb(r: random.Random, split: str) -> dict:
        return make_multibank_real_variant(r, _span_of, _rand_amount, _rand_balance, _rand_name, _rand_utr, _rand_vpa, split=split)

    # Balanced v10 synthetic mix (~45% non-transaction negatives across all 16 promo categories + multi-bank + Indic!)
    train_generators = [
        make_credit, make_credit, make_credit,
        make_debit, make_debit, make_debit,
        lambda r: _mb(r, "train"), lambda r: _mb(r, "train"), lambda r: _mb(r, "train"),
        make_terse_notification, make_terse_notification, make_terse_notification,
        make_collect, make_collect,
        make_otp_or_info, make_otp_or_info,
        make_spam, make_spam,
        lambda r: make_promo_push(r, "train"), lambda r: make_promo_push(r, "train"),
        lambda r: make_promo_push(r, "train"), lambda r: make_promo_push(r, "train"),
        lambda r: make_contrastive_hard_negative(r, "train"), lambda r: make_contrastive_hard_negative(r, "train"),
    ]
    synth_train = [rng.choice(train_generators)(rng) for _ in range(args.samples)]

    # Strictly template-disjoint synthetic VAL & CAL splits (promo/multibank/contrastive use disjoint template IDs!)
    def build_disjoint_split(n: int, split_name: str, split_seed: int) -> list[dict]:
        srng = random.Random(split_seed)
        gens = [
            make_credit, make_debit,
            lambda r: _mb(r, split_name), lambda r: _mb(r, split_name), lambda r: _mb(r, split_name),
            make_terse_notification,
            make_collect,
            make_otp_or_info,
            lambda r: make_promo_push(r, split_name), lambda r: make_promo_push(r, split_name),
            lambda r: make_promo_push(r, split_name), lambda r: make_promo_push(r, split_name),
            lambda r: make_contrastive_hard_negative(r, split_name), lambda r: make_contrastive_hard_negative(r, split_name),
        ]
        return [srng.choice(gens)(srng) for _ in range(n)]

    synth_val = build_disjoint_split(12000, "val", args.seed + 1001)
    synth_cal = build_disjoint_split(7000, "cal", args.seed + 2002)

    # Combine & enforce strict zero-leakage against ood_eval_holdout/
    def filter_leak(rows: list[dict]) -> list[dict]:
        out = []
        for row in rows:
            txt = row.get("text", "")
            if _norm_key(txt) in holdout_exact or _skel_key(txt) in holdout_skel:
                continue
            out.append({"text": txt, "intent": row["intent"], "spans": row.get("spans", [])})
        return out

    train_rows = filter_leak(synth_train + ext_train)
    # Split external val 70/30 between val and calibration split
    rng.shuffle(ext_val)
    ev_split = int(len(ext_val) * 0.70)
    val_rows = filter_leak(synth_val + ext_val[:ev_split])
    cal_rows = filter_leak(synth_cal + ext_val[ev_split:])

    rng.shuffle(train_rows)
    rng.shuffle(val_rows)
    rng.shuffle(cal_rows)

    from collections import Counter
    print("Final TRAIN intents:", dict(sorted(Counter(r["intent"] for r in train_rows).items())))
    print("Final VAL   intents:", dict(sorted(Counter(r["intent"] for r in val_rows).items())))
    print("Final CAL   intents:", dict(sorted(Counter(r["intent"] for r in cal_rows).items())))

    for name, subset in [
        ("train.jsonl", train_rows),
        ("val.jsonl", val_rows),
        ("cal.jsonl", cal_rows),
        ("hard_test.jsonl", build_hard_test_suite()),
    ]:
        out_path = args.out_dir / name
        with out_path.open("w", encoding="utf-8") as fh:
            for row in subset:
                fh.write(json.dumps(row, ensure_ascii=False) + "\n")
        print(f"Wrote {len(subset)} samples -> {out_path}")


if __name__ == "__main__":
    main()
