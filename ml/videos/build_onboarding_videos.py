#!/usr/bin/env python3
"""
Generate broadcast-grade 7-language PaySpeak AI Presenter Onboarding Videos (720x900 4:5 H.264 AAC).

Pipeline per language (en, hi, mr, gu, bn, kn, te):
1. Synthesizes studio-grade Indian Neural voices (Microsoft Edge Neural TTS — 4 exact storyboard beats)
   + mixes a warm emerald temple-bell chime right at the Scene 2 UPI payment moment.
2. Uses macOS native CoreText (render_caption_overlay.swift) to render pixel-perfect Indic subtitles,
   brand header pill, floating +₹500.00 UPI payment card, and Credit/Debit ledger summary strip.
3. Composites 4 visually consistent sunlit Indian shopkeeper keyframes with smooth Ken Burns motion,
   cross-dissolves, ease-out floating card animations, and a live 30 FPS voice-reactive acoustic
   soundwave equalizer driven by the actual presenter voice RMS envelope.
4. Encodes mobile-optimized H.264 Main Profile +faststart MP4s into ml/videos/dist/onboarding_{lang}.mp4.
"""

from __future__ import annotations

import asyncio
import json
import math
import subprocess
import sys
from pathlib import Path

import edge_tts
import imageio_ffmpeg
import numpy as np
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[2]
VIDEO_DIR = ROOT / "ml" / "videos"
ASSETS_DIR = VIDEO_DIR / "assets"
CACHE_DIR = VIDEO_DIR / "cache"
DIST_DIR = VIDEO_DIR / "dist"
SWIFT_RENDERER = VIDEO_DIR / "render_caption_overlay.swift"

WIDTH = 720
HEIGHT = 900
FPS = 30
SR = 44100

VOICE_MAP = {
    "en": ("en-IN-NeerjaExpressiveNeural", "-4%"),
    "hi": ("hi-IN-SwaraNeural", "-2%"),
    "mr": ("mr-IN-AarohiNeural", "-2%"),
    "gu": ("gu-IN-DhwaniNeural", "-2%"),
    "bn": ("bn-IN-TanishaaNeural", "-2%"),
    "kn": ("kn-IN-SapnaNeural", "-2%"),
    "te": ("te-IN-ShrutiNeural", "-2%"),
}

# 4 storyboard beats per language — perfectly aligned to the 4 scenes & captions
STORYBOARD = {
    "en": {
        "badge": "PaySpeak · English",
        "paid_label": "UPI Payment Received",
        "credit_label": "Received",
        "debit_label": "Sent",
        "beats": [
            (
                "Namaste! Busy serving customers? With PaySpeak, you never have to keep checking your phone for UPI payments.",
                "Busy serving customers?\nStop checking your phone for every payment!",
            ),
            (
                "Every time money arrives on PhonePe, Google Pay, Paytm, or WhatsApp, PaySpeak speaks the exact amount out loud instantly.",
                "Every UPI payment is spoken out loud\ninstantly in your own language.",
            ),
            (
                "It also tracks both money received and money sent automatically, with no login needed.",
                "Tracks both Received & Sent payments\nautomatically — no login needed.",
            ),
            (
                "Tap Continue below, allow two quick permissions, and your smart soundbox is ready!",
                "Tap Continue below, allow 2 quick\npermissions & you're ready!",
            ),
        ],
    },
    "hi": {
        "badge": "PaySpeak · हिंदी",
        "paid_label": "UPI पेमेंट प्राप्त हुआ",
        "credit_label": "प्राप्त हुए",
        "debit_label": "भेजे गए",
        "beats": [
            (
                "नमस्ते! दुकान पर ग्राहकों के बीच बार-बार फोन चेक करना मुश्किल है?",
                "दुकान में हर पेमेंट के लिए\nबार-बार फोन चेक न करें!",
            ),
            (
                "PaySpeak हर UPI पेमेंट को तुरंत ज़ोर से बोलकर बताता है। फोनपे, गूगल पे, पेटीएम या व्हाट्सएप — जैसे ही पैसे आएँगे, सही रकम आपकी भाषा में सुनाई देगी।",
                "हर UPI पेमेंट तुरंत आपकी भाषा में\nज़ोर से बोलकर सुनाई देगा।",
            ),
            (
                "यह आए और भेजे गए दोनों पैसों का हिसाब रखता है, बिना किसी लॉगिन के।",
                "आए और भेजे गए दोनों पैसों का हिसाब\n— बिना किसी लॉगिन के।",
            ),
            (
                "नीचे जारी रखें दबाएँ, बस दो आसान परमिशन दें और आपका स्मार्ट साउंडबॉक्स तैयार है!",
                "नीचे जारी रखें दबाएँ और\n2 आसान परमिशन देकर शुरू करें!",
            ),
        ],
    },
    "mr": {
        "badge": "PaySpeak · मराठी",
        "paid_label": "UPI पेमेंट प्राप्त झाले",
        "credit_label": "आलेले",
        "debit_label": "पाठवलेले",
        "beats": [
            (
                "नमस्कार! दुकानात ग्राहकांना सांभाळताना वारंवार फोन तपासणे त्रासदायक आहे का?",
                "प्रत्येक पेमेंटसाठी वारंवार\nफोन तपासण्याची गरज नाही!",
            ),
            (
                "PaySpeak प्रत्येक UPI पेमेंट लगेच मोठ्याने बोलून सांगतो. फोनपे, गूगल पे, पेटीएम किंवा व्हाट्सअॅपवर पैसे येताच अचूक रक्कम तुमच्या भाषेत ऐकू येईल.",
                "प्रत्येक UPI पेमेंट लगेच तुमच्या\nभाषेत मोठ्याने ऐकू येईल.",
            ),
            (
                "आलेले आणि पाठवलेले दोन्ही व्यवहार आपोआप नोंदवले जातात, कोणत्याही लॉगिनशिवाय.",
                "आलेले व पाठवलेले दोन्ही व्यवहार\n— कोणत्याही लॉगिनशिवाय.",
            ),
            (
                "खाली पुढे जा दाबा आणि दोन सोप्या परवानग्या द्या — तुमचा स्मार्ट साउंडबॉक्स तयार!",
                "पुढे जा दाबा आणि\n२ सोप्या परवानग्या द्या!",
            ),
        ],
    },
    "gu": {
        "badge": "PaySpeak · ગુજરાતી",
        "paid_label": "UPI પેમેન્ટ મળ્યું",
        "credit_label": "મળેલા",
        "debit_label": "મોકલેલા",
        "beats": [
            (
                "નમસ્તે! દુકાનમાં ગ્રાહકો વચ્ચે વારંવાર ફોન ચેક કરવો મુશ્કેલ છે?",
                "દરેક પેમેન્ટ માટે વારંવાર\nફોન ચેક કરવાની જરૂર નથી!",
            ),
            (
                "PaySpeak દરેક UPI પેમેન્ટ તરત મોટેથી બોલીને જણાવે છે. ફોનપે, ગૂગલ પે, પેટીએમ કે વોટ્સએપ પર પૈસા આવતા જ સાચી રકમ તમારી ભાષામાં સંભળાશે.",
                "દરેક UPI પેમેન્ટ તરત તમારી\nભાષામાં મોટેથી સંભળાશે.",
            ),
            (
                "આવેલા અને મોકલેલા બંને પૈસાનો હિસાબ લોગિન વગર આપમેળે રાખે છે.",
                "મળેલા અને મોકલેલા બંને પૈસાનો\nહિસાબ — લોગિન વગર.",
            ),
            (
                "નીચે આગળ વધો દબાવો અને બે સરળ પરવાનગી આપો — તમારું સ્માર્ટ સાઉન્ડબોક્સ તૈયાર!",
                "આગળ વધો દબાવો અને\n2 સરળ પરવાનગી આપો!",
            ),
        ],
    },
    "bn": {
        "badge": "PaySpeak · বাংলা",
        "paid_label": "UPI পেমেন্ট প্রাপ্ত",
        "credit_label": "পাওয়া",
        "debit_label": "পাঠানো",
        "beats": [
            (
                "নমস্কার! দোকানে ব্যস্ত থাকলে বারবার ফোন দেখা ঝামেলার?",
                "প্রতিটি পেমেন্টের জন্য বারবার\nফোন দেখার দরকার নেই!",
            ),
            (
                "PaySpeak প্রতিটি UPI পেমেন্ট সাথে সাথে জোরে বলে শোনায়। ফোনপে, গুগল পে, পেটিএম বা হোয়াটসঅ্যাপে টাকা এলেই সঠিক অঙ্ক আপনার ভাষায় শুনতে পাবেন।",
                "প্রতিটি UPI পেমেন্ট সাথে সাথে\nআপনার ভাষায় জোরে শোনাবে।",
            ),
            (
                "কোনো লগইন ছাড়াই পাওয়া ও পাঠানো দুই টাকার হিসাব স্বয়ংক্রিয়ভাবে থাকে।",
                "পাওয়া ও পাঠানো দুই টাকার হিসাব\n— কোনো লগইন ছাড়াই।",
            ),
            (
                "নিচে এগিয়ে যান চাপুন এবং দুটি সহজ অনুমতি দিন — আপনার স্মার্ট সাউন্ডবক্স তৈরি!",
                "এগিয়ে যান চাপুন এবং\n২টি সহজ অনুমতি দিন!",
            ),
        ],
    },
    "kn": {
        "badge": "PaySpeak · ಕನ್ನಡ",
        "paid_label": "UPI ಪೇಮೆಂಟ್ ಸ್ವೀಕೃತ",
        "credit_label": "ಬಂದ ಹಣ",
        "debit_label": "ಕಳುಹಿಸಿದ",
        "beats": [
            (
                "ನಮಸ್ಕಾರ! ಅಂಗಡಿಯಲ್ಲಿ ಗ್ರಾಹಕರ ನಡುವೆ ಪದೇ ಪದೇ ಫೋನ್ ನೋಡುವುದು ಕಷ್ಟವೇ?",
                "ಪ್ರತಿ ಪೇಮೆಂಟ್‌ಗಾಗಿ ಪದೇ ಪದೇ\nಫೋನ್ ನೋಡಬೇಕಾಗಿಲ್ಲ!",
            ),
            (
                "PaySpeak ಪ್ರತಿ UPI ಪೇಮೆಂಟ್ ಅನ್ನು ತಕ್ಷಣ ಜೋರಾಗಿ ಹೇಳುತ್ತದೆ. ಫೋನ್‌ಪೇ, ಗೂಗಲ್ ಪೇ, ಪೇಟಿಎಂ ಅಥವಾ ವಾಟ್ಸಾಪ್‌ನಲ್ಲಿ ಹಣ ಬಂದ ತಕ್ಷಣ ನಿಮ್ಮ ಭಾಷೆಯಲ್ಲಿ ಕೇಳಿಸುತ್ತದೆ.",
                "ಪ್ರತಿ UPI ಪೇಮೆಂಟ್ ತಕ್ಷಣ ನಿಮ್ಮ\nಭಾಷೆಯಲ್ಲಿ ಜೋರಾಗಿ ಕೇಳಿಸುತ್ತದೆ.",
            ),
            (
                "ಲಾಗಿನ್ ಇಲ್ಲದೆಯೇ ಬಂದ ಮತ್ತು ಕಳುಹಿಸಿದ ಹಣದ ಲೆಕ್ಕ ತಾನಾಗಿಯೇ ಸಿಗುತ್ತದೆ.",
                "ಬಂದ ಮತ್ತು ಕಳುಹಿಸಿದ ಹಣದ ಲೆಕ್ಕ\n— ಲಾಗಿನ್ ಇಲ್ಲದೆ.",
            ),
            (
                "ಕೆಳಗೆ ಮುಂದುವರಿಸಿ ಒತ್ತಿ ಮತ್ತು ಎರಡು ಸುಲಭ ಅನುಮತಿ ನೀಡಿ!",
                "ಮುಂದುವರಿಸಿ ಒತ್ತಿ ಮತ್ತು\n2 ಸರಳ ಅನುಮತಿ ನೀಡಿ!",
            ),
        ],
    },
    "te": {
        "badge": "PaySpeak · తెలుగు",
        "paid_label": "UPI పేమెంట్ అందింది",
        "credit_label": "వచ్చినవి",
        "debit_label": "పంపినవి",
        "beats": [
            (
                "నమస్కారం! దుకాణంలో బిజీగా ఉన్నప్పుడు ప్రతిసారి ఫోన్ చెక్ చేయడం కష్టమా?",
                "ప్రతి పేమెంట్ కోసం పదేపదే\nఫోన్ చూడాల్సిన అవసరం లేదు!",
            ),
            (
                "PaySpeak ప్రతి UPI పేమెంట్‌ను వెంటనే గట్టిగా చదివి వినిపిస్తుంది. ఫోన్‌పే, గూగుల్ పే, పేటీఎం లేదా వాట్సాప్‌లో డబ్బు రాగానే మీ భాషలో స్పష్టంగా వినిపిస్తుంది.",
                "ప్రతి UPI పేమెంట్ వెంటనే మీ\nభాషలో గట్టిగా వినిపిస్తుంది.",
            ),
            (
                "లాగిన్ లేకుండానే వచ్చిన మరియు పంపిన డబ్బు లెక్క ఆటోమేటిక్‌గా ఉంటుంది.",
                "వచ్చిన మరియు పంపిన డబ్బు లెక్క\n— లాగిన్ లేకుండానే.",
            ),
            (
                "కింద కొనసాగండి నొక్కి రెండు సులభమైన అనుమతులు ఇవ్వండి!",
                "కొనసాగండి నొక్కి\n2 సులభ అనుమతులు ఇవ్వండి!",
            ),
        ],
    },
}


def make_chime_pcm(sr: int = SR) -> np.ndarray:
    """Warm PaySpeak emerald two-tone temple bell chime (~0.55s)."""
    dur = 0.55
    t = np.linspace(0.0, dur, int(sr * dur), dtype=np.float32)
    # Two ascending crisp bell tones (C6 = 1046.5 Hz, E6 = 1318.5 Hz)
    tone1 = np.sin(2 * np.pi * 1046.5 * t) * np.exp(-t * 9.0)
    tone1 += 0.35 * np.sin(2 * np.pi * 2093.0 * t) * np.exp(-t * 14.0)
    t2 = np.maximum(0.0, t - 0.14)
    env2 = (t >= 0.14).astype(np.float32) * np.exp(-t2 * 7.5)
    tone2 = (np.sin(2 * np.pi * 1318.5 * t2) + 0.3 * np.sin(2 * np.pi * 2637.0 * t2)) * env2
    chime = (tone1 * 0.55 + tone2 * 0.65) * 0.28
    # Smooth 4ms attack
    attack = int(sr * 0.004)
    chime[:attack] *= np.linspace(0, 1, attack, dtype=np.float32)
    return chime.astype(np.float32)


def decode_audio_pcm(ffmpeg: str, mp3_path: Path) -> np.ndarray:
    proc = subprocess.run(
        [
            ffmpeg,
            "-y",
            "-i",
            str(mp3_path),
            "-f",
            "f32le",
            "-acodec",
            "pcm_f32le",
            "-ac",
            "1",
            "-ar",
            str(SR),
            "-",
        ],
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
        check=True,
    )
    pcm = np.frombuffer(proc.stdout, dtype=np.float32).copy()
    # Trim excessive leading/trailing silence (> -48dB)
    nz = np.where(np.abs(pcm) > 0.004)[0]
    if len(nz) > 0:
        s = max(0, nz[0] - int(SR * 0.05))
        e = min(len(pcm), nz[-1] + int(SR * 0.10))
        pcm = pcm[s:e]
    return pcm


async def synthesize_beats(lang: str, ffmpeg: str) -> tuple[np.ndarray, list[tuple[float, float]]]:
    voice, rate = VOICE_MAP[lang]
    audio_dir = CACHE_DIR / "audio" / lang
    audio_dir.mkdir(parents=True, exist_ok=True)
    beats = STORYBOARD[lang]["beats"]

    pieces: list[np.ndarray] = []
    timings: list[tuple[float, float]] = []
    chime = make_chime_pcm()

    # Tiny 0.25s welcoming lead-in
    lead = np.zeros(int(SR * 0.25), dtype=np.float32)
    pieces.append(lead)
    cursor = len(lead) / SR

    for idx, (spoken_text, _) in enumerate(beats):
        mp3_path = audio_dir / f"beat_{idx}.mp3"
        if not mp3_path.is_file() or mp3_path.stat().st_size < 1000:
            comm = edge_tts.Communicate(spoken_text, voice, rate=rate)
            await comm.save(str(mp3_path))
        pcm = decode_audio_pcm(ffmpeg, mp3_path)

        # Mix chime cleanly right at the start of Scene 2 (UPI payment announcement!)
        if idx == 1:
            pad_chime = np.zeros(max(len(pcm), len(chime)), dtype=np.float32)
            pad_chime[: len(pcm)] += pcm
            pad_chime[: len(chime)] += chime
            pcm = np.clip(pad_chime, -0.96, 0.96)

        start_s = cursor
        pieces.append(pcm)
        cursor += len(pcm) / SR

        # Natural breath pause between beats
        gap_s = 0.30 if idx < 3 else 0.55
        pieces.append(np.zeros(int(SR * gap_s), dtype=np.float32))
        cursor += gap_s
        timings.append((start_s, cursor))

    full_pcm = np.concatenate(pieces)
    # Peak normalize gently to -1.5 dBFS
    peak = float(np.max(np.abs(full_pcm))) if len(full_pcm) else 1.0
    if peak > 1e-4:
        full_pcm = full_pcm * (0.86 / peak)
    return full_pcm, timings


def render_all_overlays(langs: list[str]) -> None:
    ov_dir = CACHE_DIR / "overlays"
    ov_dir.mkdir(parents=True, exist_ok=True)
    items = []
    for lang in langs:
        sb = STORYBOARD[lang]
        items.append(
            {
                "outPath": str(ov_dir / f"{lang}_badge_top.png"),
                "kind": "badge_top",
                "text": sb["badge"],
                "subtext": None,
                "accentText": None,
            }
        )
        items.append(
            {
                "outPath": str(ov_dir / f"{lang}_toast_payment.png"),
                "kind": "toast_payment",
                "text": "+₹500.00",
                "subtext": sb["paid_label"],
                "accentText": None,
            }
        )
        items.append(
            {
                "outPath": str(ov_dir / f"{lang}_toast_ledger.png"),
                "kind": "toast_ledger",
                "text": sb["credit_label"],
                "subtext": sb["debit_label"],
                "accentText": None,
            }
        )
        for idx, (_, caption_text) in enumerate(sb["beats"]):
            items.append(
                {
                    "outPath": str(ov_dir / f"{lang}_caption_{idx}.png"),
                    "kind": "caption",
                    "text": caption_text,
                    "subtext": None,
                    "accentText": None,
                }
            )

    spec_path = CACHE_DIR / "overlay_spec.json"
    spec_path.write_text(json.dumps({"width": WIDTH, "height": HEIGHT, "items": items}, ensure_ascii=False, indent=2), encoding="utf-8")
    subprocess.run(["swift", str(SWIFT_RENDERER), str(spec_path)], check=True)


def load_scene_images() -> list[Image.Image]:
    """Load and prepare 4 oversampled 864x1080 RGB scene images for crisp Ken Burns zoom/pan."""
    ow, oh = int(WIDTH * 1.18), int(HEIGHT * 1.18)
    scenes = []
    for i in range(1, 5):
        p = ASSETS_DIR / f"scene_{i}.jpg"
        if not p.is_file():
            p = ASSETS_DIR / f"scene_{i}.png"
        if not p.is_file():
            p = ASSETS_DIR / f"scene_{i}.webp"
        img = Image.open(p).convert("RGB")
        # Center-crop to 4:5 aspect ratio
        iw, ih = img.size
        target_ratio = WIDTH / HEIGHT
        if iw / ih > target_ratio:
            nw = int(ih * target_ratio)
            left = (iw - nw) // 2
            img = img.crop((left, 0, left + nw, ih))
        else:
            nh = int(iw / target_ratio)
            top = (ih - nh) // 2
            img = img.crop((0, top, iw, top + nh))
        img = img.resize((ow, oh), Image.Resampling.LANCZOS)
        scenes.append(img)
    return scenes


def crop_ken_burns(img: Image.Image, progress: float, scene_idx: int) -> np.ndarray:
    """Smooth gentle Ken Burns zoom + pan returning a 720x900 float32 [0..255] array."""
    ow, oh = img.size
    # Alternate gentle zoom-in / zoom-out & subtle horizontal drift
    if scene_idx % 2 == 0:
        scale = 1.0 + 0.08 * progress
        pan_x = -0.02 + 0.04 * progress
    else:
        scale = 1.08 - 0.06 * progress
        pan_x = 0.02 - 0.04 * progress

    cw = int(round(ow / scale))
    ch = int(round(oh / scale))
    cx = int(round((ow - cw) / 2.0 + pan_x * (ow - cw)))
    cy = int(round((oh - ch) * 0.42))
    cx = max(0, min(ow - cw, cx))
    cy = max(0, min(oh - ch, cy))
    cropped = img.crop((cx, cy, cx + cw, cy + ch)).resize((WIDTH, HEIGHT), Image.Resampling.BILINEAR)
    return np.asarray(cropped, dtype=np.float32)


def load_overlay_rgba(path: Path) -> tuple[np.ndarray, np.ndarray]:
    im = Image.open(path).convert("RGBA")
    arr = np.asarray(im, dtype=np.float32)
    return arr[:, :, :3], arr[:, :, 3:4] / 255.0


def alpha_blend(dst: np.ndarray, rgb: np.ndarray, alpha: np.ndarray, opacity: float = 1.0, dy: int = 0) -> None:
    if opacity <= 0.005:
        return
    a = alpha * opacity
    if dy == 0:
        dst[:] = dst * (1.0 - a) + rgb * a
    elif dy > 0:
        dst[dy:] = dst[dy:] * (1.0 - a[:-dy]) + rgb[:-dy] * a[:-dy]
    else:
        k = -dy
        dst[:-k] = dst[:-k] * (1.0 - a[k:]) + rgb[k:] * a[k:]


def make_bottom_scrim() -> np.ndarray:
    """Subtle bottom contrast gradient so captions & controls always pop clearly."""
    scrim = np.zeros((HEIGHT, WIDTH, 1), dtype=np.float32)
    start_y = int(HEIGHT * 0.56)
    ramp = np.linspace(0.0, 0.72, HEIGHT - start_y, dtype=np.float32)[:, None, None]
    scrim[start_y:] = ramp ** 1.35
    return scrim


def draw_voice_wave_rgba(level: float, t_sec: float) -> np.ndarray:
    """Draw a sleek 9-bar emerald audio-reactive soundwave pill above the caption card."""
    w_box, h_box = 220, 46
    im = Image.new("RGBA", (w_box, h_box), (0, 0, 0, 0))
    draw = ImageDraw.Draw(im)
    draw.rounded_rectangle([0, 0, w_box - 1, h_box - 1], radius=23, fill=(11, 19, 43, 185), outline=(52, 211, 153, 130), width=1)
    n_bars = 9
    spacing = 16
    bar_w = 8
    start_x = (w_box - (n_bars * bar_w + (n_bars - 1) * (spacing - bar_w))) // 2
    cy = h_box // 2
    for i in range(n_bars):
        center_weight = 1.0 - abs(i - 4) * 0.16
        osc = 0.5 + 0.5 * math.sin(t_sec * 12.0 + i * 0.85)
        amp = min(1.0, max(0.14, (0.16 + level * 1.15 * (0.45 + 0.55 * osc)) * center_weight))
        bh = int(round(6 + amp * 24))
        x0 = start_x + i * spacing
        y0 = cy - bh // 2
        y1 = cy + bh // 2
        col = (16, 185, 129, 255) if i % 2 == 0 else (52, 211, 153, 255)
        draw.rounded_rectangle([x0, y0, x0 + bar_w, y1], radius=4, fill=col)
    return np.asarray(im, dtype=np.float32)


def ease_out_cubic(x: float) -> float:
    x = max(0.0, min(1.0, x))
    return 1.0 - (1.0 - x) ** 3


def encode_language_video(lang: str, ffmpeg: str, scenes: list[Image.Image], scrim_alpha: np.ndarray) -> Path:
    pcm, timings = asyncio.run(synthesize_beats(lang, ffmpeg))
    total_sec = len(pcm) / SR
    total_frames = int(math.ceil(total_sec * FPS))

    # Write temp WAV audio for ffmpeg muxing
    wav_path = CACHE_DIR / "audio" / lang / "full_mix.wav"
    pcm_i16 = np.clip(pcm * 32767.0, -32767, 32767).astype(np.int16)
    import wave

    with wave.open(str(wav_path), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(SR)
        wf.writeframes(pcm_i16.tobytes())

    # Compute smoothed 30 FPS voice RMS amplitude envelope
    samples_per_frame = SR / FPS
    env = np.zeros(total_frames, dtype=np.float32)
    for f in range(total_frames):
        s = int(f * samples_per_frame)
        e = min(len(pcm), int((f + 1) * samples_per_frame))
        if e > s:
            rms = float(np.sqrt(np.mean(pcm[s:e] ** 2)))
            env[f] = min(1.0, rms * 4.2)
    # Smooth envelope lightly
    smooth_env = np.zeros_like(env)
    val = 0.0
    for f in range(total_frames):
        val = val * 0.55 + env[f] * 0.45
        smooth_env[f] = val

    # Load pre-rendered CoreText overlays for this language
    ov_dir = CACHE_DIR / "overlays"
    badge_rgb, badge_a = load_overlay_rgba(ov_dir / f"{lang}_badge_top.png")
    pay_rgb, pay_a = load_overlay_rgba(ov_dir / f"{lang}_toast_payment.png")
    led_rgb, led_a = load_overlay_rgba(ov_dir / f"{lang}_toast_ledger.png")
    cap_overlays = [load_overlay_rgba(ov_dir / f"{lang}_caption_{i}.png") for i in range(4)]

    scrim_rgb = np.array([[[11.0, 19.0, 43.0]]], dtype=np.float32)
    DIST_DIR.mkdir(parents=True, exist_ok=True)
    out_mp4 = DIST_DIR / f"onboarding_{lang}.mp4"

    cmd = [
        ffmpeg,
        "-y",
        "-f",
        "rawvideo",
        "-vcodec",
        "rawvideo",
        "-pix_fmt",
        "rgb24",
        "-s",
        f"{WIDTH}x{HEIGHT}",
        "-r",
        str(FPS),
        "-i",
        "-",
        "-i",
        str(wav_path),
        "-c:v",
        "libx264",
        "-profile:v",
        "main",
        "-level",
        "3.1",
        "-pix_fmt",
        "yuv420p",
        "-preset",
        "medium",
        "-crf",
        "24",
        "-c:a",
        "aac",
        "-b:a",
        "96k",
        "-movflags",
        "+faststart",
        "-shortest",
        str(out_mp4),
    ]
    proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
    assert proc.stdin is not None

    xfade = 0.45
    wave_x = (WIDTH - 220) // 2
    wave_y = 564  # sits cleanly below floating cards and above CoreText caption pill

    for f in range(total_frames):
        t = f / FPS
        # Determine active scene (0..3)
        scene_idx = 3
        for i, (st, en) in enumerate(timings):
            if t < en:
                scene_idx = i
                break
        st, en = timings[scene_idx]
        scene_dur = max(0.1, en - st)
        scene_prog = max(0.0, min(1.0, (t - st) / scene_dur))

        frame = crop_ken_burns(scenes[scene_idx], scene_prog, scene_idx)

        # Smooth cross-dissolve from previous scene at scene boundary
        if scene_idx > 0 and (t - st) < xfade:
            alpha_in = ease_out_cubic((t - st) / xfade)
            prev_frame = crop_ken_burns(scenes[scene_idx - 1], 1.0, scene_idx - 1)
            frame = prev_frame * (1.0 - alpha_in) + frame * alpha_in

        # Subtle bottom contrast scrim
        frame = frame * (1.0 - scrim_alpha) + scrim_rgb * scrim_alpha

        # Top brand + language pill
        alpha_blend(frame, badge_rgb, badge_a, opacity=1.0)

        # Scene 2 floating UPI payment card pop-in
        if scene_idx == 1:
            dt_in = t - st
            dt_out = en - t
            op = ease_out_cubic(dt_in / 0.40) * ease_out_cubic(dt_out / 0.30)
            dy = int(round((1.0 - ease_out_cubic(dt_in / 0.40)) * 28))
            alpha_blend(frame, pay_rgb, pay_a, opacity=op, dy=dy)

        # Scene 3 dual Credit + Debit card pop-in
        if scene_idx == 2:
            dt_in = t - st
            dt_out = en - t
            op = ease_out_cubic(dt_in / 0.40) * ease_out_cubic(dt_out / 0.30)
            dy = int(round((1.0 - ease_out_cubic(dt_in / 0.40)) * 28))
            alpha_blend(frame, led_rgb, led_a, opacity=op, dy=dy)

        # Live voice-reactive emerald soundwave bar pill
        wave_arr = draw_voice_wave_rgba(float(smooth_env[f]), t)
        wa = wave_arr[:, :, 3:4] / 255.0
        patch = frame[wave_y : wave_y + 46, wave_x : wave_x + 220]
        patch[:] = patch * (1.0 - wa) + wave_arr[:, :, :3] * wa

        # Synchronized regional subtitle pill with gentle fade-in/out
        c_rgb, c_a = cap_overlays[scene_idx]
        cap_op = ease_out_cubic((t - st) / 0.25) * ease_out_cubic((en - t) / 0.20)
        alpha_blend(frame, c_rgb, c_a, opacity=cap_op)

        proc.stdin.write(np.clip(frame, 0, 255).astype(np.uint8).tobytes())

    proc.stdin.close()
    err = proc.stderr.read().decode("utf-8", errors="ignore") if proc.stderr else ""
    ret = proc.wait()
    if ret != 0:
        raise RuntimeError(f"ffmpeg failed for {lang} (code {ret}): {err[-600:]}")
    size_kb = out_mp4.stat().st_size / 1024.0
    print(f"[DONE] {lang}: {out_mp4.name} ({total_sec:.1f}s, {size_kb:.1f} KB)")
    return out_mp4


def main() -> None:
    langs = sys.argv[1:] if len(sys.argv) > 1 else list(STORYBOARD.keys())
    ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    print(f"Rendering CoreText Indic overlays for {len(langs)} languages...")
    render_all_overlays(langs)
    scenes = load_scene_images()
    scrim_alpha = make_bottom_scrim()
    for lang in langs:
        encode_language_video(lang, ffmpeg, scenes, scrim_alpha)
    print("All requested onboarding MP4s generated cleanly!")


if __name__ == "__main__":
    main()
