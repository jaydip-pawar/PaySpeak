#!/usr/bin/env python3
"""
Upload 7-language PaySpeak AI presenter onboarding MP4 videos to Cloudflare R2
via the authenticated PaySpeak Worker (/admin/ota/videos/onboarding_{lang}.mp4).

Usage:
  # Place generated 720x900 H.264 MP4s in ml/videos/dist/onboarding_{en,hi,mr,gu,bn,kn,te}.mp4
  python3 ml/videos/upload_videos_r2.py
"""
import os
import pathlib
import sys
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
ENV_FILE = ROOT / "cloudflare-worker" / ".env.cloudflare"
DIST_DIR = ROOT / "ml" / "videos" / "dist"
LANGS = ["en", "hi", "mr", "gu", "bn", "kn", "te"]


def load_env():
    env = dict(os.environ)
    if ENV_FILE.is_file():
        for line in ENV_FILE.read_text().splitlines():
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                k, v = line.split("=", 1)
                env.setdefault(k.strip(), v.strip().strip('"').strip("'"))
    return env


def main():
    env = load_env()
    base = (env.get("PAYSPEAK_CF_URL") or env.get("PAYSPEAK_API_URL") or "https://payspeak-api.payspeak-in.workers.dev").rstrip("/")
    admin_key = env.get("PAYSPEAK_CF_ADMIN_KEY") or env.get("ADMIN_API_KEY") or ""
    if not admin_key:
        print("ERROR: PAYSPEAK_CF_ADMIN_KEY missing in cloudflare-worker/.env.cloudflare", file=sys.stderr)
        sys.exit(1)

    uploaded = 0
    for lang in LANGS:
        mp4 = DIST_DIR / f"onboarding_{lang}.mp4"
        if not mp4.is_file():
            print(f"[SKIP] Missing {mp4}")
            continue
        url = f"{base}/admin/ota/videos/onboarding_{lang}.mp4"
        data = mp4.read_bytes()
        req = urllib.request.Request(
            url,
            data=data,
            method="PUT",
            headers={
                "X-Admin-Key": admin_key,
                "Content-Type": "video/mp4",
                "User-Agent": "PaySpeak-Uploader/1.0",
            },
        )
        with urllib.request.urlopen(req, timeout=120) as resp:
            print(f"[OK] {lang} ({len(data)/1024:.1f} KB) -> HTTP {resp.status}: {resp.read().decode()}")
            uploaded += 1
    print(f"Done. Uploaded {uploaded} onboarding videos.")


if __name__ == "__main__":
    main()
