"""Minimal first-call smoke test for Sarvam AI Bulbul v4-flash (Marathi TTS).

Reads SARVAM_API_KEY from environment or repo-root .env (never prints it).
"""

import base64
import os
import time
from pathlib import Path

from sarvamai import SarvamAI

REPO_ROOT = Path(__file__).resolve().parents[2]
ENV_PATH = REPO_ROOT / ".env"
OUT_PATH = Path(__file__).resolve().parent / "out" / "first_call_mr.mp3"


def load_dotenv(path: Path) -> None:
    if not path.is_file():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        os.environ.setdefault(key.strip(), value.strip().strip('"').strip("'"))


def main() -> None:
    load_dotenv(ENV_PATH)
    api_key = os.environ.get("SARVAM_API_KEY")
    if not api_key:
        raise SystemExit("SARVAM_API_KEY is not set in environment or .env")

    client = SarvamAI(api_subscription_key=api_key)

    text = "पाचशे रुपये फोन पे वर प्राप्त झाले."
    t0 = time.perf_counter()
    response = client.text_to_speech.convert(
        text=text,
        language_code="mr-IN",
        model="bulbul:v4-flash",
        speaker="ishita_mr_conversational",
        pace=1.0,
        speech_sample_rate=24000,
        output_audio_codec="mp3",
    )
    elapsed_ms = (time.perf_counter() - t0) * 1000.0

    audio_bytes = base64.b64decode(response.audios[0])
    OUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    OUT_PATH.write_bytes(audio_bytes)

    print(f"OK request_id={response.request_id}")
    print(f"model=bulbul:v4-flash speaker=ishita_mr_conversational language_code=mr-IN")
    print(f"text_chars={len(text)} elapsed_ms={elapsed_ms:.0f} bytes={len(audio_bytes)}")
    print(f"saved={OUT_PATH}")


if __name__ == "__main__":
    main()
