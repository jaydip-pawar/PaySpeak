"""Resumable Sarvam AI Bulbul v4-flash generator for PaySpeak voice packs.

Properties:
  - Reads SARVAM_API_KEY from environment or repo-root .env (never prints/logs it).
  - Full-parameter SHA-256 cache key (re-running skips completed clips cleanly).
  - Rate-limited to ~100 req/min (account cap is 150 rpm).
  - Retries 429 (honoring Retry-After), 503, and transient errors with exponential backoff.
  - Aborts immediately on 402 (no credits) or 403 (invalid key).
  - Supports --dry-run and --max-spend (INR ex-GST).
"""

from __future__ import annotations

import argparse
import base64
import csv
import hashlib
import json
import os
import time
import unicodedata
from pathlib import Path

from sarvamai import SarvamAI

ROOT = Path(__file__).resolve().parent
REPO_ROOT = ROOT.parents[1]
MIN_INTERVAL_S = 0.60  # 100 requests/minute
MAX_RETRIES = 6


def load_dotenv(path: Path) -> None:
    if not path.is_file():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        os.environ.setdefault(k.strip(), v.strip().strip('"').strip("'"))


def tts_text_for_row(row: dict, spec: dict | None = None) -> str:
    cid = row["clip_id"]
    raw_txt = row["text"]
    if spec:
        overrides = spec.get("tts_overrides") or {}
        if cid in overrides:
            raw_txt = overrides[cid]
        else:
            for src, dst in (spec.get("tts_replacements") or {}).items():
                raw_txt = raw_txt.replace(src, dst)
    txt = unicodedata.normalize("NFC", raw_txt.strip())
    if row["intonation"] == "continuing" and not txt.endswith((",", "।", ".", "!", "?")):
        return txt + ","
    return txt


def cache_key(text: str, lang: str, model: str, speaker: str, pace: float, temp: float, sr: int) -> str:
    payload = json.dumps(
        {
            "text": text,
            "language_code": lang,
            "model": model,
            "speaker": speaker,
            "pace": pace,
            "temperature": temp,
            "speech_sample_rate": sr,
            "output_audio_codec": "wav",
        },
        ensure_ascii=False,
        sort_keys=True,
    )
    return hashlib.sha256(payload.encode("utf-8")).hexdigest()[:20]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--lang", default="mr")
    ap.add_argument("--manifest", default=None)
    ap.add_argument("--pace", type=float, default=1.0)
    ap.add_argument("--temp", type=float, default=0.25)
    ap.add_argument("--max-spend", type=float, default=120.0, help="Max INR ex-GST spend")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    load_dotenv(REPO_ROOT / ".env")
    spec = json.loads((ROOT / "grammar" / f"{args.lang}.json").read_text(encoding="utf-8"))
    lang_code = spec["language_code"]
    model = spec["model"]
    speaker = spec["speaker"]
    sr = spec["sample_rate"]
    rate = spec["pricing_inr_per_10k_chars_ex_gst"][model]

    manifest_path = Path(args.manifest) if args.manifest else (ROOT / "manifests" / f"{args.lang}_tier2_single.csv")
    with manifest_path.open(encoding="utf-8", newline="") as f:
        rows = list(csv.DictReader(f))

    cache_dir = ROOT / "cache" / f"{args.lang}_{speaker}"
    pilot_cache = ROOT / "cache" / "pilot_wav"
    cache_dir.mkdir(parents=True, exist_ok=True)
    log_path = cache_dir / "generation_log.jsonl"

    plan = []
    cached_count = 0
    to_bill_chars = 0
    for r in rows:
        txt = tts_text_for_row(r, spec)
        ck = cache_key(txt, lang_code, model, speaker, args.pace, args.temp, sr)
        out_p = cache_dir / f"{r['clip_id']}_{ck}.wav"
        # Reuse exact matching pilot WAV if present
        alt_key16 = hashlib.sha256(
            json.dumps(
                {
                    "text": txt,
                    "language_code": lang_code,
                    "model": model,
                    "speaker": speaker,
                    "pace": args.pace,
                    "temperature": args.temp,
                    "speech_sample_rate": sr,
                    "output_audio_codec": "wav",
                },
                ensure_ascii=False,
                sort_keys=True,
            ).encode("utf-8")
        ).hexdigest()[:16]
        pilot_p = pilot_cache / f"{speaker}_{alt_key16}.wav"
        exists = out_p.is_file() and out_p.stat().st_size > 100
        if not exists and pilot_p.is_file() and pilot_p.stat().st_size > 100:
            out_p.write_bytes(pilot_p.read_bytes())
            exists = True
        if exists:
            cached_count += 1
        else:
            to_bill_chars += len(txt)
        plan.append((r, txt, ck, out_p, exists))

    est_ex = to_bill_chars * rate / 10000.0
    est_inc = est_ex * (1.0 + spec["gst_rate"])
    print(
        f"Manifest={manifest_path.name} total={len(rows)} cached={cached_count} "
        f"to_generate={len(rows) - cached_count} chars_to_bill={to_bill_chars} "
        f"est_cost=INR {est_ex:.2f} ex-GST / INR {est_inc:.2f} incl. 18% GST"
    )
    if est_ex > args.max_spend:
        raise SystemExit(f"ABORT: estimated spend INR {est_ex:.2f} exceeds --max-spend INR {args.max_spend:.2f}")
    if args.dry_run:
        return

    api_key = os.environ.get("SARVAM_API_KEY")
    if not api_key:
        raise SystemExit("SARVAM_API_KEY is not set")
    client = SarvamAI(api_subscription_key=api_key)

    index_map: dict[str, str] = {}
    t_start = time.monotonic()
    last_req_at = 0.0
    done_new = 0
    failed = 0

    with log_path.open("a", encoding="utf-8") as log_f:
        for i, (r, txt, ck, out_p, exists) in enumerate(plan, start=1):
            cid = r["clip_id"]
            index_map[cid] = out_p.name
            if exists:
                continue

            wait_s = MIN_INTERVAL_S - (time.monotonic() - last_req_at)
            if wait_s > 0:
                time.sleep(wait_s)

            ok = False
            for attempt in range(1, MAX_RETRIES + 1):
                t0 = time.perf_counter()
                last_req_at = time.monotonic()
                try:
                    resp = client.text_to_speech.convert(
                        text=txt,
                        language_code=lang_code,
                        model=model,
                        speaker=speaker,
                        pace=args.pace,
                        temperature=args.temp,
                        speech_sample_rate=sr,
                        output_audio_codec="wav",
                    )
                    audio = base64.b64decode(resp.audios[0])
                    if len(audio) < 200:
                        raise RuntimeError(f"Suspiciously short audio: {len(audio)} bytes")
                    tmp_p = out_p.with_suffix(".part")
                    tmp_p.write_bytes(audio)
                    tmp_p.replace(out_p)
                    dt_ms = (time.perf_counter() - t0) * 1000.0
                    log_f.write(json.dumps({
                        "clip_id": cid, "chars": len(txt), "bytes": len(audio),
                        "ms": round(dt_ms), "request_id": resp.request_id, "status": 200,
                    }) + "\n")
                    done_new += 1
                    ok = True
                    break
                except Exception as exc:
                    status = getattr(exc, "status_code", None)
                    log_f.write(json.dumps({
                        "clip_id": cid, "attempt": attempt, "status": status,
                        "err": type(exc).__name__,
                    }) + "\n")
                    log_f.flush()
                    if status == 402:
                        raise SystemExit("ABORT HTTP 402: insufficient Sarvam credits!")
                    if status == 403:
                        raise SystemExit("ABORT HTTP 403: invalid Sarvam API key!")
                    if attempt == MAX_RETRIES:
                        failed += 1
                        print(f"FAIL {cid} after {MAX_RETRIES} attempts: {type(exc).__name__} status={status}", flush=True)
                        break
                    backoff = min(30.0, (2.0 ** attempt))
                    if status == 429:
                        headers = getattr(exc, "headers", None) or {}
                        ra = headers.get("retry-after") or headers.get("Retry-After")
                        if ra:
                            try:
                                backoff = max(backoff, float(ra))
                            except ValueError:
                                pass
                    time.sleep(backoff)

            if done_new % 100 == 0 or i == len(plan):
                elapsed = time.monotonic() - t_start
                rate_rpm = done_new / max(elapsed / 60.0, 1e-6)
                rem = len(rows) - cached_count - done_new - failed
                eta_min = rem / max(rate_rpm, 1.0)
                print(
                    f"[{i}/{len(rows)}] new={done_new} cached={cached_count} fail={failed} "
                    f"rpm={rate_rpm:.1f} elapsed={elapsed/60:.1f}m eta={eta_min:.1f}m",
                    flush=True,
                )

    (cache_dir / "index_map.json").write_text(json.dumps(index_map, indent=2, ensure_ascii=False), encoding="utf-8")
    if failed > 0:
        raise SystemExit(f"Finished with {failed} failed clip(s). Re-run to resume.")
    print(f"COMPLETE: {len(rows)}/{len(rows)} clips ready in {cache_dir}")


if __name__ == "__main__":
    main()
