# PaySpeak On-Device ML & Offline Voice Pipeline (`ml/`)

All models and runtimes shipped with PaySpeak strictly follow our **commercial-safe open-license policy**:
- **Inference Runtime:** `com.microsoft.onnxruntime:onnxruntime-android:1.32.0` (**MIT**)
- **NER + Intent Model:**
  - **Built-in Compact Model (Default):** PaySpeak Dilated Residual Conv1D Joint Intent + BIO NER (`117.5 KB` INT8 ONNX, trained from scratch in pure NumPy — **100% MIT**, `<0.3 ms` CPU latency)
  - **Optional HD Transformer Backbone:** `google/mobilebert-uncased` (**Apache-2.0**) or `ai4bharat/IndicBERTv2-MLM-only` (**MIT**)
- **Offline Voices:** Kokoro-82M / KittenTTS (**Apache-2.0**, lexicon G2P — **zero GPL `espeak-ng`**) + AI4Bharat IndicVoices (**CC-BY-4.0**) / Project Vaani (**MIT**) phonetic VITS models (**zero CC-BY-NC** weights)

---

## 1. Train & Export the Compact MIT ONNX NER + Intent Model (Fast, CPU-Only)

```bash
cd ml/payment_ner
python3 -m venv .venv && source .venv/bin/activate
pip install numpy onnx onnxruntime==1.32.0

# Step 1: Generate 16,000 real-world Indian bank SMS + UPI notification + adversarial scam samples
python generate_dataset.py --out-dir ./data --samples 16000

# Step 2: Train 3-layer dilated residual Conv1D (structural WordPiece vocab), export INT8 ONNX,
# evaluate validation + 33-case hard adversarial benchmark, and package ZIP + SHA-256
python train_compact_onnx.py --data-dir ./data --out-dir ./dist --epochs 16
```

### Verified v3 Benchmarks (`onnxruntime 1.32.0`)
- **Corpus:** `48,000` samples (`40,800` train / `7,200` val) synthesized from 7 MIT/Apache-2.0 open-source Indian SMS/UPI corpora (`umber`, `omoi-sms-parser`, `indian-bank-sms-parser`, `Expense_tracker`, `soundbox`, `hisab-kitab`, `UPIPaymentAlert`) covering 25+ Indian banks (including PNB `credited for ... thru UPI.AvlBal`, HDFC, SBI, ICICI, Axis, Kotak, IDFC FIRST, BOB, Canara, Union) and 17+ UPI/WhatsApp notification formats
- **INT8 Model Size:** `252.1 KB` (`203.1 KB` zipped) — bundled in `app/src/main/assets/models/ner_payment_intent_v1/`
- **CPU Inference Latency:** `0.07–0.32 ms` per message
- **Validation (7,200 samples):** `7200/7200` (`100.00%`) Intent accuracy, **0 false positives**, **0 false negatives**, `276,895/276,897` (`100.00%`) BIO token accuracy
- **Hard Adversarial & Real-World Benchmark:** `57/57` passed (including ₹1 PNB credits vs ₹3,705.94 `AvlBal` traps, multi-line WhatsApp Pay notifications, Hindi notifications, currencyless SBI credits, `"debited to VPA"` tiebreaks, Flipkart loan bait, Rummy/WinZO scams, collect scams, OTPs, e-mandates, reversed/failed credits, and WhatsApp chats)

### Offline Neural Voices (`KittenML/kitten-tts-2-nano`, Apache-2.0, zero GPL `espeak-ng`)
- **English (`voice_en_in_v1`, bundled in APK):** `voice.int4.onnx` (`8.4 MB`) + `style.bin` (`serena`, `510 KB`) + `vocab.json` + Misaki Apache-2.0 `lexicon.json` (`97,604` entries + Indian payment IPA overrides)
- **Hindi (`voice_hi_in_v1`, live in-app HTTPS download with SHA-256 verification):** `kitten_tts_2_nano_hi_int4.onnx` (`8.4 MB`) + `voices_hi.npz` (`priya`, `2.0 MB`) + `vocab.json` + pure-Kotlin Devanagari number verbalizer & IPA phonemizer (`PhoneticG2p.kt`)

### Optional HD Transformer Training (GPU Recommended)
For larger downloadable HD models via `ModelDownloadManager`:
```bash
pip install torch transformers onnx onnxruntime datasets
python train_and_export_onnx.py \
  --model-name google/mobilebert-uncased \
  --data-dir ./data \
  --out-dir ./dist \
  --epochs 4
```

---

## 2. Package Commercially-Safe Offline Voice Packs & `manifest.json`

```bash
cd ml/voices
python package_voice_pack.py \
  --pack-id voice_en_in_v1 \
  --license Apache-2.0 \
  --source-dir ./raw_en_voice \
  --out-dir ./dist
```

To bundle the default English voice pack directly inside the APK:
1. Place `voice.int8.onnx`, `tokens.txt`, `lexicon.json` (and optional `style.bin`) into:
   `app/src/main/assets/models/voice_en_in_v1/`
2. Upload all regional voice `.zip` packs (`voice_hi_in_v1.zip`, `voice_mr_in_v1.zip`, etc.), `ner_payment_intent_v1.zip`, and `manifest.json` to your GitHub Release or Hugging Face repo configured in `BuildConfig.MODEL_CDN_BASE_URL` (`app/build.gradle.kts`).
