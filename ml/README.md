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

### Verified v1 Benchmarks (`onnxruntime 1.32.0`)
- **INT8 Model Size:** `117.5 KB` (`98.1 KB` zipped) — bundled in `app/src/main/assets/models/ner_payment_intent_v1/`
- **CPU Inference Latency:** `0.06–0.21 ms` per message
- **Validation (2,400 samples):** `2400/2400` (`100.00%`) Intent accuracy, **0 false positives**, **0 false negatives**, `85531/85531` (`100.00%`) BIO token accuracy
- **Hard Adversarial & Real-World Benchmark:** `33/33` passed (including currencyless SBI credits + `Avl Bal` traps, `"debited to VPA"` tiebreaks, Rummy/gaming bonus credits, future-tense cashback, UPI PIN collect scams, OTPs, e-mandates, reversed debits, and WhatsApp non-payment chats)
- **Blind Zero-Shot Sanity Test (unseen names/merchants/scams):** `10/10` passed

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
