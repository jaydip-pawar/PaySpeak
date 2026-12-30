"""Tiny native-vs-Latin brand pronunciation & edge-case pilot for bn/kn/te.

Because Bengali, Kannada, and Telugu lack Devanagari/Gujarati Chandra E/O vowels,
we compare native-script vs Latin brand spellings inside target-language tails
so we can pick the spelling that sounds closest to en/mr before full generation.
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
SR = 24000
MODEL = "bulbul:v4-flash"

PILOTS = {
    "bn": {
        "language_code": "bn-IN",
        "default_speaker": "roopa_bn_conversational",
        "pairs": [
            ("amazon_native", "অ্যামাজন পে এ প্রাপ্ত হয়েছে।"),
            ("amazon_latin", "Amazon Pay-তে প্রাপ্ত হয়েছে।"),
            ("axis_native", "অ্যাক্সিস ব্যাঙ্ক অ্যাকাউন্টে জমা হয়েছে।"),
            ("axis_latin", "Axis Bank অ্যাকাউন্টে জমা হয়েছে।"),
            ("canara_native", "ক্যানারা ব্যাঙ্ক অ্যাকাউন্টে জমা হয়েছে।"),
            ("canara_latin", "Canara Bank অ্যাকাউন্টে জমা হয়েছে।"),
            ("whatsapp_native", "হোয়াটসঅ্যাপ এ প্রাপ্ত হয়েছে।"),
            ("whatsapp_latin", "WhatsApp-এ প্রাপ্ত হয়েছে।"),
            ("payzapp_native", "পেজ্যাপ এ প্রাপ্ত হয়েছে।"),
            ("payzapp_latin", "PayZapp-এ প্রাপ্ত হয়েছে।"),
            ("samsung_native", "স্যামসাং ওয়ালেট এ প্রাপ্ত হয়েছে।"),
            ("samsung_latin", "Samsung Wallet-এ প্রাপ্ত হয়েছে।"),
            ("scb_native", "স্ট্যান্ডার্ড চার্টার্ড ব্যাঙ্ক অ্যাকাউন্টে জমা হয়েছে।"),
            ("scb_latin", "Standard Chartered Bank অ্যাকাউন্টে জমা হয়েছে।"),
            ("zoro_native", "জোরোঅ্যাস্ট্রিয়ান সমবায় ব্যাঙ্ক অ্যাকাউন্টে জমা হয়েছে।"),
            ("tvam_lxme_cheq", "ত্বম। লক্ষ্মী। চেক অ্যাপ। স্যালারি সে অ্যাপ।"),
        ],
    },
    "kn": {
        "language_code": "kn-IN",
        "default_speaker": "chaitra_kn_conversation",
        "pairs": [
            ("amazon_native", "ಅಮೆಜಾನ್ ಪೇ ನಲ್ಲಿ ಬಂದಿದೆ."),
            ("amazon_latin", "Amazon Pay ನಲ್ಲಿ ಬಂದಿದೆ."),
            ("axis_native", "ಆ್ಯಕ್ಸಿಸ್ ಬ್ಯಾಂಕ್ ಖಾತೆಗೆ ಜಮಾ ಆಗಿದೆ."),
            ("axis_latin", "Axis Bank ಖಾತೆಗೆ ಜಮಾ ಆಗಿದೆ."),
            ("canara_native", "ಕೆನರಾ ಬ್ಯಾಂಕ್ ಖಾತೆಗೆ ಜಮಾ ಆಗಿದೆ."),
            ("canara_latin", "Canara Bank ಖಾತೆಗೆ ಜಮಾ ಆಗಿದೆ."),
            ("whatsapp_native", "ವಾಟ್ಸಾಪ್ ನಲ್ಲಿ ಬಂದಿದೆ."),
            ("whatsapp_latin", "WhatsApp ನಲ್ಲಿ ಬಂದಿದೆ."),
            ("payzapp_native", "ಪೇಜ್ಯಾಪ್ ನಲ್ಲಿ ಬಂದಿದೆ."),
            ("payzapp_latin", "PayZapp ನಲ್ಲಿ ಬಂದಿದೆ."),
            ("samsung_native", "ಸ್ಯಾಮ್‌ಸಂಗ್ ವಾಲೆಟ್ ನಲ್ಲಿ ಬಂದಿದೆ."),
            ("samsung_latin", "Samsung Wallet ನಲ್ಲಿ ಬಂದಿದೆ."),
            ("scb_native", "ಸ್ಟ್ಯಾಂಡರ್ಡ್ ಚಾರ್ಟರ್ಡ್ ಬ್ಯಾಂಕ್ ಖಾತೆಗೆ ಜಮಾ ಆಗಿದೆ."),
            ("scb_latin", "Standard Chartered Bank ಖಾತೆಗೆ ಜಮಾ ಆಗಿದೆ."),
            ("zoro_native", "ಜೋರಾಸ್ಟ್ರಿಯನ್ ಸಹಕಾರಿ ಬ್ಯಾಂಕ್ ಖಾತೆಗೆ ಜಮಾ ಆಗಿದೆ."),
            ("tvam_lxme_cheq", "ತ್ವಂ. ಲಕ್ಷ್ಮಿ. ಚೆಕ್ ಆ್ಯಪ್. ಸ್ಯಾಲರಿ ಸೇ ಆ್ಯಪ್."),
        ],
    },
    "te": {
        "language_code": "te-IN",
        "default_speaker": "kavitha_te_conversation",
        "pairs": [
            ("amazon_native", "అమెజాన్ పే లో వచ్చాయి."),
            ("amazon_latin", "Amazon Pay లో వచ్చాయి."),
            ("axis_native", "యాక్సిస్ బ్యాంక్ ఖాతాలో జమ అయ్యాయి."),
            ("axis_latin", "Axis Bank ఖాతాలో జమ అయ్యాయి."),
            ("canara_native", "కెనరా బ్యాంక్ ఖాతాలో జమ అయ్యాయి."),
            ("canara_latin", "Canara Bank ఖాతాలో జమ అయ్యాయి."),
            ("whatsapp_native", "వాట్సాప్ లో వచ్చాయి."),
            ("whatsapp_latin", "WhatsApp లో వచ్చాయి."),
            ("payzapp_native", "పేజాప్ లో వచ్చాయి."),
            ("payzapp_latin", "PayZapp లో వచ్చాయి."),
            ("samsung_native", "శామ్‌సంగ్ వాలెట్ లో వచ్చాయి."),
            ("samsung_latin", "Samsung Wallet లో వచ్చాయి."),
            ("scb_native", "స్టాండర్డ్ చార్టర్డ్ బ్యాంక్ ఖాతాలో జమ అయ్యాయి."),
            ("scb_latin", "Standard Chartered Bank ఖాతాలో జమ అయ్యాయి."),
            ("zoro_native", "జొరాస్ట్రియన్ సహకారి బ్యాంక్ ఖాతాలో జమ అయ్యాయి."),
            ("tvam_lxme_cheq", "త్వం. లక్ష్మి. చెక్ యాప్. శాలరీ సే యాప్."),
            ("laksha_check", "ఒక లక్షా రెండు వేల రూపాయలు. రెండు వందల రూపాయలు."),
        ],
    },
}


def load_dotenv(path: Path) -> None:
    if not path.is_file():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        os.environ.setdefault(k.strip(), v.strip().strip('"').strip("'"))


def concat_with_gap(wav_paths: list[Path], out_path: Path, gap_ms: int = 450) -> None:
    parts = []
    gap = np.zeros(int(SR * gap_ms / 1000.0), dtype=np.float32)
    for idx, p in enumerate(wav_paths):
        with wave.open(str(p), "rb") as w:
            x = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16).astype(np.float32) / 32768.0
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
    ap.add_argument("--lang", choices=["bn", "kn", "te"], required=True)
    ap.add_argument("--speaker", default=None)
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    cfg = PILOTS[args.lang]
    speaker = args.speaker or cfg["default_speaker"]
    pairs = cfg["pairs"]
    total_chars = sum(len(t) for _, t in pairs)
    est_ex = total_chars * 20.0 / 10000.0
    print(f"brand_pilot {args.lang}/{speaker}: {len(pairs)} clips, {total_chars} chars, est=INR {est_ex:.2f} ex-GST / INR {est_ex*1.18:.2f} incl. GST")
    if args.dry_run:
        return

    load_dotenv(REPO_ROOT / ".env")
    api_key = os.environ.get("SARVAM_API_KEY")
    if not api_key:
        raise SystemExit("SARVAM_API_KEY not set")
    client = SarvamAI(api_subscription_key=api_key)

    out_dir = ROOT / "pilot" / f"brand_pilot_{args.lang}"
    out_dir.mkdir(parents=True, exist_ok=True)
    paths = []
    last_call = 0.0
    for tag, txt in pairs:
        p = out_dir / f"{tag}.wav"
        if not (p.is_file() and p.stat().st_size > 100):
            wait_s = 0.65 - (time.monotonic() - last_call)
            if wait_s > 0:
                time.sleep(wait_s)
            last_call = time.monotonic()
            resp = client.text_to_speech.convert(
                text=txt,
                language_code=cfg["language_code"],
                model=MODEL,
                speaker=speaker,
                pace=1.0,
                temperature=0.25,
                speech_sample_rate=SR,
                output_audio_codec="wav",
            )
            p.write_bytes(base64.b64decode(resp.audios[0]))
        paths.append(p)
        print(f"  OK {tag}: {txt}")

    combined = out_dir / f"{args.lang}_BRAND_PILOT_ALL.wav"
    concat_with_gap(paths, combined)
    print(f"SAVED {combined}")


if __name__ == "__main__":
    main()
