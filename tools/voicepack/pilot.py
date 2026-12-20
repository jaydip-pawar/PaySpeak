"""Gate 1 Pilot generator & acoustic analyzer for PaySpeak Marathi (bulbul:v4-flash).

Compares:
  1. 6 Marathi-capable speakers on the exact PaySpeak amount-first phrase
  2. Continuing vs final intonation (bare, comma, danda) with trailing pitch-slope measurement
  3. Pronunciation variants (रुपये vs रुपया, पैसे vs पैसा, नऊशे vs नवशे, eyelash-ra, nuqta apps, 3 shop closings)
  4. Join A/B test: (a) phrase clips, (b) 1-99 + hundreds reuse, (c) single full-sentence reference
  5. Real Opus bitrate comparison (16 / 24 / 32 kbps) via opusenc/ffmpeg when installed

Reads SARVAM_API_KEY from environment or repo-root .env (never prints it).
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import io
import json
import math
import os
import shutil
import subprocess
import time
import wave
from pathlib import Path

import numpy as np
from sarvamai import SarvamAI

ROOT = Path(__file__).resolve().parent
REPO_ROOT = ROOT.parents[1]
PILOT_DIR = ROOT / "pilot"
CACHE_DIR = ROOT / "cache" / "pilot_wav"
SR = 24000
MODEL = "bulbul:v4-flash"
LANG = "mr-IN"


def load_dotenv(path: Path) -> None:
    if not path.is_file():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        os.environ.setdefault(k.strip(), v.strip().strip('"').strip("'"))


def cache_key(text: str, speaker: str, pace: float = 1.0, temp: float = 0.25) -> str:
    payload = json.dumps(
        {
            "text": text,
            "language_code": LANG,
            "model": MODEL,
            "speaker": speaker,
            "pace": pace,
            "temperature": temp,
            "speech_sample_rate": SR,
            "output_audio_codec": "wav",
        },
        ensure_ascii=False,
        sort_keys=True,
    )
    return hashlib.sha256(payload.encode("utf-8")).hexdigest()[:16]


def synthesize_wav(client: SarvamAI, text: str, speaker: str, pace: float = 1.0, temp: float = 0.25, dry_run: bool = False) -> tuple[Path, bool]:
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    p = CACHE_DIR / f"{speaker}_{cache_key(text, speaker, pace, temp)}.wav"
    if p.is_file():
        return p, True
    if dry_run:
        return p, False
    resp = client.text_to_speech.convert(
        text=text,
        language_code=LANG,
        model=MODEL,
        speaker=speaker,
        pace=pace,
        temperature=temp,
        speech_sample_rate=SR,
        output_audio_codec="wav",
    )
    p.write_bytes(base64.b64decode(resp.audios[0]))
    time.sleep(0.35)
    return p, False


def read_pcm16(path: Path) -> np.ndarray:
    with wave.open(str(path), "rb") as w:
        assert w.getnchannels() == 1 and w.getsampwidth() == 2 and w.getframerate() == SR, (
            f"Unexpected WAV format: ch={w.getnchannels()} sw={w.getsampwidth()} sr={w.getframerate()}"
        )
        raw = w.readframes(w.getnframes())
    return np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0


def write_pcm16(path: Path, samples: np.ndarray) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    clipped = np.clip(samples, -0.99, 0.99)
    pcm = (clipped * 32767.0).astype(np.int16)
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm.tobytes())


def trim_and_normalize(samples: np.ndarray, pad_ms: float = 18.0, fade_ms: float = 4.0, thresh_db: float = -42.0, target_rms: float = 0.16) -> tuple[np.ndarray, dict]:
    x = samples - float(np.mean(samples))  # remove DC offset
    win = max(1, int(SR * 0.01))
    thresh = 10.0 ** (thresh_db / 20.0)
    frames = np.arange(0, max(1, len(x) - win), win)
    rms_env = np.array([math.sqrt(float(np.mean(x[i:i + win] ** 2)) + 1e-12) for i in frames])
    active = np.where(rms_env >= thresh)[0]
    if len(active) == 0:
        return x, {"dur_s": len(x) / SR, "lead_ms": 0.0, "trail_ms": 0.0, "peak": 0.0, "rms": 0.0, "pitch_slope_hz_s": 0.0}
    lead_idx = int(frames[active[0]])
    trail_idx = min(len(x), int(frames[active[-1]]) + win)
    pad = int(SR * pad_ms / 1000.0)
    s0 = max(0, lead_idx - pad)
    s1 = min(len(x), trail_idx + pad)
    y = x[s0:s1].copy()

    active_samples = np.concatenate([x[i:i + win] for i in frames[active]])
    cur_rms = math.sqrt(float(np.mean(active_samples ** 2)) + 1e-12)
    gain = min(target_rms / max(cur_rms, 1e-6), 0.96 / max(float(np.max(np.abs(y))), 1e-6))
    y *= gain

    fade = min(int(SR * fade_ms / 1000.0), len(y) // 4)
    if fade > 0:
        ramp = 0.5 - 0.5 * np.cos(np.linspace(0, math.pi, fade))
        y[:fade] *= ramp
        y[-fade:] *= ramp[::-1]

    slope = trailing_pitch_slope(y)
    stats = {
        "dur_s": round(len(y) / SR, 3),
        "raw_dur_s": round(len(x) / SR, 3),
        "lead_trimmed_ms": round(lead_idx / SR * 1000.0, 1),
        "trail_trimmed_ms": round((len(x) - trail_idx) / SR * 1000.0, 1),
        "peak": round(float(np.max(np.abs(y))), 3),
        "rms_db": round(20.0 * math.log10(max(math.sqrt(float(np.mean(y ** 2))), 1e-6)), 1),
        "pitch_slope_hz_s": round(slope, 1),
    }
    return y, stats


def trailing_pitch_slope(y: np.ndarray, tail_ms: float = 220.0) -> float:
    tail = y[-min(len(y), int(SR * tail_ms / 1000.0)):]
    win = int(SR * 0.032)
    hop = int(SR * 0.012)
    f0_pts: list[tuple[float, float]] = []
    min_lag = int(SR / 400)
    max_lag = int(SR / 70)
    for start in range(0, max(0, len(tail) - win), hop):
        seg = tail[start:start + win]
        if math.sqrt(float(np.mean(seg ** 2))) < 0.025:
            continue
        seg = seg - np.mean(seg)
        corr = np.correlate(seg, seg, mode="full")[win - 1:]
        if corr[0] <= 1e-8:
            continue
        window = corr[min_lag:max_lag]
        lag_idx = int(np.argmax(window))
        if window[lag_idx] / corr[0] < 0.45:
            continue
        f0 = SR / (min_lag + lag_idx)
        f0_pts.append(((start + win / 2) / SR, f0))
    if len(f0_pts) < 3:
        return 0.0
    ts = np.array([p[0] for p in f0_pts])
    fs = np.array([p[1] for p in f0_pts])
    return float(np.polyfit(ts, fs, 1)[0])


def crossfade_join(clips: list[np.ndarray], xf_ms: float = 16.0) -> np.ndarray:
    if not clips:
        return np.zeros(0, dtype=np.float32)
    out = clips[0].copy()
    xf = int(SR * xf_ms / 1000.0)
    for nxt in clips[1:]:
        n = min(xf, len(out) // 3, len(nxt) // 3)
        if n <= 0:
            out = np.concatenate([out, nxt])
            continue
        theta = np.linspace(0, math.pi / 2, n)
        fade_out = np.cos(theta)
        fade_in = np.sin(theta)
        mid = out[-n:] * fade_out + nxt[:n] * fade_in
        out = np.concatenate([out[:-n], mid, nxt[n:]])
    return np.clip(out, -0.98, 0.98)


def build_jobs(primary_speaker: str) -> list[tuple[str, str, str]]:
    jobs: list[tuple[str, str, str]] = []
    # 1. Speaker comparison (6 speakers)
    compare_speakers = [
        "ishita_mr_conversational",
        "nilesh_mr_conversation",
        "soham_mr_narration",
        "mrunal_mr_narration",
        "ritu_mr_narration",
        "shubh_enhi_ads",
    ]
    sample_phrase = "पाचशे रुपये फोन पे वर प्राप्त झाले."
    for sp in compare_speakers:
        jobs.append((f"speaker_{sp}", sp, sample_phrase))

    # 2. Intonation test on primary speaker (bare vs comma vs danda)
    for tag, txt in [
        ("int_T1_bare", "एक हजार"),
        ("int_T1_comma", "एक हजार,"),
        ("int_T1_danda", "एक हजार।"),
        ("int_L12_comma", "बारा लाख,"),
        ("int_T34_comma", "चौतीस हजार,"),
        ("int_F567_comma", "पाचशे सदुसष्ट रुपये,"),
        ("int_F250_danda", "दोनशे पन्नास रुपये।"),
        ("int_F250_comma", "दोनशे पन्नास रुपये,"),
        ("int_F50_comma", "पन्नास रुपये,"),
        ("int_F50_danda", "पन्नास रुपये।"),
        ("int_PA25_comma", "आणि पंचवीस पैसे,"),
        ("int_PO50_comma", "पन्नास पैसे,"),
    ]:
        jobs.append((tag, primary_speaker, txt))

    # 3. Tails + pronunciation checks on primary speaker
    for tag, txt in [
        ("tail_phonepe_credit", "फोन पे वर प्राप्त झाले."),
        ("tail_generic_credit", "आपल्या खात्यात जमा झाले."),
        ("pron_1_rupaye", "एक रुपये,"),
        ("pron_1_rupaya", "एक रुपया,"),
        ("pron_1_paise", "आणि एक पैसे,"),
        ("pron_1_paisa", "आणि एक पैसा,"),
        ("pron_900_naushe", "नऊशे रुपये,"),
        ("pron_900_navshe", "नवशे रुपये,"),
        ("pron_94_u0931", "चौऱ्याण्णव रुपये,"),
        ("pron_94_nukta", "चौर\u093c्याण्णव रुपये,"),
        ("pron_94_zwj", "चौर्\u200dयाण्णव रुपये,"),
        ("pron_paytm_biz_z", "पेटीएम बिझनेस वर प्राप्त झाले."),
        ("pron_paytm_biz_nuqta", "पेटीएम बिज़नेस वर प्राप्त झाले."),
        ("pron_amazon_zh", "अमेझॉन पे वर प्राप्त झाले."),
        ("pron_amazon_nuqta", "अमेज़न पे वर प्राप्त झाले."),
        ("shop_opt1", "श्री कृष्णा स्टोअर मध्ये आल्याबद्दल धन्यवाद."),
        ("shop_opt2", "धन्यवाद, श्री कृष्णा स्टोअर."),
        ("shop_opt3", "श्री कृष्णा स्टोअर कडून आपल्या सहकार्याबद्दल धन्यवाद."),
    ]:
        jobs.append((tag, primary_speaker, txt))

    # 4. Join A/B comparator: (b) 1-99 + hundreds word reuse, (c) full single-call references
    for tag, txt in [
        ("reuse_500", "पाचशे,"),
        ("reuse_67", "सदुसष्ट रुपये,"),
        ("ref_50_phonepe", "पन्नास रुपये फोन पे वर प्राप्त झाले."),
        ("ref_1250_phonepe", "एक हजार दोनशे पन्नास रुपये फोन पे वर प्राप्त झाले."),
        ("ref_1234567_25_phonepe", "बारा लाख चौतीस हजार पाचशे सदुसष्ट रुपये आणि पंचवीस पैसे फोन पे वर प्राप्त झाले."),
        ("ref_0_50_generic", "पन्नास पैसे आपल्या खात्यात जमा झाले."),
        ("ref_1250_shop1", "एक हजार दोनशे पन्नास रुपये फोन पे वर प्राप्त झाले. श्री कृष्णा स्टोअर मध्ये आल्याबद्दल धन्यवाद."),
    ]:
        jobs.append((tag, primary_speaker, txt))

    return jobs


def measure_opus(wav_paths: dict[str, Path]) -> dict:
    opusenc = shutil.which("opusenc")
    if not opusenc:
        return {"available": False}
    results = {}
    sample_tags = [k for k in wav_paths if k.startswith(("int_", "tail_"))]
    opus_dir = PILOT_DIR / "opus_bench"
    opus_dir.mkdir(parents=True, exist_ok=True)
    for br in (16, 24, 32):
        total_bytes = 0
        total_dur = 0.0
        for tag in sample_tags:
            wp = wav_paths[tag]
            op = opus_dir / f"{tag}_{br}k.opus"
            subprocess.run(
                [opusenc, "--quiet", "--bitrate", str(br), "--framesize", "20", "--speech", str(wp), str(op)],
                check=True,
            )
            total_bytes += op.stat().st_size
            with wave.open(str(wp), "rb") as w:
                total_dur += w.getnframes() / w.getframerate()
        avg_dur = total_dur / max(1, len(sample_tags))
        avg_bytes = total_bytes / max(1, len(sample_tags))
        results[f"{br}kbps"] = {
            "clips_measured": len(sample_tags),
            "avg_dur_s": round(avg_dur, 3),
            "avg_bytes_per_clip": round(avg_bytes, 1),
            "est_1395_mb": round(avg_bytes * 1395 / 1e6, 2),
            "est_2790_mb": round(avg_bytes * 2790 / 1e6, 2),
        }
    return {"available": True, "benchmarks": results}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--speaker", default="ishita_mr_conversational")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    load_dotenv(REPO_ROOT / ".env")
    jobs = build_jobs(args.speaker)
    total_chars = sum(len(t) for _, _, t in jobs)
    cost_ex = total_chars * 2.0 / 1000.0
    cost_inc = cost_ex * 1.18
    print(f"Pilot jobs={len(jobs)} total_chars={total_chars} est_cost=INR {cost_ex:.2f} ex-GST / INR {cost_inc:.2f} incl. 18% GST")
    if args.dry_run:
        return

    client = SarvamAI(api_subscription_key=os.environ["SARVAM_API_KEY"])
    trimmed_dir = PILOT_DIR / "clips"
    asm_dir = PILOT_DIR / "assembled"
    metrics: dict[str, dict] = {}
    trimmed_pcm: dict[str, np.ndarray] = {}
    trimmed_wavs: dict[str, Path] = {}

    hits = 0
    for tag, sp, txt in jobs:
        raw_path, cached = synthesize_wav(client, txt, sp)
        if cached:
            hits += 1
        y, stats = trim_and_normalize(read_pcm16(raw_path))
        out_wav = trimmed_dir / f"{tag}.wav"
        write_pcm16(out_wav, y)
        trimmed_pcm[tag] = y
        trimmed_wavs[tag] = out_wav
        metrics[tag] = {"speaker": sp, "text": txt, "chars": len(txt), **stats}

    # Assemble listening samples (amount-first!)
    assemblies = {
        "asm_a_50_phonepe": ["int_F50_comma", "tail_phonepe_credit"],
        "asm_a_1250_phonepe": ["int_T1_comma", "int_F250_comma", "tail_phonepe_credit"],
        "asm_a_1250_danda_vs_comma": ["int_T1_danda", "int_F250_danda", "tail_phonepe_credit"],
        "asm_a_1234567_25_phonepe": ["int_L12_comma", "int_T34_comma", "int_F567_comma", "int_PA25_comma", "tail_phonepe_credit"],
        "asm_b_reuse_1234567_25_phonepe": ["int_L12_comma", "int_T34_comma", "reuse_500", "reuse_67", "int_PA25_comma", "tail_phonepe_credit"],
        "asm_a_0_50_generic": ["int_PO50_comma", "tail_generic_credit"],
        "asm_a_1250_phonepe_shop1": ["int_T1_comma", "int_F250_comma", "tail_phonepe_credit", "shop_opt1"],
        "asm_a_1250_phonepe_shop2": ["int_T1_comma", "int_F250_comma", "tail_phonepe_credit", "shop_opt2"],
    }
    asm_info = {}
    for name, seq in assemblies.items():
        joined = crossfade_join([trimmed_pcm[k] for k in seq], xf_ms=16.0)
        p = asm_dir / f"{name}.wav"
        write_pcm16(p, joined)
        asm_info[name] = round(len(joined) / SR, 3)

    opus_info = measure_opus(trimmed_wavs)
    report = {
        "model": MODEL,
        "primary_speaker": args.speaker,
        "jobs": len(jobs),
        "cache_hits": hits,
        "total_chars": total_chars,
        "est_cost_inr_ex_gst": round(cost_ex, 2),
        "est_cost_inr_incl_gst": round(cost_inc, 2),
        "assembled_durations_s": asm_info,
        "opus_benchmark": opus_info,
        "metrics": metrics,
    }
    rep_path = PILOT_DIR / "pilot_report.json"
    rep_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")

    # Compact printed summary
    print(f"DONE cache_hits={hits}/{len(jobs)} report={rep_path}")
    print("\n--- Intonation trailing pitch slope (Hz/s; negative = falling, flat/pos = continuing) ---")
    for k in [k for k in metrics if k.startswith("int_")]:
        m = metrics[k]
        print(f"  {k:18s} dur={m['dur_s']:.2f}s raw={m['raw_dur_s']:.2f}s rms={m['rms_db']:5.1f}dB slope={m['pitch_slope_hz_s']:+7.1f} Hz/s")
    print("\n--- Assembled durations ---")
    for k, d in asm_info.items():
        print(f"  {k:32s} {d:.2f}s")
    print("\n--- Opus benchmark ---")
    print(json.dumps(opus_info, indent=2))


if __name__ == "__main__":
    main()
