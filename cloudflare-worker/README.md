# PaySpeak Cloudflare Edge API (Workers + R2 + D1)

24/7 global HTTPS backend running on Cloudflare's free tier (`$0/month`):
- **Live URL:** `https://payspeak-api.payspeak-in.workers.dev`
- **Admin Console:** `https://payspeak-api.payspeak-in.workers.dev/admin`
- **R2 Bucket (`OTA_BUCKET`):** `payspeak-ota` (APAC, 10 GB free storage + unlimited free egress)
- **D1 Database (`FEEDBACK_DB`):** `payspeak-feedback` (APAC, `561c95b6-dda7-4f34-afa2-1d87ff65f5c3`)
- **Admin Secret (`ADMIN_API_KEY`):** Stored as an encrypted Cloudflare Worker secret (never committed to git)

## Publishing Future OTA Models / Voice Packs to R2

```bash
export PAYSPEAK_CF_ADMIN_KEY="<your-admin-key>"
./cloudflare-worker/publish_to_cloudflare.sh
```
