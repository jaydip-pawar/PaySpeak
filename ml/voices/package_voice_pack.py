#!/usr/bin/env python3
"""License-audited packager for PaySpeak offline ONNX voice packs and manifest.json.

Strictly rejects GPL/LGPL/AGPL/CC-BY-NC licenses and espeak-ng binary/data blobs.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import zipfile
from pathlib import Path

APPROVED_LICENSES = {"Apache-2.0", "MIT", "BSD-3-Clause", "CC-BY-4.0"}
FORBIDDEN_FILE_PATTERNS = ("espeak", "gpl", "noncommercial")


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--pack-id", required=True, help="e.g. voice_en_in_v1 or voice_hi_in_v1")
    parser.add_argument("--license", required=True, help="SPDX license ID (Apache-2.0, MIT, BSD-3-Clause, CC-BY-4.0)")
    parser.add_argument("--source-dir", type=Path, required=True)
    parser.add_argument("--out-dir", type=Path, default=Path("./dist"))
    parser.add_argument("--cdn-base-url", default="https://huggingface.co/payspeak-models/payspeak-packs/resolve/main/v1")
    args = parser.parse_args()

    if args.license not in APPROVED_LICENSES:
        raise SystemExit(
            f"REJECTED license '{args.license}'. Only {sorted(APPROVED_LICENSES)} are permitted for commercial distribution."
        )

    files = [p for p in sorted(args.source_dir.iterdir()) if p.is_file()]
    names = {p.name for p in files}
    for required in ("voice.int8.onnx", "tokens.txt"):
        if required not in names:
            raise SystemExit(f"Missing required voice pack file: {required}")

    for f in files:
        lower = f.name.lower()
        if any(bad in lower for bad in FORBIDDEN_FILE_PATTERNS):
            raise SystemExit(f"REJECTED forbidden copyleft/non-commercial asset: {f.name}")

    args.out_dir.mkdir(parents=True, exist_ok=True)
    zip_path = args.out_dir / f"{args.pack_id}.zip"
    with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for f in files:
            zf.write(f, arcname=f.name)

    digest = sha256_file(zip_path)
    manifest_path = args.out_dir / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8")) if manifest_path.is_file() else {"version": 1, "artifacts": {}}
    manifest["artifacts"][args.pack_id] = {
        "url": f"{args.cdn_base_url.rstrip('/')}/{zip_path.name}",
        "sha256": digest,
        "license": args.license,
        "size_bytes": zip_path.stat().st_size,
    }
    manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"Packaged {zip_path.name} ({args.license}) sha256={digest}")


if __name__ == "__main__":
    main()
