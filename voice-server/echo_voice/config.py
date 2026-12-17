from __future__ import annotations

import os
import secrets
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class Settings:
    data_dir: Path
    token: str
    host: str = "0.0.0.0"
    port: int = 8765
    #: int8 dynamic quantization; CPU only. Off by default until measured on the target PC.
    quantize: bool = False

    @property
    def reference_path(self) -> Path:
        return self.data_dir / "reference.wav"

    @property
    def voice_state_path(self) -> Path:
        return self.data_dir / "voice.safetensors"

    @property
    def voice_meta_path(self) -> Path:
        return self.data_dir / "voice.json"


def _read_token(data_dir: Path) -> str:
    """ECHO_TOKEN wins; otherwise a token file in the data dir (created by install.sh)."""
    env = os.environ.get("ECHO_TOKEN", "").strip()
    if env:
        return env
    token_file = data_dir / "token"
    if token_file.exists():
        token = token_file.read_text().strip()
        if token:
            return token
    raise SystemExit(
        f"No access token. Set ECHO_TOKEN or create {token_file} "
        "(install.sh does this). Refusing to serve the voice without one."
    )


def load_settings() -> Settings:
    data_dir = Path(
        os.environ.get("ECHO_DATA_DIR", Path.home() / ".local" / "share" / "echo-voice")
    ).expanduser()
    data_dir.mkdir(parents=True, exist_ok=True)
    token = _read_token(data_dir)
    if len(token) < 24:
        raise SystemExit("ECHO_TOKEN must be at least 24 characters.")
    return Settings(
        data_dir=data_dir,
        token=token,
        host=os.environ.get("ECHO_HOST", "0.0.0.0"),
        port=int(os.environ.get("ECHO_PORT", "8765")),
        quantize=os.environ.get("ECHO_QUANTIZE", "").lower() in {"1", "true", "yes"},
    )


def new_token() -> str:
    return secrets.token_urlsafe(32)
