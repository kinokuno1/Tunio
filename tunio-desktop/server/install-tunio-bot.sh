#!/usr/bin/env bash
# Adds the Tunio Discord bot to a Pi that already runs the Tunio home server.
#   curl -fsSL https://github.com/kinokuno1/Claude-allowed/releases/download/tunio-latest/install-tunio-bot.sh | sudo bash
# It asks for the bot token once (stored only on the Pi, in /var/lib/tunio/bot.json, readable by Tunio only).
# New token:  curl -fsSL .../install-tunio-bot.sh | sudo NEW_TOKEN=1 bash
set -euo pipefail

RELEASE="${TUNIO_RELEASE:-https://github.com/kinokuno1/Claude-allowed/releases/download/tunio-latest}"
APP=/opt/tunio-server
DATA=/var/lib/tunio

say() { printf '\n\033[1;35m==>\033[0m %s\n' "$*"; }

if [ "$(id -u)" -ne 0 ]; then
  echo "Please run with sudo:  curl -fsSL $RELEASE/install-tunio-bot.sh | sudo bash" >&2
  exit 1
fi
if [ ! -x "$APP/venv/bin/python" ] || [ ! -d "$APP/app/tunio_desktop" ]; then
  echo "Install the Tunio home server first:  curl -fsSL $RELEASE/install-tunio-server.sh | sudo bash" >&2
  exit 1
fi
if [ ! -f "$APP/app/tunio_desktop/discordbot.py" ]; then
  echo "Your Tunio server is too old for the bot. Update it first:  curl -fsSL $RELEASE/install-tunio-server.sh | sudo bash" >&2
  exit 1
fi

say "Installing what the bot needs (Opus for voice, discord.py)..."
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq libopus0 >/dev/null
"$APP/venv/bin/pip" install -q --upgrade "discord.py[voice]"

RUN_ENV=(env TUNIO_DATA_DIR="$DATA" TUNIO_CACHE_DIR="$DATA/cache" HOME="$DATA" PYTHONPATH="$APP/app")
BOT=("${RUN_ENV[@]}" "$APP/venv/bin/python" -m tunio_desktop.discordbot)

if [ -n "${NEW_TOKEN:-}" ] || ! runuser -u tunio -- "${BOT[@]}" --has-token; then
  say "Your bot token"
  cat <<'TXT'
  1. Open https://discord.com/developers/applications and click "New Application" (name it Tunio).
  2. Bot (left menu) > "Reset Token" > copy it.
  3. Paste it here (nothing shows while you paste, that's normal) and press Enter.
TXT
  TOKEN=""
  while [ -z "$TOKEN" ]; do
    read -r -s -p "  Token: " TOKEN </dev/tty || true
    echo
  done
  printf '%s\n' "$TOKEN" | runuser -u tunio -- "${BOT[@]}" --set-token
  chmod 600 "$DATA/bot.json"
else
  TOKEN="$(python3 -c "import json; print(json.load(open('$DATA/bot.json')).get('token',''))")"
fi

say "Starting the bot (and making it start by itself when the Pi turns on)..."
cat > /etc/systemd/system/tunio-bot.service <<UNIT
[Unit]
Description=Tunio Discord bot
After=network-online.target tunio-server.service
Wants=network-online.target

[Service]
User=tunio
Environment=TUNIO_DATA_DIR=$DATA
Environment=TUNIO_CACHE_DIR=$DATA/cache
Environment=HOME=$DATA
Environment=PYTHONPATH=$APP/app
Environment=PYTHONUNBUFFERED=1
Environment=PATH=$APP/bin:$APP/venv/bin:/usr/local/bin:/usr/bin:/bin
ExecStart=$APP/venv/bin/python -m tunio_desktop.discordbot
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable tunio-bot >/dev/null 2>&1
systemctl restart tunio-bot

# The first part of a token is the bot's id, which the invite link needs.
ID="$(printf '%s' "${TOKEN%%.*}" | python3 -c "import base64,sys; s=sys.stdin.read().strip(); print(base64.b64decode(s + '=' * (-len(s) % 4)).decode())" 2>/dev/null || true)"
say "Done! The bot is running."
if [ -n "$ID" ]; then
  echo "  Add it to your Discord server with this link:"
  echo "  https://discord.com/oauth2/authorize?client_id=$ID&scope=bot+applications.commands&permissions=3165184"
fi
echo "  Then join a voice channel and type /play."
echo "  Logs: journalctl -u tunio-bot -f"
