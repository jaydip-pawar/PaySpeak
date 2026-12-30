"""Multi-language low-cost A/B speaker shootout for Sarvam bulbul:v4-flash.

Tests candidate speakers for hi-IN, en-IN, or gu-IN with tricky amounts, bank acronyms,
UPI app names, and an onboarding sentence (also measuring internal silence gaps!).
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
SR = 24000
MODEL = "bulbul:v4-flash"

LANG_CONFIGS = {
    "hi": {
        "language_code": "hi-IN",
        "speakers": [
            "ishita_hi_banking",
            "ishita_hi_numbers",
            "sanchita_hi_banking",
            "ritu_hi_banking",
            "kavya_hi_conversational",
            "shubh_hi_customer",
        ],
        "phrases": [
            ("1_rs", "एक रुपया,"),
            ("79_rs", "उनासी रुपये,"),
            ("13L_47_jama", "तेरह लाख सैंतालीस रुपये और पचास पैसे आपके खाते में जमा हुए।"),
            ("500_phonepe", "पांच सौ रुपये फोन पे पर प्राप्त हुए।"),
            ("hdfc_onboard", "एच डी एफ सी बैंक खाते में जमा हुए। शुरू करने के लिए नीचे आगे बढ़ें दबाएँ।"),
        ],
    },
    "en": {
        "language_code": "en-IN",
        "speakers": [
            "ishita_en_numbers",
            "ishita_en_customer",
            "simran_en_customer",
            "roopa_en_conversational",
            "shalini_en_customer",
            "shubh_en_numbers",
        ],
        "phrases": [
            ("1_rs", "one rupee,"),
            ("1L_25k_paise", "one lakh twenty five thousand three hundred and forty two rupees and fifty paise received in your account."),
            ("500_phonepe", "five hundred rupees received on PhonePe."),
            ("hdfc_onboard", "received in your H D F C Bank account. Tap Continue below to set up your phone."),
        ],
    },
    "gu": {
        "language_code": "gu-IN",
        "speakers": [
            "pooja_gu_conversational",
            "pooja_gu_customer",
            "bhavik_gu_conversation",
            "ishita_hi_banking",
        ],
        "phrases": [
            ("1_rs", "એક રૂપિયો,"),
            ("274_rs", "બસો ચુમોતેર રૂપિયા,"),
            ("13L_jama", "તેર લાખ ચુમોતેર રૂપિયા અને પચાસ પૈસા તમારા ખાતામાં જમા થયા."),
            ("500_phonepe", "પાંચસો રૂપિયા ફોન પે પર પ્રાપ્ત થયા."),
            ("hdfc_onboard", "એચ ડી એફ સી બેંક ખાતામાં જમા થયા. શરૂ કરવા નીચે આગળ વધો દબાવો."),
        ],
    },
    "bn": {
        "language_code": "bn-IN",
        "speakers": [
            "roopa_bn_conversational",
            "arnab_bn_conversation",
            "bimal_bn_suspense",
        ],
        "phrases": [
            ("1_rs", "এক টাকা,"),
            ("74_79_rs", "চুয়াত্তর টাকা, উনাশি টাকা,"),
            ("50_50_phonepe", "পঞ্চাশ টাকা আর পঞ্চাশ পয়সা ফোন পে-তে প্রাপ্ত হয়েছে।"),
            ("hdfc_onboard", "এইচ ডি এফ সি ব্যাঙ্ক অ্যাকাউন্টে জমা হয়েছে। শুরু করতে নিচে এগিয়ে যান ট্যাপ করুন।"),
        ],
    },
    "kn": {
        "language_code": "kn-IN",
        "speakers": [
            "chaitra_kn_conversation",
            "chaitra_kn_narration",
            "suchitra_kn_narration",
            "chetan_kn_conversation",
        ],
        "phrases": [
            ("1_rs", "ಒಂದು ರೂಪಾಯಿ,"),
            ("274_rs", "ಇನ್ನೂರ ಎಪ್ಪತ್ತನಾಲ್ಕು ರೂಪಾಯಿ,"),
            ("50_50_phonepe", "ಐವತ್ತು ರೂಪಾಯಿ ಮತ್ತು ಐವತ್ತು ಪೈಸೆ ಫೋನ್ ಪೇ ನಲ್ಲಿ ಬಂದಿದೆ."),
            ("hdfc_onboard", "ಎಚ್ ಡಿ ಎಫ್ ಸಿ ಬ್ಯಾಂಕ್ ಖಾತೆಗೆ ಜಮಾ ಆಗಿದೆ. ಶುರು ಮಾಡಲು ಕೆಳಗೆ ಮುಂದುವರಿಸಿ ಒತ್ತಿ."),
        ],
    },
    "te": {
        "language_code": "te-IN",
        "speakers": [
            "kavitha_te_conversation",
            "kavitha_te_narration",
            "pooja_te_conversation",
            "tarun_te_narration",
        ],
        "phrases": [
            ("1_rs", "ఒక రూపాయి,"),
            ("274_rs", "రెండు వందల డెబ్బై నాలుగు రూపాయలు,"),
            ("50_50_phonepe", "యాభై రూపాయలు మరియు యాభై పైసలు ఫోన్ పే లో వచ్చాయి."),
            ("hdfc_onboard", "హెచ్ డి ఎఫ్ సి బ్యాంక్ ఖాతాలో జమ అయ్యాయి. ప్రారంభించడానికి క్రింద కొనసాగండి నొక్కండి."),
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


def analyze_wav(path: Path) -> dict:
    with wave.open(str(path), "rb") as w:
        raw = w.readframes(w.getnframes())
        sr = w.getframerate()
    x = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0
    dur = len(x) / sr
    half = max(1, len(x) // 2)
    r1 = math.sqrt(float(np.mean(x[:half] ** 2)) + 1e-12)
    r2 = math.sqrt(float(np.mean(x[half:] ** 2)) + 1e-12)
    shift_db = 20.0 * math.log10(r2 / r1)
    peak = float(np.max(np.abs(x)))

    win = max(1, int(sr * 0.01))
    thresh = 10.0 ** (-42.0 / 20.0)
    sil = [math.sqrt(float(np.mean(x[i:i + win] ** 2)) + 1e-12) < thresh for i in range(0, max(1, len(x) - win), win)]
    active_idx = [idx for idx, is_sil in enumerate(sil) if not is_sil]
    max_gap_ms = 0
    if len(active_idx) >= 2:
        cur = 0
        for idx in range(active_idx[0], active_idx[-1]):
            if sil[idx]:
                cur += 10
                max_gap_ms = max(max_gap_ms, cur)
            else:
                cur = 0
    return {
        "dur_s": round(dur, 2),
        "peak": round(peak, 3),
        "half_shift_db": round(shift_db, 1),
        "max_gap_ms": max_gap_ms,
    }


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
    ap.add_argument("--lang", choices=["hi", "en", "gu", "bn", "kn", "te"], required=True)
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    cfg = LANG_CONFIGS[args.lang]
    speakers = cfg["speakers"]
    phrases = cfg["phrases"]
    lang_code = cfg["language_code"]
    out_dir = ROOT / "pilot" / f"speaker_shootout_{args.lang}"

    total_chars = sum(len(t) for _, t in phrases) * len(speakers)
    est_ex = total_chars * 20.0 / 10000.0
    print(f"lang={lang_code} speakers={len(speakers)} phrases={len(phrases)} chars={total_chars} est=INR {est_ex:.2f} ex-GST / INR {est_ex*1.18:.2f} incl. GST")
    if args.dry_run:
        return

    load_dotenv(REPO_ROOT / ".env")
    api_key = os.environ.get("SARVAM_API_KEY")
    if not api_key:
        raise SystemExit("SARVAM_API_KEY not set")

    out_dir.mkdir(parents=True, exist_ok=True)
    client = SarvamAI(api_subscription_key=api_key)

    report = {}
    last_call = 0.0
    for sp in speakers:
        sp_dir = out_dir / sp
        sp_dir.mkdir(parents=True, exist_ok=True)
        paths = []
        sp_stats = {}
        for tag, txt in phrases:
            out_wav = sp_dir / f"{tag}.wav"
            if not (out_wav.is_file() and out_wav.stat().st_size > 100):
                wait_s = 0.65 - (time.monotonic() - last_call)
                if wait_s > 0:
                    time.sleep(wait_s)
                last_call = time.monotonic()
                resp = client.text_to_speech.convert(
                    text=txt,
                    language_code=lang_code,
                    model=MODEL,
                    speaker=sp,
                    pace=1.0,
                    temperature=0.25,
                    speech_sample_rate=SR,
                    output_audio_codec="wav",
                )
                out_wav.write_bytes(base64.b64decode(resp.audios[0]))
            paths.append(out_wav)
            sp_stats[tag] = analyze_wav(out_wav)
        combined = out_dir / f"{sp}_ALL.wav"
        concat_with_gap(paths, combined)
        report[sp] = {"combined": str(combined.relative_to(REPO_ROOT)), "phrases": sp_stats}
        print(f"DONE {args.lang}/{sp}: {json.dumps(sp_stats)}", flush=True)

    (out_dir / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"Saved report to {out_dir / 'report.json'}")


if __name__ == "__main__":
    main()
