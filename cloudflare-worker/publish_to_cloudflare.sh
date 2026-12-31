#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
LIVE_DIR="$ROOT_DIR/backend/releases/live"
API_URL="${PAYSPEAK_CF_URL:-https://payspeak-api.payspeak-in.workers.dev}"

if [ -z "${PAYSPEAK_CF_ADMIN_KEY:-}" ]; then
  if [ -f "$ROOT_DIR/private/.env.cloudflare" ]; then
    # shellcheck disable=SC1091
    source "$ROOT_DIR/private/.env.cloudflare"
  elif [ -f "$ROOT_DIR/cloudflare-worker/.env.cloudflare" ]; then
    # shellcheck disable=SC1091
    source "$ROOT_DIR/cloudflare-worker/.env.cloudflare"
  fi
fi

if [ -z "${PAYSPEAK_CF_ADMIN_KEY:-}" ]; then
  echo "ERROR: Set PAYSPEAK_CF_ADMIN_KEY or create private/.env.cloudflare" >&2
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

# Upload direct-APK binaries BEFORE app_release.json so clients never see a release pointing to a 404 APK
if [ -d "$LIVE_DIR/apk" ]; then
  while IFS= read -r -d '' apk_file; do
    rel_key="${apk_file#$LIVE_DIR/}"
    upload_file "$apk_file" "$rel_key"
  done < <(find "$LIVE_DIR/apk" -type f -name '*.apk' -print0 | sort -z)
fi

# Upload legal JSON documents (privacy, terms, refund, supported_apps) so /api/v1/legal/* never goes stale
if [ -d "$LIVE_DIR/legal" ]; then
  for legal_file in "$LIVE_DIR"/legal/*.json; do
    [ -f "$legal_file" ] || continue
    rel_key="${legal_file#$LIVE_DIR/}"
    upload_file "$legal_file" "$rel_key"
  done
fi

# Upload lightweight OTA JSON catalogs & remote config AFTER binary artifacts
for json_name in apps_catalog.json remote_config.json app_release.json; do
  if [ -f "$LIVE_DIR/$json_name" ]; then
    upload_file "$LIVE_DIR/$json_name" "$json_name"
  fi
done

# Upload manifest.json LAST so clients only see artifacts already present in R2
upload_file "$LIVE_DIR/manifest.json" "manifest.json"

echo "Done! Verifying live health & manifest:"
curl -sfS "$API_URL/health" && echo ""
