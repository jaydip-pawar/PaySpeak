# PaySpeak Self-Hosted OTA Model & Feedback Server

Lightweight FastAPI server that handles:
1. **User feedback ingestion (`POST /api/v1/feedback`)** — receives privacy-scrubbed false alerts and missed payments from the Android app, runs a second-pass PII scrubber, and deduplicates identical templates in SQLite.
2. **OTA AI Model CDN (`GET /models/manifest.json`, `GET /models/{version}/{file}`)** — serves versioned SHA-256 verified ONNX payment detection packs with HTTP `Range` support.
3. **1-Click Admin Review & Auto-Retrain Console (`GET /admin`)** — approve reported messages, trigger automated synthetic dataset expansion + ONNX retraining + regression gating, and publish passing releases OTA with 1 click.

## Quick Local Run (USB Phone Testing)

```bash
cd backend
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
PAYSPEAK_ADMIN_KEY="change-me" .venv/bin/uvicorn app:app --host 127.0.0.1 --port 8000
```

Then forward your USB Android phone (`debug` APK defaults to `http://127.0.0.1:8000`):
```bash
adb reverse tcp:8000 tcp:8000
```

Open `http://127.0.0.1:8000/admin` in your browser to review reports, run retraining, and publish OTA releases.

## Production Deployment

Set a strong admin key and point release builds to your HTTPS domain:
```bash
export PAYSPEAK_ADMIN_KEY="strong-random-secret"
./gradlew assembleRelease -PPAYSPEAK_API_URL=https://your-domain.example.com
```
