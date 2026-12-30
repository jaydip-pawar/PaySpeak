# PaySpeak Sarvam Voice Pack Rules & Pre-Generation Checklist

> Mandatory standard for **every** PaySpeak language pack (`en`, `hi`, `mr`, `gu`, `bn`, `kn`, `te`, and any future language).
> Read and verify **every** rule before generating audio — especially for languages the developer does not personally read.

---

## A. Core Rules (Non-Negotiable)

### 1. Proper Nouns Must Sound Identical Across All Languages
- App names, UPI apps, credit cards, and bank names are **proper nouns**, NOT translations. They must sound the same in every language pack, using **`mr.json` / `en.json` as the pronunciation reference**.
- **Never flatten English `/æ/` (`a` in Amazon, Axis, Canara, WhatsApp, Cashfree, Cap, App) or `/ɒ/` (`o` in Amazon, Wallet, Cosmos, Pop, FinCorp) into `/e/` or `/o/`.**
  - **Devanagari (`mr`, `hi`):** Use Chandra A (`ॲ`, `U+0972` — never ZWJ `अ\u200dॅ`!), Chandra matra (`ॅ`, `U+0945`), and Chandra O (`ऑ`/`ॉ`, `U+0911`/`U+0949`) — e.g. `ॲमेझॉन पे`, `ॲक्सिस बैंक`, `कॅनरा बैंक`, `व्हॉट्सॲप`, `कॅशफ्री`, `पेझॅप`, `फॅमपे`, `सॅमसंग वॉलेट`, `स्टॅंडर्ड चार्टर्ड`, `ज़ोरॅस्ट्रियन`, `वसई कॅथलिक`.
  - **Gujarati (`gu`):** Use Gujarati Chandra E (`ઍ`/`ૅ`, `U+0A8D`/`U+0AC5`) and Chandra O (`ઑ`/`ૉ`, `U+0A91`/`U+0AC9`) — e.g. `ઍમેઝૉન પે`, `ઍક્સિસ બેંક`, `કૅનરા બેંક`, `વૉટ્સઍપ`, `કૅશફ્રી`, `પેઝૅપ`, `ફૅમપે`, `સૅમસંગ વૉલેટ`, `સ્ટૅન્ડર્ડ ચાર્ટર્ડ`, `ઝોરૅસ્ટ્રિયન`, `વસઈ કૅથલિક`.
  - **Scripts without native Chandra E/O (`bn`, `kn`, `te`):** Do **NOT** guess phonetic transliterations. Run a tiny Sarvam speaker pilot comparing (a) native-script spelling vs (b) Latin brand spelling inside the target-language sentence, and listen with your ears before locking the grammar. Whenever a native transliteration causes a slurred consonant cluster (e.g. Bengali `পেজ্যাপ` → `"Pejjap"`), override that single key to Latin — and separate Latin brands from postpositions with a **space, never a hyphen** (e.g. Bengali `WhatsApp-এ` glitched as `"WhatsApek"`, whereas `হোয়াটসঅ্যাপ এ` and `PayZapp এ` are clean).
- **Disambiguate tricky brand names identically in every language:**
  - `LXME` → always spoken **`Lakshmi`** / `लक्ष्मी` / `લક્ષ્મી` (never `"L-X-M-E"`).
  - `CHEQ` → always include **"app"**: `Cheq app` / `चेक ॲप` / `ચેક ઍપ` (never sounds like a bank cheque).
  - `SALARYSE` → always include **"app"**: `SalarySe app` / `सॅलरी से ॲप` / `સૅલરી સે ઍપ` (prevents `"से से"` stutter).
  - `BHIM` → always **`Bhim UPI`** (never bare `"Bhim"`).
  - `BASSEIN_CATHOLIC` → always spoken **`Vasai Catholic Bank`** (`वसई` / `વસઈ`).
  - `TVAM` → spoken **`त्वम`** in Indic scripts; ear-test Latin/Indic variants in English/other scripts (note: `"Twam"` read as `"2 AM"`, `"Thvam"` read as `"Thama"`).
- **Space out initialisms in EVERY language** so TTS spells every letter cleanly instead of guessing a syllable:
  - `HDFC`, `ICICI`, `IDFC_FIRST`, `IDBI`, `RBL`, `DCB`, `CSB`, `NKGSB`, `SVC`, `AU_SFB`, `ESAF_SFB`, `HSBC`, `SBM`, `DBS`, `TJSB`, `NSDL_PB`, `SBI_CARD`, `INDMONEY`.

### 2. Cards Are Cards — Never Bank Accounts
- `SBI_CARD` and `AMEX` MUST use `card_tail_templates` (defined in `build_manifest.py` via `CARD_BANK_KEYS`) — never `bank_tail_templates`:
  - `AMEX` label includes **"Card"** (`American Express Card` / `अमेरिकन एक्सप्रेस कार्ड` / `અમેરિકન એક્સપ્રેસ કાર્ડ`).
  - Spoken tail uses **"from card / on card"** (`कार्ड से / कार्ड में`, `मधून / मध्ये`, `માંથી / માં`, `from your ... / on your ...`), never `"खाते से"` / `"account"`.

### 3. Stay Current with RBI / Indian Bank Mergers (2025 "One State, One RRB")
- Keep **all legacy SMS keys** in grammar & extraction code so historical bank SMS headers continue matching, while mapping spoken names to the current unified bank names:
  - `BUPB`, `PRATHAMA_UP`, `ARYAVART` → **Uttar Pradesh Gramin Bank**
  - `BGGB` → **Gujarat Gramin Bank**
  - `RMGB` → **Rajasthan Gramin Bank**
  - `APGVB`, `SAPTAGIRI_GB` → **Andhra Pradesh Grameena Bank** *(note: Telangana branches of erstwhile APGVB moved to `TELANGANA_GB` on Jan 1, 2025; SMS key alone cannot distinguish AP vs TG)*
  - `VKGB`, `MGB` → **Maharashtra Gramin Bank**
  - `KARNATAKA_GB` → **Karnataka Gramin Bank** · `KERALA_GB` → **Kerala Gramin Bank** · `PUNJAB_GB` → **Punjab Gramin Bank**
- Re-check RBI/NPCI merger news whenever adding a new language or updating banks.

### 4. Natural Everyday Speech (Per Language — Not Blind Literal Translation)
- **Rupee / Paisa singular vs plural:** Configure `currency_policy.use_plural_always` according to how people actually talk in daily life:
  - `mr`, `hi`: `true` (`एक रुपये`, `एक पैसे`)
  - `en`: `false` (`one rupee` / `two rupees`, `one paisa` / `two paise`)
  - `gu`: `false` (`એક રૂપિયો` / `બે રૂપિયા`, `એક પૈસો` / `બે પૈસા`)
  - `bn`, `kn`, `te`: verify natural everyday merchant speech with a native check / Sarvam pilot before finalizing.
- **`100` vs `101` consistency:** Use `hundred_exact` = `words_1_to_100[99]` matching `hundreds_prefixes["1"]` where natural (`एक सौ` in `hi`, `એકસો` in `gu`, `one hundred` in `en`), keeping idiomatic exceptions only where universal (`शंभर` in `mr`).
- **Expiring-time singular vs plural:** Include singular units wherever the noun inflects (`greeting_expiring_unit_hours_sg` = `घंटा` in `hi`, `hour` in `en`; `greeting_expiring_unit_days_sg` = `day` in `en`).
- **Unicode:** Always normalize grammar strings to **NFC** (`build_manifest.py` enforces `unicodedata.normalize("NFC", ...)`).
- **No customer sender names, max cap `₹99,99,999.99` (Indian numbering: thousand, lakh).**

### 5. Prosody, Intonation & Anti-Choppy Synthesis (`continuing` vs `final`)
- **Rule:** Any clip that can be followed by another clip in a stitched phrase **MUST** be marked `intonation: "continuing"` (so `tts_text_for_row` appends `,` and avoids a falling end-of-sentence drop).
- **Anti-choppy synthesis defaults (discovered Dec 2026 on `voice_en_sarvam_v1` `v4`):**
  - Never generate long `SENT_*` clips at overly stiff `temperature=0.25` — use **`temperature=0.55`** with best-of-3/4 silence selection so instructions flow naturally in one breath.
  - **English (`en.json`) casing & brand rules:**
    - Use **`Payspeak`** (NOT CamelCase `PaySpeak`, which splits into `"pay...speak"`).
    - Use **lowercase UI labels** inside English sentences (`open app settings`, `allow`, `continue`, `not now`, `permissions`, `battery`, `no restrictions`, `autostart`) — Title Case causes robotic micro-pauses between words (`"Open App ... Settings"`).
    - Do **NOT** space out English `"SMS"` / `"OTP"` in English sentences (`en-IN` reads them naturally; keep letter-spacing strictly for Indic-script spelled-out acronyms and bank initialisms).
  - **Indic hyphens:** Avoid hyphens between Latin brands and Indic postpositions (e.g., `WhatsApp-এ`); also check `pop-up` (`पॉप-अप` / `পপ-আপে` / `પોપ-અપ` / `ಪಾಪ್-ಅಪ್` / `పాప్-అప్`) during ear checks.
  - **Speaking-rate & RMS outlier gates:** Screen **every** clip for speaking rate (`cps < 0.62 × median` or `> 1.55 × median`) to catch TTS hallucinations/stretches (e.g. Telugu `APP_RIO_CREDIT` `"uh..."` filler at `6.8 cps` vs `12.4` median, `L57c` stretched at `5.9 cps`), and check packed `rms_db_min` / `rms_db_spread` (e.g. Bengali `N1` clamped to `-22.57 dB`, `6.57 dB` spread due to a sharp peak transient).
- `build_manifest.py` enforces this automatically for:
  - All `F1c..F999c`, `T*c`, `T*p`, `L*c`, `L*p`
  - **All 198 paise clips (`PA1..PA99`, `PO1..PO99`)** — because the app/bank tail follows them!
  - All non-terminal sentence pieces in `CONTINUING_SENTENCE_KEYS`: `daily_summary_prefix`, `daily_summary_tx_joiner`, `daily_summary_debit_joiner`, `greeting_expiring_prefix`, `greeting_expiring_unit_days*`, `greeting_expiring_unit_hours*`, `greeting_expiring_unit_min_sg/pl`.
  - All bare currency clips (`N1..N100`, `H1..H9`, `CURR_*`).
- **Never** add a new stitched prefix/joiner clip without adding its key to `CONTINUING_SENTENCE_KEYS`.

---

## B. Pre-Generation & Post-Generation Checklist (Run in Order)

1. **Grammar & Cross-Language Parity Audit:**
   - [ ] `len(words_1_to_100) == 100` — double-check every decade boundary (`19`, `29`, `39`, `49`, `59`, `69`, `79`, `87`, `89`, `99`, `100`).
   - [ ] All `66` UPI apps & `92` bank keys present and 1-to-1 with `mr.json` / `en.json`.
   - [ ] Proper nouns checked side-by-side (`en | mr | <lang>`) for Chandra E/O vowels, `LXME`→Lakshmi, `CHEQ`→app, `SALARYSE`→app, `BHIM`→UPI, `BASSEIN`→Vasai, spaced initials, and 2025 RRB mergers.
   - [ ] `card_tail_templates` defined (`SBI_CARD`, `AMEX`).
   - [ ] `currency_policy`, `hundred_exact`, `currency_units` (incl. plural clips if language inflects foreign units like English), and expiring-time singular/plural units verified.
   - [ ] `build_manifest.py --lang <lang> --mode single --write` produces expected clip count and continuing flags.
2. **Speaker Shootout & Brand Pronunciation Pilot (~₹5–8):**
   - [ ] Test **all available `bulbul:v4-flash` speakers** for the target language on: `₹1`, `₹100`, `₹50.50` stitched with PhonePe, `₹74`, `₹79`, `₹87`, `₹919`, `Amazon Pay`, `Axis Bank`, `Canara Bank`, `WhatsApp`, `PayZapp`, `LXME`, `INDmoney`, `TVAM`, `Cheq app`, `SalarySe app`, `SBI Card`, `American Express Card`, `HDFC`, `ICICI`, `IDBI`, `NSDL`, `TJSB`, `DBS`.
   - [ ] **Actually listen** to every pilot WAV via `read_file` before committing to full generation.
3. **Full Generation & Cost Safety:**
   - [ ] Run `generate_pack.py --lang <lang> --dry-run` first to verify exact clip count, cached hits, and INR cost.
   - [ ] Set `--max-spend` tightly; never print or commit `SARVAM_API_KEY`.
   - [ ] Run languages **sequentially** (account cap is 150 rpm; generator runs at 100 rpm).
4. **Packing, Silence-Gap Audit & Retry:**
   - [ ] Run `pack_voice.py --lang <lang> --artifact-id voice_<lang>_sarvam_v1 --version v<N> --bitrate 24`.
   - [ ] Run `verify_pack.py` (strictly sorted IDs, valid Opus frames, SHA-256 match, `< 20 MB`, all required keys present).
   - [ ] Retry any clip with internal silence gap **`>= 400 ms`** (any clip), **`>= 350 ms`** (`SENT_*`), **`>= 4` pauses `>= 180 ms`** (`SENT_*`), or **`> 240 ms`** (non-sentence) — keep best of up to 3–4 takes (`temperature=0.55` for sentences), then repack and re-verify until warnings are minimized/zero.
   - [ ] Run the **speaking-rate outlier scan** (`cps < 0.62 × median` or `> 1.55 × median`) and **packed RMS spread check** (`rms_db_spread > 3.5 dB` indicates a peak-clamped quiet clip such as `BN` `N1`). Listen to every flagged clip and regenerate genuine defects.
5. **Post-Pack Ear Check (Mandatory):**
   - [ ] Stitch and **listen** to: `F1c`, `F100c`, `F50c+PA50+APP_PHONEPE_CREDIT`, `APP_AMAZON_PAY_CREDIT`, `APP_WHATSAPP_CREDIT`, `APP_PAYZAPP_CREDIT`, `APP_LXME_CREDIT`, `APP_INDMONEY_CREDIT`, `APP_TVAM_CREDIT`, `APP_SALARYSE_DEBIT`, `APP_CHEQ_CREDIT`, `BANK_AXIS_CREDIT`, `BANK_CANARA_CREDIT`, `BANK_SBI_CARD_DEBIT`, `BANK_AMEX_DEBIT`, `BANK_BUPB_CREDIT`, `BANK_HDFC_CREDIT`, `BANK_ICICI_CREDIT`, `BANK_IDBI_CREDIT`, `BANK_NSDL_PB_CREDIT`, `BANK_TJSB_CREDIT`, `BANK_DBS_CREDIT`, `SENT_DAILY_SUMMARY_*`, and `SENT_GREETING_EXPIRING_*`.
   - [ ] Check for wrong Hindi/foreign accent leaks, dropped vowels, stutters, or tail volume drops.
6. **Upload, Sync, Test & Keep Legacy Live:**
   - [ ] Upload under versioned path `voices/<artifact_id>/v<N>/<artifact_id>.zip`; **never delete older R2 versions** until users have upgraded.
   - [ ] Patch `manifest.json` **last**; verify `HTTP 206` Range on new ZIPs and `HTTP 200` on legacy ZIPs.
   - [ ] Update `ModelCatalog.kt` version + SHA-256 (and bundled assets if English).
   - [ ] Rebuild `tools/voicepack/<lang>_voice_review.xlsx` via `build_lang_excel.py`.
   - [ ] Run `testPlayStoreDebugUnitTest`, `testDirectApkDebugUnitTest`, `lintPlayStoreDebug`, commit, and push.
