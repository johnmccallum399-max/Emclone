#!/usr/bin/env bash
# Installs the Echo voice server as a systemd *user* service (no root needed
# for the service itself). Re-run it any time to upgrade; your enrolled voice
# and token are kept.
#
#   cd Emclone/voice-server && ./install.sh
set -euo pipefail

SRC_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DATA_DIR="${ECHO_DATA_DIR:-$HOME/.local/share/echo-voice}"
VENV="$DATA_DIR/venv"
PORT="${ECHO_PORT:-8765}"
UNIT_DIR="$HOME/.config/systemd/user"

say() { printf '\033[1m==> %s\033[0m\n' "$*"; }

command -v python3 >/dev/null || { echo "python3 not found. Install it: sudo apt install python3 python3-venv"; exit 1; }
python3 - <<'PY' || { echo "Python 3.10-3.14 is required."; exit 1; }
import sys; sys.exit(0 if (3, 10) <= sys.version_info[:2] < (3, 15) else 1)
PY
python3 -c 'import ensurepip' 2>/dev/null || { echo "python3-venv is missing. Install it: sudo apt install python3-venv"; exit 1; }

mkdir -p "$DATA_DIR"
chmod 700 "$DATA_DIR"

say "Creating virtualenv in $VENV"
[ -x "$VENV/bin/python" ] || python3 -m venv "$VENV"
"$VENV/bin/pip" install --quiet --upgrade pip

# CPU-only PyTorch: without this index pip pulls ~3 GB of CUDA wheels that a
# Radeon/CPU machine can't use (per the Pocket TTS README).
say "Installing the server and Pocket TTS (CPU build of PyTorch; a few hundred MB)"
"$VENV/bin/pip" install --quiet --upgrade \
  --extra-index-url https://download.pytorch.org/whl/cpu \
  "$SRC_DIR[model]"

# Voice cloning uses Kyutai's gated weights: the Hugging Face account must have
# accepted the terms at https://huggingface.co/kyutai/pocket-tts, and this PC
# must be logged in. The token is cached in ~/.cache/huggingface, which the
# user service reads.
if [ -z "${HF_TOKEN:-}" ] && ! "$VENV/bin/hf" auth whoami >/dev/null 2>&1; then
  say "Hugging Face login (needed once for voice cloning)"
  echo "1. Sign in at https://huggingface.co and open https://huggingface.co/kyutai/pocket-tts"
  echo "   Read Kyutai's terms there and accept them if you agree."
  echo "2. Create a READ token at https://huggingface.co/settings/tokens"
  if [ -t 0 ]; then
    "$VENV/bin/hf" auth login || echo "Login skipped; run it later: $VENV/bin/hf auth login"
  else
    echo "Then run:  $VENV/bin/hf auth login"
  fi
fi

if [ ! -s "$DATA_DIR/token" ]; then
  say "Generating an access token"
  ( umask 077; "$VENV/bin/echo-voice-server" --new-token > "$DATA_DIR/token" )
fi

say "Installing the systemd user service"
mkdir -p "$UNIT_DIR"
cat > "$UNIT_DIR/echo-voice.service" <<UNIT
[Unit]
Description=Echo voice server (owner's cloned voice, Pocket TTS on CPU)
After=network-online.target

[Service]
Environment=ECHO_DATA_DIR=$DATA_DIR
Environment=ECHO_PORT=$PORT
ExecStart=$VENV/bin/echo-voice-server
Restart=on-failure
RestartSec=5
# Leave headroom on an 8 GB machine.
MemoryMax=3G
Nice=5

[Install]
WantedBy=default.target
UNIT

systemctl --user daemon-reload
systemctl --user enable --now echo-voice.service
systemctl --user restart echo-voice.service

# Without lingering, user services stop when you log out.
if ! loginctl show-user "$USER" -p Linger 2>/dev/null | grep -q yes; then
  echo
  echo "To keep the voice server running while you're logged out, run once:"
  echo "    sudo loginctl enable-linger $USER"
fi

ADDR="<this PC's address>"
if command -v tailscale >/dev/null && TS_IP="$(tailscale ip -4 2>/dev/null | head -n1)" && [ -n "$TS_IP" ]; then
  ADDR="$TS_IP"
else
  echo
  echo "Tailscale isn't set up yet. Install it so your phone can reach this PC from anywhere:"
  echo "    curl -fsSL https://tailscale.com/install.sh | sh && sudo tailscale up"
fi

echo
say "Done. Enter these in Echo (Settings -> Voice server):"
echo "    Server URL: http://$ADDR:$PORT"
echo "    Token:      $(cat "$DATA_DIR/token")"
echo
echo "The first start downloads the Pocket TTS weights (~100M parameters) from Hugging Face."
echo "Watch it with:  journalctl --user -u echo-voice -f"
