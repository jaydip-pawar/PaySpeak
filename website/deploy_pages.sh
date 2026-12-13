#!/usr/bin/env bash
set -euo pipefail
# Deploy PaySpeak static website to Cloudflare Pages (free tier, unlimited bandwidth)
# Usage: ./website/deploy_pages.sh
cd "$(dirname "$0")"
cp -f ../assets/brand/payspeak_playstore_512.png assets/payspeak-icon-512.png 2>/dev/null || true
npx --yes wrangler pages deploy . --project-name payspeak-web
