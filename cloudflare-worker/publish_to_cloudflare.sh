#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
LIVE_DIR="$ROOT_DIR/backend/releases/live"
API_URL="${PAYSPEAK_CF_URL:-https://payspeak-api.payspeak-in.workers.dev}"

if [ -z "${PAYSPEAK_CF_ADMIN_KEY:-}" ] && [ -f "$ROOT_DIR/cloudflare-worker/.env.cloudflare" ]; then
  # shellcheck disable=SC1091
  source "$ROOT_DIR/cloudflare-worker/.env.cloudflare"
fi

if [ -z "${PAYSPEAK_CF_ADMIN_KEY:-}" ]; then
  echo "ERROR: Set PAYSPEAK_CF_ADMIN_KEY or create cloudflare-worker/.env.cloudflare" >&2
  exit 1
fi

upload_file() {
  local local_path="$1"
  local remote_key="$2"
  echo "Uploading $remote_key ($(du -h "$local_path" | awk '{print $1}'))..."
  curl -sfS -X PUT \
    -H "X-Admin-Key: $PAYSPEAK_CF_ADMIN_KEY" \
    --data-binary "@$local_path" \
    "$API_URL/admin/ota/$remote_key"
  echo ""
}

# Upload all versioned model & voice zip artifacts first
while IFS= read -r -d '' zip_file; do
  rel_key="${zip_file#$LIVE_DIR/}"
  upload_file "$zip_file" "$rel_key"
done < <(find "$LIVE_DIR" -type f -name '*.zip' -print0 | sort -z)

# Upload lightweight OTA UPI/Bank apps catalog if present
if [ -f "$LIVE_DIR/apps_catalog.json" ]; then
  upload_file "$LIVE_DIR/apps_catalog.json" "apps_catalog.json"
fi

# Upload manifest.json LAST so clients only see artifacts already present in R2
upload_file "$LIVE_DIR/manifest.json" "manifest.json"

echo "Done! Verifying live health & manifest:"
curl -sfS "$API_URL/health" && echo ""
