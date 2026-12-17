"""End-to-end smoke test against the REAL Pocket TTS model on CPU (run in CI).

Always: loads the model and synthesizes with a built-in voice (ungated).
Voice cloning uses Kyutai's *gated* weights (accept the terms at
huggingface.co/kyutai/pocket-tts, then log in). So:
  - with HF_TOKEN set (an account that accepted the terms): enrols a clone
    through the server exactly as Echo does, speaks through /speak, restarts;
  - without it: checks the server answers enrolment with the actionable 503
    instead of crashing, and reports the cloning test as SKIPPED.

    python smoke_real_model.py
"""
from __future__ import annotations

import io
import os
import tempfile
import time
import wave
from pathlib import Path

from fastapi.testclient import TestClient

from echo_voice.app import create_app
from echo_voice.audio import to_wav
from echo_voice.config import Settings
from echo_voice.engine import PocketTTSEngine

TOKEN = "smoke-test-token-" + "x" * 16
AUTH = {"Authorization": f"Bearer {TOKEN}"}
REFERENCE_TEXT = (
    "Good morning. Here is where things stand: two meetings today, one at ten and one after lunch. "
    "The rest of the afternoon is clear, so if anything urgent comes up, we can handle it then. "
    "Take a jacket, because light rain is expected this evening."
)


def main() -> None:
    from pocket_tts import TTSModel

    with tempfile.TemporaryDirectory() as tmp:
        data_dir = Path(tmp)

        started = time.monotonic()
        model = TTSModel.load_model()
        print(f"model load: {time.monotonic() - started:.1f}s, sample rate {model.sample_rate}")
        builtin = model.get_state_for_audio_prompt("alba")
        ref_audio = model.generate_audio(builtin, REFERENCE_TEXT).detach().cpu().numpy()
        reference = to_wav(int(model.sample_rate), [ref_audio])
        with wave.open(io.BytesIO(reference)) as w:
            ref_seconds = w.getnframes() / w.getframerate()
        print(f"reference clip: {ref_seconds:.1f}s")
        del model, builtin

        app = create_app(PocketTTSEngine(), Settings(data_dir=data_dir, token=TOKEN), load_in_background=False)
        with TestClient(app) as client:
            status = client.get("/status", headers=AUTH).json()
            assert status["model"] == "ready", status

            res = client.put("/voice", headers=AUTH, files={"audio": ("ref.wav", reference, "audio/wav")},
                             data={"consent": "true", "name": "smoke"})
            if not os.environ.get("HF_TOKEN"):
                assert res.status_code == 503, res.text
                assert "huggingface.co/kyutai/pocket-tts" in res.json()["detail"], res.text
                print("gated-weights path: server returned the actionable 503 as expected")
                print("SKIPPED: voice cloning (no HF_TOKEN secret with accepted Pocket TTS terms)")
                return
            assert res.status_code == 200, res.text
            assert (data_dir / "voice.safetensors").exists()

            text = "This is Echo, speaking in an enrolled voice. Testing one, two, three."
            started = time.monotonic()
            res = client.post("/speak", headers=AUTH, json={"text": text})
            elapsed = time.monotonic() - started
            assert res.status_code == 200, res.text
            with wave.open(io.BytesIO(res.content)) as w:
                seconds = w.getnframes() / w.getframerate()
            assert seconds > 1.0, f"suspiciously short output: {seconds:.2f}s"
            print(f"speak: {seconds:.1f}s of audio in {elapsed:.1f}s (RTF {seconds / elapsed:.2f}x)")

        # A fresh server must pick the persisted voice up without re-enrolling.
        app2 = create_app(PocketTTSEngine(), Settings(data_dir=data_dir, token=TOKEN), load_in_background=False)
        with TestClient(app2) as client:
            res = client.post("/speak", headers=AUTH, json={"text": "Still here after a restart."})
            assert res.status_code == 200, res.text
        print("smoke test passed")


if __name__ == "__main__":
    main()
