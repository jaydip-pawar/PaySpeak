#!/usr/bin/env python3
"""Download, INT8-quantize, smoke-test, and package 100% commercial-safe OTA Indian voice packs
into `backend/releases/live/` so PaySpeak serves ALL voices from your own OTA server / free CDN
with ZERO runtime dependency on third-party repositories.

Licenses (strictly commercial-safe, zero GPL espeak-ng, zero CC-BY-NC):
- English (10 personas bundled in APK): KittenML/kitten-tts-2-nano INT8 (Apache-2.0)
- Hindi   (4 personas OTA ~16.4 MB):    KittenML/kitten-tts-2-nano INT8 (Apache-2.0)
- Indian English HD & Marathi, Gujarati, Bengali, Kannada, Telugu Female + PRO Male (OTA ~60 MB):
    IISc Bengaluru SPIRE Lab SYSPIN VITS ONNX via codebucketsolutions/bolo-syspin-*
    (Weights: MIT, Corpus: CC-BY-4.0, FP32 HiFi-GAN vocoder, pure character input — zero espeak-ng)
"""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import time
import urllib.request
import zipfile
from pathlib import Path
from typing import Any, Dict, List

import numpy as np
import onnx
import onnxruntime as ort
from onnxruntime.quantization import QuantType, quantize_dynamic

SCRIPT_DIR = Path(__file__).resolve().parent
PROJECT_ROOT = SCRIPT_DIR.parent.parent
DEFAULT_LIVE_DIR = PROJECT_ROOT / "backend" / "releases" / "live"
CACHE_DIR = SCRIPT_DIR / "cache"

KITTEN_BASE = "https://huggingface.co/KittenML/kitten-tts-2-nano/resolve/main"

SYSPIN_PACKS: List[Dict[str, Any]] = [
    {
        "id": "voice_mr_in_v1",
        "version": "v2",
        "language": "mr",
        "repo": "codebucketsolutions/bolo-syspin-marathi-female",
        "smoke_text": "पाचशे रुपये प्राप्त झाले.",
    },
    {
        "id": "voice_gu_in_v1",
        "version": "v2",
        "language": "gu",
        "repo": "codebucketsolutions/bolo-syspin-gujarati-female",
        "smoke_text": "પાંચ સો રૂપિયા પ્રાપ્ત થયા.",
    },
    {
        "id": "voice_bn_in_v1",
        "version": "v2",
        "language": "bn",
        "repo": "codebucketsolutions/bolo-syspin-bengali-female",
        "smoke_text": "পাঁচশো টাকা প্রাপ্ত হয়েছে.",
    },
    {
        "id": "voice_kn_in_v1",
        "version": "v2",
        "language": "kn",
        "repo": "codebucketsolutions/bolo-syspin-kannada-female",
        "smoke_text": "ಐನೂರು ರೂಪಾಯಿ ಸ್ವೀಕರಿಸಲಾಗಿದೆ.",
    },
    {
        "id": "voice_te_in_v1",
        "version": "v2",
        "language": "te",
        "cli_key": "te",
        "repo": "codebucketsolutions/bolo-syspin-telugu-female",
        "smoke_text": "ఐదు వందల రూపాయలు జమ అయ్యాయి.",
    },
    {
        "id": "voice_en_indian_v1",
        "version": "v1",
        "language": "en",
        "cli_key": "en_indian",
        "repo": "codebucketsolutions/bolo-syspin-english-female",
        "smoke_text": "five hundred rupees credited on phonepe.",
    },
    {
        "id": "voice_mr_male_v1",
        "version": "v1",
        "language": "mr",
        "cli_key": "mr_male",
        "repo": "codebucketsolutions/bolo-syspin-marathi-male",
        "smoke_text": "पाचशे रुपये जमा झाले.",
    },
    {
        "id": "voice_gu_male_v1",
        "version": "v1",
        "language": "gu",
        "cli_key": "gu_male",
        "repo": "codebucketsolutions/bolo-syspin-gujarati-male",
        "smoke_text": "પાંચ સો રૂપિયા જમા થયા.",
    },
    {
        "id": "voice_bn_male_v1",
        "version": "v1",
        "language": "bn",
        "cli_key": "bn_male",
        "repo": "codebucketsolutions/bolo-syspin-bengali-male",
        "smoke_text": "পাঁচশো টাকা জমা হয়েছে.",
    },
    {
        "id": "voice_kn_male_v1",
        "version": "v1",
        "language": "kn",
        "cli_key": "kn_male",
        "repo": "codebucketsolutions/bolo-syspin-kannada-male",
        "smoke_text": "ಐನೂರು ರೂಪಾಯಿ ಜಮಾ ಆಗಿದೆ.",
    },
    {
        "id": "voice_te_male_v1",
        "version": "v1",
        "language": "te",
        "cli_key": "te_male",
        "repo": "codebucketsolutions/bolo-syspin-telugu-male",
        "smoke_text": "ఐదు వందల రూపాయలు జమ అయ్యాయి.",
    },
]


def download_file(url: str, dest: Path) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    if dest.is_file() and dest.stat().st_size > 0:
        return
    tmp = dest.with_suffix(dest.suffix + ".part")
    req = urllib.request.Request(url, headers={"User-Agent": "PaySpeak-VoiceBuilder/1.0"})
    with urllib.request.urlopen(req, timeout=120) as resp, tmp.open("wb") as out:
        shutil.copyfileobj(resp, out, length=128 * 1024)
    tmp.replace(dest)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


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
                tokens[line[:idx]] = int(line[idx + 1 :].strip())
    return tokens


def smoke_test_vits(onnx_path: Path, tokens_path: Path, meta: Dict[str, Any], text: str) -> None:
    tokens = parse_tokens_txt(tokens_path)
    add_blank = bool(meta.get("add_blank", True))
    blank_id = int(meta.get("blank_id", 0))
    raw_ids = [tokens[c] for c in text if c in tokens]
    if not raw_ids:
        raise RuntimeError(f"Zero tokens matched smoke text for {onnx_path.name}")
    if add_blank:
        ids = [blank_id]
        for x in raw_ids:
            ids.extend([x, blank_id])
    else:
        ids = raw_ids

    sess = ort.InferenceSession(str(onnx_path), providers=["CPUExecutionProvider"])
    feed: Dict[str, np.ndarray] = {}
    for inp in sess.get_inputs():
        if inp.name in ("input", "x"):
            feed[inp.name] = np.array([ids], dtype=np.int64)
        elif "len" in inp.name:
            feed[inp.name] = np.array([len(ids)], dtype=np.int64)
        elif inp.name == "scales":
            feed[inp.name] = np.array([0.667, 1.0, 0.8], dtype=np.float32)
    wav = sess.run(None, feed)[0].reshape(-1)
    sr = int(meta.get("sample_rate", 22050))
    dur = len(wav) / float(sr)
    peak = float(np.max(np.abs(wav)))
    rms = float(np.sqrt(np.mean(wav ** 2)))
    print(f"    [SMOKE PASS] {onnx_path.name}: dur={dur:.2f}s peak={peak:.3f} rms={rms:.3f} blank_id={blank_id}")
    if dur < 0.4 or peak < 0.05:
        raise RuntimeError(f"Smoke test produced silent/invalid audio: dur={dur}, peak={peak}")


def build_hindi_kitten_pack(live_dir: Path) -> Dict[str, Any]:
    artifact_id = "voice_hi_in_v1"
    version = "v3"
    print(f"\n==> Building {artifact_id} ({version}) from KittenTTS 2 Nano Hindi INT8 HD (Apache-2.0)...")
    work = CACHE_DIR / artifact_id
    work.mkdir(parents=True, exist_ok=True)

    files = [
        (f"{KITTEN_BASE}/kitten_tts_2_nano_hi.onnx", work / "voice.onnx"),
        (f"{KITTEN_BASE}/voices_hi.npz", work / "voices.npz"),
        (f"{KITTEN_BASE}/vocab.json", work / "vocab.json"),
    ]
    for url, dest in files:
        download_file(url, dest)

    meta = {
        "architecture": "kitten_tts_v2",
        "language": "hi",
        "sample_rate": 24000,
        "speakers": ["priya", "arjun", "ananya", "vikram"],
        "default_speaker": "priya",
        "quantization": "int8",
        "license": "Apache-2.0",
    }
    meta_path = work / "voice_meta.json"
    meta_path.write_text(json.dumps(meta, indent=2), encoding="utf-8")

    out_dir = live_dir / "voices" / artifact_id / version
    out_dir.mkdir(parents=True, exist_ok=True)
    zip_path = out_dir / f"{artifact_id}.zip"
    with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.write(work / "voice.onnx", arcname="voice.onnx")
        zf.write(work / "voices.npz", arcname="voices.npz")
        zf.write(work / "vocab.json", arcname="vocab.json")
        zf.write(meta_path, arcname="voice_meta.json")

    digest = sha256_file(zip_path)
    print(f"    Packaged {zip_path.name}: {zip_path.stat().st_size / 1048576:.2f} MB sha256={digest[:16]}...")
    return {
        "id": artifact_id,
        "version": version,
        "minAppVersionCode": 1,
        "url": f"/models/voices/{artifact_id}/{version}/{zip_path.name}",
        "sha256": digest,
        "sizeBytes": zip_path.stat().st_size,
    }


def build_english_bundled_personas() -> None:
    """Packs ALL 10 Apache-2.0 English studio speakers into bundled voices.npz."""
    en_assets_dir = PROJECT_ROOT / "app" / "src" / "main" / "assets" / "models" / "voice_en_in_v1"
    if not en_assets_dir.is_dir():
        print("Skipping English bundled persona update: assets dir missing")
        return
    work = CACHE_DIR / "voice_en_personas"
    work.mkdir(parents=True, exist_ok=True)
    full_npz = work / "voices_en.npz"
    download_file(f"{KITTEN_BASE}/voices_en.npz", full_npz)

    subset_path = en_assets_dir / "voices.npz"
    packed = []
    with zipfile.ZipFile(full_npz, "r") as zin, zipfile.ZipFile(subset_path, "w", compression=zipfile.ZIP_DEFLATED) as zout:
        for info in zin.infolist():
            if info.filename.endswith(".npy"):
                stem = Path(info.filename).stem.lower()
                zout.writestr(f"{stem}.npy", zin.read(info.filename))
                packed.append(stem)
    print(f"Updated bundled English 10-speaker pack: {subset_path} ({subset_path.stat().st_size / 1024:.1f} KB, voices={packed})")


def build_syspin_pack(spec: Dict[str, Any], live_dir: Path, rebuild: bool = False) -> Dict[str, Any]:
    artifact_id = spec["id"]
    version = spec["version"]
    repo = spec["repo"]
    print(f"\n==> Building {artifact_id} ({version}) from {repo} (MIT + CC-BY-4.0, FP32 HiFi-GAN vocoder)...")
    work = CACHE_DIR / artifact_id
    work.mkdir(parents=True, exist_ok=True)

    base = f"https://huggingface.co/{repo}/resolve/main"
    fp32_path = work / "model.fp32.onnx"
    tokens_path = work / "tokens.txt"
    int8_path = work / "voice.int8.onnx"

    download_file(f"{base}/tokens.txt", tokens_path)
    download_file(f"{base}/model.onnx", fp32_path)

    # Extract exact Coqui VITS metadata (`blank_id`, `add_blank`, `sample_rate`) BEFORE quantization
    proto = onnx.load(str(fp32_path))
    raw_meta = {p.key: p.value for p in proto.metadata_props}
    meta = {
        "architecture": "vits_characters",
        "language": spec["language"],
        "sample_rate": int(raw_meta.get("sample_rate", 22050)),
        "add_blank": str(raw_meta.get("add_blank", "1")).lower() in ("1", "true"),
        "blank_id": int(raw_meta.get("blank_id", 0)),
        "pad_id": int(raw_meta.get("pad_id", 0)),
        "use_eos_bos": str(raw_meta.get("use_eos_bos", "0")).lower() in ("1", "true"),
        "bos_id": int(raw_meta.get("bos_id", 0)),
        "eos_id": int(raw_meta.get("eos_id", 0)),
        "license": "MIT (weights) / CC-BY-4.0 (SYSPIN IISc Bengaluru corpus)",
        "source_repo": repo,
        "quantization": "selective_int8_fp32_vocoder",
    }
    meta_path = work / "voice_meta.json"
    meta_path.write_text(json.dumps(meta, indent=2), encoding="utf-8")

    if rebuild or not int8_path.is_file() or int8_path.stat().st_size == 0:
        # Exclude HiFi-GAN waveform_decoder layers from INT8 quantization to eliminate metallic buzzing
        # and ARM64 ConvInteger slowdown (sherpa-onnx#575 / #3754).
        vocoder_nodes = [
            n.name for n in proto.graph.node
            if n.name and ("/waveform_decoder/" in n.name or "dec." in n.name or "/dec/" in n.name)
        ]
        print(f"    Selective INT8 quantization: keeping {len(vocoder_nodes)} HiFi-GAN vocoder nodes in pure FP32")
        quantize_dynamic(
            str(fp32_path),
            str(int8_path),
            weight_type=QuantType.QInt8,
            nodes_to_exclude=vocoder_nodes,
        )

    smoke_test_vits(int8_path, tokens_path, meta, spec["smoke_text"])

    out_dir = live_dir / "voices" / artifact_id / version
    out_dir.mkdir(parents=True, exist_ok=True)
    zip_path = out_dir / f"{artifact_id}.zip"
    with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.write(int8_path, arcname="voice.int8.onnx")
        zf.write(tokens_path, arcname="tokens.txt")
        zf.write(meta_path, arcname="voice_meta.json")

    # Free raw FP32 cache file after verified INT8 zip creation
    fp32_path.unlink(missing_ok=True)

    digest = sha256_file(zip_path)
    print(
        f"    Packaged {zip_path.name}: {zip_path.stat().st_size / 1048576:.2f} MB "
        f"(INT8 {int8_path.stat().st_size / 1048576:.1f} MB) sha256={digest[:16]}..."
    )
    return {
        "id": artifact_id,
        "version": version,
        "minAppVersionCode": 1,
        "url": f"/models/voices/{artifact_id}/{version}/{zip_path.name}",
        "sha256": digest,
        "sizeBytes": zip_path.stat().st_size,
    }


def update_live_manifest(live_dir: Path, entries: List[Dict[str, Any]]) -> None:
    manifest_path = live_dir / "manifest.json"
    manifest = (
        json.loads(manifest_path.read_text(encoding="utf-8"))
        if manifest_path.is_file()
        else {"schemaVersion": 1, "updatedAt": 0, "artifacts": {}}
    )
    manifest["schemaVersion"] = 1
    manifest["updatedAt"] = int(time.time() * 1000)
    artifacts = manifest.setdefault("artifacts", {})
    for item in entries:
        aid = item["id"]
        artifacts[aid] = {
            "version": item["version"],
            "minAppVersionCode": item["minAppVersionCode"],
            "url": item["url"],
            "sha256": item["sha256"],
            "sizeBytes": item["sizeBytes"],
        }
    tmp = live_dir / "manifest.json.tmp"
    tmp.write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    tmp.replace(manifest_path)
    print(f"\nUpdated live OTA manifest ({len(artifacts)} total artifacts): {manifest_path}")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--live-dir", type=Path, default=DEFAULT_LIVE_DIR)
    parser.add_argument(
        "--langs",
        type=str,
        default="en,hi,mr,gu,bn,kn,te",
        help="Comma-separated packs to build (en, hi, en_indian, mr, mr_male, gu, gu_male, bn, bn_male, kn, kn_male, te, te_male)",
    )
    parser.add_argument(
        "--rebuild",
        action="store_true",
        help="Force re-quantization of cached SYSPIN voice packs",
    )
    args = parser.parse_args()
    selected = {x.strip().lower() for x in args.langs.split(",") if x.strip()}
    args.live_dir.mkdir(parents=True, exist_ok=True)

    manifest_entries: List[Dict[str, Any]] = []
    if "en" in selected:
        build_english_bundled_personas()
    if "hi" in selected:
        manifest_entries.append(build_hindi_kitten_pack(args.live_dir))
    for spec in SYSPIN_PACKS:
        key = spec.get("cli_key", spec["language"])
        if key in selected or spec["id"] in selected:
            manifest_entries.append(build_syspin_pack(spec, args.live_dir, rebuild=args.rebuild))

    if manifest_entries:
        update_live_manifest(args.live_dir, manifest_entries)


if __name__ == "__main__":
    main()
