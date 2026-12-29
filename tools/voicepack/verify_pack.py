"""Verifies a built PSVP v1 voice pack ZIP against its manifest and format invariants."""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import struct
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def parse_psvp(data: bytes) -> tuple[dict, dict[str, tuple[int, int, int, int]]]:
    assert len(data) >= 64, "PSVP too small"
    magic, version, flags, sr, clip_count, idx_off, id_off, data_off, lang_b, voice_b, _ = struct.unpack_from(
        "<4sHHIIIII8s24sI", data, 0
    )
    assert magic == b"PSVP", f"Bad magic: {magic!r}"
    assert version == 1, f"Bad version: {version}"
    assert sr == 24000, f"Bad sample rate: {sr}"
    assert idx_off == 64
    assert id_off == idx_off + clip_count * 20
    assert id_off <= data_off <= len(data)

    lang = lang_b.split(b"\x00", 1)[0].decode("ascii")
    voice = voice_b.split(b"\x00", 1)[0].decode("ascii")
    id_pool = data[id_off:data_off]
    data_len_total = len(data) - data_off

    entries: dict[str, tuple[int, int, int, int]] = {}
    prev_key = b""
    for i in range(clip_count):
        e_id_off, e_id_len, e_d_off, e_d_len, samples_24k, frames = struct.unpack_from(
            "<IHIIIH", data, idx_off + i * 20
        )
        assert e_id_off + e_id_len <= len(id_pool)
        assert e_d_off + e_d_len <= data_len_total
        key_b = id_pool[e_id_off:e_id_off + e_id_len]
        assert key_b > prev_key, f"IDs not strictly sorted at {i}: {key_b!r}"
        prev_key = key_b
        cid = key_b.decode("utf-8")

        # Validate internal length-prefixed Opus frames
        clip_slice = data[data_off + e_d_off:data_off + e_d_off + e_d_len]
        pre_skip = struct.unpack_from("<H", clip_slice, 0)[0]
        p = 2
        seen_frames = 0
        while p < len(clip_slice):
            assert p + 2 <= len(clip_slice), f"Truncated frame len in {cid}"
            flen = struct.unpack_from("<H", clip_slice, p)[0]
            p += 2
            assert 1 <= flen <= 1500 and p + flen <= len(clip_slice), f"Bad frame len {flen} in {cid}"
            p += flen
            seen_frames += 1
        assert p == len(clip_slice), f"Trailing bytes in {cid}"
        assert seen_frames == frames, f"Frame count mismatch in {cid}: {seen_frames} != {frames}"
        assert samples_24k > 0 and pre_skip < 2400
        entries[cid] = (e_d_off, e_d_len, samples_24k, frames)

    header = {"version": version, "flags": flags, "sr": sr, "clip_count": clip_count, "lang": lang, "voice": voice}
    return header, entries


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--zip", default=str(ROOT / "dist" / "voice_mr_sarvam_v1.zip"))
    ap.add_argument("--manifest", default=str(ROOT / "manifests" / "mr_tier2_single.csv"))
    ap.add_argument("--lang", default=None)
    args = ap.parse_args()

    zp = Path(args.zip)
    size_bytes = zp.stat().st_size
    assert size_bytes <= 20_000_000, f"Pack exceeds 20 MB cap: {size_bytes}"
    sha = hashlib.sha256(zp.read_bytes()).hexdigest()

    with zipfile.ZipFile(zp, "r") as z:
        names = set(z.namelist())
        for req in ("voice.psvp", "voice_meta.json", "NOTICE.txt"):
            assert req in names, f"Missing {req} in zip"
        psvp_bytes = z.read("voice.psvp")
        meta = json.loads(z.read("voice_meta.json").decode("utf-8"))

    header, entries = parse_psvp(psvp_bytes)
    with Path(args.manifest).open(encoding="utf-8", newline="") as f:
        manifest_ids = {r["clip_id"] for r in csv.DictReader(f)}

    missing = manifest_ids - set(entries.keys())
    extra = set(entries.keys()) - manifest_ids
    assert not missing, f"Missing clip IDs: {sorted(missing)[:10]}"
    assert not extra, f"Extra clip IDs: {sorted(extra)[:10]}"
    assert hashlib.sha256(psvp_bytes).hexdigest() == meta["psvp_sha256"], "PSVP SHA mismatch!"

    # Verify key boundary amounts resolve cleanly across all supported Sarvam languages
    required_keys = [
        "F1c", "F19c", "F900c", "F919c", "F999c",
        "T1c", "T1p", "L1c", "L1p", "PA1", "PA99", "PO1", "PO99",
        "APP_PHONEPE_CREDIT", "APP_BHIM_CREDIT", "APP_AMAZON_PAY_CREDIT",
        "BANK_HDFC_CREDIT", "BANK_SBI_CREDIT", "BANK_ICICI_CREDIT",
        "SENT_AMT_CREDIT_TAIL", "SENT_AMT_DEBIT_TAIL",
        "SENT_GREETING_FIRST_ACT", "SENT_GREETING_REINSTALL_1D",
        "SENT_GREETING_EXPIRED", "SENT_PRO_ACTIVATED",
        "SENT_ONBOARDING_VOICE_HELP_STEP1", "SENT_PERM_GUIDE_AUTOSTART_SPOKEN",
        "N1", "N19", "N50", "N100", "H1", "H9",
        "CURR_AND", "CURR_USD", "CURR_EUR", "CURR_GBP", "CURR_AED",
        "CURR_SGD", "CURR_AUD", "CURR_CAD", "CURR_JPY",
        "CURR_CENT", "CURR_PENCE", "CURR_FILS",
    ]
    if args.lang == "en":
        required_keys.extend([
            "CURR_USD_PL", "CURR_EUR_PL", "CURR_GBP_PL", "CURR_AED_PL",
            "CURR_SGD_PL", "CURR_AUD_PL", "CURR_CAD_PL", "CURR_CENT_PL",
        ])
    for req_id in required_keys:
        assert req_id in entries, f"Key clip missing: {req_id}"

    print(f"VERIFY PASS: {zp.name}")
    print(f"  zip_bytes={size_bytes:,} ({size_bytes / 1_000_000:.2f} MB / {size_bytes / (1024*1024):.2f} MiB)")
    print(f"  zip_sha256={sha}")
    print(f"  psvp_bytes={len(psvp_bytes):,} clips={header['clip_count']} lang={header['lang']} voice={header['voice']}")
    print(f"  avg_dur={meta['avg_duration_s']}s rms_spread={meta['rms_db_spread']}dB saved_vs_ogg={meta['raw_vs_ogg_saved_bytes']:,}B")


if __name__ == "__main__":
    main()
