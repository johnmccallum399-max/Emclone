from __future__ import annotations

import logging
from pathlib import Path
from typing import Any, Protocol

import numpy as np

log = logging.getLogger("echo_voice")


class CloningUnavailable(RuntimeError):
    """The model loaded, but its voice-cloning weights are not available to this machine."""


HF_GATE_HELP = (
    "Voice cloning needs Kyutai's gated Pocket TTS weights. On the PC: accept the terms at "
    "https://huggingface.co/kyutai/pocket-tts with your Hugging Face account, then run "
    "`~/.local/share/echo-voice/venv/bin/hf auth login` and restart the server "
    "(systemctl --user restart echo-voice)."
)


class Engine(Protocol):
    """What the server needs from a voice model. Tests use a fake; production uses Pocket TTS."""

    @property
    def sample_rate(self) -> int: ...

    def load(self) -> None:
        """Load model weights (slow; called once, off the request path)."""

    def enroll(self, reference_wav: Path, state_out: Path) -> None:
        """Build the voice from a reference recording and persist it to state_out."""

    def load_voice(self, state_path: Path) -> None:
        """Load a previously persisted voice (fast)."""

    def forget_voice(self) -> None: ...

    def synthesize(self, text: str) -> np.ndarray:
        """Speak one chunk in the loaded voice; mono samples at sample_rate."""


class PocketTTSEngine:
    """Kyutai Pocket TTS on CPU, using only the Python API shown in its README."""

    def __init__(self, quantize: bool = False) -> None:
        self._quantize = quantize
        self._model: Any = None
        self._voice: Any = None

    @property
    def sample_rate(self) -> int:
        return int(self._model.sample_rate)

    def load(self) -> None:
        from pocket_tts import TTSModel  # heavy import, deferred

        if self._quantize:
            try:
                self._model = TTSModel.load_model(quantize=True)
                log.info("Pocket TTS loaded with int8 quantization")
                return
            except TypeError:
                log.warning("This pocket-tts version has no quantize option; loading unquantized")
        self._model = TTSModel.load_model()
        log.info("Pocket TTS loaded")

    def enroll(self, reference_wav: Path, state_out: Path) -> None:
        from pocket_tts import export_model_state

        try:
            state = self._model.get_state_for_audio_prompt(str(reference_wav))
        except ValueError as e:
            # pocket-tts raises ValueError when the gated cloning weights couldn't be downloaded.
            if "voice cloning" in str(e).lower():
                raise CloningUnavailable(HF_GATE_HELP) from e
            raise
        export_model_state(state, str(state_out))
        self._voice = state

    def load_voice(self, state_path: Path) -> None:
        self._voice = self._model.get_state_for_audio_prompt(str(state_path))

    def forget_voice(self) -> None:
        self._voice = None

    def synthesize(self, text: str) -> np.ndarray:
        if self._voice is None:
            raise RuntimeError("No voice enrolled")
        audio = self._model.generate_audio(self._voice, text)
        return audio.detach().cpu().numpy()
