# Prior art: self-hosted voice clone

Researched 2026-12-01. **What was verified, and how:**

- Package versions, last release dates and code licenses come from PyPI's JSON
  API.
- Claims marked **(README)** were read from each project's README, as
  published on PyPI.
- huggingface.co is not reachable from the build environment, so no model card
  (where weight licenses usually live) was read.
- Rows marked *unverified* are from memory. Confirm them before relying on
  them.

## The ask

A standalone voice clone of the owner's own voice that can do two things:

1. **Talk as me:** a conversational mode that replies in my voice.
2. **Read text in my voice:** read aloud, and export the audio.

"We make our own clone" rules out a hosted cloning vendor. The voice model
runs on infrastructure we control, from open weights. This sits alongside the
ElevenLabs clone merged in #19, which stays as an option.

## Open source (self-hosted models)

| Candidate | What it covers | Gap for us | License | Maintenance |
| --- | --- | --- | --- | --- |
| **Chatterbox** (`chatterbox-tts`, Resemble AI) | Zero-shot cloning from a short reference clip. Turbo is 350M parameters, English only, with "less compute and VRAM". Multilingual is 500M parameters, 23+ languages **(README)**. | Needs a PyTorch host. A GPU is strongly preferred; CPU speed is unmeasured. | Code: MIT (PyPI). Weights: *unverified* (believed MIT). | Last release 2026-03-26 |
| **F5-TTS** (`f5-tts`) | Zero-shot cloning from reference audio plus its transcript. Docker image and Gradio UI included; NVIDIA, AMD and Intel GPUs **(README)**. | GPU required in practice. | "Our code is released under MIT License. The pre-trained models are licensed under the CC-BY-NC license" **(README)**. Non-commercial is fine for personal use. | Active: v1.2.0, 2026-11-26 |
| **XTTS-v2** via `coqui-tts` (idiap fork) | 17 languages, streaming under 200 ms **(README)**, zero-shot cloning. | GPU for real-time. Original Coqui (`TTS`, last release 2023-12) is abandoned; only the idiap fork is maintained. | Code: MPL-2.0. Weights: Coqui Public Model License, non-commercial *unverified*. | Fork active: 0.28.0, 2026-10-19 |
| **Piper** (`piper-tts`, OHF-Voice) | Fast, small on-device TTS that runs offline on a phone. | **No zero-shot cloning.** You fine-tune a voice on your recordings, which takes GPU hours once, and quality is below the models above. | GPL-3.0-or-later | Active: 1.8.0, 2026-09-04. The old `rhasspy/piper` repo was superseded. |
| **Pocket TTS** (`pocket-tts`, Kyutai) | "Designed to run efficiently on CPUs", "Small model size, 100M parameters", "~6x real-time on a CPU of MacBook Air M4", "Uses only 2 CPU cores", "Voice cloning", English plus fr/de/pt/it/es/nl **(README)**. Also smaller English variants: 18M, 7M and 2M parameters. Training code released in August 2026. | Phone speed is unmeasured; the README benchmark is a laptop. Smaller variants trade quality for speed. | Package: no license field on PyPI. The README defers voice licenses to the Hugging Face page. Weights: *unverified* (Hugging Face blocked). | Active: 4.0.1, 2026-10-21 |
| **sherpa-onnx** (k2-fsa) | On-device speech engine for Android, iOS and desktop, with Kotlin and Java APIs. Its README lists "Voice cloning with Pocket TTS (English)" and "Voice cloning with ZipVoice (Chinese+English)", plus Piper, Kokoro and Matcha voices. | Not on Maven Central. Android ships as an AAR in its GitHub releases, which are unreachable from this build environment but reachable from CI and the phone. Whether the *Android* Kotlin API exposes Pocket TTS cloning: *unverified*. | Apache-2.0 (PyPI) | Active: 2.0.3, 2026-11-22 |
| **ZipVoice** (`zipvoice`, k2-fsa) | "zero-shot TTS", "only 123M parameters", "state-of-the-art performance in speaker similarity" **(README)**. CPU deployment goes through sherpa-onnx. | Chinese and English only. Flow matching runs several steps, so phone speed is unknown. | Apache-2.0 (PyPI) | 0.1.0, 2026-01-16 |
| Kokoro, StyleTTS2, CosyVoice, Orpheus, Fish Speech | TTS models | Kokoro has no cloning. The rest are stale on PyPI (2024–mid-2025), or their cloning terms are unchecked. | Mixed | Not shortlisted |

## Purchase (one-time license)

None found that ship a self-hostable cloning model under a one-time license.
Not searched exhaustively.

## Subscription

| Candidate | Notes |
| --- | --- |
| ElevenLabs Instant Voice Cloning | Already integrated (#19). Ruled out here by "make our own". |
| Rented GPU (RunPod, Modal, Replicate and similar) | Not a cloning product. A place to run the open model above if there is no home GPU. Pay per second; prices *unverified*. |

## Decision (revised 2026-12-01 after the owner's answers)

**Owner's constraints:**
- The voice runs on **their PC only**: a Ryzen 5 5600U with Radeon Vega 7
  integrated graphics, 8 GB RAM, Zorin OS 18.1. Plan for CPU and don't assume
  ROCm.
- The "talk as me" brain is the existing backend.
- The clone is a **separate app**.

**Adopt Pocket TTS (Python package, CPU-only install)** as the model. **Build**
a thin token-protected HTTP server around its documented Python API, plus a
separate Android app (Echo).

Why Pocket TTS:
- It is the only shortlisted cloning model designed for CPU:
  - "Uses only 2 CPU cores", 100M parameters **(README)**
  - CPU-only PyTorch install is "roughly 3 GB instead of 200 MB" **(README)**,
    which matters at 8 GB of RAM
  - int8 `quantize=True` on CPU **(README)**
- F5-TTS and Chatterbox are GPU-class models, impractical on this CPU and RAM.
- sherpa-onnx/on-phone is no longer needed, because the owner chose PC-only.

Why not Pocket TTS's own `serve` command:
- Its HTTP API is only documented on a site unreachable from the build
  environment, so we won't build an app against an unverified contract.
- Our server also adds what `serve` doesn't advertise: a bearer token (the PC
  is reachable over Tailscale), a persistent enrolled voice, sentence
  chunking, and a consent gate.

The voice server uses only the API calls the README shows: `load_model`,
`get_state_for_audio_prompt`, `export_model_state`, `generate_audio`,
`sample_rate`.

**Usage terms.** The model's "Prohibited use" section bans "voice
impersonation or cloning without explicit and lawful consent" and "presenting
generated content as genuine recordings of real people" **(README)**. Echo
clones only the owner's own voice, requires a consent confirmation at
enrolment, and labels exports as synthetic in their file names.

**Found by CI against the real library (2026-12-01):** Pocket TTS's
**voice-cloning weights are gated on Hugging Face.**
- The ungated base model loads and speaks with the built-in voices.
- `get_state_for_audio_prompt(<wav>)` raises "We could not download the
  weights for the model with voice cloning … go to
  https://huggingface.co/kyutai/pocket-tts and accept the terms, then make sure
  you're logged in locally with `uvx hf auth login`."
- Those terms have **not been read** for this doc, because huggingface.co is
  unreachable from the build environment. The owner must read and accept them
  personally before enrolling. `install.sh` walks through the login.

**Still to verify on the owner's PC:**
- Real-time factor on the 5600U. The README's ~2.3–2.5x RTF figure is for a
  4-vCPU cloud VM.
- Whether `quantize=True` helps.
- How much reference audio gives the best likeness. The README doesn't say;
  Echo asks for about 20–30 s.
