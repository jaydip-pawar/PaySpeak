"""Post-processes generated WAVs, encodes 24 kbps raw Opus packets, packs PSVP v1 blob, verifies, and zips.

Output:
  tools/voicepack/dist/voice_mr_sarvam_v1/voice.psvp
  tools/voicepack/dist/voice_mr_sarvam_v1/voice_meta.json
  tools/voicepack/dist/voice_mr_sarvam_v1/NOTICE.txt
  tools/voicepack/dist/voice_mr_sarvam_v1.zip
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import shutil
import struct
import subprocess
import tempfile
import wave
import zipfile
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent
SR = 24000


def read_pcm16(path: Path) -> np.ndarray:
    with wave.open(str(path), "rb") as w:
        assert w.getnchannels() == 1 and w.getsampwidth() == 2 and w.getframerate() == SR
        raw = w.readframes(w.getnframes())
    return np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0


def write_pcm16(path: Path, samples: np.ndarray) -> None:
    clipped = np.clip(samples, -0.99, 0.99)
    pcm = (clipped * 32767.0).astype(np.int16)
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm.tobytes())


def trim_and_normalize(samples: np.ndarray, pad_ms: float = 18.0, fade_ms: float = 4.0, thresh_db: float = -42.0, target_rms: float = 0.16) -> tuple[np.ndarray, float, float]:
    x = samples - float(np.mean(samples))
    win = max(1, int(SR * 0.01))
    thresh = 10.0 ** (thresh_db / 20.0)
    frames = np.arange(0, max(1, len(x) - win), win)
    rms_env = np.array([math.sqrt(float(np.mean(x[i:i + win] ** 2)) + 1e-12) for i in frames])
    active = np.where(rms_env >= thresh)[0]
    if len(active) == 0:
        return x, 0.0, -99.0
    lead_idx = int(frames[active[0]])
    trail_idx = min(len(x), int(frames[active[-1]]) + win)
    pad = int(SR * pad_ms / 1000.0)
    y = x[max(0, lead_idx - pad):min(len(x), trail_idx + pad)].copy()

    active_samples = np.concatenate([x[i:i + win] for i in frames[active]])
    cur_rms = math.sqrt(float(np.mean(active_samples ** 2)) + 1e-12)
    gain = min(target_rms / max(cur_rms, 1e-6), 0.96 / max(float(np.max(np.abs(y))), 1e-6))
    y *= gain

    fade = min(int(SR * fade_ms / 1000.0), len(y) // 4)
    if fade > 0:
        ramp = 0.5 - 0.5 * np.cos(np.linspace(0, math.pi, fade))
        y[:fade] *= ramp
        y[-fade:] *= ramp[::-1]

    peak = float(np.max(np.abs(y)))
    rms_db = 20.0 * math.log10(max(math.sqrt(float(np.mean(y ** 2))), 1e-6))
    return y, peak, rms_db


def parse_ogg_opus_packets(ogg_bytes: bytes) -> tuple[int, list[bytes]]:
    """Extracts pre_skip (at 48 kHz) and raw Opus audio packets from an Ogg Opus stream."""
    pos = 0
    n = len(ogg_bytes)
    packets: list[bytes] = []
    cur = bytearray()
    page_idx = 0
    pre_skip_48k = 0
    while pos + 27 <= n:
        if ogg_bytes[pos:pos + 4] != b"OggS":
            raise ValueError(f"Bad OggS sync at {pos}")
        n_segs = ogg_bytes[pos + 26]
        seg_table = ogg_bytes[pos + 27:pos + 27 + n_segs]
        pos += 27 + n_segs
        for seg_len in seg_table:
            cur.extend(ogg_bytes[pos:pos + seg_len])
            pos += seg_len
            if seg_len < 255:
                pkt = bytes(cur)
                cur.clear()
                if pkt.startswith(b"OpusHead"):
                    pre_skip_48k = struct.unpack_from("<H", pkt, 10)[0]
                elif pkt.startswith(b"OpusTags"):
                    pass
                else:
                    packets.append(pkt)
        page_idx += 1
    if cur:
        packets.append(bytes(cur))
    return pre_skip_48k, packets


def pack_psvp(out_path: Path, lang_code: str, voice_id: str, clip_records: list[tuple[str, bytes, int, int]]) -> None:
    """Writes PSVP v1 binary with sorted clip IDs."""
    clip_records.sort(key=lambda r: r[0].encode("utf-8"))
    clip_count = len(clip_records)
    index_offset = 64
    id_pool = bytearray()
    data_pool = bytearray()
    index_buf = bytearray()

    for cid, payload, pcm_samples_24k, frame_count in clip_records:
        id_b = cid.encode("utf-8")
        id_off = len(id_pool)
        id_pool.extend(id_b)
        d_off = len(data_pool)
        data_pool.extend(payload)
        index_buf.extend(
            struct.pack("<IHIIIH", id_off, len(id_b), d_off, len(payload), pcm_samples_24k, frame_count)
        )

    id_pool_offset = index_offset + len(index_buf)
    data_offset = id_pool_offset + len(id_pool)
    lang_b = lang_code.encode("ascii")[:8].ljust(8, b"\x00")
    voice_b = voice_id.encode("ascii")[:24].ljust(24, b"\x00")
    header = struct.pack(
        "<4sHHIIIII8s24sI",
        b"PSVP", 1, 0, SR, clip_count, index_offset, id_pool_offset, data_offset, lang_b, voice_b, 0
    )
    assert len(header) == 64
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(header + index_buf + id_pool + data_pool)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def max_internal_silence_ms(y: np.ndarray, thresh_db: float = -42.0) -> int:
    win = max(1, int(SR * 0.01))
    thresh = 10.0 ** (thresh_db / 20.0)
    frames = range(0, max(1, len(y) - win), win)
    sil = [math.sqrt(float(np.mean(y[i:i + win] ** 2)) + 1e-12) < thresh for i in frames]
    active_idx = [idx for idx, is_sil in enumerate(sil) if not is_sil]
    if len(active_idx) < 2:
        return 0
    first, last = active_idx[0], active_idx[-1]
    best = 0
    cur = 0
    for idx in range(first, last):
        if sil[idx]:
            cur += 10
            if cur > best:
                best = cur
        else:
            cur = 0
    return best


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--lang", default="mr")
    ap.add_argument("--artifact-id", default="voice_mr_sarvam_v1")
    ap.add_argument("--version", default="v1")
    ap.add_argument("--bitrate", type=int, default=24)
    args = ap.parse_args()

    opusenc = shutil.which("opusenc")
    if not opusenc:
        raise SystemExit("opusenc not found in PATH")

    spec = json.loads((ROOT / "grammar" / f"{args.lang}.json").read_text(encoding="utf-8"))
    speaker = spec["speaker"]
    cache_dir = ROOT / "cache" / f"{args.lang}_{speaker}"
    index_map = json.loads((cache_dir / "index_map.json").read_text(encoding="utf-8"))

    dist_dir = ROOT / "dist" / args.artifact_id
    dist_dir.mkdir(parents=True, exist_ok=True)

    clip_records: list[tuple[str, bytes, int, int]] = []
    rms_list: list[float] = []
    durs_s: list[float] = []
    total_ogg_bytes = 0
    total_raw_bytes = 0
    silent_or_bad = []
    gap_warnings = []

    with tempfile.TemporaryDirectory() as td:
        td_path = Path(td)
        wav_tmp = td_path / "in.wav"
        opus_tmp = td_path / "out.opus"
        for i, (cid, fname) in enumerate(sorted(index_map.items()), start=1):
            src = cache_dir / fname
            pcm = read_pcm16(src)
            y, peak, rms_db = trim_and_normalize(pcm)
            if peak < 0.05 or rms_db < -35.0 or len(y) < 1200:
                silent_or_bad.append((cid, peak, rms_db, len(y)))
            max_gap = max_internal_silence_ms(y)
            gap_limit = 420 if cid.startswith("SENT_") else 240
            if max_gap > gap_limit:
                gap_warnings.append((cid, max_gap))
            rms_list.append(rms_db)
            durs_s.append(len(y) / SR)

            write_pcm16(wav_tmp, y)
            subprocess.run(
                [opusenc, "--quiet", "--bitrate", str(args.bitrate), "--framesize", "20", "--speech", str(wav_tmp), str(opus_tmp)],
                check=True,
            )
            ogg = opus_tmp.read_bytes()
            total_ogg_bytes += len(ogg)
            pre_skip_48k, packets = parse_ogg_opus_packets(ogg)
            pre_skip_24k = pre_skip_48k // 2
            payload = bytearray(struct.pack("<H", pre_skip_24k))
            for pkt in packets:
                assert len(pkt) < 65535
                payload.extend(struct.pack("<H", len(pkt)))
                payload.extend(pkt)
            total_raw_bytes += len(payload)
            clip_records.append((cid, bytes(payload), len(y), len(packets)))

            if i % 300 == 0 or i == len(index_map):
                print(f"Encoded {i}/{len(index_map)} clips...", flush=True)

    if silent_or_bad:
        print(f"WARNING: {len(silent_or_bad)} quiet/short clips:", silent_or_bad[:10])
    if gap_warnings:
        print(f"WARNING: {len(gap_warnings)} clips with long internal silence gaps:", sorted(gap_warnings, key=lambda x: -x[1])[:15])

    psvp_path = dist_dir / "voice.psvp"
    pack_psvp(psvp_path, spec["language_code"], speaker[:24], clip_records)
    psvp_sha = sha256_file(psvp_path)

    meta = {
        "artifact_id": args.artifact_id,
        "version": args.version,
        "format": "psvp-opus-v1",
        "language_code": spec["language_code"],
        "model": spec["model"],
        "speaker": speaker,
        "mode": spec["mode"],
        "sample_rate_hz": SR,
        "opus_bitrate_kbps": args.bitrate,
        "clip_count": len(clip_records),
        "max_amount_rupees": spec["max_amount_rupees"],
        "avg_duration_s": round(sum(durs_s) / len(durs_s), 3),
        "min_duration_s": round(min(durs_s), 3),
        "max_duration_s": round(max(durs_s), 3),
        "rms_db_min": round(min(rms_list), 2),
        "rms_db_max": round(max(rms_list), 2),
        "rms_db_spread": round(max(rms_list) - min(rms_list), 2),
        "internal_gap_warning_count": len(gap_warnings),
        "psvp_bytes": psvp_path.stat().st_size,
        "psvp_sha256": psvp_sha,
        "raw_vs_ogg_saved_bytes": total_ogg_bytes - total_raw_bytes,
    }
    (dist_dir / "voice_meta.json").write_text(json.dumps(meta, indent=2, ensure_ascii=False), encoding="utf-8")

    lang_names = {
        "mr-IN": "Marathi",
        "hi-IN": "Hindi",
        "en-IN": "English (India)",
        "gu-IN": "Gujarati",
        "bn-IN": "Bengali",
        "kn-IN": "Kannada",
        "te-IN": "Telugu",
    }
    lang_label = lang_names.get(spec["language_code"], spec["language_code"])
    notice = (
        f"PaySpeak {lang_label} Voice Pack ({args.artifact_id})\n"
        "- Audio generated under PaySpeak's commercial Sarvam AI account (Bulbul v4 Flash).\n"
        "- For use inside PaySpeak only; redistribution as standalone audio files is prohibited.\n"
        "- Encoded with libopus (BSD-3-Clause) and decoded with libopus (BSD-3-Clause) + Sonic (Apache-2.0).\n"
    )
    (dist_dir / "NOTICE.txt").write_text(notice, encoding="utf-8")

    zip_path = ROOT / "dist" / f"{args.artifact_id}.zip"
    with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_STORED) as z:
        for fn in ("voice.psvp", "voice_meta.json", "NOTICE.txt"):
            z.write(dist_dir / fn, arcname=fn)
    zip_sha = sha256_file(zip_path)
    meta["zip_bytes"] = zip_path.stat().st_size
    meta["zip_sha256"] = zip_sha
    (dist_dir / "voice_meta.json").write_text(json.dumps(meta, indent=2, ensure_ascii=False), encoding="utf-8")
    # Update zip with final voice_meta.json
    with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_STORED) as z:
        for fn in ("voice.psvp", "voice_meta.json", "NOTICE.txt"):
            z.write(dist_dir / fn, arcname=fn)
    zip_sha = sha256_file(zip_path)

    print("\n=== PACK VERIFICATION SUMMARY ===")
    print(json.dumps({**meta, "final_zip_bytes": zip_path.stat().st_size, "final_zip_sha256": zip_sha}, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
