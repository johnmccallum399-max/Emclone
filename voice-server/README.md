# Echo voice server

Speaks text in **your own cloned voice**, generated on **your own PC**.
It uses [Pocket TTS](https://pypi.org/project/pocket-tts/), Kyutai's
100M-parameter model built for CPUs, so it needs no GPU and no cloud voice
service. The [Echo](../android/echo) app on your phone talks to this server.

Why this model: see `docs/prior-art/voice-clone.md`.

## Install (Zorin OS / Ubuntu)

```bash
git clone https://github.com/johnmccallum399-max/Emclone.git
cd Emclone/voice-server
./install.sh
```

The script:

- creates a virtualenv;
- installs the **CPU-only** build of PyTorch, about 200 MB rather than about
  3 GB of CUDA wheels;
- generates an access token;
- starts the server as a systemd user service on port 8765.

At the end it prints the URL and token to enter in Echo. The first start
downloads the model weights from Hugging Face.

**One-time Hugging Face step (required for cloning).** Kyutai gates the
voice-cloning weights:

1. Make a free account at <https://huggingface.co>.
2. Open <https://huggingface.co/kyutai/pocket-tts>, **read the terms** and
   accept them if you agree.
3. Create a *read* token at <https://huggingface.co/settings/tokens>.
4. `install.sh` then runs `hf auth login` for you.

Without this, the server still runs, but enrolling a voice returns a 503 that
says exactly this.

To reach the PC from your phone anywhere, install
[Tailscale](https://tailscale.com) on both devices and sign in to the same
account. Echo then uses the PC's Tailscale address, `100.x.y.z`. Every
endpoint except `/health` needs the token.

```bash
journalctl --user -u echo-voice -f         # logs, incl. load time and real-time factor
systemctl --user restart echo-voice        # restart
sudo loginctl enable-linger "$USER"        # keep running while logged out
```

## API (all JSON/WAV; `Authorization: Bearer <token>`)

| Method | Path | What it does |
| --- | --- | --- |
| GET | `/health` | Liveness check. Needs no token and reveals nothing about the voice. |
| GET | `/status` | `{model: loading\|ready\|error, modelError, voice: {name, referenceSeconds, createdAt} \| null}` |
| PUT | `/voice` | Multipart upload. `audio` is a 16-bit PCM WAV of 5–120 s of you speaking. `consent=true` confirms it's your own voice. `name` is optional. |
| DELETE | `/voice` | Forgets the voice: deletes the reference recording and the voice embedding. |
| POST | `/speak` | `{text}` (max 5,000 characters). Returns `audio/wav`. Long text is spoken sentence by sentence. |

## Limits and honesty

- **Speed on your Ryzen 5 5600U is not measured yet.** Kyutai report about
  2.3–2.5× real time on a 4-vCPU cloud VM. CI prints the real-time factor for
  its runner. Your PC logs it on every `/speak`.
- Setting `ECHO_QUANTIZE=1` enables int8 quantization, which is CPU-only per
  the Pocket TTS README. It's off until measured.
- Pocket TTS's terms prohibit cloning anyone's voice without their explicit
  consent, and presenting generated audio as a genuine recording. Echo clones
  only you.
