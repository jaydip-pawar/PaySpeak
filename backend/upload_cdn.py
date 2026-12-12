#!/usr/bin/env python3
"""Optional zero-cost production CDN uploader for PaySpeak OTA models & voice packs.

Supports publishing `backend/releases/live/` to:
1. Cloudflare R2 ($0/month for 10 GB storage + UNLIMITED free egress!) via S3-compatible endpoint
2. Your own Hugging Face Hub repo ($0/month unlimited free bandwidth)
3. GitHub Releases ($0/month global CDN, up to 2 GB/file)

Once uploaded, set `PAYSPEAK_PUBLIC_MODEL_BASE_URL` on your FastAPI server (or point the Android
release build directly at your free CDN URL with `-PPAYSPEAK_API_URL=...`) so your backend pays
$0 in bandwidth even with 100,000+ downloads.
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
from pathlib import Path

LIVE_DIR = Path(__file__).resolve().parent / "releases" / "live"


def rewrite_manifest_for_cdn(live_dir: Path, public_base_url: str) -> Path:
    manifest_path = live_dir / "manifest.json"
    data = json.loads(manifest_path.read_text(encoding="utf-8"))
    base = public_base_url.rstrip("/")
    for _, entry in data.get("artifacts", {}).items():
        url = str(entry.get("url", ""))
        if url.startswith("/models/"):
            rel = url.removeprefix("/models/")
            entry["url"] = f"{base}/{rel}"
    out = live_dir / "manifest.cdn.json"
    out.write_text(json.dumps(data, indent=2), encoding="utf-8")
    return out


def main() -> None:
    parser = argparse.ArgumentParser(description="Upload PaySpeak OTA packs to a $0/month CDN.")
    parser.add_argument("--provider", choices=["r2", "hf", "gh-release"], required=True)
    parser.add_argument("--target", required=True, help="R2 bucket name, HF repo_id (org/repo), or GitHub tag (e.g. ota-v5)")
    parser.add_argument("--public-base-url", required=True, help="Public HTTPS base URL where files will be served")
    args = parser.parse_args()

    cdn_manifest = rewrite_manifest_for_cdn(LIVE_DIR, args.public_base_url)
    print(f"Generated CDN manifest: {cdn_manifest}")

    if args.provider == "r2":
        endpoint = os.environ.get("R2_ENDPOINT_URL")
        if not endpoint:
            raise SystemExit("Set R2_ENDPOINT_URL (https://<account_id>.r2.cloudflarestorage.com) + AWS_ACCESS_KEY_ID/AWS_SECRET_ACCESS_KEY")
        subprocess.run(
            ["aws", "s3", "sync", str(LIVE_DIR), f"s3://{args.target}", "--endpoint-url", endpoint, "--exclude", "manifest.json"],
            check=True,
        )
        subprocess.run(
            ["aws", "s3", "cp", str(cdn_manifest), f"s3://{args.target}/manifest.json", "--endpoint-url", endpoint, "--content-type", "application/json"],
            check=True,
        )
        print("Uploaded all OTA models & voices to Cloudflare R2 ($0 egress)!")
    elif args.provider == "hf":
        subprocess.run(
            ["huggingface-cli", "upload", args.target, str(LIVE_DIR), ".", "--repo-type", "model"],
            check=True,
        )
        subprocess.run(
            ["huggingface-cli", "upload", args.target, str(cdn_manifest), "manifest.json", "--repo-type", "model"],
            check=True,
        )
        print("Uploaded all OTA models & voices to your own Hugging Face repo ($0/month)!")
    elif args.provider == "gh-release":
        files = [str(p) for p in LIVE_DIR.rglob("*.zip")] + [str(cdn_manifest)]
        subprocess.run(["gh", "release", "upload", args.target, *files, "--clobber"], check=True)
        print("Uploaded all OTA zip packs to GitHub Release ($0/month)!")


if __name__ == "__main__":
    main()
