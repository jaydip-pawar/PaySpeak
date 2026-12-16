#!/usr/bin/env python3
"""Strictly held-out OOD benchmark evaluator for PaySpeak ONNX NER models (v9 vs v10).

Evaluates any INT8 ONNX model + vocab.txt across ALL 10 held-out real & OOD suites:
  1. PaySpeak Baseline 50 Real Promos (v9 had 18/50 = 36.0% FPR!)
  2. PaySpeak Extended 50 Unseen Promos across all 16 categories
  3. PaySpeak 50 Diverse Multi-Bank Real SMS/Notifications (incl. BOB, Amex, OneCard, Slice, SBI Card, AU, Federal, etc.)
  4. junioralive_ood.jsonl (MIT — 175 REAL held-out Indian telecom promo SMS)
  5. finnai_v4_test_sms.jsonl (Apache-2.0 — 1,742 non-parser Indian SMS)
  6. tarizvi_test_ood.jsonl (Apache-2.0 — 500 unseen templates + unseen merchants)
  7. Meowniece OOD + Challenge + Qwen2.5-72B Rephrased (CC-BY-4.0 / Qwen eval-only)
  8. txnparse_bank_sms_samples.json (MIT — 183 cases across 52 Indian banks)
  9. harshsingh_fixtures.jsonl (MIT — 67 redacted real-inbox fixtures)
 10. akhilnarang_fixtures.jsonl (MIT — 201 Indian bank/card .txt fixtures)
 11. cashbuddy_labelled_v1.csv (Apache-2.0 — reported as 3 clean sub-metrics!)
"""

from __future__ import annotations

import argparse
import csv
import json
import re
from pathlib import Path

import numpy as np
import onnxruntime as ort

from train_compact_onnx import INTENT_LABELS, extract_first_span, wordpiece_tokenize

OOD_DIR = Path(__file__).resolve().parent / "data" / "external_datasets" / "ood_eval_holdout"

# Exact 50 baseline promos where v9 got 18/50 (36.0% FPR!)
BASELINE_50_PROMOS = [
    "PhonePe\nGet ₹500 cashback on your electricity bill payment today!",
    "PhonePe\nInstant Personal Loan up to ₹5,00,000 approved for you. Apply in 2 mins!",
    "PhonePe\nStart SIP with just ₹100/month and build wealth!",
    "PhonePe\nSend ₹1 to your friend & get assured cashback up to ₹100!",
    "PhonePe\nSave ₹200 on flight bookings with PhonePe Switch!",
    "PhonePe\nYour gold worth ₹50 is waiting! Buy 24K Digital Gold now",
    "Google Pay\nPay 3 friends ₹100 or more to earn up to ₹501 cashback",
    "Google Pay\nGet a personal loan of ₹2,00,000 with instant disbursal",
    "Google Pay\nRecharge for ₹299 & get ₹50 cashback on Jio",
    "Google Pay\nInvite friends to Google Pay and earn ₹201 each!",
    "Paytm\nFlat ₹150 cashback on your first UPI Lite payment of ₹500",
    "Paytm\nYour Paytm Postpaid limit of ₹60,000 is ready to activate!",
    "Paytm\nBook train tickets & get ₹100 instant discount. Zero convenience fee!",
    "Paytm\nInvest ₹500 in Digital Gold and get ₹50 extra gold FREE!",
    "Paytm\nHurry! ₹1,000 cashback voucher added to your account. Use before tonight!",
    "Paytm\n₹250 credited? Check your Paytm Cashback points now!",
    "Paytm\nZero fee credit card bill payment! Pay ₹10,000 & get 1000 Cashback Points",
    "CRED\nYou have unlocked ₹500 off on CRED Store. Shop now!",
    "CRED\nGet instant cash of ₹3,00,000 in your bank account in 60 seconds",
    "CRED\nPay your rent of ₹15,000 with credit card & earn reward points",
    "CRED\nFlat ₹250 cashback on your next electricity bill payment on CRED",
    "Amazon Pay\nFlat ₹100 back on min order ₹500 via Amazon Pay UPI",
    "Amazon Pay\nGreat Indian Festival: Save up to ₹5,000 with ICICI Credit Card!",
    "Amazon Pay\n₹75 cashback unlocked on your next Swiggy order",
    "BharatPe\nEasy Business Loan up to ₹10,00,000 at low interest! Apply today",
    "BharatPe\nEarn 12% interest on your ₹1,00,000 investment with BharatPe!",
    "Navi\nCongratulations! Instant Cash Loan of ₹2,50,000 is ready for transfer to your bank account",
    "Navi\nStart Mutual Fund SIP at ₹10 only. Zero commission!",
    "MobiKwik\nSuperCash of ₹500 added! Use it on your next recharge or bill payment",
    "MobiKwik\nZIP Pay Later limit of ₹30,000 waiting for you. Activate now!",
    "HDFC Bank\nPre-approved Jumbo Loan of Rs.5,00,000 on your HDFC Credit Card! Disbursal in 10 sec.",
    "HDFC Bank\nUpgrade to HDFC Regalia Gold Credit Card with ₹2,500 welcome voucher!",
    "HDFC Bank\nGet 5% CashBack up to Rs.1,000 on Flipkart using HDFC Debit Card.",
    "ICICI Bank\nInstant Personal Loan up to Rs. 10,00,000 credited to your bank in 3 seconds! T&C apply",
    "ICICI Bank\nEnjoy Rs. 1,500 off on MakeMyTrip flights with ICICI Bank Card.",
    "Axis Bank\nGrab Deals: Flat Rs. 500 instant discount on Amazon using Axis Credit Card",
    "Axis Bank\nYour pre-approved Personal Loan of Rs 3,00,000 is just 1 click away!",
    "SBI\nYONO SBI: Get Pre-Approved Personal Loan up to Rs. 8,00,000 in 4 clicks!",
    "Kotak 811\nActivate your Kotak 811 Debit Card & get ₹250 Amazon voucher!",
    "Slice\nBorrow up to ₹50,000 instantly at 0% interest for 1 month!",
    "Jupiter\nEarn 1% rewards up to ₹1,500 every month on UPI spends with Edge CSB RuPay Card!",
    "Groww\nNFO Alert: Invest starting ₹500 in Nifty 500 Momentum Index Fund",
    "Bajaj Finserv\nYour Insta EMI Card limit of ₹1,50,000 is approved! Shop at 0% down payment",
    "Super.money\nGet up to 5% cashback on every UPI payment! Scan & pay ₹100 now",
    "Flipkart\n₹500 SuperCoins credited to your Flipkart account! Redeem on Big Billion Days",
    "Airtel Thanks\nGet ₹40 cashback on ₹299 recharge via Airtel Payments Bank UPI!",
    "BHIM\nSend ₹100 using BHIM UPI and stand a chance to win ₹1,000 daily!",
    "FamPay\nInvite 5 friends and get ₹500 directly in your FamX wallet!",
    "IndusInd Bank\nExclusive Offer! Earn 3X Reward Points worth ₹2,000 on weekend spends.",
    "IDFC FIRST Bank\nEarn up to 7.25% p.a. interest paid monthly on your Savings Account!",
]

# 50 additional unseen real-world promotional / non-txn push traps (different phrasing, regional Indic, live OSS traps)
EXTENDED_50_UNSEEN_PROMOS = [
    "PhonePe Business\nToday's total collection: ₹14,820 from 31 payments. Tap to view",
    "Google Pay for Business\n₹9,400 settled to your HDFC Bank account XX4321",
    "Paytm for Business\nDaily payment summary: ₹22,150 collected across 48 transactions",
    "CRED\nYou earned 2,500 CRED Coins worth ₹1,250! Redeem on CRED Store",
    "Tata Neu\n300 NeuCoins credited to your account — expiring on 31 Dec!",
    "PhonePe\nBike insurance starting at ₹538/yr — renew in 60 seconds!",
    "Paytm\nFASTag low balance (₹45) — recharge ₹500 now to avoid double toll",
    "Amazon\nItems worth ₹2,499 waiting in your cart! Complete your order now",
    "Flipkart\nPrice dropped by ₹1,200 on your wishlist item! Buy before stock runs out",
    "Internshala\nPaid Internship — ₹25,000/month Remote Software Role. Apply today!",
    "LinkedIn\nNew job match: Android Developer — Average CTC ₹24.60 LPA",
    "SBI Card\nSBI Card Bill Pay Alert! Statement for Rs. 12,345.60 due by 20-Dec-2026. Click here to pay now",
    "HDFC Bank\nUPDATE : You can convert your Credit Card xx1004 outstanding bill of Rs.27,169.60 into SmartEMI of Rs.3,282 + GST",
    "SBI Card\nGet 5% Extra Cashback at Monte Carlo Outlets with your SBI Credit Card. Min. Trxn.: Rs. 7500; Max. Cashback: Rs. 1000",
    "BOBCARD\nPayment of Rs 1,317.80 received for your BOBCARD ending 2844",
    "slice\nRepayment of Rs.5,000 received for the slice credit card. The amount has been credited to your card account",
    "UPI AutoPay\nUPI AutoPay for NETFLIX debit of ₹649 is scheduled on 18-Dec-26. Please ensure sufficient balance",
    "Google Pay\nUPI Circle payment approval request of ₹1,500 from Rohan. Tap to approve or decline",
    "HDFC Bank\nCredit Line on UPI of ₹50,000 sanctioned on your A/c XX1234. Start spending now!",
    "ICICI Bank\nAn amount of Rs. 15,000 has been blocked in your A/c XX4321 towards IPO ASBA application",
    "PhonePe\nActivate UPI Lite & get ₹50 instant cashback on your first PIN-less payment!",
    "CRED\nYour CIBIL score is 792! Check your free credit report & unlock ₹5,00,000 offers",
    "MobiKwik\nEarn up to 9.5% p.a. on Xtra FD! Start investing with ₹1,000 today",
    "Airtel Thanks\nAlert! 90% of daily data used. Recharge ₹299 pack to continue high-speed internet",
    "MyJio\nYour Jio plan expires tomorrow! Recharge ₹349 and get 2GB/day + JioCinema free",
    "Kotak Bank\nPre-approved Personal Loan up to Rs. 12,00,000 at 10.99% p.a.! Zero collateral",
    "Axis Bank\nLifetime Free Axis My Zone Credit Card! Get ₹1,000 Swiggy voucher on joining",
    "Federal Bank\nExclusive festive deal: Flat 10% instant discount up to Rs. 1,500 on Croma!",
    "RBL Bank\nCongratulations! Your RBL Credit Card limit has been enhanced to Rs. 2,50,000",
    "AU Bank\nEarn 7.5% interest p.a. on AU Savings Account with monthly interest payout!",
    "Jupiter\nWeekly spend insights: You spent ₹6,450 this week across 14 merchants",
    "Fi Money\nSmart Deposit: Save ₹2,000 every week and grow your savings automatically!",
    "Groww\nPurchased 10 shares of TCS at ₹3,850? Track your portfolio on Groww now",
    "Bajaj Finserv\nZero down payment! Buy iPhone on No-Cost EMI starting ₹3,999/month",
    "Navi\nHealth Insurance cover of ₹10,00,000 starting at just ₹235/month! Cashless claims",
    "FamPay\nStreak bonus! Unlock ₹250 gift card by completing 3 tasks before midnight",
    "Amazon Pay\nOrder Confirmed: Refund of ₹1,299 initiated — will be credited in 5-7 business days",
    "Paytm\nMovie Night! Flat ₹200 off on 2 tickets using code MOVIE200 on BookMyShow",
    "PhonePe\nCollect 5 Diwali laddoos & win up to ₹1,001 assured reward!",
    "Google Pay\nRefer a friend to Google Pay & both of you get ₹201 cashback!",
    "PhonePe\nतुमच्यासाठी ₹2,00,000 चे झटपट पर्सनल लोन मंजूर! आजच अर्ज करा",
    "Paytm\nफक्त ₹100 पासून SIP सुरू करा आणि मोठा परतावा मिळवा!",
    "Google Pay\nતમારા માટે ₹5,00,000 ની પ્રી-અપ્રૂવ્ડ લોન તૈયાર છે! અત્યારે જ અરજી કરો",
    "PhonePe\nFlipkart પર ₹500 નું ફ્લેટ ડિસ્કાઉન્ટ! ઓફર આજે રાત્રે સમાપ્ત થાય છે",
    "Paytm\nअभी ₹3,00,000 का इंस्टेंट पर्सनल लोन पाएं! बिना दस्तावेज़ के 2 मिनट में",
    "PhonePe\nSwiggy पर ₹150 की सीधी छूट पाएं! कोड SAVE150 इस्तेमाल करें",
    "CRED\nAapke liye ₹4,00,000 ka instant cash ready hai! Abhi bank mein transfer karein",
    "Paytm\nআপনার জন্য ₹1,50,000 টাকার ইনস্ট্যান্ট লোন প্রস্তুত! এখনই আবেদন করুন",
    "PhonePe\nನಿಮಗಾಗಿ ₹2,50,000 ತ್ವರಿತ ಲೋನ್ ಸಿದ್ಧವಾಗಿದೆ! ಇಂದೇ ಅರ್ಜಿ ಸಲ್ಲಿಸಿ",
    "Google Pay\nమీ కోసం ₹3,00,000 ఇన్‌స్టంట్ లోన్ సిద్ధంగా ఉంది! ఇప్పుడే దరఖాస్తు చేయండి",
]

MULTIBANK_50_TXNS = [
    ("GENUINE_CREDIT", "Your a/c no. XXXXXXXX1234 is credited by Rs.500.00 on 15-12-26 by a/c linked to mobile 98XXXXXX10 (IMPS Ref no 634912345678). -SBI"),
    ("GENUINE_CREDIT", "INR 1,200.00 has been credited to your A/c no. XX4512 on 15/12/2026 at 10:22:11 towards UPI/CR/634912345678/RAHUL/SBIN. Avl Bal INR 18,400.00 -Axis Bank"),
    ("GENUINE_CREDIT", "Dear Customer, your Account XX7890 has been credited with INR 2,500.00 on 15-Dec-26. Info: NEFT-HDFCN26349123456-ACME CORP. Available Balance is INR 42,100.50. -Kotak Bank"),
    ("GENUINE_CREDIT", "Rs.350.00 credited to your Canara Bank A/c XX4321 on 15/12/26 via UPI. RRN 634911223344. Clear Bal: Rs.9,850.00."),
    ("GENUINE_CREDIT", "Your IDFC FIRST Bank A/c XX9081 is credited with INR 750.00 on 15-12-2026 11:05 AM by UPI/634944556677/PRIYA. Updated Bal is INR 14,200.00"),
    ("GENUINE_CREDIT", "RBL Bank: INR 1,500.00 credited to your A/c XX3344 on 15-12-26 via IMPS Ref 634988776655. Available Bal INR 21,500.00."),
    ("GENUINE_CREDIT", "South Indian Bank: Your A/c XX5566 is credited with Rs 450.00 on 15/12/26 via UPI Ref 634912341234. Avl Bal Rs 12,340.00."),
    ("GENUINE_CREDIT", "KVB: A/c XX2211 Cr by Rs.800.00 on 15-12-26 UPI/634955667788. Bal Rs.15,200.00"),
    ("GENUINE_CREDIT", "CUB: Your SB A/c XX8877 Credited Rs.600.00 on 15/12/26. UPI Ref 634999887766. Bal Rs.11,450.00"),
    ("GENUINE_CREDIT", "Karnataka Bank: A/c XX1122 is credited for Rs.1,100.00 on 15-12-26. UPI Ref No 634933221100. Clr Bal Rs.28,900.00"),
    ("GENUINE_CREDIT", "Bandhan Bank: Dear Customer, INR 950.00 has been credited to your A/c XX6655 on 15-12-2026. UPI Ref: 634977665544. Avl Bal: INR 16,300.00"),
    ("GENUINE_CREDIT", "DCB Bank: Rs.2,000.00 credited to A/c XX7744 on 15Dec26 via UPI Ref 634922334455. Bal Rs.35,000.00"),
    ("GENUINE_CREDIT", "TMB: Your A/c XX9900 is credited with Rs.550.00 on 15/12/26 thru UPI Ref 634966554433. Avl Bal Rs.19,200.00"),
    ("GENUINE_CREDIT", "CSB Bank: A/c XX3311 Cr Rs.425.00 on 15-12-26 UPI Ref 634911002299. Bal Rs.8,725.00"),
    ("GENUINE_CREDIT", "Equitas Bank: Rs.1,800.00 credited to A/c XX4488 on 15-12-26 via UPI Ref 634988990011. Avl Bal Rs.22,100.00"),
    ("GENUINE_CREDIT", "Ujjivan SFB: A/c XX5522 credited by Rs.300.00 on 15-12-26 via UPI Ref 634944332211. Bal Rs.6,400.00"),
    ("GENUINE_CREDIT", "Central Bank of India: A/c XX7711 credited with Rs.1,250.00 on 15-12-26 by UPI Ref 634955443322. Bal Rs.17,800.00"),
    ("GENUINE_CREDIT", "UCO Bank: Your A/c XX8833 credited by INR 650.00 on 15-12-26. UPI Ref 634912349876. Avl Bal INR 10,950.00"),
    ("GENUINE_CREDIT", "Bank of Maharashtra: Ac XX2299 credited with Rs.900.00 on 15-12-26. Bal Rs.14,900.00 CR"),
    ("GENUINE_CREDIT", "Punjab & Sind Bank: A/c XX6611 credited for Rs.400.00 on 15-12-26 via UPI Ref 634900112233. Bal Rs.7,200.00"),
    ("GENUINE_CREDIT", "Credited INR 1,000.00 to A/c X4321 on 15-DEC-2026 Ref 634988112233 | RAHUL SHARMA. Bal INR 12,000.00.\n-AU Bank"),
    ("GENUINE_CREDIT", "Cashback of Rs.50.00 credited to Kotak Bank A/c XX7890 on 15-12-26. Avl Bal Rs.11,250.00."),
    ("GENUINE_CREDIT", "PhonePe Business\n₹250 received from Amit Kumar\nInstant settlement to SBI"),
    ("GENUINE_CREDIT", "Google Pay for Business\n₹180 received from Priya\nSettled in HDFC Bank"),
    ("GENUINE_CREDIT", "BharatPe\nReceived ₹500 from Rahul via UPI"),
    ("DEBIT", "Dear Customer, INR 1,450.00 is debited from your HDFC Bank Card x1234 at ZOMATO on 15-Dec-26 20:15. Avl Bal: INR 48,550.00."),
    ("DEBIT", "Alert: You've spent Rs.2,199.00 on your SBI Credit Card ending 5678 at AMAZON PAY on 15/12/26. Avl Limit: Rs.87,801.00."),
    ("DEBIT", "Thank you for using your Axis Bank Credit Card no. XX9012 for INR 3,499.00 at FLIPKART on 15-12-26 19:45 IST. Avl Lmt: INR 1,12,501.00."),
    ("DEBIT", "ICICI Bank Card XX3456 used for Rs 899.00 on 15-Dec-26 on SWIGGY. Avl Lmt: Rs 65,101.00. To dispute, call 18002662."),
    ("DEBIT", "Your Kotak Credit Card xx7890 has been used for Rs.1,299.00 at MYNTRA on 15-12-2026. Avl Credit Limit Rs.74,701.00."),
    ("DEBIT", "You have made a purchase of INR 4,500.00 on your OneCard ending 4321 at CROMA on 15-Dec-26. Available limit: INR 95,500.00."),
    ("DEBIT", "Tank's full! Rs. 210.00 spent at Veer Petroleum, Surat on your SBM One Credit Card xxXX6438. Reward points added. To dispute, click: https://1crd.in/OneCrd/HQL"),
    ("DEBIT", "Your Amex Card ending 1004 was charged INR 6,200.00 at INDIGO AIRLINES on 15/12/2026."),
    ("DEBIT", "Your slice credt card transaction of Rs.188.33 on Amazon is sucessful. Avl limit Rs.14,811.67"),
    ("DEBIT", "Standard Chartered: Transaction of INR 1,850.00 on Credit Card XX2233 at STARBUCKS on 15-12-26."),
    ("DEBIT", "HSBC: Your credit card ending 9988 was used for INR 2,750.00 at UBER INDIA on 15/12/2026. Avl limit INR 1,45,000.00."),
    ("DEBIT", "Bank of Baroda: Rs.500.00 transferred from A/c XX4321 to VPA merchant@ybl via UPI. Ref 634977889900. Bal Rs.12,000.00"),
    ("DEBIT", "Alert! Your AU Bank A/c No. X4321 has been Dr with INR 2,345.00 on 15-DEC-2026 for IMPS-MERCHANT. Avl Bal: INR 18,000.00.\n- AU Bank"),
    ("DEBIT", "Rs 1158 spent@ WWW AMAZON on 15DEC26 from Federal Bank Card XX4321. BAL-Rs.24,500.00"),
    ("DEBIT", "Canara Bank: INR 750.00 has been debited from A/c XXXX5678 towards UPI/DR/634911223344/BLINKIT on 15/12/26. Avl Bal INR 15,250.00"),
    ("DEBIT", "Union Bank: A/c *9012 Debited Rs.320.00 on 15-12-26 by UPI Ref 634933445566. Avl Bal Rs.8,680.00"),
    ("DEBIT", "Federal Bank: Rs 600.00 debited from your A/c XX1234 on 15-Dec-26 towards IMPS/634966778899. Bal Rs 22,400.00"),
    ("DEBIT", "IDFC FIRST Bank: INR 1,100.00 spent on your Credit Card XX5678 at BIGBASKET on 15-12-26. Avl Limit: INR 58,900.00"),
    ("DEBIT", "RBL Bank: Rs.2,400.00 spent on RBL Credit Card XX4455 at RELIANCE DIGITAL on 15-12-26. Avl Limit Rs.47,600.00"),
    ("DEBIT", "AU Bank: Rs.850.00 debited from A/c XX7788 via UPI to swiggy@axisbank on 15-12-26. Ref 634955661122. Bal Rs.14,150.00"),
    ("DEBIT", "BOBCARD ending 4321 used for Rs. 1,999.00 at RELIANCE SMART on 15-12-26. Avl Limit: Rs. 48,001.00."),
    ("DEBIT", "Paytm: Paid ₹150 to Sharma Kirana\nFrom HDFC Bank XX1234"),
    ("GENUINE_CREDIT", "तुमच्या SBI खाते XX4321 मध्ये ₹500 जमा झाले. UPI Ref 634912345678. शिल्लक ₹12,500"),
    ("GENUINE_CREDIT", "તમારા HDFC ખાતા XX4321 માં ₹750 જમા થયા છે. UPI Ref 634912345678. બેલેન્સ ₹14,250"),
    ("DEBIT", "તમારા ખાતા XX4321 માંથી ₹300 ઉધાર થયા છે (SWIGGY). Ref 634912345678. બેલેન્સ ₹13,950"),
]


def _predict_batch(sess: ort.InferenceSession, vocab: dict[str, int], texts: list[str], bs: int = 128):
    preds = []
    confs = []
    for i in range(0, len(texts), bs):
        chunk = texts[i : i + bs]
        tok_list = [wordpiece_tokenize(t, vocab)[0] for t in chunk]
        max_t = max(len(x) for x in tok_list)
        inp = np.zeros((len(chunk), max_t), dtype=np.int64)
        mask = np.zeros((len(chunk), max_t), dtype=np.int64)
        for b, ids in enumerate(tok_list):
            inp[b, : len(ids)] = ids
            mask[b, : len(ids)] = 1
        il = sess.run(["intent_logits"], {"input_ids": inp, "attention_mask": mask})[0]
        shifted = il - il.max(axis=-1, keepdims=True)
        probs = np.exp(shifted)
        probs /= probs.sum(axis=-1, keepdims=True)
        for b in range(len(chunk)):
            idx = int(probs[b].argmax())
            preds.append(idx)
            confs.append(float(probs[b, idx]))
    return preds, confs


def _iter_jsonl(path: Path):
    if not path.is_file():
        return
    with path.open(encoding="utf-8", errors="ignore") as fh:
        for ln in fh:
            if not ln.strip():
                continue
            try:
                yield json.loads(ln)
            except Exception:
                continue


def evaluate_all_ood(onnx_path: Path, vocab_path: Path, ood_dir: Path = OOD_DIR, verbose: bool = True) -> dict:
    vocab_lines = vocab_path.read_text(encoding="utf-8").splitlines()
    vocab = {tok: i for i, tok in enumerate(vocab_lines)}
    sess = ort.InferenceSession(str(onnx_path), providers=["CPUExecutionProvider"])

    results: dict[str, dict] = {}

    # 1. Baseline 50 Real Promos
    preds, confs = _predict_batch(sess, vocab, BASELINE_50_PROMOS)
    fps = [(INTENT_LABELS[p], round(c, 3), t.replace("\n", " | ")) for p, c, t in zip(preds, confs, BASELINE_50_PROMOS) if p in (0, 1)]
    results["baseline_50_promos"] = {
        "total": len(BASELINE_50_PROMOS),
        "false_positives": len(fps),
        "fpr_pct": round(100.0 * len(fps) / len(BASELINE_50_PROMOS), 2),
        "failures": fps[:10],
    }

    # 2. Extended 50 Unseen Promos
    preds, confs = _predict_batch(sess, vocab, EXTENDED_50_UNSEEN_PROMOS)
    fps = [(INTENT_LABELS[p], round(c, 3), t.replace("\n", " | ")) for p, c, t in zip(preds, confs, EXTENDED_50_UNSEEN_PROMOS) if p in (0, 1)]
    results["extended_50_promos"] = {
        "total": len(EXTENDED_50_UNSEEN_PROMOS),
        "false_positives": len(fps),
        "fpr_pct": round(100.0 * len(fps) / len(EXTENDED_50_UNSEEN_PROMOS), 2),
        "failures": fps[:10],
    }

    # 3. Diverse 50 Multi-Bank Transactions
    mb_texts = [t for _, t in MULTIBANK_50_TXNS]
    mb_exp = [0 if lbl == "GENUINE_CREDIT" else 1 for lbl, _ in MULTIBANK_50_TXNS]
    preds, confs = _predict_batch(sess, vocab, mb_texts)
    mb_ok = sum(1 for p, e in zip(preds, mb_exp) if p == e)
    mb_errs = [(INTENT_LABELS[e], INTENT_LABELS[p], round(c, 3), t.replace("\n", " | ")) for e, p, c, t in zip(mb_exp, preds, confs, mb_texts) if p != e]
    results["multibank_50_txns"] = {
        "total": len(mb_texts),
        "correct": mb_ok,
        "accuracy_pct": round(100.0 * mb_ok / len(mb_texts), 2),
        "failures": mb_errs[:10],
    }

    # 4. junioralive_ood.jsonl (REAL Indian telecom promo SMS!)
    jun_spam = [r["text"] for r in _iter_jsonl(ood_dir / "junioralive_ood.jsonl") if r.get("label") == "spam"]
    if jun_spam:
        preds, confs = _predict_batch(sess, vocab, jun_spam)
        j_fps = [(INTENT_LABELS[p], round(c, 3), t[:90]) for p, c, t in zip(preds, confs, jun_spam) if p in (0, 1)]
        results["junioralive_real_promos_ood"] = {
            "total": len(jun_spam),
            "false_positives": len(j_fps),
            "fpr_pct": round(100.0 * len(j_fps) / len(jun_spam), 2),
            "failures": j_fps[:8],
        }

    # 5. finnai_v4_test_sms.jsonl (non-parser Indian INR SMS)
    fin_texts, fin_exp = [], []
    for r in _iter_jsonl(ood_dir / "finnai_v4_test_sms.jsonl"):
        g = r.get("gold") or {}
        gt = str(g.get("type") or "").upper()
        if gt == "INCOME":
            fin_texts.append(r["sms"]); fin_exp.append(0)
        elif gt in ("EXPENSE", "CREDIT"):
            fin_texts.append(r["sms"]); fin_exp.append(1)
        elif not g:
            fin_texts.append(r["sms"]); fin_exp.append(-1)  # non-txn (2/3/4)
    if fin_texts:
        preds, _ = _predict_batch(sess, vocab, fin_texts)
        ok = sum(1 for p, e in zip(preds, fin_exp) if (p == e if e >= 0 else p in (2, 3, 4)))
        neg_tot = sum(1 for e in fin_exp if e < 0)
        neg_fp = sum(1 for p, e in zip(preds, fin_exp) if e < 0 and p in (0, 1))
        results["finnai_v4_test_ood"] = {
            "total": len(fin_texts),
            "correct": ok,
            "accuracy_pct": round(100.0 * ok / len(fin_texts), 2),
            "neg_total": neg_tot,
            "neg_fp": neg_fp,
            "neg_fpr_pct": round(100.0 * neg_fp / max(1, neg_tot), 2),
        }

    # 6. tarizvi_test_ood.jsonl (500 unseen templates + unseen merchants)
    tz_texts, tz_exp = [], []
    for r in _iter_jsonl(ood_dir / "tarizvi_test_ood.jsonl"):
        d = (r.get("label") or {}).get("direction", "").lower()
        if d in ("credit", "debit"):
            tz_texts.append(r["text"]); tz_exp.append(0 if d == "credit" else 1)
    if tz_texts:
        preds, _ = _predict_batch(sess, vocab, tz_texts)
        ok = sum(1 for p, e in zip(preds, tz_exp) if p == e)
        results["tarizvi_test_ood"] = {
            "total": len(tz_texts),
            "correct": ok,
            "accuracy_pct": round(100.0 * ok / len(tz_texts), 2),
        }

    # 7. Meowniece OOD + Challenge + Qwen2.5 Rephrased
    for name in ("meowniece_test_ood", "meowniece_challenge", "meowniece_test_ood_rephrased", "meowniece_challenge_rephrased"):
        mt, me = [], []
        for r in _iter_jsonl(ood_dir / f"{name}.jsonl"):
            g = r.get("gold") or {}
            fam = (r.get("family") or "").lower()
            if fam in ("failed_txn", "otp", "bill_due", "scheduled_debit", "balance_info", "promo") or not g.get("is_transaction"):
                mt.append(r["sms"]); me.append(-1)
            else:
                tt = (g.get("type") or "").lower()
                if tt in ("credit", "debit"):
                    mt.append(r["sms"]); me.append(0 if tt == "credit" else 1)
        if mt:
            preds, _ = _predict_batch(sess, vocab, mt)
            ok = sum(1 for p, e in zip(preds, me) if (p == e if e >= 0 else p in (2, 3, 4)))
            neg_tot = sum(1 for e in me if e < 0)
            neg_fp = sum(1 for p, e in zip(preds, me) if e < 0 and p in (0, 1))
            results[name] = {
                "total": len(mt),
                "correct": ok,
                "accuracy_pct": round(100.0 * ok / len(mt), 2),
                "neg_fp": neg_fp,
                "neg_total": neg_tot,
            }

    # 8. akshar2324/txnparse (52 Indian banks)
    tp_path = ood_dir / "txnparse_bank_sms_samples.json"
    if tp_path.is_file():
        tp = json.loads(tp_path.read_text(encoding="utf-8", errors="ignore"))
        tt, te = [], []
        for c in tp.get("cases", []):
            cls = ((c.get("expected") or {}).get("classification") or "").lower()
            sms = (c.get("sms") or "").strip()
            if not sms:
                continue
            if cls in ("credit", "refund", "cashback", "cash_deposit"):
                tt.append(sms); te.append(0)
            elif cls in ("debit", "cash_withdrawal"):
                tt.append(sms); te.append(1)
            elif cls in ("ignore", "pending", "bill_statement", "card_payment"):
                tt.append(sms); te.append(-1)
        if tt:
            preds, _ = _predict_batch(sess, vocab, tt)
            ok = sum(1 for p, e in zip(preds, te) if (p == e if e >= 0 else p in (2, 3, 4)))
            neg_tot = sum(1 for e in te if e < 0)
            neg_fp = sum(1 for p, e in zip(preds, te) if e < 0 and p in (0, 1))
            results["txnparse_52_banks_ood"] = {
                "total": len(tt),
                "correct": ok,
                "accuracy_pct": round(100.0 * ok / len(tt), 2),
                "neg_fp": neg_fp,
                "neg_total": neg_tot,
            }

    # 9. harshsingh_fixtures.jsonl (67 real-inbox fixtures)
    ht, he = [], []
    for r in _iter_jsonl(ood_dir / "harshsingh_fixtures.jsonl"):
        exp = r.get("expect") or {}
        st = (exp.get("status") or "").lower()
        txt = (r.get("text") or "").strip()
        if not txt:
            continue
        if st == "ignored":
            ht.append(txt); he.append(-1)
        elif st == "parsed":
            d = (exp.get("direction") or "").lower()
            if d in ("credit", "debit"):
                ht.append(txt); he.append(0 if d == "credit" else 1)
    if ht:
        preds, _ = _predict_batch(sess, vocab, ht)
        ok = sum(1 for p, e in zip(preds, he) if (p == e if e >= 0 else p in (2, 3, 4)))
        neg_tot = sum(1 for e in he if e < 0)
        neg_fp = sum(1 for p, e in zip(preds, he) if e < 0 and p in (0, 1))
        results["harshsingh_real_inbox_ood"] = {
            "total": len(ht),
            "correct": ok,
            "accuracy_pct": round(100.0 * ok / len(ht), 2),
            "neg_fp": neg_fp,
            "neg_total": neg_tot,
        }

    # 10. akhilnarang/bank-sms-parser (MIT — 18 Indian banks/cards real fixtures!)
    ak_t, ak_e = [], []
    for r in _iter_jsonl(ood_dir / "akhilnarang_fixtures.jsonl"):
        txt = (r.get("text") or "").strip()
        fname = (r.get("file") or "").lower()
        if not txt:
            continue
        if r.get("is_negative") or any(k in fname for k in ("declined", "failed", "payment_received", "neft_completion", "mandate", "reminder", "otp", "statement", "due")):
            ak_t.append(txt); ak_e.append(-1)
        elif any(k in fname for k in ("credit", "cashback", "refund", "reversal", "deposit")):
            ak_t.append(txt); ak_e.append(0)
        elif any(k in fname for k in ("debit", "spend", "withdrawal", "fee", "emi", "charge", "purchase", "atm")):
            ak_t.append(txt); ak_e.append(1)
    if ak_t:
        preds, _ = _predict_batch(sess, vocab, ak_t)
        ok = sum(1 for p, e in zip(preds, ak_e) if (p == e if e >= 0 else p in (2, 3, 4)))
        neg_tot = sum(1 for e in ak_e if e < 0)
        neg_fp = sum(1 for p, e in zip(preds, ak_e) if e < 0 and p in (0, 1))
        results["akhilnarang_18_banks_ood"] = {
            "total": len(ak_t),
            "correct": ok,
            "accuracy_pct": round(100.0 * ok / len(ak_t), 2),
            "neg_fp": neg_fp,
            "neg_total": neg_tot,
        }

    # 11. CashBuddy labelled_v1.csv (3 clean sub-metrics per Checker Round-1!)
    cb_path = ood_dir / "cashbuddy_labelled_v1.csv"
    if cb_path.is_file():
        bank_t, bank_e, neg_t, app_t = [], [], [], []
        with cb_path.open(encoding="utf-8", errors="ignore") as fh:
            for r in csv.DictReader(fh):
                rid = int(r["id"])
                txt = (r["text"] or "").strip()
                act = (r["ground_truth_action"] or "").upper()
                etype = (r["expected_type"] or "").upper()
                if act == "IGNORE":
                    neg_t.append(txt)
                elif rid <= 50 and etype in ("CREDIT", "DEBIT"):
                    bank_t.append(txt); bank_e.append(0 if etype == "CREDIT" else 1)
                elif 51 <= rid <= 65:
                    app_t.append(txt)
        p_b, _ = _predict_batch(sess, vocab, bank_t)
        p_n, _ = _predict_batch(sess, vocab, neg_t)
        p_a, _ = _predict_batch(sess, vocab, app_t)
        b_ok = sum(1 for p, e in zip(p_b, bank_e) if p == e)
        n_fp = sum(1 for p in p_n if p in (0, 1))
        a_det = sum(1 for p in p_a if p in (0, 1))
        results["cashbuddy_labelled_v1_ood"] = {
            "bank_sms_acc_pct": round(100.0 * b_ok / max(1, len(bank_t)), 2),
            "bank_sms_correct": f"{b_ok}/{len(bank_t)}",
            "promo_job_otp_fp": n_fp,
            "promo_job_otp_total": len(neg_t),
            "promo_job_otp_fpr_pct": round(100.0 * n_fp / max(1, len(neg_t)), 2),
            "consumer_app_receipt_detected": f"{a_det}/{len(app_t)}",
        }

    # 12. gandharvbakshi/SMS-dataset-sample-10k (MIT — 1,302 skeleton-disjoint REAL Indian inbox SMS!)
    gn_t, gn_e = [], []
    for r in _iter_jsonl(ood_dir / "gandharv_real_indian_sms_ood.jsonl"):
        txt = (r.get("text") or "").strip()
        if not txt:
            continue
        it = int(r.get("intent", 3))
        gn_t.append(txt)
        gn_e.append(it if it in (0, 1) else -1)
    if gn_t:
        preds, _ = _predict_batch(sess, vocab, gn_t)
        ok = sum(1 for p, e in zip(preds, gn_e) if (p == e if e >= 0 else p in (2, 3, 4)))
        neg_tot = sum(1 for e in gn_e if e < 0)
        neg_fp = sum(1 for p, e in zip(preds, gn_e) if e < 0 and p in (0, 1))
        results["gandharv_real_indian_sms_ood"] = {
            "total": len(gn_t),
            "correct": ok,
            "accuracy_pct": round(100.0 * ok / len(gn_t), 2),
            "neg_fp": neg_fp,
            "neg_total": neg_tot,
            "neg_fpr_pct": round(100.0 * neg_fp / max(1, neg_tot), 2),
        }

    # 13. shariul-islam/bengali-sms-smishing-dataset (MIT — 1,192 held-out BN/Banglish/CodeMix SMS!)
    sh_t = [r["text"] for r in _iter_jsonl(ood_dir / "shariul_bengali_smish_ood.jsonl") if (r.get("text") or "").strip()]
    if sh_t:
        preds, _ = _predict_batch(sess, vocab, sh_t)
        sh_fp = sum(1 for p in preds if p in (0, 1))
        results["shariul_bengali_smish_ood"] = {
            "total": len(sh_t),
            "false_positives": sh_fp,
            "fpr_pct": round(100.0 * sh_fp / len(sh_t), 2),
        }

    # 14. Wide OSS Android UPI App Notifications OOD (kharcha-core, Delfrost/PayUp, riteshsahu/soundbox, UPIAwaaz!)
    wo_t, wo_e = [], []
    for r in _iter_jsonl(ood_dir / "wide_oss_upi_notifications_ood.jsonl"):
        txt = (r.get("text") or "").strip()
        if not txt:
            continue
        it = int(r.get("intent", 3))
        wo_t.append(txt)
        wo_e.append(it if it in (0, 1) else -1)
    if wo_t:
        preds, confs = _predict_batch(sess, vocab, wo_t)
        ok = sum(1 for p, e in zip(preds, wo_e) if (p == e if e >= 0 else p in (2, 3, 4)))
        neg_tot = sum(1 for e in wo_e if e < 0)
        neg_fp = sum(1 for p, e in zip(preds, wo_e) if e < 0 and p in (0, 1))
        wo_errs = [(e, INTENT_LABELS[p], round(c, 3), t.replace("\n", " | ")[:90]) for e, p, c, t in zip(wo_e, preds, confs, wo_t) if not (p == e if e >= 0 else p in (2, 3, 4))]
        results["wide_oss_upi_notifications_ood"] = {
            "total": len(wo_t),
            "correct": ok,
            "accuracy_pct": round(100.0 * ok / len(wo_t), 2),
            "neg_fp": neg_fp,
            "neg_total": neg_tot,
            "failures": wo_errs[:8],
        }

    # 15. PaySpeak Real Production Cloudflare D1 Reports OOD (100% HELD OUT — super.money + GPay + GSMCBL!)
    d1_rows = list(_iter_jsonl(ood_dir / "payspeak_d1_production_reports_ood.jsonl"))
    if d1_rows:
        d1_t = [r["text"] for r in d1_rows]
        d1_e = [int(r["intent"]) if int(r["intent"]) in (0, 1) else -1 for r in d1_rows]
        preds, confs = _predict_batch(sess, vocab, d1_t)
        ok = sum(1 for p, e in zip(preds, d1_e) if (p == e if e >= 0 else p in (2, 3, 4)))
        neg_tot = sum(1 for e in d1_e if e < 0)
        neg_fp = sum(1 for p, e in zip(preds, d1_e) if e < 0 and p in (0, 1))
        d1_errs = [(r["id"], r["app"], INTENT_LABELS[p], round(c, 3)) for r, e, p, c in zip(d1_rows, d1_e, preds, confs) if not (p == e if e >= 0 else p in (2, 3, 4))]
        results["payspeak_d1_reports_ood"] = {
            "total": len(d1_t),
            "correct": ok,
            "accuracy_pct": round(100.0 * ok / len(d1_t), 2),
            "neg_fp": neg_fp,
            "neg_total": neg_tot,
            "failures": d1_errs,
        }

    # 16. Credit Card (Debit + Credit/Refund) & Multi-Currency (USD/EUR/GBP/AED/SGD/JPY) OOD Suite (v12!)
    cc_rows = list(_iter_jsonl(ood_dir / "credit_card_multicurrency_ood.jsonl"))
    if cc_rows:
        cc_t = [r["text"] for r in cc_rows]
        cc_e = [int(r["intent"]) if int(r["intent"]) in (0, 1) else -1 for r in cc_rows]
        preds, confs = _predict_batch(sess, vocab, cc_t)
        ok = sum(1 for p, e in zip(preds, cc_e) if (p == e if e >= 0 else p in (2, 3, 4)))
        neg_tot = sum(1 for e in cc_e if e < 0)
        neg_fp = sum(1 for p, e in zip(preds, cc_e) if e < 0 and p in (0, 1))
        cc_errs = [(r.get("category", ""), e, INTENT_LABELS[p], round(c, 3), r["text"][:80]) for r, e, p, c in zip(cc_rows, cc_e, preds, confs) if not (p == e if e >= 0 else p in (2, 3, 4))]
        results["credit_card_multicurrency_ood"] = {
            "total": len(cc_t),
            "correct": ok,
            "accuracy_pct": round(100.0 * ok / len(cc_t), 2),
            "neg_fp": neg_fp,
            "neg_total": neg_tot,
            "failures": cc_errs,
        }

    if verbose:
        print(f"\n================ HELD-OUT OOD BENCHMARK REPORT ({onnx_path.name}) ================")
        for k, v in results.items():
            summary = {kk: vv for kk, vv in v.items() if kk != "failures"}
            print(f"  {k:32s}: {summary}")
            for fail in v.get("failures", [])[:5]:
                print(f"     [FAIL] {fail}")
    return results


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--onnx", type=Path, default=Path("ml/payment_ner/dist/payment_ner.int8.onnx"))
    ap.add_argument("--vocab", type=Path, default=Path("ml/payment_ner/dist/vocab.txt"))
    args = ap.parse_args()
    evaluate_all_ood(args.onnx, args.vocab)
