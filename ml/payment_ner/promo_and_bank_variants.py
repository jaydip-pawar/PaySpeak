#!/usr/bin/env python3
"""High-diversity v10 Indian multi-bank, 16-category promotional push, and contrastive minimal-pair generators.

Designed with **family-stratified template-disjoint splits** (`split="train"` vs `split="val"` / `"cal"`):
  - EVERY promo category, EVERY Indic language (EN, Hinglish, Hindi, Marathi, Gujarati, Bengali, Kannada, Telugu),
    EVERY Indian bank/card format, and EVERY contrastive hard-negative family has MULTIPLE distinct phrasing
    templates: train gets the primary templates, val gets strictly unseen held-out phrasings, and cal gets
    strictly unseen calibration phrasings.
  - Zero template leakage between train/val/cal, AND zero concept/language starvation in train!
"""

from __future__ import annotations

import random


PROMO_APPS = [
    "PhonePe", "PhonePe Business", "Google Pay", "Google Pay for Business", "Paytm", "Paytm for Business",
    "BharatPe", "BHIM", "Amazon Pay", "CRED", "MobiKwik", "super.money", "Navi", "FamPay", "Slice",
    "Jupiter", "Fi Money", "Tata Neu", "Flipkart", "Groww", "Bajaj Finserv", "Airtel Thanks", "MyJio",
    "JioFinance", "HDFC Bank", "ICICI Bank", "Axis Bank", "SBI", "YONO SBI", "Kotak 811",
    "IndusInd Bank", "IDFC FIRST Bank", "RBL Bank", "AU Bank", "OneCard", "SBI Card", "BOBCARD",
]

PROMO_MERCHANTS = [
    "Amazon", "Flipkart", "Swiggy", "Zomato", "MakeMyTrip", "Goibibo", "Myntra", "Blinkit", "Zepto",
    "BigBasket", "Croma", "Reliance Digital", "BookMyShow", "Uber", "Ola", "IRCTC", "Airtel", "Jio",
    "Vi", "Tata Play", "Apollo Pharmacy", "Dominos", "KFC", "Ajio", "Nykaa", "Monte Carlo", "DMart",
]

PROMO_AMOUNTS = [
    "10", "25", "40", "50", "75", "99", "100", "150", "199", "200", "201", "250", "299", "399", "500",
    "501", "538", "750", "899", "1,000", "1,499", "1,500", "2,000", "2,500", "3,282", "5,000", "7,500",
    "10,000", "15,000", "25,000", "30,000", "50,000", "60,000", "1,00,000", "1,50,000", "2,00,000",
    "2,50,000", "3,00,000", "5,00,000", "8,00,000", "10,00,000", "15,00,000",
]

CAMPAIGN_NOUNS = [
    "PhonePe Switch", "Grab Deals", "SmartBuy", "Regalia Gold", "Millennia", "Pixel Play", "SimplyCLICK",
    "Edge CSB RuPay", "Nifty 500 Momentum", "Large Cap Direct", "Flexi Cap Fund", "SuperCard",
    "Great Indian Festival", "Big Billion Days", "End of Reason Sale", "Freedom Sale", "Festive Bonanza",
    "SuperCoins", "CRED Coins", "NeuCoins", "FamCoins", "Fi-Coins", "Navi Coins", "Bajaj Coins",
    "Cashback Points", "SuperCash", "Jumbo Loan", "Xpress Loan", "CRED Cash", "Insta EMI Card",
    "ZIP Pay Later", "Postpaid Mini", "UPI Lite", "SmartWealth", "Gold Locker", "24K Digital Gold",
]


def _pick_from_family(rng: random.Random, family_dict: dict[str, list], split: str):
    """Pick from strictly disjoint train/val/cal phrasing pools inside a chosen semantic family."""
    pool = family_dict.get(split) or family_dict["train"]
    return rng.choice(pool)


def make_promo_push(rng: random.Random, split: str = "train") -> dict:
    """16-Category Indian UPI, Bank & Super-App Promotional Push Generator (EN + Hinglish + 7 Indic scripts).
    Each family has strictly disjoint train / val / cal phrasings so every language & category is learned AND tested OOD."""
    app = rng.choice(PROMO_APPS)
    m = rng.choice(PROMO_MERCHANTS)
    amt = rng.choice(PROMO_AMOUNTS)
    amt2 = rng.choice(["100", "200", "299", "500", "1,000", "2,000", "5,000", "10,000"])
    pct = rng.choice(["5", "10", "12", "15", "20", "25", "50"])
    rate = rng.choice(["7.25", "8.5", "9.1", "9.99", "10.5", "12"])
    curr = rng.choice(["₹", "₹ ", "Rs.", "Rs. ", "Rs ", "INR "])
    sep = rng.choice(["\n", ": ", " — ", " - "])
    camp = rng.choice(CAMPAIGN_NOUNS)
    code = rng.choice(["FLY500", "SAVE100", "UPI50", "FESTIVE", "FIRST100", "PAY200", "CRED250", "GOLD50"])
    pts = rng.choice(["250", "500", "1,000", "2,500", "5,000"])
    cnt = rng.randint(3, 45)
    acct = f"XX{rng.randint(1000, 9999)}"
    dt = rng.choice(["15-Dec-26", "20-Dec-26", "31-Dec-26", "tomorrow", "midnight", "tonight"])
    bk = rng.choice(["HDFC Bank", "SBI", "ICICI Bank", "Axis Bank", "Kotak Bank"])

    families = [
        # 1. Cashback offers
        {
            "train": [
                f"{app}{sep}Get {curr}{amt} cashback on your electricity bill payment today!",
                f"{app}{sep}Flat {curr}{amt} cashback on your first UPI Lite payment of {curr}{amt2}",
                f"{app}{sep}Flat {curr}{amt} back on min order {curr}{amt2} via {app} UPI",
                f"{app}{sep}Get up to {pct}% cashback up to {curr}{amt} on {m} using {app}!",
                f"{app}{sep}Recharge for {curr}{amt2} & get {curr}{amt} cashback on {m}",
                f"Get {pct}% Extra Cashback at {m} Outlets with your {app} Credit Card. Min. Trxn.: {curr}{amt2}; Max. Cashback: {curr}{amt}.",
                f"{app}{sep}Zero fee credit card bill payment! Pay {curr}{amt2} & get {pts} {camp}",
            ],
            "val": [
                f"{app}{sep}Assured cashback up to {curr}{amt} waiting! Pay {curr}{amt2} via {app} UPI now",
                f"{app}{sep}Flat {curr}{amt} cashback on your next broadband or gas bill payment",
            ],
            "cal": [
                f"{app}{sep}{curr}{amt} cashback unlocked on your next {m} order! Tap to apply",
            ],
        },
        # 2. Scratch cards, vouchers & gamification
        {
            "train": [
                f"{app}{sep}Send {curr}1 to your friend & get assured cashback up to {curr}{amt}!",
                f"{app}{sep}Pay 3 friends {curr}{amt2} or more to earn up to {curr}{amt} cashback",
                f"{app}{sep}Scratch card unlocked! Win up to {curr}{amt} before {dt}",
                f"{app}{sep}Hurry! {curr}{amt} cashback voucher added to your account. Use before {dt}!",
                f"{app}{sep}You have unlocked {curr}{amt} off on {camp}. Shop now!",
                f"{app}{sep}{curr}{amt} credited as FREE UNLIMITED Cash Points in your account! Last 2 days",
            ],
            "val": [
                f"{app}{sep}Send {curr}{amt2} using {app} UPI and stand a chance to win {curr}{amt} daily!",
                f"{app}{sep}Spin to win {curr}{amt} guaranteed rewards! Tap to play now",
            ],
            "cal": [
                f"{app}{sep}Collect 5 festive stamps & win {curr}{amt} cashback directly!",
            ],
        },
        # 3. Pre-approved loans & instant cash
        {
            "train": [
                f"{app}{sep}Instant Personal Loan up to {curr}{amt} approved for you. Apply in 2 mins!",
                f"{app}{sep}Get a personal loan of {curr}{amt} with instant disbursal and zero paperwork",
                f"{app}{sep}Get instant cash of {curr}{amt} in your bank account in 60 seconds",
                f"{app}{sep}Congratulations! Instant Cash Loan of {curr}{amt} is ready for transfer to your bank account",
                f"{app}{sep}Pre-approved {camp} of {curr}{amt} on your {app} Credit Card! Disbursal in 10 sec.",
                f"{app}{sep}Instant Personal Loan up to {curr}{amt} credited to your bank in 3 seconds! T&C apply",
                f"{app}{sep}Borrow up to {curr}{amt} instantly at 0% interest for 1 month!",
            ],
            "val": [
                f"{app}{sep}Easy Business Loan up to {curr}{amt} at low interest! Apply today",
                f"{app}{sep}Your pre-approved Personal Loan of {curr}{amt} is just 1 click away!",
            ],
            "cal": [
                f"{app}{sep}Pre-qualified for {curr}{amt} personal loan at {rate}% p.a. No income proof needed",
            ],
        },
        # 4. Card upgrades, SmartEMI & limits
        {
            "train": [
                f"{app}{sep}Upgrade to {app} {camp} Credit Card with {curr}{amt} welcome voucher!",
                f"{app}{sep}Lifetime Free RuPay Credit Card on UPI! Limit up to {curr}{amt}. Apply now",
                f"{app}{sep}Activate your {app} Debit Card & get {curr}{amt} {m} voucher!",
                f"{app}{sep}Your {camp} limit of {curr}{amt} is approved! Shop at 0% down payment",
                f"UPDATE : You can convert your Credit Card {acct} outstanding bill of {curr}{amt} into SmartEMI of {curr}{amt2} + GST",
                f"{app}{sep}Your {app} Postpaid limit of {curr}{amt} is ready to activate!",
                f"{app}{sep}ZIP Pay Later limit of {curr}{amt} waiting for you. Activate now!",
            ],
            "val": [
                f"{app}{sep}Convert your recent {m} purchase of {curr}{amt} into easy No-Cost EMI starting {curr}{amt2}/month",
                f"{app}{sep}Congratulations! Your {app} Credit Card limit has been enhanced to {curr}{amt}",
            ],
            "cal": [
                f"{app}{sep}Enjoy {curr}{amt} welcome gift card on {m} {app} Credit Card! Zero joining fee",
            ],
        },
        # 5. SIP / NFO / Gold / FD / Savings interest
        {
            "train": [
                f"{app}{sep}Start SIP with just {curr}{amt}/month and build wealth!",
                f"{app}{sep}Start Mutual Fund SIP at {curr}{amt} only. Zero commission!",
                f"{app}{sep}NFO Alert: Invest starting {curr}{amt} in {camp} Index Fund",
                f"{app}{sep}Invest {curr}{amt2} in Digital Gold and get {curr}{amt} extra gold FREE!",
                f"{app}{sep}Your gold worth {curr}{amt} is waiting! Buy 24K Digital Gold now",
                f"{app}{sep}Earn {rate}% interest on your {curr}{amt} investment with {app}!",
                f"{app}{sep}Earn up to {rate}% p.a. interest paid monthly on your Savings Account!",
            ],
            "val": [
                f"{app}{sep}Book Fixed Deposit of {curr}{amt} at {rate}% p.a. returns today!",
                f"{app}{sep}Smart Deposit: Save {curr}{amt} every week and grow your savings automatically!",
            ],
            "cal": [
                f"{app}{sep}IPO Alert: Apply for upcoming IPO lot starting {curr}{amt} via UPI ASBA",
            ],
        },
        # 6. Flights / Shopping / Card discounts / Rent / Prepaid recharge
        {
            "train": [
                f"{app}{sep}Save {curr}{amt} on flight bookings with {camp}!",
                f"{app}{sep}Enjoy {curr}{amt} off on {m} flights with {app} Card.",
                f"{app}{sep}Book train tickets & get {curr}{amt} instant discount. Zero convenience fee!",
                f"{app}{sep}{camp}: Save up to {curr}{amt} with {app} Credit Card!",
                f"{app}{sep}{camp}: Flat {curr}{amt} instant discount on {m} using {app} Credit Card",
                f"{app}{sep}Flat {curr}{amt} off on {m} orders above {curr}{amt2}! Use code {code}",
                f"{app}{sep}Pay your rent of {curr}{amt} with credit card & earn reward points",
                f"{app}{sep}Your prepaid plan expires {dt}! Recharge {curr}{amt} pack for 2GB/day data",
                f"{app}{sep}Alert! 90% daily data used. Recharge {curr}{amt} pack to continue high-speed internet",
            ],
            "val": [
                f"{app}{sep}Save {pct}% up to {curr}{amt} on hotel & flight bookings using {app} Card!",
                f"{app}{sep}Your mobile pack ends {dt}! Recharge {curr}{amt} now for unlimited calls & 2GB/day",
            ],
            "cal": [
                f"{app}{sep}Festive deal: Get {curr}{amt} instant discount on {m} with {app} Debit Card!",
            ],
        },
        # 7. Referrals & loyalty coins
        {
            "train": [
                f"{app}{sep}Invite friends to {app} and earn {curr}{amt} each!",
                f"{app}{sep}Invite 5 friends and get {curr}{amt} directly in your wallet!",
                f"{app}{sep}{curr}{amt} {camp} credited to your account! Redeem on {m}",
                f"{app}{sep}You earned {pts} {camp} worth {curr}{amt}! Redeem before {dt}",
                f"{app}{sep}Exclusive Offer! Earn 3X Reward Points worth {curr}{amt} on weekend spends.",
                f"{app}{sep}Earn 1% rewards up to {curr}{amt} every month on UPI spends with {camp}!",
                f"{app}{sep}{camp} of {curr}{amt} added! Use it on your next recharge or bill payment",
                f"{app}{sep}{curr}{amt} credited? Check your {app} {camp} now!",
            ],
            "val": [
                f"{app}{sep}Refer a friend & earn {curr}{amt} guaranteed cashback on their first UPI payment",
                f"{app}{sep}{pts} NeuCoins credited to your account — expiring on {dt}!",
            ],
            "cal": [
                f"{app}{sep}Share your referral link and earn up to {curr}{amt} bonus today!",
            ],
        },
        # 8. FASTag / Insurance / CIBIL / UPI Lite / Cart / Job alerts
        {
            "train": [
                f"{app}{sep}FASTag low balance ({curr}{amt2}) — recharge {curr}{amt} now to avoid double toll",
                f"{app}{sep}FASTag low balance alert! Recharge {curr}{amt} immediately before highway travel",
                f"{app}{sep}Bike insurance starting at {curr}{amt}/yr — renew in 60 seconds!",
                f"{app}{sep}Health Insurance cover of {curr}{amt} starting at just {curr}{amt2}/month!",
                f"{app}{sep}Activate UPI Lite today & get {curr}{amt} cashback on first scan & pay!",
                f"{app}{sep}Your CIBIL score is 792! Check free credit report & unlock {curr}{amt} offers",
                f"{app}{sep}Items worth {curr}{amt} waiting in your cart! Complete your order now",
                f"Internshala{sep}Paid Internship — {curr}{amt}/month Remote Role. Apply today!",
            ],
            "val": [
                f"{app}{sep}Low FASTag balance ({curr}{amt2})! Top up {curr}{amt} now for smooth toll transit",
                f"{app}{sep}Price dropped by {curr}{amt} on your wishlist item! Buy before stock runs out",
            ],
            "cal": [
                f"{app}{sep}Car insurance renewal starting at {curr}{amt}/yr! Instant policy download",
            ],
        },
        # 9. Merchant daily summaries & bank settlement alerts (NOT individual incoming payments!)
        {
            "train": [
                f"{app}{sep}Today's total collection: {curr}{amt} from {cnt} payments. Tap to view",
                f"{app}{sep}Daily payment summary: {curr}{amt} collected across {cnt} transactions",
                f"{app}{sep}Weekly spend insights: You spent {curr}{amt} this week across {cnt} merchants",
                f"{app}{sep}{curr}{amt} settled to your {bk} account {acct}",
                f"{app}{sep}Settlement of {curr}{amt} credited to your {bk} A/c {acct}",
                f"{app}{sep}Daily bank settlement of {curr}{amt} processed to {bk} {acct}",
            ],
            "val": [
                f"{app}{sep}Total merchant collection today: {curr}{amt} across {cnt} QR payments",
                f"{app}{sep}Your daily settlement of {curr}{amt} has been moved to {bk} A/c {acct}",
            ],
            "cal": [
                f"{app}{sep}Monthly spend report: You spent {curr}{amt} across {cnt} payments",
            ],
        },
        # 10. Hindi & Hinglish promos
        {
            "train": [
                f"{app}{sep}अभी {curr}{amt} का इंस्टेंट पर्सनल लोन पाएं! बिना दस्तावेज़ के 2 मिनट में",
                f"{app}{sep}{m} पर {curr}{amt} की सीधी छूट पाएं! कोड {code} इस्तेमाल करें",
                f"{app}{sep}सिर्फ {curr}{amt} से SIP शुरू करें और शानदार रिटर्न पाएं!",
                f"{app}{sep}Aapke liye {curr}{amt} ka instant cash ready hai! Abhi bank mein transfer karein",
                f"{app}{sep}Aapke liye {curr}{amt} ka pre-approved personal loan tayyar hai! Abhi apply karein",
            ],
            "val": [
                f"{app}{sep}बधाई हो! {curr}{amt} तक का पर्सनल लोन तुरंत अप्रूव! अभी अप्लाई करें",
                f"{app}{sep}{m} order par flat {curr}{amt} cashback payein! Offer aaj raat khatam",
            ],
            "cal": [
                f"{app}{sep}फ्री क्रेडिट कार्ड और {curr}{amt} का वेलकम वाउचर पाएं!",
            ],
        },
        # 11. Marathi promos (loans + SIP + discounts)
        {
            "train": [
                f"{app}{sep}तुमच्यासाठी {curr}{amt} चे झटपट पर्सनल लोन मंजूर! आजच अर्ज करा",
                f"{app}{sep}फक्त {curr}{amt} पासून SIP सुरू करा आणि मोठा परतावा मिळवा!",
                f"{app}{sep}{m} वर {curr}{amt} ची थेट सूट मिळवा! ऑफर आज रात्री संपेल",
                f"{app}{sep}तुमच्यासाठी {curr}{amt} चा कॅशबॅक ऑफर तयार आहे! आताच पेमेंट करा आणि बक्षीस जिंका",
            ],
            "val": [
                f"{app}{sep}फक्त २ मिनिटांत {curr}{amt} पर्यंत झटपट लोन मिळवा! कोणतीही कागदपत्रे नाहीत",
                f"{app}{sep}दरमहा फक्त {curr}{amt} गुंतवा आणि म्युच्युअल फंड SIP सुरू करा!",
            ],
            "cal": [
                f"{app}{sep}{m} शॉपिंगवर {curr}{amt} पर्यंत फ्लॅट डिस्काउंट! कोड {code} वापरा",
            ],
        },
        # 12. Gujarati promos (loans + SIP + discounts)
        {
            "train": [
                f"{app}{sep}તમારા માટે {curr}{amt} ની પ્રી-અપ્રૂવ્ડ લોન તૈયાર છે! અત્યારે જ અરજી કરો",
                f"{app}{sep}{m} પર {curr}{amt} નું ફ્લેટ ડિસ્કાઉન્ટ! ઓફર આજે રાત્રે સમાપ્ત થાય છે",
                f"{app}{sep}માત્ર {curr}{amt} થી SIP શરૂ કરો અને વધારે વળતર મેળવો!",
                f"{app}{sep}તમારા માટે {curr}{amt} ઇન્સ્ટન્ટ કેશબેક ઓફર! આજે જ UPI પેમેન્ટ કરો",
            ],
            "val": [
                f"{app}{sep}અભિનંદન! {curr}{amt} સુધીની ઇન્સ્ટન્ટ પર્સનલ લોન મંજૂર! તરત અરજી કરો",
                f"{app}{sep}{m} ઓર્ડર પર {curr}{amt} ની સીધી બચત! કોડ {code} વાપરો",
            ],
            "cal": [
                f"{app}{sep}આજે જ {curr}{amt} થી ડિજિટલ ગોલ્ડ ખરીદો અને ફ્રી બોનસ મેળવો!",
            ],
        },
        # 13. Bengali promos
        {
            "train": [
                f"{app}{sep}আপনার জন্য {curr}{amt} টাকার ইনস্ট্যান্ট লোন প্রস্তুত! এখনই আবেদন করুন",
                f"{app}{sep}{m}-এ {curr}{amt} টাকা ফ্ল্যাট ডিসকাউন্ট পান! অফার আজ রাতেই শেষ",
                f"{app}{sep}মাত্র {curr}{amt} টাকা থেকে SIP শুরু করুন এবং ক্যাশব্যাক জিতুন!",
            ],
            "val": [
                f"{app}{sep}অভিনন্দন! {curr}{amt} টাকার প্রি-অ্যাপ্রুভড পার্সোনাল লোন এখনই নিন",
            ],
            "cal": [
                f"{app}{sep}{m} শপিংয়ে {curr}{amt} টাকা ক্যাশব্যাক অফার! কোড {code} ব্যবহার করুন",
            ],
        },
        # 14. Kannada promos (ensures Kannada promos are IN train AND val AND cal!)
        {
            "train": [
                f"{app}{sep}ನಿಮಗಾಗಿ {curr}{amt} ತ್ವರಿತ ಲೋನ್ ಸಿದ್ಧವಾಗಿದೆ! ಇಂದೇ ಅರ್ಜಿ ಸಲ್ಲಿಸಿ",
                f"{app}{sep}ನಿಮಗಾಗಿ {curr}{amt} ಪರ್ಸನಲ್ ಲೋನ್ ಅನುಮೋದಿಸಲಾಗಿದೆ! 2 ನಿಮಿಷದಲ್ಲಿ ಅರ್ಜಿ ಸಲ್ಲಿಸಿ",
                f"{app}{sep}{m} ನಲ್ಲಿ {curr}{amt} ಫ್ಲಾಟ್ ಡಿಸ್ಕೌಂಟ್ ಪಡೆಯಿರಿ! ಇಂದೇ ಶಾಪಿಂಗ್ ಮಾಡಿ",
                f"{app}{sep}ಕೇವಲ {curr}{amt} ಇಂದ SIP ಪ್ರಾರಂಭಿಸಿ ಮತ್ತು ಕ್ಯಾಶ್‌ಬ್ಯಾಕ್ ಗೆಲ್ಲಿರಿ!",
            ],
            "val": [
                f"{app}{sep}ಅಭಿನಂದನೆಗಳು! {curr}{amt} ವರೆಗೆ ತ್ವರಿತ ಪರ್ಸನಲ್ ಲೋನ್ ಆಫರ್ ಸಿದ್ಧವಾಗಿದೆ! ಈಗಲೇ ಅನ್ವಯಿಸಿ",
            ],
            "cal": [
                f"{app}{sep}{m} ಆರ್ಡರ್‌ನಲ್ಲಿ {curr}{amt} ಕ್ಯಾಶ್‌ಬ್ಯಾಕ್ ಪಡೆಯಿರಿ! ಆಫರ್ ಇಂದು ರಾತ್ರಿ ಮುಗಿಯುತ್ತದೆ",
            ],
        },
        # 15. Telugu promos (ensures Telugu promos are IN train AND val AND cal!)
        {
            "train": [
                f"{app}{sep}మీ కోసం {curr}{amt} ఇన్‌స్టంట్ లోన్ సిద్ధంగా ఉంది! ఇప్పుడే దరఖాస్తు చేయండి",
                f"{app}{sep}మీ కోసం {curr}{amt} పర్సనల్ లోన్ ఆమోదించబడింది! 2 నిమిషాల్లో అప్లై చేయండి",
                f"{app}{sep}{m} లో {curr}{amt} ఫ్లాట్ డిస్కౌంట్ పొందండి! ఆఫర్ ఈ రాత్రి ముగుస్తుంది",
                f"{app}{sep}కేవలం {curr}{amt} తో SIP ప్రారంభించండి మరియు క్యాష్‌బ్యాక్ గెలుచుకోండి!",
            ],
            "val": [
                f"{app}{sep}అభినందనలు! {curr}{amt} వరకు ప్రీ-అప్రూవ్డ్ లోన్ ఆఫర్ సిద్ధం! ఇప్పుడే దరఖాస్తు చేయండి",
            ],
            "cal": [
                f"{app}{sep}{m} ఆర్డర్‌పై {curr}{amt} క్యాష్‌బ్యాక్ పొందండి! కోడ్ {code} వాడండి",
            ],
        },
        # 16. Emoji-heavy Super-App E-Commerce Percentage-Off & Flash Sale Pushes (ZERO ₹/Rs currency symbol!)
        {
            "train": [
                f"👟 Puma ➡️ min {pct}% off 🔥\nAdidas, Reebok min 45% off. End of Season Sale",
                f"⌚ Titan ➡️ flat {pct}% off 🤩\nFastrack ➕ Fossil min 35% off in Festive Sale deals",
                f"👜 Lavie ➡️ min {pct}% off ✨\nCaprese, Allen Solly flat 40% off. EOSS deals",
                f"⏰ Flash sale ➡️ ends 11 PM ⚡\n👕 Levi's ➕ UCB ➡️ min {pct}% off",
                f"🟩🟩🟩🟩⬜⬜⬜⬜\n{pct}% SALE ending soon. Lowest prices on {m} 📉",
                f"🔥 Steal deals on {app} ➡️ up to {pct}% off! Shop top brands before midnight",
                f"🛍️ Mega EOSS live now! Min {pct}% off on sneakers, watches & fashion on {camp}",
            ],
            "val": [
                f"🕶️ Ray-Ban ➡️ min {pct}% off 🔥\nOakley ➕ Vogue flat 30% off in Season Sale!",
                f"⏳ Tonight's flash deals ➡️ end 9 PM! Min {pct}% off on electronics & apparel",
            ],
            "cal": [
                f"🔥 {pct}% SALE live now! Lowest prices on {m} & {camp} 📉",
            ],
        },
        # 17. Affordable Loans / Low-Interest EMI Push Banners
        {
            "train": [
                f"Affordable loans: EMIs from {curr}{amt} 🎉\nFund big spends with a low interest loan on {app}",
                f"Easy personal loans: EMIs starting {curr}{amt}/month ✨\nInstant approval on {app} with flexible tenure",
                f"{app}{sep}Low interest loans with EMIs from {curr}{amt}! Check eligibility in 30 secs",
            ],
            "val": [
                f"Budget-friendly loans: EMIs from {curr}{amt} 💰\nCover big expenses with low-rate financing on {app}",
            ],
            "cal": [
                f"{app}{sep}Quick cash loans: EMIs starting at {curr}{amt}/mo — zero foreclosure fees!",
            ],
        },
    ]

    fam = rng.choice(families)
    txt = _pick_from_family(rng, fam, split)
    return {"text": txt, "intent": 4, "spans": [], "src": f"promo_push_{split}"}


def make_multibank_real_variant(rng: random.Random, span_fn, rand_amt_fn, rand_bal_fn, rand_name_fn, rand_utr_fn, rand_vpa_fn, split: str = "train") -> dict:
    """Bank-exact multi-bank templates with family-stratified train/val/cal phrasings so EVERY bank
    (Amex, OneCard, BOBCard, Slice, SBI Card, BOB transferred-from, Federal spent@, AU Bank, KVB/CUB/SIB/
    Karnataka/Bandhan/DCB/TMB/CSB/Equitas/Ujjivan/HSBC/SCB/Refunds/Cashback/Marathi/Gujarati) is trained AND tested."""
    amt = rand_amt_fn(rng, small_bias=rng.random() < 0.25)
    bal = rand_bal_fn(rng)
    name = rand_name_fn(rng)
    merch = rng.choice(PROMO_MERCHANTS).upper()
    utr = rand_utr_fn(rng)
    vpa = rand_vpa_fn(rng, name)
    dt = rng.choice(["15-12-26", "15/12/2026", "15-Dec-26", "15Dec26", "16-NOV-26", "2026-12-15"])
    tm = rng.choice(["10:22:11", "19:45:02", "14:05:33 IST", "21:10"])
    acct = f"{rng.choice(['XX', 'X', 'XXXX', '**'])}{rng.randint(1000, 9999)}"
    last4 = acct[-4:]
    curr = rng.choice(["Rs.", "Rs. ", "Rs ", "INR ", "₹"])

    def row(text: str, intent: int, amt_s=amt, snd=None, utr_s=None) -> dict:
        sp = []
        if amt_s:
            s = span_fn(text, amt_s, "AMOUNT")
            if s: sp.append(s)
        if snd:
            s = span_fn(text, snd, "SENDER")
            if s: sp.append(s)
        if utr_s:
            s = span_fn(text, utr_s, "UTR")
            if s: sp.append(s)
        return {"text": text, "intent": intent, "spans": sp, "src": f"multibank_{split}"}

    # Each family has disjoint train / val / cal phrasings!
    families = [
        # BOB "transferred from" DEBIT
        {
            "train": [
                row(f"Bank of Baroda: {curr}{amt} transferred from A/c {acct} to VPA {vpa} via UPI. Ref {utr}. Bal {curr}{bal}", 1, amt, vpa, utr),
                row(f"{curr}{amt} transferred from BOB A/c {acct} to {vpa} on {dt}. UPI Ref {utr}. Avl Bal {curr}{bal}", 1, amt, vpa, utr),
            ],
            "val": [row(f"Dear Customer, {curr}{amt} has been transferred from your BOB A/c {acct} to {vpa} on {dt} Ref {utr}.", 1, amt, vpa, utr)],
            "cal": [row(f"BOB Alert: {curr}{amt} transferred from A/c {acct} via UPI to {vpa}. Ref {utr}. Bal {curr}{bal}", 1, amt, vpa, utr)],
        },
        # Amex "was charged" / "charge of" DEBIT
        {
            "train": [
                row(f"Your Amex Card ending {last4} was charged INR {amt} at {merch} on {dt}.", 1, amt, merch),
                row(f"Alert: A charge of INR {amt} was made on your American Express Card ending {last4} at {merch} on {dt}.", 1, amt, merch),
                row(f"American Express: Card ending {last4} was charged {curr}{amt} at {merch} on {dt}.", 1, amt, merch),
            ],
            "val": [row(f"Amex Alert: INR {amt} was charged on your Amex Card ending {last4} at {merch} on {dt}.", 1, amt, merch)],
            "cal": [row(f"A charge of {curr}{amt} occurred on your American Express Card {acct} at {merch} on {dt}.", 1, amt, merch)],
        },
        # OneCard purchase + "Reward points added" + 1crd.in DEBIT
        {
            "train": [
                row(f"You have made a purchase of INR {amt} on your OneCard ending {last4} at {merch} on {dt}. Available limit: INR {bal}.", 1, amt, merch),
                row(f"Tank's full! {curr}{amt} spent at {merch} on your SBM One Credit Card {acct}. Reward points added. To dispute, click: https://1crd.in/OneCrd/HQL", 1, amt, merch),
                row(f"{curr}{amt} spent at {merch} on your Federal OneCard {acct} on {dt}. Reward points added. Avl limit {curr}{bal}", 1, amt, merch),
            ],
            "val": [row(f"Swipe alert! {curr}{amt} spent at {merch} on your OneCard Credit Card {acct}. Reward points added. https://1crd.in/OneCrd/XYZ", 1, amt, merch)],
            "cal": [row(f"Purchase of {curr}{amt} done on OneCard ending {last4} at {merch} on {dt}. Avl limit {curr}{bal}.", 1, amt, merch)],
        },
        # Slice credit card (including real typos "credt", "sucessful") DEBIT
        {
            "train": [
                row(f"Your slice credt card transaction of {curr}{amt} on {merch} is sucessful. Avl limit {curr}{bal}", 1, amt, merch),
                row(f"Your slice credit card transaction of {curr}{amt} on {merch} is successful. Avl limit {curr}{bal}", 1, amt, merch),
            ],
            "val": [row(f"Slice Card: Transaction of {curr}{amt} at {merch} is sucessful on {dt}. Avl limit {curr}{bal}.", 1, amt, merch)],
            "cal": [row(f"Alert: slice credit card spend of {curr}{amt} on {merch} was successful. Avl limit {curr}{bal}", 1, amt, merch)],
        },
        # AU Bank "has been Dr with" DEBIT & "Credited INR X to A/c" CREDIT
        {
            "train": [
                row(f"Alert! Your AU Bank A/c No. {acct} has been Dr with INR {amt} on {dt} for {utr}-{merch}. Avl Bal: INR {bal}.\n- AU Bank", 1, amt, None, utr),
                row(f"Dr INR {amt} - AU A/c {acct} {dt}\nNEFT DR-{utr} -{merch}\nBal INR {bal}", 1, amt, None, utr),
                row(f"Credited INR {amt} to A/c {acct} on {dt} Ref {utr} | {name}. Bal INR {bal}.\n-AU Bank", 0, amt, name, utr),
            ],
            "val": [row(f"AU Bank Alert: Your A/c No. {acct} has been Dr with {curr}{amt} on {dt} via IMPS-{merch}. Avl Bal {curr}{bal}.", 1, amt)],
            "cal": [row(f"AU Small Finance Bank: Credited {curr}{amt} to A/c {acct} on {dt} Ref {utr} | {name}. Bal {curr}{bal}.", 0, amt, name, utr)],
        },
        # Federal Bank "spent@" + "BAL-Rs." DEBIT
        {
            "train": [
                row(f"Rs {amt} spent@ WWW {merch} on {dt} from Federal Bank Card {acct}. BAL-Rs.{bal}", 1, amt, merch),
                row(f"INR {amt} spent@ {merch} on {dt} using Federal Bank Debit Card {acct}. BAL-INR {bal}", 1, amt, merch),
            ],
            "val": [row(f"Rs.{amt} spent@ {merch} INDIA on {dt} via Federal Bank Card {acct}. BAL-Rs.{bal}", 1, amt, merch)],
            "cal": [row(f"Federal Bank: Rs {amt} spent@ {merch} on {dt} from Card {acct}. Avl Bal Rs.{bal}", 1, amt, merch)],
        },
        # Major Indian Credit Cards (SBI Card, Axis, ICICI, Kotak, SCB, HSBC, BOBCARD, RBL, IDFC, Pluxee) DEBIT
        {
            "train": [
                row(f"Alert: You've spent {curr}{amt} on your SBI Credit Card ending {last4} at {merch} on {dt}. Avl Limit: {curr}{bal}.", 1, amt, merch),
                row(f"Thank you for using your Axis Bank Credit Card no. {acct} for INR {amt} at {merch} on {dt} {tm}. Avl Lmt: INR {bal}.", 1, amt, merch),
                row(f"ICICI Bank Card {acct} used for {curr}{amt} on {dt} on {merch}. Avl Lmt: {curr}{bal}. To dispute, call 18002662.", 1, amt, merch),
                row(f"Your Kotak Credit Card {acct} has been used for {curr}{amt} at {merch} on {dt}. Avl Credit Limit {curr}{bal}.", 1, amt, merch),
                row(f"Standard Chartered: Transaction of INR {amt} on Credit Card {acct} at {merch} on {dt}. Avl Limit INR {bal}.", 1, amt, merch),
                row(f"HSBC: Your credit card ending {last4} was used for INR {amt} at {merch} on {dt}. Avl limit INR {bal}.", 1, amt, merch),
                row(f"BOBCARD ending {last4} used for {curr}{amt} at {merch} on {dt}. Avl Limit: {curr}{bal}.", 1, amt, merch),
                row(f"RBL Bank: {curr}{amt} spent on RBL Credit Card {acct} at {merch} on {dt}. Avl Limit {curr}{bal}.", 1, amt, merch),
                row(f"IDFC FIRST Bank: INR {amt} spent on your Credit Card {acct} at {merch} on {dt}. Avl Limit: INR {bal}.", 1, amt, merch),
                row(f"{curr}{amt} spent using your {rng.choice(['Pluxee Meal Card', 'Simpl PayLater', 'LazyPay'])} at {merch} on {dt}. Available balance: {curr}{bal}.", 1, amt, merch),
            ],
            "val": [
                row(f"Spent {curr}{amt} on your {rng.choice(['HSBC', 'Standard Chartered', 'BOBCARD', 'SBI'])} Credit Card ending {last4} at {merch} on {dt}. Avl Lmt {curr}{bal}.", 1, amt, merch),
            ],
            "cal": [
                row(f"Card ending {last4} was used for {curr}{amt} at {merch} on {dt}. Available credit limit {curr}{bal}.", 1, amt, merch),
            ],
        },
        # Tier-2 / Regional / SFB / PSU Credits (KVB, CUB, SIB, Karnataka, Bandhan, DCB, TMB, CSB, Equitas, Ujjivan, CBI, UCO, BOM, PSB, SBI IMPS mobile-linked)
        {
            "train": [
                row(f"KVB: A/c {acct} Cr by {curr}{amt} on {dt} UPI/{utr}. Bal {curr}{bal}", 0, amt, None, utr),
                row(f"CUB: Your SB A/c {acct} Credited {curr}{amt} on {dt}. UPI Ref {utr}. Bal {curr}{bal}", 0, amt, None, utr),
                row(f"South Indian Bank: Your A/c {acct} is credited with {curr}{amt} on {dt} via UPI Ref {utr}. Avl Bal {curr}{bal}.", 0, amt, None, utr),
                row(f"Karnataka Bank: A/c {acct} is credited for {curr}{amt} on {dt}. UPI Ref No {utr}. Clr Bal {curr}{bal}", 0, amt, None, utr),
                row(f"Bandhan Bank: Dear Customer, INR {amt} has been credited to your A/c {acct} on {dt}. UPI Ref: {utr}. Avl Bal: INR {bal}", 0, amt, None, utr),
                row(f"DCB Bank: {curr}{amt} credited to A/c {acct} on {dt} via UPI Ref {utr}. Bal {curr}{bal}", 0, amt, None, utr),
                row(f"TMB: Your A/c {acct} is credited with {curr}{amt} on {dt} thru UPI Ref {utr}. Avl Bal {curr}{bal}", 0, amt, None, utr),
                row(f"CSB Bank: A/c {acct} Cr {curr}{amt} on {dt} UPI Ref {utr}. Bal {curr}{bal}", 0, amt, None, utr),
                row(f"Equitas Bank: {curr}{amt} credited to A/c {acct} on {dt} via UPI Ref {utr}. Avl Bal {curr}{bal}", 0, amt, None, utr),
                row(f"Ujjivan SFB: A/c {acct} credited by {curr}{amt} on {dt} via UPI Ref {utr}. Bal {curr}{bal}", 0, amt, None, utr),
                row(f"Your a/c no. {acct} is credited by {curr}{amt} on {dt} by a/c linked to mobile 98XXXXXX10 (IMPS Ref no {utr}). -SBI", 0, amt, None, utr),
                row(f"Central Bank of India: A/c {acct} credited with {curr}{amt} on {dt} by UPI Ref {utr}. Bal {curr}{bal}", 0, amt, None, utr),
                row(f"UCO Bank: Your A/c {acct} credited by INR {amt} on {dt}. UPI Ref {utr}. Avl Bal INR {bal}", 0, amt, None, utr),
                row(f"Bank of Maharashtra: Ac {acct} credited with {curr}{amt} on {dt}. Bal {curr}{bal} CR", 0, amt),
                row(f"Punjab & Sind Bank: A/c {acct} credited for {curr}{amt} on {dt} via UPI Ref {utr}. Bal {curr}{bal}", 0, amt, None, utr),
            ],
            "val": [
                row(f"{rng.choice(['KVB', 'CUB', 'CSB Bank', 'DCB Bank', 'TMB', 'Bandhan Bank'])}: A/c {acct} has been credited by {curr}{amt} on {dt} via IMPS Ref {utr}. Avl Bal {curr}{bal}", 0, amt, None, utr),
            ],
            "cal": [
                row(f"{rng.choice(['Equitas Bank', 'Ujjivan SFB', 'Karnataka Bank', 'South Indian Bank'])}: {curr}{amt} credited in A/c {acct} on {dt} Ref {utr}. Bal {curr}{bal}", 0, amt, None, utr),
            ],
        },
        # Completed Bank Cashback Credit & Card Refund Credit (GENUINE_CREDIT!)
        {
            "train": [
                row(f"Cashback of {curr}{amt} credited to {rng.choice(['Kotak Bank', 'HDFC Bank', 'Axis Bank', 'ICICI Bank', 'SBI'])} A/c {acct} on {dt}. Avl Bal {curr}{bal}.", 0, amt),
                row(f"{merch} refund of {curr}{amt} credited to {rng.choice(['ICICI Bank', 'HDFC Bank', 'Axis Bank', 'SBI'])} Card {acct} on {dt}.", 0, amt, merch),
                row(f"Refund of {curr}{amt} from {merch} has been credited to your A/c {acct} on {dt}. Bal {curr}{bal}", 0, amt, merch),
            ],
            "val": [row(f"Your {rng.choice(['HDFC Bank', 'Kotak Bank', 'ICICI Bank'])} A/c {acct} is credited with cashback of {curr}{amt} on {dt}. Bal {curr}{bal}.", 0, amt)],
            "cal": [row(f"Merchant {merch} refund of {curr}{amt} has been credited to your Card {acct} on {dt}.", 0, amt, merch)],
        },
        # Cheque / TDS / Charges / NACH Debits
        {
            "train": [
                row(f"Cheque No 442190 for {curr}{amt} paid from your {rng.choice(['SBI', 'HDFC Bank', 'PNB'])} A/c {acct} on {dt}. Avl Bal {curr}{bal}.", 1, amt),
                row(f"SMS alert charges of {curr}{amt} debited from your {rng.choice(['SBI', 'ICICI Bank', 'Canara Bank'])} A/c {acct} on {dt}. Bal {curr}{bal}.", 1, amt),
                row(f"TDS of {curr}{amt} deducted from your {rng.choice(['HDFC Bank', 'Axis Bank', 'BOB'])} A/c {acct} on {dt}. Avl Bal {curr}{bal}.", 1, amt),
                row(f"Your A/C {acct} has a debit by NACH of {curr}{amt} on {dt}. Avl Bal {curr}{bal}. -SBI", 1, amt),
            ],
            "val": [row(f"Annual maintenance charges of {curr}{amt} debited from A/c {acct} on {dt}. Avl Bal {curr}{bal}.", 1, amt)],
            "cal": [row(f"NACH auto-debit of {curr}{amt} processed from your A/c {acct} on {dt}. Bal {curr}{bal}.", 1, amt)],
        },
        # Marathi & Gujarati Genuine Credits & Debits (closes regional gaps!)
        {
            "train": [
                row(f"तुमच्या {rng.choice(['SBI', 'HDFC', 'PNB', 'Bank of Maharashtra'])} खाते {acct} मध्ये {curr}{amt} जमा झाले. संदर्भ: {utr}. शिल्लक {curr}{bal}", 0, amt, None, utr),
                row(f"तुमच्या खाते {acct} मधून {curr}{amt} डेबिट झाले ({merch}). UPI Ref {utr}. शिल्लक {curr}{bal}", 1, amt, None, utr),
                row(f"તમારા {rng.choice(['SBI', 'HDFC', 'Bank of Baroda', 'Kotak'])} ખાતા {acct} માં {curr}{amt} જમા થયા છે. UPI Ref {utr}. બેલેન્સ {curr}{bal}", 0, amt, None, utr),
                row(f"તમારા ખાતા {acct} માંથી {curr}{amt} ઉધાર થયા છે ({merch}). Ref {utr}. બેલેન્સ {curr}{bal}", 1, amt, None, utr),
            ],
            "val": [
                row(f"तुमच्या खाते {acct} मध्ये UPI द्वारे {curr}{amt} प्राप्त झाले (Ref {utr}). शिल्लक {curr}{bal}", 0, amt, None, utr),
                row(f"તમારા ખાતા {acct} માંથી {curr}{amt} કપાયા છે ({merch}). UPI Ref {utr}. બેલેન્સ {curr}{bal}", 1, amt, None, utr),
            ],
            "cal": [
                row(f"તમારા {rng.choice(['SBI', 'HDFC'])} ખાતા {acct} માં UPI દ્વારા {curr}{amt} જમા થયા. Ref {utr}.", 0, amt, None, utr),
            ],
        },
    ]

    fam = rng.choice(families)
    return _pick_from_family(rng, fam, split)


def make_contrastive_hard_negative(rng: random.Random, split: str = "train") -> dict:
    """Family-stratified counterfactual hard negatives:
    NPCI OC-151 AutoPay, OC-201 UPI Circle, Credit Line, IPO/ASBA block, CC Repayments (BOBCARD/Slice/HDFC/Axis/Equitas),
    SBI Card 'due by', SmartEMI, Hindi/Hinglish/Marathi/Gujarati failed txn, scheduled EMI ('agli EMI ... ko kategi'),
    and balance-only ('A/c XX... mein balance Rs ... hai')."""
    app = rng.choice(PROMO_APPS)
    m = rng.choice(PROMO_MERCHANTS).upper()
    amt = rng.choice(PROMO_AMOUNTS)
    amt2 = rng.choice(["500", "1,000", "3,282", "5,000"])
    curr = rng.choice(["₹", "Rs.", "Rs. ", "INR "])
    acct = f"XX{rng.randint(1000, 9999)}"
    last4 = acct[-4:]
    dt = rng.choice(["15-Dec-26", "20-Nov-26", "01-Jan-27", "18/12/2026"])
    loan_id = f"LN{rng.randint(100000, 999999)}"

    families = [
        # 1. NPCI OC-151 UPI AutoPay non-money-moving alerts
        {
            "train": [
                (f"You have received a UPI AutoPay Mandate registration collect request from {m} for {curr}{amt}. Login into {app} to authorize.", 2),
                (f"UPI AutoPay for {m} debit of {curr}{amt} is scheduled on {dt}, 10:00 AM. Please ensure sufficient balance in your account.", 3),
                (f"UPI AutoPay mandate set towards {m} with {curr}{amt} is paused from {dt}.", 3),
                (f"UPI ASPRESENTED mandate created towards {m} till {dt}. Max amount {curr}{amt}.", 3),
            ],
            "val": [(f"UPI AutoPay mandate for {m} of {curr}{amt} has been revoked on {dt}.", 3)],
            "cal": [(f"Reminder: Your UPI AutoPay debit of {curr}{amt} for {m} will be processed on {dt}.", 3)],
        },
        # 2. NPCI OC-201 UPI Circle approval requests
        {
            "train": [
                (f"{app}: UPI Circle payment approval request of {curr}{amt} from Family Member. Tap to approve or decline.", 2),
                (f"UPI Circle linking request received on {app} with monthly spend limit {curr}{amt}. Approve to activate.", 2),
            ],
            "val": [(f"{app}: Family Member requested UPI Circle spend approval of {curr}{amt}. Tap to approve.", 2)],
            "cal": [(f"UPI Circle delegate approval needed for {curr}{amt} on {app}.", 2)],
        },
        # 3. Credit Line on UPI & IPO/ASBA block & Balance Hold
        {
            "train": [
                (f"Credit Line on UPI of {curr}{amt} sanctioned on your {app} A/c {acct}. Available limit: {curr}{amt}.", 3),
                (f"An amount of {curr}{amt} has been blocked in your {app} A/c {acct} towards IPO ASBA application Ref 987654321.", 3),
                (f"An amount of {curr}{amt} has been kept on hold in your {app} A/c {acct}.", 3),
                (f"Dear Customer, the Curr bal in your {app} A/c {acct} is {amt}.", 3),
            ],
            "val": [(f"ASBA block of {curr}{amt} created on A/c {acct} for IPO mandate. Funds remain in account until allotment.", 3)],
            "cal": [(f"Amount {curr}{amt} placed on lien/hold in your {app} A/c {acct} on {dt}.", 3)],
        },
        # 4. Credit Card Bill Repayments (BOBCARD, Slice, HDFC, Axis, Equitas — NOT incoming merchant revenue!)
        {
            "train": [
                (f"Payment of {curr}{amt} received for your BOBCARD ending {last4}. Thank you for your payment.", 3),
                (f"Update: Payment of {curr}{amt} received for your BOBCARD ending {last4} on {dt}.", 3),
                (f"Repayment of {curr}{amt} received for the slice credit card. The amount has been credited to your card account.", 3),
                (f"Payment of {curr}{amt} has been received towards your {app} Credit Card {acct} on {dt}.", 3),
                (f"Thank you for the payment of {curr}{amt} towards your {app} Credit Card {last4}, credited to your card account.", 3),
            ],
            "val": [
                (f"We have received payment of {curr}{amt} for your {rng.choice(['BOBCARD', 'Axis Bank Credit Card', 'Equitas Credit Card'])} ending {last4} on {dt}.", 3),
            ],
            "cal": [
                (f"Payment of {curr}{amt} received towards your {rng.choice(['SBI Credit Card', 'HDFC Credit Card', 'BOBCARD'])} {acct}.", 3),
            ],
        },
        # 5. Credit Card Bill Due / Statement / SmartEMI
        {
            "train": [
                (f"SBI Card Bill Pay Alert! Statement for {curr}{amt} due by {dt}. Click here to pay now.", 3),
                (f"Your {app} Credit Card {acct} bill of {curr}{amt} is due by {dt}. Min amt due {curr}{amt2}.", 3),
                (f"Statement for BOBCARD {acct} is generated. Pay Total: {curr}{amt} or Min Due: {curr}{amt2} by {dt}.", 3),
                (f"UPDATE : You can convert your Credit Card {acct} outstanding bill of {curr}{amt} into SmartEMI of {curr}{amt2} + GST.", 4),
            ],
            "val": [
                (f"Payment of {app} Credit Card {last4} is due on {dt}. Min due {curr}{amt2} Total due {curr}{amt}.", 3),
            ],
            "cal": [
                (f"Bill Alert: {app} Card {acct} total due {curr}{amt} payable by {dt}. Ignore if already paid.", 3),
            ],
        },
        # 6. Hindi / Hinglish Failed Txns, Scheduled EMI & Balance Info (closes Meowniece OOD gaps!)
        {
            "train": [
                (f"लेनदेन अस्वीकृत: कार्ड {acct} से {m} पर {curr}{amt}, {dt}। कारण: अपर्याप्त शेष।", 3),
                (f"Txn decline hua: Card {acct} se {m} par {curr}{amt}, {dt}. Reason: balance kam hai.", 3),
                (f"Aapka {curr}{amt} ka UPI payment fail ho gaya hai. Khate se paise nahi kate.", 3),
                (f"लोन {loan_id} की {curr}{amt} की आगामी EMI {dt} को कटेगी। -{app}।", 3),
                (f"Loan {loan_id} ki {curr}{amt} ki agli EMI {dt} ko kategi. Balance rakhein. -{app}", 3),
                (f"Dear Customer, A/c {acct} mein {dt} ko balance {curr}{amt} hai. -{app}.", 3),
                (f"{app}: आपका {curr}{amt} का बिल {dt} तक देय है। लेट फीस से बचने के लिए अभी भुगतान करें", 3),
            ],
            "val": [
                (f"Txn failed hua: A/c {acct} se {m} par {curr}{amt} decline ho gaya. Reason: insufficient balance.", 3),
                (f"Loan {loan_id} ki {curr}{amt} rupaye ki aagami EMI {dt} ko auto-debit hogi. -{app}", 3),
                (f"A/c {acct} mein aaj ka uplabdh balance {curr}{amt} hai. -{app}", 3),
            ],
            "cal": [
                (f"कार्ड {acct} पर {curr}{amt} का भुगतान असफल रहा। अपर्याप्त बैलेंस।", 3),
            ],
        },
        # 7. Marathi & Gujarati Failed Txns, Bills & Collect Requests
        {
            "train": [
                (f"{app}: {curr}{amt} चे पेमेंट अयशस्वी झाले. खात्यातून पैसे कपात झाले नाहीत", 3),
                (f"{app}: तुमचा {curr}{amt} चा व्यवहार अपयशी ठरला. अपुरी शिल्लक.", 3),
                (f"{app}: तुमचे {curr}{amt} चे वीज बिल {dt} पर्यंत देय आहे. आताच भरा", 3),
                (f"{app}: {curr}{amt} નું પેમેન્ટ નિષ્ફળ ગયું છે. ખાતામાંથી પૈસા કપાયા નથી", 3),
                (f"{app}: તમારો {curr}{amt} નો વ્યવહાર નિષ્ફળ ગયો. અપૂરતું બેલેન્સ.", 3),
                (f"{app}: તમારું {curr}{amt} નું બિલ {dt} સુધી ભરવાનું બાકી છે. અત્યારે જ ચૂકવો", 3),
                (f"राहुल ने आपसे {curr}{amt} की पेमेंट रिक्वेस्ट भेजी है। पे करने के लिए PIN दर्ज करें", 2),
                (f"राहुलने तुमच्याकडे {curr}{amt} ची विनंती पाठवली आहे. मंजूर करण्यासाठी टॅप करा", 2),
                (f"રાહુલે તમારી પાસે {curr}{amt} ની વિનંતી મોકલી છે. ચૂકવવા માટે ટૅપ કરો", 2),
            ],
            "val": [
                (f"{app}: {curr}{amt} चा UPI व्यवहार नाकारला गेला आहे. खात्यातून रक्कम कापली गेली नाही.", 3),
                (f"{app}: {curr}{amt} નો UPI વ્યવહાર અસફળ રહ્યો. ખાતામાંથી રકમ કપાઈ નથી.", 3),
            ],
            "cal": [
                (f"{app}: {curr}{amt} चे क्रेडिट कार्ड बिल {dt} पर्यंत भरावे. विलंब शुल्क टाळा.", 3),
            ],
        },
    ]

    fam = rng.choice(families)
    txt, intent = _pick_from_family(rng, fam, split)
    return {"text": txt, "intent": intent, "spans": [], "src": f"contrastive_{split}"}
