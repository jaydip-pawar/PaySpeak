"""Generate & upload all 7 PaySpeak voices for an approved Custom Shop / Business Name.

Reuses PaySpeak's exact PSVP v1 single-blob Opus encoder (`pack_voice.py`, 24 kHz mono,
24 kbps raw Opus, clip ID `SHOP_GREETING`) and the exact per-language Bulbul v4 Flash speaker
from `tools/voicepack/grammar/{en,hi,mr,gu,bn,kn,te}.json`.

Usage:
  # Fetch request from Worker admin queue, generate all 7 clips, upload & approve:
  python3 tools/voicepack/generate_shop_name.py --request-id 12

  # Preview spoken text without spending credits:
  python3 tools/voicepack/generate_shop_name.py --request-id 12 --dry-run

  # Override a language's spelling/pronunciation locally before generating:
  python3 tools/voicepack/generate_shop_name.py --request-id 12 --override mr="श्री कृष्ण स्टोर मध्ये आल्याबद्दल धन्यवाद."

  # Offline standalone generation into a folder (zero Worker calls):
  python3 tools/voicepack/generate_shop_name.py --name "Ramesh Auto" --ending RIDE_DRIVER --out-dir /tmp/ramesh_auto
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import io
import json
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import urllib.error
import urllib.request
import wave
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parent
REPO_ROOT = ROOT.parents[1]
sys.path.insert(0, str(ROOT))
import pack_voice  # noqa: E402

API_BASE = "https://payspeak-api.payspeak-in.workers.dev"
LANGS = ["en", "hi", "mr", "gu", "bn", "kn", "te"]
SR = 24000
CLIP_ID = "SHOP_GREETING"

ENDINGS = {
    "SHOP_VISIT": {
        "en": "Thank you for visiting {name}.",
        "hi": "{name} में आने के लिए धन्यवाद।",
        "mr": "{name} मध्ये आल्याबद्दल धन्यवाद.",
        "gu": "{name} માં આવવા બદલ આભાર.",
        "bn": "{name}-এ আসার জন্য ধন্যবাদ।",
        "kn": "{name} ಗೆ ಭೇಟಿ ನೀಡಿದ್ದಕ್ಕೆ ಧನ್ಯವಾದಗಳು.",
        "te": "{name} కు వచ్చినందుకు ధన్యవాదాలు.",
    },
    "FOOD_CAFE": {
        "en": "Thank you for ordering from {name}.",
        "hi": "{name} से ऑर्डर करने के लिए धन्यवाद।",
        "mr": "{name} मधून ऑर्डर केल्याबद्दल धन्यवाद.",
        "gu": "{name} માંથી ઓર્ડર કરવા બદલ આભાર.",
        "bn": "{name} থেকে অর্ডার করার জন্য ধন্যবাদ।",
        "kn": "{name} ನಿಂದ ಆರ್ಡರ್ ಮಾಡಿದ್ದಕ್ಕೆ ಧನ್ಯವಾದಗಳು.",
        "te": "{name} నుండి ఆర్డర్ చేసినందుకు ధన్యవాదాలు.",
    },
    "RIDE_DRIVER": {
        "en": "Thank you for riding with {name}.",
        "hi": "{name} के साथ सफ़र करने के लिए धन्यवाद।",
        "mr": "{name} सोबत प्रवास केल्याबद्दल धन्यवाद.",
        "gu": "{name} સાથે મુસાફરી કરવા બદલ આભાર.",
        "bn": "{name}-এর সাথে যাতায়াতের জন্য ধন্যবাদ।",
        "kn": "{name} ಜೊತೆ ಪ್ರಯಾಣಿಸಿದ್ದಕ್ಕೆ ಧನ್ಯವಾದಗಳು.",
        "te": "{name} తో ప్రయాణించినందుకు ధన్యవాదాలు.",
    },
    "DELIVERY_ORDER": {
        "en": "Thank you for your order with {name}.",
        "hi": "{name} से डिलीवरी के लिए धन्यवाद।",
        "mr": "{name} कडून डिलिव्हरी घेतल्याबद्दल धन्यवाद.",
        "gu": "{name} ની ડિલિવરી માટે આભાર.",
        "bn": "{name} থেকে ডেলিভারির জন্য ধন্যবাদ।",
        "kn": "{name} ಡೆಲಿವರಿಗೆ ಧನ್ಯವಾದಗಳು.",
        "te": "{name} డెలివరీకి ధన్యవాదాలు.",
    },
    "SERVICE_CHOOSE": {
        "en": "Thank you for choosing {name}.",
        "hi": "{name} को चुनने के लिए धन्यवाद।",
        "mr": "{name} ची निवड केल्याबद्दल धन्यवाद.",
        "gu": "{name} પસંદ કરવા બદલ આભાર.",
        "bn": "{name} বেছে নেওয়ার জন্য ধন্যবাদ।",
        "kn": "{name} ಆಯ್ಕೆ ಮಾಡಿದ್ದಕ್ಕೆ ಧನ್ಯವಾದಗಳು.",
        "te": "{name} ను ఎంచుకున్నందుకు ధన్యవాదాలు.",
    },
    "PAY_PERSONAL": {
        "en": "Thank you from {name}.",
        "hi": "{name} की तरफ़ से धन्यवाद।",
        "mr": "{name} यांच्याकडून धन्यवाद.",
        "gu": "{name} તરફથી આભાર.",
        "bn": "{name}-এর পক্ষ থেকে ধন্যবাদ।",
        "kn": "{name} ಅವರಿಂದ ಧನ್ಯವಾದಗಳು.",
        "te": "{name} తరపున ధన్యవాదాలు.",
    },
    "THANK_YOU_NAME": {
        "en": "Thank you, {name}.",
        "hi": "{name}, धन्यवाद।",
        "mr": "धन्यवाद, {name}.",
        "gu": "આભાર, {name}.",
        "bn": "ধন্যবাদ, {name}।",
        "kn": "ಧನ್ಯವಾದಗಳು, {name}.",
        "te": "ధన్యవాదాలు, {name}.",
    },
    "NAME_ONLY": {
        "en": "{name}.",
        "hi": "{name}।",
        "mr": "{name}.",
        "gu": "{name}.",
        "bn": "{name}।",
        "kn": "{name}.",
        "te": "{name}.",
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


def normalize_name(raw: str) -> str:
    return " ".join(raw.strip().split()).rstrip(".,!?।").lower()


def name_key_for(raw_name: str, ending_id: str) -> str:
    return hashlib.sha256(f"{normalize_name(raw_name)}|{ending_id}".encode("utf-8")).hexdigest()[:32]


def admin_request(method: str, path: str, admin_key: str, data: bytes | None = None, content_type: str = "application/json") -> bytes:
    req = urllib.request.Request(
        f"{API_BASE}{path}",
        data=data,
        method=method,
        headers={
            "X-Admin-Key": admin_key,
            "Content-Type": content_type,
        },
    )
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.read()


def wav_bytes_to_pcm16(wav_bytes: bytes) -> np.ndarray:
    with wave.open(io.BytesIO(wav_bytes), "rb") as w:
        assert w.getnchannels() == 1 and w.getsampwidth() == 2 and w.getframerate() == SR
        raw = w.readframes(w.getnframes())
    return np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0


def encode_single_clip_psvp(wav_bytes: bytes, lang_code: str, speaker: str, out_path: Path, bitrate: int = 24) -> int:
    opusenc = shutil.which("opusenc")
    if not opusenc:
        raise SystemExit("opusenc not found in PATH")
    pcm = wav_bytes_to_pcm16(wav_bytes)
    y, peak, rms_db = pack_voice.trim_and_normalize(pcm)
    if peak < 0.03 or len(y) < 1200:
        raise RuntimeError(f"Generated clip too quiet/short for {lang_code}: peak={peak:.3f} rms={rms_db:.1f}dB")

    with tempfile.TemporaryDirectory() as td:
        td_path = Path(td)
        wav_tmp = td_path / "in.wav"
        opus_tmp = td_path / "out.opus"
        pack_voice.write_pcm16(wav_tmp, y)
        subprocess.run(
            [opusenc, "--quiet", "--bitrate", str(bitrate), "--framesize", "20", "--speech", str(wav_tmp), str(opus_tmp)],
            check=True,
        )
        ogg = opus_tmp.read_bytes()
        pre_skip_48k, packets = pack_voice.parse_ogg_opus_packets(ogg)
        pre_skip_24k = pre_skip_48k // 2
        payload = bytearray(struct.pack("<H", pre_skip_24k))
        for pkt in packets:
            payload.extend(struct.pack("<H", len(pkt)))
            payload.extend(pkt)
        pack_voice.pack_psvp(out_path, lang_code, speaker[:24], [(CLIP_ID, bytes(payload), len(y), len(packets))])
    return out_path.stat().st_size


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--request-id", type=int, default=0, help="Worker shop_name_requests ID")
    ap.add_argument("--name", default="", help="Standalone display name (when not using --request-id)")
    ap.add_argument("--ending", default="SHOP_VISIT", choices=sorted(ENDINGS.keys()))
    ap.add_argument("--override", action="append", default=[], help="Override lang=text (repeatable)")
    ap.add_argument("--pace", type=float, default=1.0)
    ap.add_argument("--temp", type=float, default=0.25)
    ap.add_argument("--out-dir", default="", help="Optional local output dir")
    ap.add_argument("--no-approve", action="store_true", help="Upload clips without approving yet")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    load_dotenv(REPO_ROOT / ".env")
    load_dotenv(REPO_ROOT / "private" / ".env.cloudflare")
    admin_key = os.environ.get("PAYSPEAK_ADMIN_KEY") or os.environ.get("ADMIN_API_KEY") or ""

    spoken_texts: dict[str, str] = {}
    display_name = args.name.strip()
    ending_id = args.ending
    name_key = ""

    if args.request_id > 0:
        if not admin_key:
            raise SystemExit("Set ADMIN_API_KEY (or keep it in private/.env.cloudflare) to use --request-id")
        raw = admin_request("GET", "/admin/shop-names?status=ALL", admin_key)
        data = json.loads(raw.decode("utf-8"))
        req = next((r for r in data.get("requests", []) if int(r.get("id", 0)) == args.request_id), None)
        if not req:
            raise SystemExit(f"Request #{args.request_id} not found")
        display_name = (req.get("corrected_name") or req.get("raw_name") or "").strip()
        ending_id = req.get("ending_id") or "SHOP_VISIT"
        name_key = req.get("name_key") or name_key_for(display_name, ending_id)
        spoken_texts = dict(req.get("spoken_text") or {})
        if req.get("has_voice_note"):
            print(f"NOTE: Request #{args.request_id} has an optional pronunciation voice note — listen in Console first.")
    else:
        if len(display_name) < 2:
            raise SystemExit("Pass either --request-id <id> or --name '<Name>' --ending <STYLE>")
        name_key = name_key_for(display_name, ending_id)

    for lang in LANGS:
        if not spoken_texts.get(lang):
            spoken_texts[lang] = ENDINGS[ending_id][lang].replace("{name}", display_name)

    for item in args.override:
        if "=" not in item:
            raise SystemExit(f"Invalid --override '{item}' (expected lang=text)")
        lang, text = item.split("=", 1)
        lang = lang.strip().lower()
        if lang not in LANGS:
            raise SystemExit(f"Unsupported lang in --override: {lang}")
        spoken_texts[lang] = text.strip()

    # Bengali hyphen guard: avoid slurred "Name-এ" when Latin script appears
    if spoken_texts["bn"].find("-এ") != -1 and any(ord(c) < 128 and c.isalpha() for c in display_name):
        spoken_texts["bn"] = spoken_texts["bn"].replace("-এ", " এ").replace("-এর", " এর")

    print(f"Shop Name : {display_name}")
    print(f"Ending    : {ending_id}")
    print(f"Name Key  : {name_key}")
    for lang in LANGS:
        spec = json.loads((ROOT / "grammar" / f"{lang}.json").read_text(encoding="utf-8"))
        print(f"  [{lang}] ({spec['speaker']}): {spoken_texts[lang]}")

    if args.dry_run:
        return

    api_key = os.environ.get("SARVAM_API_KEY")
    if not api_key:
        raise SystemExit("SARVAM_API_KEY is not set in environment or .env")

    from sarvamai import SarvamAI  # lazy import so --dry-run works cleanly

    client = SarvamAI(api_subscription_key=api_key)
    out_dir = Path(args.out_dir) if args.out_dir else (ROOT / "dist" / "shop_names" / name_key)
    out_dir.mkdir(parents=True, exist_ok=True)

    for lang in LANGS:
        spec = json.loads((ROOT / "grammar" / f"{lang}.json").read_text(encoding="utf-8"))
        txt = spoken_texts[lang]
        resp = client.text_to_speech.convert(
            text=txt,
            language_code=spec["language_code"],
            model=spec["model"],
            speaker=spec["speaker"],
            pace=args.pace,
            temperature=args.temp,
            speech_sample_rate=SR,
            output_audio_codec="wav",
        )
        wav_bytes = base64.b64decode(resp.audios[0])
        psvp_path = out_dir / f"{lang}.psvp"
        size = encode_single_clip_psvp(wav_bytes, spec["language_code"], spec["speaker"], psvp_path)
        print(f"Generated {lang}.psvp ({size} B)")

        if args.request_id > 0:
            admin_request(
                "PUT",
                f"/admin/shop-names/{args.request_id}/audio/{lang}",
                admin_key,
                data=psvp_path.read_bytes(),
                content_type="application/octet-stream",
            )
            print(f"  Uploaded {lang}.psvp -> R2")

    if args.request_id > 0 and not args.no_approve:
        payload = json.dumps({"corrected_name": display_name, "spoken_text": spoken_texts}, ensure_ascii=False).encode("utf-8")
        res = json.loads(admin_request("POST", f"/admin/shop-names/{args.request_id}/approve", admin_key, data=payload).decode("utf-8"))
        print(f"APPROVED request #{args.request_id}: v{res.get('version')} ({len(res.get('langs_ready', []))} voices). Voice note deleted.")
    else:
        print(f"Done. Local PSVP clips saved in {out_dir}")


if __name__ == "__main__":
    main()
