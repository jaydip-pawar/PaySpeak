# Third-Party Open-Source Dataset & Fixture Notices (PaySpeak NER v12)

PaySpeak strictly adheres to commercial Play Store distribution compliance (`MIT`, `Apache-2.0`, `BSD-3-Clause`, `CC-BY-4.0`, `CC0-1.0`).
Zero code, regexes, templates, or fixtures from copyleft (`AGPL-3.0`, `GPL-3.0`), `CC-BY-NC`, `CC-BY-SA`, or unlicensed repositories are used in PaySpeak's training corpus or Android app.

## 1. Training Pool Sources (Commercial-Safe Permissive Licenses)

1. **`finndot/finnai-slm-data-v4`** — **Apache-2.0**
   - URL: `https://huggingface.co/datasets/finndot/finnai-slm-data-v4`
   - Usage: Native synthetic Indian bank SMS templates only (`task == "sms"`, INR/Indian banks, strictly excluding `parser/*` template IDs). Modified/mapped into PaySpeak's 5-class Intent + BIO schema (mapping `CREDIT` credit-card spends to PaySpeak `DEBIT`).
2. **`Ranjit0034/finee-dataset`** — **Apache-2.0**
   - URL: `https://huggingface.co/datasets/Ranjit0034/finee-dataset`
   - Usage: Balanced training/validation sample with verbatim BIO span grounding and direction-consistency sanitization.
3. **`TARizvi/indian-bank-txn-parsing`** (`Tanzil-Ali-Rizvi/bank-txn-parser-qlora`) — **Apache-2.0**
   - URL: `https://huggingface.co/datasets/TARizvi/indian-bank-txn-parsing`
   - Usage: `train.jsonl` + `val.jsonl` in training pool; `test_ood.jsonl` strictly held out for evaluation.
4. **`Meowniece/tiny-aya-sms-extract-data`** (Author: Anshul J Amin) — **CC-BY-4.0**
   - URL: `https://huggingface.co/datasets/Meowniece/tiny-aya-sms-extract-data`
   - Attribution & Change Notice: Stage 1 programmatic `data/train_curated.jsonl` and `data/dev.jsonl` used under CC-BY-4.0 (`https://creativecommons.org/licenses/by/4.0/`), converted to PaySpeak's 5-class Intent + BIO span schema. Stage 2 `train_v3.jsonl` (Aya CC-BY-NC rewrites) and `unrelated.jsonl` (Wikipedia CC-BY-SA) are strictly excluded.
5. **`junioralive/india-spam-sms-classification`** — **MIT**
   - URL: `https://github.com/junioralive/india-spam-sms-classification`
   - Usage: Real Indian telecom promotional SMS (`spam` rows) split 80% train / 20% held-out OOD eval.
6. **`anmolshrivastav/scam-ham-india`** — **Apache-2.0**
   - URL: `https://huggingface.co/datasets/anmolshrivastav/scam-ham-india`
   - Usage: Deduplicated Indian spam/scam negative SMS.
7. **`ysangam/Indian_Cyber_Scam_PhoneCall_Hinglish_Dataset`** — **Apache-2.0**
   - URL: `https://huggingface.co/datasets/ysangam/Indian_Cyber_Scam_PhoneCall_Hinglish_Dataset`
   - Usage: Concise (`len <= 340`, non-dialogue) English/Hindi/Hinglish scam negatives.
8. **`Ridham115/indian-scam-sms-synthetic-audited`** — **CC-BY-4.0**
   - URL: `https://huggingface.co/datasets/Ridham115/indian-scam-sms-synthetic-audited`
   - Attribution & Change Notice: Strictly filtered to `generator == "groq/openai/gpt-oss-120b"` and `label == "scam"` under CC-BY-4.0 (`https://creativecommons.org/licenses/by/4.0/`), mapped to PaySpeak `SPAM_OR_PROMO`/`OTP_OR_INFO`.
9. **BTTC: Bangla Tri-class Text Corpus** (Tahmid et al., March 2026) — **CC-BY-4.0**
   - DOI/URL: `https://data.mendeley.com/datasets/5wrm959d6f/1` (`10.17632/5wrm959d6f.1`)
   - Attribution & Change Notice: Strictly `Source == "SMS"` and `Label in ("PROMO", "SPAM")` under CC-BY-4.0 (`https://creativecommons.org/licenses/by/4.0/`), with `'XXXXX'` masks replaced by realistic numeric placeholders.
10. **`l1khith/CashBuddy`** — **Apache-2.0**
    - URL: `https://github.com/l1khith/CashBuddy`
    - Usage: Deterministic synthetic training split (`train` only) covering Indian UPI notifications & 17 negative categories; `docs/accuracy/labelled_v1.csv` held out strictly for OOD evaluation.
11. **`itsluminous/ClearSMS` / `harishkotra/inbo`** (Copyright 2026 Prakash) — **Apache-2.0**
    - URL: `https://github.com/itsluminous/ClearSMS` / `https://github.com/harishkotra/inbo`
    - Usage: TRAI Indian DLT brand/sender header reference (`rules/brands/brands.json`) and demo SMS messages.
12. **`avksr/PhishLens`** — **MIT**
    - URL: `https://github.com/avksr/PhishLens`
    - Usage: Verified TRAI DLT header reference (`backend/data/trai_dlt_registry.json`) and `datasets/benchmark_60.json`.
13. **`gandharvbakshi/SMS-dataset-sample-10k`** — **MIT**
    - URL: `https://huggingface.co/datasets/gandharvbakshi/SMS-dataset-sample-10k`
    - Usage: 10,000 real Indian inbox SMS with TRAI DLT sender IDs, partitioned 80% skeleton-disjoint train / 20% strictly held-out OOD eval.
14. **`shariul-islam/bengali-sms-smishing-dataset`** — **MIT**
    - URL: `https://huggingface.co/datasets/shariul-islam/bengali-sms-smishing-dataset`
    - Usage: Bengali / Banglish / Code-Mixed `smish`, `promo`, and `normal` SMS (`train` split for training; `test` split held out for OOD eval).
15. **`alusci/sms-otp-spam-dataset`** — **MIT**
    - URL: `https://huggingface.co/datasets/alusci/sms-otp-spam-dataset`
    - Usage: 2,500 diverse OTP SMS negatives (`OTP_OR_INFO`).
16. **Wide Verified Permissive Indian Bank/UPI SMS Parser Test Fixtures (`MIT` / `Apache-2.0`):**
    - `AkashPriyadarshii/kharcha-core` (**MIT**, `https://github.com/AkashPriyadarshii/kharcha-core` — bank SMS parity/card-bill/bypass test fixtures; `tests/notifications.rs` kept strictly in OOD eval)
    - `dishudhalwal12/Pece` (**MIT**, `https://github.com/dishudhalwal12/Pece` — `indian_sms_corpus.rs`)
    - `allwin-antony/Expense_tracker` (**Apache-2.0**, `https://github.com/allwin-antony/Expense_tracker` — `synthetic_banking_sms_test.dart`)
    - `abhirajsinha/omoi-sms-parser` (**MIT**, `https://github.com/abhirajsinha/omoi-sms-parser` — `parser.spec.ts`)
    - `anmolkumr/SaveMyMoney` (**MIT**, `https://github.com/anmolkumr/SaveMyMoney` — `sms_fixtures.dart`)
    - `pothak/ManageMyWallet` (**MIT**, `https://github.com/pothak/ManageMyWallet` — `SmsParserTest.kt`)
    - `TVRCloud/indian-bank-sms-parser` (**MIT**, `https://github.com/TVRCloud/indian-bank-sms-parser` — `parser.test.ts`)
    - `maheshwarineeraj/KoshApp` (**Apache-2.0**, `https://github.com/maheshwarineeraj/KoshApp` — `SmsParserTest.kt`)
    - `gkrish088-blip/upi_sms_parser` (**MIT**, `https://github.com/gkrish088-blip/upi_sms_parser` — `upi_sms_parser_test.dart`)
    - `VasuGajjar/hisaab` (**MIT**, `https://github.com/VasuGajjar/hisaab` — `sms_test.dart`)
    - `kalp-cg/DhanPath` (**MIT**, `https://github.com/kalp-cg/DhanPath` — extended Indian bank parser fixtures)
    - `saisaharsh3/Leftovers` (**MIT**, `https://github.com/saisaharsh3/Leftovers` — UPI/bank notification & SMS fixtures)
    - `harshil5506/Trackify` (**MIT**, `https://github.com/harshil5506/Trackify` — notification fixtures)
    - `swaraj429/fireflyIII-sms-auto-scanner` (**MIT**, `https://github.com/swaraj429/fireflyIII-sms-auto-scanner` — SMS fixtures)
    - `techabbayi/aka-pay-opensource` (**Apache-2.0**, `https://github.com/techabbayi/aka-pay-opensource` — UPI payment observer fixtures)
    - `PATILYASHH/XPENC` (**MIT**, `https://github.com/PATILYASHH/XPENC` — SMS/notification tracking fixtures)
    - `aarush-ships/LocalTally` (**MIT**, `https://github.com/aarush-ships/LocalTally` — SMS fixtures)
    - `anujkdotexe/Finance-Automation-Android` (**MIT**, `https://github.com/anujkdotexe/Finance-Automation-Android` — Indian bank/UPI fixtures)
    - `Justinvcj/Intent_Pay` (**MIT**, `https://github.com/Justinvcj/Intent_Pay` — UPI/merchant fixtures)
    - `DarkNeuronAI/spam-sms-collection-01` (**MIT**, `https://huggingface.co/datasets/DarkNeuronAI/spam-sms-collection-01` — real mobile spam SMS)
17. **Multi-Currency & Credit Card Debit/Refund Corpus Sources (v12, Commercial-Safe Permissive Licenses):**
    - `peteretelej/sms-transaction-parser` (**Apache-2.0**, `https://github.com/peteretelej/sms-transaction-parser` — ISO-4217 multi-currency transaction SMS provider patterns)
    - `MabudAlam/transaction_sms_parser` (**MIT**, `https://github.com/MabudAlam/transaction_sms_parser` — credit card spend/refund & multi-currency SMS parsing patterns)
    - `saurabhgupta050890/transaction-sms-parser` (**MIT**, `https://github.com/saurabhgupta050890/transaction-sms-parser` — Indian bank & credit card debit/refund SMS patterns)

## 2. Strictly Held-Out OOD Evaluation Benchmarks (Never Used for Training)

1. **`akshar2324/txnparse`** — **MIT** (`https://github.com/akshar2324/txnparse`, `bank-sms-samples.json`, 183 cases across 52 Indian banks/issuers).
2. **`harshsingh-io/indian-bank-sms-parser`** — **MIT** (`https://github.com/harshsingh-io/indian-bank-sms-parser`, 67 redacted real-inbox fixtures).
3. **`akhilnarang/bank-sms-parser`** — **MIT** (`https://github.com/akhilnarang/bank-sms-parser`, 18 Indian bank/card `.txt` fixture sets).
4. **`Meowniece/tiny-aya-sms-extract-v3-data`** (`test_ood.jsonl`, `challenge.jsonl`, `test_ood_rephrased.jsonl`, `challenge_rephrased.jsonl`) — **CC-BY-4.0** (paraphrased eval splits generated via `Qwen/Qwen2.5-72B-Instruct` under **Qwen License** — strictly evaluation-only, never used for model training).
5. **`Shreyy24/chakravyuh-bench-v0`** — **CC-BY-4.0** (`https://huggingface.co/datasets/Shreyy24/chakravyuh-bench-v0`, strictly evaluation-only SMS scam slice per author `"Do NOT train"` directive).
6. **`finndot/finnai-slm-data-v4`** (`test.jsonl` / `test_sms.jsonl`, non-parser Indian INR SMS) — **Apache-2.0** (evaluation-only).
7. **`TARizvi/indian-bank-txn-parsing`** (`test_ood.jsonl`) — **Apache-2.0** (evaluation-only).
8. **`l1khith/CashBuddy`** (`docs/accuracy/labelled_v1.csv`) — **Apache-2.0** (evaluation-only).
9. **`gandharvbakshi/SMS-dataset-sample-10k`** (`20%` skeleton-disjoint OOD slice, 1,302 real Indian inbox SMS) — **MIT** (evaluation-only).
10. **`shariul-islam/bengali-sms-smishing-dataset`** (`test` split, 1,192 BN/Banglish/CodeMix SMS) — **MIT** (evaluation-only).
11. **Wide OSS Live Android UPI Notification Benchmark** (`46` cases, strictly evaluation-only): `AkashPriyadarshii/kharcha-core` (**MIT**, `tests/notifications.rs`), `Delfrost/PayUp` (**Apache-2.0**, `NotificationParserTest.kt`), `riteshsahu/soundbox` (**MIT**, `PaymentNotificationParserTest.kt`), `himanta11/UPIAwaaz` (**MIT**, `EngineTestRunner.kt`).
12. **PaySpeak Production Cloudflare D1 Reports Benchmark** (`8` real user-reported messages from `super.money`, `Google Pay`, and `GS Mahanagar Bank`) — **Internal PaySpeak Telemetry** (strictly held-out evaluation-only).
13. **PaySpeak Credit Card Debit/Credit & Multi-Currency Held-Out OOD Benchmark** (`30` cases across `USD`, `EUR`, `GBP`, `AED`, `SGD`, `AUD`, `CAD`, `JPY`, INR CC spends, CC refunds/cashbacks, and hard CC promo/repayment negatives) — **Strictly Held-Out Evaluation-Only** (`credit_card_multicurrency_ood.jsonl`).
