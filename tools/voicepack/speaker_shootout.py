"""Low-cost A/B speaker shootout across all 9 Marathi speakers on Sarvam bulbul:v4-flash.

Generates 4 tricky Marathi phrases per speaker (36 clips, ~909 chars, ~INR 1.82 ex-GST)
so the user can listen side-by-side and choose the most genuinely Marathi voice.
Reads SARVAM_API_KEY from repo-root .env (never prints or logs it).
"""

from __future__ import annotations

import argparse
import base64
import json
import math
import os
import time
import wave
from pathlib import Path

import numpy as np
from sarvamai import SarvamAI

ROOT = Path(__file__).resolve().parent
REPO_ROOT = ROOT.parents[1]
OUT_DIR = ROOT / "pilot" / "speaker_shootout"
SR = 24000
MODEL = "bulbul:v4-flash"
LANG = "mr-IN"

SPEAKERS = [
    "ishita_mr_conversational",
    "mrunal_mr_narration",
    "neha_mr_narration",
    "nilesh_mr_conversation",
    "ritu_mr_insurance",
    "ritu_mr_narration",
    "rupali_mr_stories",
    "soham_mr_narration",
    "mukul_mr_stories",
]

PHRASES = [
    ("74", "चौऱ्याहत्तर रुपये,"),
    ("94", "चौऱ्याण्णव रुपये,"),
    ("13L_74_jama", "तेरा लाख चौऱ्याहत्तर रुपये आपल्या खात्यात जमा झाले."),
    ("500_phonepe", "पाचशे रुपये फोन पे वर प्राप्त झाले."),
]


def load_dotenv(path: Path) -> None:
    if not path.is_file():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        os.environ.setdefault(k.strip(), v.strip().strip('"').strip("'"))


def analyze_wav(path: Path) -> dict:
    with wave.open(str(path), "rb") as w:
        raw = w.readframes(w.getnframes())
        sr = w.getframerate()
    x = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0
    dur = len(x) / sr
    half = len(x) // 2
    r1 = math.sqrt(float(np.mean(x[:half] ** 2)) + 1e-12)
    r2 = math.sqrt(float(np.mean(x[half:] ** 2)) + 1e-12)
    shift_db = 20.0 * math.log10(r2 / r1)
    peak = float(np.max(np.abs(x)))
    return {"dur_s": round(dur, 2), "peak": round(peak, 3), "half_shift_db": round(shift_db, 1)}


def concat_with_gap(wav_paths: list[Path], out_path: Path, gap_ms: int = 450) -> None:
    parts = []
    gap = np.zeros(int(SR * gap_ms / 1000.0), dtype=np.float32)
    for idx, p in enumerate(wav_paths):
        with wave.open(str(p), "rb") as w:
            x = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16).astype(np.float32) / 32768.0
        # Normalize each phrase cleanly to -16 dBFS active RMS (no limiter!)
        rms = math.sqrt(float(np.mean(x ** 2)) + 1e-12)
        gain = min(0.14 / max(rms, 1e-6), 0.92 / max(float(np.max(np.abs(x))), 1e-6))
        parts.append(x * gain)
        if idx < len(wav_paths) - 1:
            parts.append(gap)
    full = np.clip(np.concatenate(parts), -0.98, 0.98)
    pcm = (full * 32767.0).astype(np.int16)
    with wave.open(str(out_path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm.tobytes())


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    total_chars = sum(len(t) for _, t in PHRASES) * len(SPEAKERS)
    est_ex = total_chars * 20.0 / 10000.0
    print(f"Speakers={len(SPEAKERS)} Phrases={len(PHRASES)} TotalChars={total_chars} EstCost=INR {est_ex:.2f} ex-GST / INR {est_ex*1.18:.2f} incl. GST")
    if args.dry_run:
        return

    load_dotenv(REPO_ROOT / ".env")
    api_key = os.environ.get("SARVAM_API_KEY")
    if not api_key:
        raise SystemExit("SARVAM_API_KEY not set")

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    client = SarvamAI(api_subscription_key=api_key)

    report = {}
    last_call = 0.0
    for sp in SPEAKERS:
        sp_dir = OUT_DIR / sp
        sp_dir.mkdir(parents=True, exist_ok=True)
        paths = []
        sp_stats = {}
        for tag, txt in PHRASES:
            out_wav = sp_dir / f"{tag}.wav"
            if not (out_wav.is_file() and out_wav.stat().st_size > 100):
                wait_s = 0.60 - (time.monotonic() - last_call)
                if wait_s > 0:
                    time.sleep(wait_s)
                last_call = time.monotonic()
                resp = client.text_to_speech.convert(
                    text=txt,
                    language_code=LANG,
                    model=MODEL,
                    speaker=sp,
                    pace=1.0,
                    temperature=0.25,
                    speech_sample_rate=SR,
                    output_audio_codec="wav",
                )
                audio_b64 = resp.audios[0]
                out_wav.write_bytes(base64.b64decode(audio_b64))
            paths.append(out_wav)
            sp_stats[tag] = analyze_wav(out_wav)
        combined = OUT_DIR / f"{sp}_ALL.wav"
        concat_with_gap(paths, combined)
        report[sp] = {"combined": str(combined.relative_to(REPO_ROOT)), "phrases": sp_stats}
        print(f"DONE {sp}: {json.dumps(sp_stats)}", flush=True)

    (OUT_DIR / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"Saved report to {OUT_DIR / 'report.json'}")


if __name__ == "__main__":
    main()
