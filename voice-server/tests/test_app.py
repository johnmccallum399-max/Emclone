from __future__ import annotations

import io
import wave
from pathlib import Path

import numpy as np
import pytest
from fastapi.testclient import TestClient

from echo_voice.app import create_app
from echo_voice.audio import chunk_text
from echo_voice.config import Settings

TOKEN = "t" * 32
AUTH = {"Authorization": f"Bearer {TOKEN}"}


from echo_voice.engine import CloningUnavailable


class FakeEngine:
    """Records calls; 'speaks' 0.1s of a constant tone per character-bucket."""

    sample_rate = 24000

    def __init__(self, fail_load: bool = False, cloning: bool = True) -> None:
        self.fail_load = fail_load
        self.cloning = cloning
        self.loaded = False
        self.voice: str | None = None
        self.spoken: list[str] = []

    def load(self) -> None:
        if self.fail_load:
            raise RuntimeError("no weights")
        self.loaded = True

    def enroll(self, reference_wav: Path, state_out: Path) -> None:
        assert reference_wav.exists()
        if not self.cloning:
            raise CloningUnavailable("accept the terms at huggingface.co/kyutai/pocket-tts")
        state_out.write_bytes(b"state:" + reference_wav.read_bytes()[:16])
        self.voice = "enrolled"

    def load_voice(self, state_path: Path) -> None:
        self.voice = state_path.read_bytes().decode(errors="ignore")[:6]

    def forget_voice(self) -> None:
        self.voice = None

    def synthesize(self, text: str) -> np.ndarray:
        assert self.voice is not None
        self.spoken.append(text)
        return np.full(2400, 0.25, dtype=np.float32)


def wav_bytes(seconds: float, rate: int = 24000) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(b"\x00\x00" * int(seconds * rate))
    return buf.getvalue()


def make(tmp_path: Path, engine: FakeEngine | None = None):
    engine = engine or FakeEngine()
    settings = Settings(data_dir=tmp_path, token=TOKEN)
    client = TestClient(create_app(engine, settings, load_in_background=False))
    client.__enter__()  # run startup (synchronous model load)
    return client, engine


def enroll(client: TestClient, seconds: float = 20, consent: str = "true"):
    return client.put(
        "/voice",
        headers=AUTH,
        files={"audio": ("me.wav", wav_bytes(seconds), "audio/wav")},
        data={"consent": consent, "name": "Me"},
    )


def test_health_is_open_but_everything_else_needs_the_token(tmp_path):
    client, _ = make(tmp_path)
    assert client.get("/health").json() == {"status": "ok"}
    assert client.get("/status").status_code == 401
    assert client.get("/status", headers={"Authorization": "Bearer wrong"}).status_code == 401
    assert client.post("/speak", json={"text": "hi"}).status_code == 401
    assert client.get("/status", headers=AUTH).json() == {"model": "ready", "modelError": None, "voice": None}


def test_speaking_before_enrolment_is_a_conflict(tmp_path):
    client, _ = make(tmp_path)
    assert client.post("/speak", headers=AUTH, json={"text": "hello"}).status_code == 409


def test_enrolment_requires_consent_and_a_usable_wav(tmp_path):
    client, engine = make(tmp_path)
    assert enroll(client, consent="false").status_code == 400
    assert enroll(client, seconds=2).status_code == 400  # too short
    bad = client.put("/voice", headers=AUTH, files={"audio": ("x.m4a", b"not a wav", "audio/mp4")},
                     data={"consent": "true"})
    assert bad.status_code == 400
    assert "PCM WAV" in bad.json()["detail"]
    assert engine.voice is None


def test_enrol_speak_restart_and_forget(tmp_path):
    client, engine = make(tmp_path)
    res = enroll(client)
    assert res.status_code == 200
    assert res.json()["voice"]["name"] == "Me"
    assert res.json()["voice"]["referenceSeconds"] == 20.0
    assert (tmp_path / "reference.wav").exists() and (tmp_path / "voice.safetensors").exists()

    spoken = client.post("/speak", headers=AUTH, json={"text": "First sentence. Second one!"})
    assert spoken.status_code == 200
    assert spoken.headers["content-type"] == "audio/wav"
    with wave.open(io.BytesIO(spoken.content)) as w:
        assert (w.getnchannels(), w.getsampwidth(), w.getframerate()) == (1, 2, 24000)
        assert w.getnframes() == 2400  # one short chunk, no gaps
    assert engine.spoken == ["First sentence. Second one!"]

    # A restarted server picks the persisted voice back up.
    client2, engine2 = make(tmp_path)
    assert engine2.voice == "state:"
    assert client2.get("/status", headers=AUTH).json()["voice"]["name"] == "Me"

    assert client2.delete("/voice", headers=AUTH).status_code == 204
    assert not (tmp_path / "voice.safetensors").exists() and not (tmp_path / "reference.wav").exists()
    assert client2.post("/speak", headers=AUTH, json={"text": "hi"}).status_code == 409


def test_long_text_is_spoken_in_chunks_with_gaps(tmp_path):
    client, engine = make(tmp_path)
    enroll(client)
    text = " ".join(f"Sentence number {i} is here." for i in range(60))
    res = client.post("/speak", headers=AUTH, json={"text": text})
    assert res.status_code == 200
    assert len(engine.spoken) > 1
    with wave.open(io.BytesIO(res.content)) as w:
        gaps = int(24000 * 0.15) * (len(engine.spoken) - 1)
        assert w.getnframes() == 2400 * len(engine.spoken) + gaps


def test_model_load_failure_is_reported_not_crashed(tmp_path):
    client, _ = make(tmp_path, FakeEngine(fail_load=True))
    status = client.get("/status", headers=AUTH).json()
    assert status["model"] == "error" and "no weights" in status["modelError"]
    assert client.post("/speak", headers=AUTH, json={"text": "hi"}).status_code == 503


def test_gated_cloning_weights_give_actionable_503_and_leave_no_voice(tmp_path):
    client, engine = make(tmp_path, FakeEngine(cloning=False))
    res = enroll(client)
    assert res.status_code == 503
    assert "huggingface.co/kyutai/pocket-tts" in res.json()["detail"]
    assert client.get("/status", headers=AUTH).json()["voice"] is None
    assert not (tmp_path / "reference.wav").exists() and not (tmp_path / "reference.upload.wav").exists()


def test_text_limits(tmp_path):
    client, _ = make(tmp_path)
    enroll(client)
    assert client.post("/speak", headers=AUTH, json={"text": ""}).status_code == 422
    assert client.post("/speak", headers=AUTH, json={"text": "x" * 5001}).status_code == 422


@pytest.mark.parametrize(
    "text,limit,expected",
    [
        ("One. Two. Three.", 400, ["One. Two. Three."]),
        ("One. Two. Three.", 9, ["One. Two.", "Three."]),
        ("Line one\nLine two", 400, ["Line one Line two"]),
        ("word " * 10, 12, ["word word", "word word", "word word", "word word", "word word"]),
        ("   ", 400, []),
    ],
)
def test_chunk_text(text, limit, expected):
    assert chunk_text(text, limit) == expected
