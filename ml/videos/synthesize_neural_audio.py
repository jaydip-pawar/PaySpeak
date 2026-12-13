#!/usr/bin/env python3
"""
Synthesize 100% commercial-safe 7-language PaySpeak onboarding narration WAVs
using PaySpeak's OWN neural ONNX voice packs (ZERO edge-tts, ZERO GPL espeak-ng):
  - English (`en`): KittenTTS 2 Nano INT4 (`serena`, Apache-2.0) + Misaki overrides + durations trim
  - Hindi   (`hi`): KittenTTS 2 Nano Hindi INT4 (`priya`, Apache-2.0) + Devanagari IPA + durations trim
  - Marathi (`mr`), Gujarati (`gu`), Bengali (`bn`), Kannada (`kn`), Telugu (`te`):
      IISc Bengaluru SYSPIN VITS selective-INT8 / FP32-HiFiGAN vocoder (MIT / CC-BY-4.0)

Writes 24 kHz mono 16-bit PCM WAVs to `ml/videos/cache/neural_audio/narration_{lang}.wav`.
"""
from __future__ import annotations

import argparse
import json
import math
import re
import wave
from pathlib import Path
from typing import Dict, List, Tuple

import numpy as np
import onnxruntime as ort

SCRIPT_DIR = Path(__file__).resolve().parent
PROJECT_ROOT = SCRIPT_DIR.parent.parent
SCRIPTS_JSON = SCRIPT_DIR / "onboarding_scripts.json"
OUT_DIR = SCRIPT_DIR / "cache" / "neural_audio"
EN_ASSETS = PROJECT_ROOT / "app" / "src" / "main" / "assets" / "models" / "voice_en_in_v1"
VOICE_CACHE = PROJECT_ROOT / "ml" / "voices" / "cache"

TARGET_SR = 24000

MISAKI_OVERRIDES: Dict[str, str] = {
    "payspeak": "pˈAspek",
    "upi": "jˌupiˈI",
    "phonepe": "fˈOnpA",
    "gpay": "ʤˈipA",
    "paytm": "pˈAtiɛm",
    "whatsapp": "wˈɑtsæp",
    "namaste": "nəmˈɑstA",
    "rupee": "ɹupˈi",
    "rupees": "ɹupˈiz",
    "soundbox": "sˈWndbɑks",
    "permissions": "pəɹmˈɪʃənz",
    "permission": "pəɹmˈɪʃən",
    "automatically": "ˌɔTəmˈæTɪkli",
    "instantly": "ˈɪnstəntli",
    "customers": "kˈʌstəməɹz",
    "login": "lˈɔɡɪn",
    "continue": "kəntˈɪnju",
    "received": "ɹɪsˈivd",
    "checking": "ʧˈɛkɪŋ",
    "speaks": "spˈiks",
    "exact": "ɪɡzˈækt",
    "amount": "əmˈWnt",
    "aloud": "əlˈWd",
    "loud": "lˈWd",
    "busy": "bˈɪzi",
    "serving": "sˈɜɹvɪŋ",
    "arrives": "əɹˈIvz",
    "tracks": "tɹˈæks",
    "quick": "kwˈɪk",
    "smart": "smˈɑɹt",
    "ready": "ɹˈɛdi",
    "google": "ɡˈuɡəl",
    "pay": "pˈA",
    "two": "tˈu",
    "you're": "jʊɹ",
    "don't": "dˈOnt",
    "meet": "mˈit",
    "free": "fɹˈi",
    "mobile": "mˈObəl",
    "payment": "pˈAmənt",
    "whenever": "wɛnˈɛvəɹ",
    "money": "mˈʌni",
    "bank": "bˈæŋk",
    "sms": "ɛsɛmˈɛs",
    "announces": "ənˈWnsɪz",
    "watch": "wˈɑʧ",
    "just": "ʤˈʌst",
    "three": "θɹˈi",
    "short": "ʃˈɔɹt",
    "video": "vˈɪdiO",
    "ads": "ˈædz",
    "inside": "ɪnsˈId",
    "app": "ˈæp",
    "unlock": "ʌnlˈɑk",
    "seven": "sˈɛvən",
    "full": "fˈʊl",
    "days": "dˈAz",
    "top": "tˈɑp",
    "anytime": "ˈɛnitIm",
    "prefer": "pɹɪfˈɜɹ",
    "zero": "zˈɪɹO",
    "upgrade": "ʌpɡɹˈAd",
    "pro": "pɹˈO",
    "ninety": "nˈInti",
    "nine": "nˈIn",
    "month": "mˈʌnθ",
    "four": "fˈɔɹ",
    "hundred": "hˈʌndɹəd",
    "year": "jˈɪɹ",
    "tap": "tˈæp",
    "below": "bɪlˈO",
    "start": "stˈɑɹt",
}

DEVANAGARI_VOWELS = {
    "अ": "ə", "आ": "aː", "इ": "ɪ", "ई": "iː", "उ": "ʊ", "ऊ": "uː",
    "ऋ": "ɾɪ", "ए": "eː", "ऐ": "ɛː", "ओ": "oː", "औ": "ɔː", "ऑ": "ɔː", "ॲ": "æ",
}
DEVANAGARI_MATRAS = {
    "ा": "aː", "ि": "ɪ", "ी": "iː", "ु": "ʊ", "ू": "uː",
    "ृ": "ɾɪ", "े": "eː", "ै": "ɛː", "ो": "oː", "ौ": "ɔː", "ॉ": "ɔː", "ॅ": "æ",
}
DEVANAGARI_CONSONANTS = {
    "क": "k", "ख": "kʰ", "ग": "ɡ", "घ": "ɡʰ", "ङ": "ŋ",
    "च": "ʧ", "छ": "ʧʰ", "ज": "ʤ", "झ": "ʤʰ", "ञ": "ɲ",
    "ट": "ʈ", "ठ": "ʈʰ", "ड": "ɖ", "ढ": "ɖʰ", "ण": "ɳ",
    "त": "t", "थ": "tʰ", "द": "d", "ध": "dʰ", "न": "n",
    "प": "p", "फ": "pʰ", "ब": "b", "भ": "bʰ", "म": "m",
    "य": "j", "र": "ɾ", "ल": "l", "ळ": "l", "व": "ʋ",
    "श": "ʃ", "ष": "ʂ", "स": "s", "ह": "h",
    "\u0958": "q", "\u0959": "x", "\u095A": "ɣ", "\u095B": "z",
    "\u095C": "ɽ", "\u095D": "ɽʰ", "\u095E": "f",
}

BRAND_TRANSLIT = {
    "mr": {"payspeak": "पेस्पीक", "upi": "यूपीआय"},
    "gu": {"payspeak": "પેસ્પીક", "upi": "યૂપીઆઈ"},
    "bn": {"payspeak": "পেস্পিক", "upi": "ইউপিআই"},
    "kn": {"payspeak": "ಪೇಸ್ಪೀಕ್", "upi": "ಯುಪಿಐ"},
    "te": {"payspeak": "పేస్పీక్", "upi": "యూపీఐ"},
    "hi": {"payspeak": "पेस्पीक", "upi": "यूपीआई"},
}


def fallback_en_misaki(word: str) -> str:
    w = re.sub(r"[^a-z]", "", word.lower())
    out = []
    i = 0
    n = len(w)
    while i < n:
        rem = w[i:]
        if rem.startswith("tion"):
            out.append("ʃən"); i += 4
        elif rem.startswith("sh"):
            out.append("ʃ"); i += 2
        elif rem.startswith("ch"):
            out.append("ʧ"); i += 2
        elif rem.startswith("th"):
            out.append("θ"); i += 2
        elif rem.startswith("ng"):
            out.append("ŋ"); i += 2
        elif rem.startswith("ee") or rem.startswith("ea"):
            out.append("i"); i += 2
        elif rem.startswith("oo"):
            out.append("u"); i += 2
        elif rem.startswith("ou") or rem.startswith("ow"):
            out.append("W"); i += 2
        elif rem.startswith("ai") or rem.startswith("ay"):
            out.append("A"); i += 2
        elif rem.startswith("ph"):
            out.append("f"); i += 2
        else:
            ch = w[i]
            if ch == "e" and i == n - 1 and n > 2:
                pass
            else:
                out.append({
                    "a": "æ", "e": "ɛ", "i": "ɪ", "o": "ɑ", "u": "ʌ",
                    "c": "s" if (i + 1 < n and w[i + 1] in "eiy") else "k",
                    "g": "ʤ" if (i + 1 < n and w[i + 1] in "eiy") else "ɡ",
                    "j": "ʤ", "q": "k", "r": "ɹ", "x": "ks",
                    "y": "i" if i == n - 1 else "j",
                }.get(ch, ch))
            i += 1
    return "".join(out)


def en_to_tokens(text: str, vocab: Dict[str, int], lexicon: Dict[str, str]) -> List[int]:
    clean_text = text.replace("—", ", ").replace("–", ", ")
    tokens = re.findall(r"[A-Za-z']+|[.,!?;:]", clean_text)
    phon_parts: List[str] = []
    for tok in tokens:
        if len(tok) == 1 and tok in ".,!?;:":
            if phon_parts:
                phon_parts[-1] += tok
            continue
        low = tok.lower()
        p = MISAKI_OVERRIDES.get(low) or lexicon.get(low) or fallback_en_misaki(low)
        phon_parts.append(p)
    joined = " ".join(phon_parts)
    ids = [0]
    for ch in joined:
        if ch in vocab:
            ids.append(int(vocab[ch]))
    if "…" in vocab:
        ids.append(int(vocab["…"]))
    ids.append(0)
    return ids


def devanagari_word_to_ipa(word: str) -> str:
    sb = []
    n = len(word)
    i = 0
    while i < n:
        ch = word[i]
        nxt = word[i + 1] if i + 1 < n else ""
        if ch in DEVANAGARI_VOWELS:
            sb.append(DEVANAGARI_VOWELS[ch]); i += 1
        elif ch in DEVANAGARI_CONSONANTS:
            cons = DEVANAGARI_CONSONANTS[ch]
            step = 1
            if nxt == "\u093C":
                cons = {"क": "q", "ख": "x", "ग": "ɣ", "ज": "z", "ड": "ɽ", "ढ": "ɽʰ", "फ": "f"}.get(ch, cons)
                step = 2
            after = word[i + step] if i + step < n else ""
            if after == "\u094D":
                sb.append(cons); i += step + 1
            elif after in DEVANAGARI_MATRAS:
                sb.append(cons); sb.append(DEVANAGARI_MATRAS[after]); i += step + 1
            else:
                sb.append(cons)
                at_end = (i + step == n) or (after in ".,!?;:।")
                if not at_end or len(sb) == 1:
                    sb.append("ə")
                i += step
        elif ch in ("\u0902", "\u0901"):
            sb.append("̃" if ch == "\u0901" else "n"); i += 1
        elif ch == "\u0903":
            sb.append("h"); i += 1
        elif ch in ".,!?;:":
            sb.append(ch); i += 1
        elif ch == "।":
            sb.append("."); i += 1
        else:
            i += 1
    return "".join(sb)


def hi_to_tokens(text: str, vocab: Dict[str, int], lexicon: Dict[str, str]) -> List[int]:
    t = text.replace("—", ", ").replace("–", ", ").replace("।", ".")
    t = re.sub(r"\bPaySpeak\b", "पेस्पीक", t, flags=re.IGNORECASE)
    t = re.sub(r"\bUPI\b", "यूपीआई", t, flags=re.IGNORECASE)
    words = [w for w in t.split() if w.strip()]
    parts = []
    for w in words:
        if any("\u0900" <= c <= "\u097F" for c in w):
            parts.append(devanagari_word_to_ipa(w))
        else:
            low = w.lower().strip(".,!?;:")
            punct = w[-1] if w[-1] in ".,!?;:" else ""
            parts.append((MISAKI_OVERRIDES.get(low) or lexicon.get(low) or fallback_en_misaki(low)) + punct)
    joined = " ".join(parts)
    ids = [0]
    for ch in joined:
        if ch in vocab:
            ids.append(int(vocab[ch]))
    if "…" in vocab:
        ids.append(int(vocab["…"]))
    ids.append(0)
    return ids


def split_sentences(text: str, max_chars: int = 125) -> List[str]:
    text = text.replace("।", ".").strip()
    sents = [s.strip() for s in re.split(r"(?<=[.!?])\s+", text) if s.strip()]
    chunks: List[str] = []
    for s in sents:
        if len(s) <= max_chars:
            chunks.append(s)
        else:
            for sub in re.split(r"(?<=[,;—–])\s+", s):
                sub = sub.strip()
                if sub:
                    chunks.append(sub)
    return chunks


def postprocess_chunk(wav: np.ndarray, sr: int, target_rms: float = 0.18) -> np.ndarray:
    wav = np.nan_to_num(wav.astype(np.float32), nan=0.0, posinf=0.0, neginf=0.0)
    if len(wav) == 0:
        return wav
    # DC removal
    wav = wav - float(np.mean(wav))
    # Trim leading/trailing pure silence (keep 25ms padding)
    abs_w = np.abs(wav)
    nz = np.where(abs_w > 0.012)[0]
    if len(nz) > 0:
        pad = int(sr * 0.025)
        s0 = max(0, int(nz[0]) - pad)
        s1 = min(len(wav), int(nz[-1]) + pad)
        wav = wav[s0:s1]
    # Loudness equalization + smooth tanh soft-limiter
    rms = float(np.sqrt(np.mean(wav ** 2)))
    if rms > 1e-4:
        gain = min(target_rms / rms, 5.0)
        wav = np.tanh(wav * gain * 1.1) / math.tanh(1.1)
    # 6ms raised-cosine edge fades
    fade = min(int(sr * 0.006), len(wav) // 4)
    if fade > 1:
        ramp = 0.5 * (1.0 - np.cos(np.pi * np.arange(fade) / fade))
        wav[:fade] *= ramp
        wav[-fade:] *= ramp[::-1]
    return wav


def resample_linear(wav: np.ndarray, src_sr: int, dst_sr: int) -> np.ndarray:
    if src_sr == dst_sr or len(wav) == 0:
        return wav
    new_len = int(round(len(wav) * dst_sr / float(src_sr)))
    x_old = np.linspace(0.0, 1.0, len(wav), endpoint=False)
    x_new = np.linspace(0.0, 1.0, new_len, endpoint=False)
    return np.interp(x_new, x_old, wav).astype(np.float32)


def make_bell_chime(sr: int = TARGET_SR) -> np.ndarray:
    """Gentle 280ms resonant emerald temple-bell notification chime."""
    dur = 0.28
    t = np.linspace(0.0, dur, int(sr * dur), endpoint=False, dtype=np.float32)
    env = np.exp(-t * 14.0) * np.minimum(1.0, t / 0.008)
    sig = (
        0.55 * np.sin(2 * np.pi * 880.0 * t)
        + 0.30 * np.sin(2 * np.pi * 1318.5 * t)
        + 0.15 * np.sin(2 * np.pi * 1760.0 * t)
    ) * env * 0.26
    return sig.astype(np.float32)


def synth_kitten(lang: str, model_dir: Path, speaker: str, sentences: List[str], lexicon: Dict[str, str]) -> np.ndarray:
    vocab = json.loads((model_dir / "vocab.json").read_text(encoding="utf-8"))
    voices = np.load(model_dir / "voices.npz")
    style_table = voices[speaker]
    model_file = next(
        (model_dir / name for name in ("voice.onnx", "voice.int8.onnx", "voice.int4.onnx") if (model_dir / name).is_file()),
        model_dir / "voice.int4.onnx",
    )
    sess = ort.InferenceSession(str(model_file), providers=["CPUExecutionProvider"])

    pieces: List[np.ndarray] = []
    gap = np.zeros(int(TARGET_SR * 0.22), dtype=np.float32)
    chime = make_bell_chime(TARGET_SR)

    for idx, sent in enumerate(sentences):
        ids = en_to_tokens(sent, vocab, lexicon) if lang == "en" else hi_to_tokens(sent, vocab, lexicon)
        ref_idx = max(0, min(len(ids) - 1, style_table.shape[0] - 1))
        style_vec = style_table[ref_idx].reshape(1, -1).astype(np.float32)
        speed = np.array([1.02 if lang == "en" else 0.98], dtype=np.float32)
        outs = sess.run(None, {
            "input_ids": np.array([ids], dtype=np.int64),
            "style": style_vec,
            "speed": speed,
        })
        wav = outs[0].reshape(-1).astype(np.float32)
        # Duration-aware KittenTTS trim (KittenML/KittenTTS#196 & PR#197)
        if len(outs) > 1 and outs[1] is not None:
            durs = outs[1].reshape(-1).astype(np.float32)
            total_frames = float(np.sum(durs))
            if total_frames > 0 and len(durs) >= 3:
                spf = len(wav) / total_frames
                lead_trim = int(durs[0] * spf)
                tail_frames = durs[-1] + (durs[-2] if len(durs) >= 4 else 0.0)
                tail_trim = int(tail_frames * spf * 0.85)
                if lead_trim + tail_trim < len(wav) - 1200:
                    wav = wav[lead_trim : len(wav) - tail_trim]
        wav = postprocess_chunk(wav, TARGET_SR)
        if idx == 1:
            pieces.append(chime)
            pieces.append(np.zeros(int(TARGET_SR * 0.08), dtype=np.float32))
        pieces.append(wav)
        if idx < len(sentences) - 1:
            pieces.append(gap)
    return np.concatenate([np.zeros(int(TARGET_SR * 0.15), dtype=np.float32)] + pieces + [np.zeros(int(TARGET_SR * 0.25), dtype=np.float32)])


def parse_tokens_txt(path: Path) -> Dict[str, int]:
    tokens: Dict[str, int] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line:
            continue
        if "\t" in line:
            k, v = line.split("\t", 1)
            tokens[k] = int(v.strip())
        else:
            idx = line.rfind(" ")
            if idx > 0:
                tokens[line[:idx]] = int(line[idx + 1:].strip())
    return tokens


def synth_syspin(lang: str, model_dir: Path, sentences: List[str]) -> np.ndarray:
    tokens = parse_tokens_txt(model_dir / "tokens.txt")
    meta = json.loads((model_dir / "voice_meta.json").read_text(encoding="utf-8"))
    sr = int(meta.get("sample_rate", 22050))
    add_blank = bool(meta.get("add_blank", True))
    blank_id = int(meta.get("blank_id", 0))
    model_file = next(
        (model_dir / name for name in ("voice.onnx", "voice.int8.onnx", "voice.int4.onnx") if (model_dir / name).is_file()),
        model_dir / "voice.int8.onnx",
    )
    sess = ort.InferenceSession(str(model_file), providers=["CPUExecutionProvider"])

    pieces: List[np.ndarray] = []
    gap = np.zeros(int(TARGET_SR * 0.24), dtype=np.float32)
    chime = make_bell_chime(TARGET_SR)
    brands = BRAND_TRANSLIT.get(lang, {})

    for idx, sent in enumerate(sentences):
        norm = sent.replace("—", ", ").replace("–", ", ").replace("।", ".")
        for k, v in brands.items():
            norm = re.sub(rf"\b{k}\b", v, norm, flags=re.IGNORECASE)
        raw_ids = [tokens[c] for c in norm if c in tokens]
        if not raw_ids:
            continue
        if add_blank:
            ids = [blank_id]
            for x in raw_ids:
                ids.extend([x, blank_id])
        else:
            ids = raw_ids

        feed = {}
        for inp in sess.get_inputs():
            if inp.name in ("input", "x"):
                feed[inp.name] = np.array([ids], dtype=np.int64)
            elif "len" in inp.name:
                feed[inp.name] = np.array([len(ids)], dtype=np.int64)
            elif inp.name == "scales":
                feed[inp.name] = np.array([0.45, 0.96, 0.70], dtype=np.float32)
        wav = sess.run(None, feed)[0].reshape(-1).astype(np.float32)
        wav = postprocess_chunk(wav, sr)
        wav_24k = resample_linear(wav, sr, TARGET_SR)
        if idx == 1:
            pieces.append(chime)
            pieces.append(np.zeros(int(TARGET_SR * 0.08), dtype=np.float32))
        pieces.append(wav_24k)
        if idx < len(sentences) - 1:
            pieces.append(gap)
    return np.concatenate([np.zeros(int(TARGET_SR * 0.15), dtype=np.float32)] + pieces + [np.zeros(int(TARGET_SR * 0.25), dtype=np.float32)])


def write_wav_16bit(path: Path, wav: np.ndarray, sr: int = TARGET_SR) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    clipped = np.clip(wav, -0.98, 0.98)
    pcm = (clipped * 32767.0).astype(np.int16)
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(sr)
        wf.writeframes(pcm.tobytes())


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--langs", type=str, default="en,hi,mr,gu,bn,kn,te")
    args = parser.parse_args()
    langs = [x.strip().lower() for x in args.langs.split(",") if x.strip()]

    scripts = json.loads(SCRIPTS_JSON.read_text(encoding="utf-8"))["languages"]
    lexicon = json.loads((EN_ASSETS / "lexicon.json").read_text(encoding="utf-8"))

    for lang in langs:
        spoken = scripts[lang]["spoken_script"]
        if re.search(r"\d", spoken):
            raise ValueError(f"Spoken script for '{lang}' contains raw digits — spell numbers in words so Indic neural TTS never drops them!")
        sentences = split_sentences(spoken)
        if lang == "en":
            wav = synth_kitten("en", EN_ASSETS, "serena", sentences, lexicon)
        elif lang == "hi":
            wav = synth_kitten("hi", VOICE_CACHE / "voice_hi_in_v1", "priya", sentences, lexicon)
        else:
            wav = synth_syspin(lang, VOICE_CACHE / f"voice_{lang}_in_v1", sentences)

        out_wav = OUT_DIR / f"narration_{lang}.wav"
        write_wav_16bit(out_wav, wav, TARGET_SR)
        dur = len(wav) / float(TARGET_SR)
        rms = float(np.sqrt(np.mean(wav ** 2)))
        peak = float(np.max(np.abs(wav)))
        print(f"[AUDIO OK] {lang}: {dur:.2f}s ({len(sentences)} chunks) rms={rms:.3f} peak={peak:.3f} -> {out_wav}")


if __name__ == "__main__":
    main()
