from __future__ import annotations

import io
import re
import wave

import numpy as np

MIN_REFERENCE_SECONDS = 5.0
MAX_REFERENCE_SECONDS = 120.0
MAX_CHUNK_CHARS = 400
GAP_SECONDS = 0.15


class AudioError(ValueError):
    pass


def reference_duration(data: bytes) -> float:
    """Duration of an uploaded reference recording; only PCM WAV is accepted."""
    try:
        with wave.open(io.BytesIO(data), "rb") as w:
            frames, rate = w.getnframes(), w.getframerate()
    except (wave.Error, EOFError) as e:
        raise AudioError(f"Not a PCM WAV file ({e}).") from e
    if rate <= 0:
        raise AudioError("WAV file has no sample rate.")
    seconds = frames / rate
    if seconds < MIN_REFERENCE_SECONDS:
        raise AudioError(f"Recording is {seconds:.1f}s; at least {MIN_REFERENCE_SECONDS:.0f}s is needed.")
    if seconds > MAX_REFERENCE_SECONDS:
        raise AudioError(f"Recording is {seconds:.0f}s; keep it under {MAX_REFERENCE_SECONDS:.0f}s.")
    return seconds


_SENTENCE_END = re.compile(r"(?<=[.!?…])\s+|\n+")


def chunk_text(text: str, limit: int = MAX_CHUNK_CHARS) -> list[str]:
    """Split into sentence-aligned chunks so long inputs are synthesized piece by piece."""
    chunks: list[str] = []
    current = ""
    for sentence in (s.strip() for s in _SENTENCE_END.split(text)):
        if not sentence:
            continue
        while len(sentence) > limit:  # a single overlong "sentence": cut at a space
            cut = sentence.rfind(" ", 0, limit)
            cut = cut if cut > 0 else limit
            if current:
                chunks.append(current)
                current = ""
            chunks.append(sentence[:cut].strip())
            sentence = sentence[cut:].strip()
        if current and len(current) + 1 + len(sentence) > limit:
            chunks.append(current)
            current = sentence
        else:
            current = f"{current} {sentence}".strip()
    if current:
        chunks.append(current)
    return chunks


def to_wav(sample_rate: int, pieces: list[np.ndarray]) -> bytes:
    """Concatenate mono float (-1..1) or int16 pieces with short gaps into 16-bit PCM WAV."""
    gap = np.zeros(int(sample_rate * GAP_SECONDS), dtype=np.float32)
    parts: list[np.ndarray] = []
    for i, piece in enumerate(pieces):
        arr = np.asarray(piece).reshape(-1)
        if arr.dtype == np.int16:
            arr = arr.astype(np.float32) / 32768.0
        parts.append(arr.astype(np.float32))
        if i < len(pieces) - 1:
            parts.append(gap)
    samples = np.concatenate(parts) if parts else np.zeros(0, dtype=np.float32)
    pcm = (np.clip(samples, -1.0, 1.0) * 32767.0).astype("<i2")
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(sample_rate)
        w.writeframes(pcm.tobytes())
    return buf.getvalue()
