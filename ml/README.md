# PaySpeak On-Device ML & Offline Voice Pipeline (`ml/`)

All models and runtimes shipped with PaySpeak strictly follow our **commercial-safe open-license policy**:
- **Inference Runtime:** `com.microsoft.onnxruntime:onnxruntime-android` (**MIT**)
- **NER + Intent Backbone:** `google/mobilebert-uncased` (**Apache-2.0**) or `ai4bharat/IndicBERTv2-MLM-only` (**MIT**)
- **Offline Voices:** Kokoro-82M / KittenTTS (**Apache-2.0**, lexicon G2P — **zero GPL `espeak-ng`**) + AI4Bharat IndicVoices (**CC-BY-4.0**) / Project Vaani (**MIT**) phonetic VITS models (**zero CC-BY-NC** weights)

---

## 1. Train & Export the Quantized NER + Intent Model

```bash
cd ml/payment_ner
python3 -m venv .venv && source .venv/bin/activate
pip install torch transformers onnx onnxruntime datasets

# Step 1: Generate balanced Indian UPI + Bank SMS dataset (5 intents + BIO spans)
python generate_dataset.py --out-dir ./data --samples 8000

# Step 2: Fine-tune joint Intent + BIO NER model, export ONNX, quantize INT8, zip + SHA-256
python train_and_export_onnx.py \
  --model-name google/mobilebert-uncased \
  --data-dir ./data \
  --out-dir ./dist \
  --epochs 4
```

This outputs:
- `ml/payment_ner/dist/ner_payment_intent_v1.zip` (containing `payment_ner.int8.onnx`, `vocab.txt`, `labels.json`)
- SHA-256 digest ready to upload to **GitHub Releases** or **Hugging Face Hub**.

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
