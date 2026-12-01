from __future__ import annotations

import hmac
import json
import logging
import threading
import time
from contextlib import asynccontextmanager
from datetime import datetime, timezone

from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, UploadFile
from fastapi.responses import Response
from pydantic import BaseModel, Field

from .audio import AudioError, chunk_text, reference_duration, to_wav
from .config import Settings
from .engine import CloningUnavailable, Engine

log = logging.getLogger("echo_voice")

MAX_SPEAK_CHARS = 5000
MAX_UPLOAD_BYTES = 25 * 1024 * 1024


class VoiceService:
    """Owns the model lifecycle and serializes access (batch size 1 on CPU)."""

    def __init__(self, engine: Engine, settings: Settings) -> None:
        self.engine = engine
        self.settings = settings
        self.model_status = "loading"  # loading | ready | error
        self.model_error: str | None = None
        self.voice_loaded = False
        self._lock = threading.Lock()

    def start(self, background: bool = True) -> None:
        if background:
            threading.Thread(target=self._load, name="model-load", daemon=True).start()
        else:
            self._load()

    def _load(self) -> None:
        started = time.monotonic()
        try:
            with self._lock:
                self.engine.load()
                if self.settings.voice_state_path.exists():
                    self.engine.load_voice(self.settings.voice_state_path)
                    self.voice_loaded = True
            self.model_status = "ready"
            log.info("Model ready in %.1fs (voice enrolled: %s)", time.monotonic() - started, self.voice_loaded)
        except Exception as e:  # noqa: BLE001 - surfaced via /status
            self.model_status = "error"
            self.model_error = f"{type(e).__name__}: {e}"
            log.exception("Model failed to load")

    def require_ready(self) -> None:
        if self.model_status == "loading":
            raise HTTPException(503, "Voice model is still loading; try again in a minute.")
        if self.model_status == "error":
            raise HTTPException(503, f"Voice model failed to load: {self.model_error}")

    def voice_meta(self) -> dict | None:
        path = self.settings.voice_meta_path
        if not self.voice_loaded or not path.exists():
            return None
        return json.loads(path.read_text())

    def enroll(self, data: bytes, name: str) -> dict:
        seconds = reference_duration(data)
        self.require_ready()
        s = self.settings
        tmp = s.reference_path.with_suffix(".upload.wav")
        tmp.write_bytes(data)
        try:
            with self._lock:
                self.engine.enroll(tmp, s.voice_state_path)
                tmp.replace(s.reference_path)
                self.voice_loaded = True
        finally:
            tmp.unlink(missing_ok=True)
        meta = {
            "name": name,
            "referenceSeconds": round(seconds, 1),
            "createdAt": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        }
        s.voice_meta_path.write_text(json.dumps(meta))
        return meta

    def forget(self) -> None:
        with self._lock:
            self.engine.forget_voice()
            self.voice_loaded = False
            for p in (self.settings.voice_state_path, self.settings.reference_path, self.settings.voice_meta_path):
                p.unlink(missing_ok=True)

    def speak(self, text: str) -> bytes:
        self.require_ready()
        if not self.voice_loaded:
            raise HTTPException(409, "No voice enrolled yet: record one in Echo first.")
        chunks = chunk_text(text)
        if not chunks:
            raise HTTPException(400, "Nothing to say.")
        started = time.monotonic()
        with self._lock:
            pieces = [self.engine.synthesize(chunk) for chunk in chunks]
            rate = self.engine.sample_rate
        wav = to_wav(rate, pieces)
        audio_seconds = sum(len(p.reshape(-1)) for p in pieces) / rate
        elapsed = time.monotonic() - started
        log.info("Spoke %d chars in %.1fs (%.1fs audio, RTF %.2fx)", len(text), elapsed, audio_seconds,
                 audio_seconds / elapsed if elapsed else 0)
        return wav


class SpeakRequest(BaseModel):
    text: str = Field(min_length=1, max_length=MAX_SPEAK_CHARS)


def create_app(engine: Engine, settings: Settings, load_in_background: bool = True) -> FastAPI:
    service = VoiceService(engine, settings)

    @asynccontextmanager
    async def lifespan(_: FastAPI):
        service.start(background=load_in_background)
        yield

    app = FastAPI(title="Echo voice server", docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)
    app.state.service = service

    def authorize(authorization: str | None = Header(default=None)) -> None:
        expected = f"Bearer {settings.token}"
        if not authorization or not hmac.compare_digest(authorization.encode(), expected.encode()):
            raise HTTPException(401, "Missing or wrong token.")

    @app.get("/health")
    def health() -> dict:
        # Unauthenticated liveness only; reveals nothing about the voice.
        return {"status": "ok"}

    @app.get("/status", dependencies=[Depends(authorize)])
    def status() -> dict:
        return {"model": service.model_status, "modelError": service.model_error, "voice": service.voice_meta()}

    @app.put("/voice", dependencies=[Depends(authorize)])
    async def enroll(
        audio: UploadFile = File(...),
        consent: str = Form(...),
        name: str = Form("My voice"),
    ) -> dict:
        if consent != "true":
            raise HTTPException(400, "Confirm this is your own voice (consent=true).")
        data = await audio.read(MAX_UPLOAD_BYTES + 1)
        if len(data) > MAX_UPLOAD_BYTES:
            raise HTTPException(413, "Recording too large.")
        try:
            return {"voice": service.enroll(data, name.strip()[:100] or "My voice")}
        except AudioError as e:
            raise HTTPException(400, str(e)) from e
        except CloningUnavailable as e:
            raise HTTPException(503, str(e)) from e

    @app.delete("/voice", dependencies=[Depends(authorize)], status_code=204)
    def forget() -> Response:
        service.forget()
        return Response(status_code=204)

    @app.post("/speak", dependencies=[Depends(authorize)])
    def speak(body: SpeakRequest) -> Response:
        return Response(content=service.speak(body.text), media_type="audio/wav")

    return app
