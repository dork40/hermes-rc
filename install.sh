#!/usr/bin/env bash
# One command setup for hermes-rc on this PC:
#   - links the /rc plugin into Hermes and enables it
#   - installs the bridge as a systemd user service (started on demand by /rc)
#   - opens port 8787 on Tailscale (ufw); add --lan to also open it to the home network
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
PORT="${HERMES_RC_PORT:-8787}"

echo "› plugin"
mkdir -p ~/.hermes/plugins
ln -sfn "$HERE/plugin/hermes-rc" ~/.hermes/plugins/hermes-rc
hermes plugins enable hermes-rc >/dev/null 2>&1 || true

echo "› bridge service"
chmod +x "$HERE/bridge/run.sh"
mkdir -p ~/.config/systemd/user
cat > ~/.config/systemd/user/hermes-rc.service <<EOF
[Unit]
Description=hermes-rc bridge (Hermes remote control for the RC phone app)
After=network-online.target

[Service]
ExecStart=$HERE/bridge/run.sh
Restart=on-failure
RestartSec=3

[Install]
WantedBy=default.target
EOF
systemctl --user daemon-reload

echo "› firewall"
# this machine's LAN subnet, e.g. 192.168.1.0/24
SUBNET="$(ip -o -4 route show scope link | grep -v -E 'tailscale|docker|virbr|br-' | awk '{print $1; exit}')"
SUBNET="${SUBNET:-192.168.0.0/16}"
if command -v ufw >/dev/null && sudo -n true 2>/dev/null; then
  if [[ " $* " == *" --lan "* ]]; then
    sudo ufw allow from "$SUBNET" to any port "$PORT" proto tcp comment hermes-rc >/dev/null
    python3 - <<PY
import json, os, pathlib
d = pathlib.Path(os.environ.get("HERMES_RC_HOME", pathlib.Path.home() / ".config/hermes-rc")); d.mkdir(parents=True, exist_ok=True); d.chmod(0o700)
f = d / "config.json"; c = json.loads(f.read_text()) if f.exists() else {}; c["lan"] = True; f.write_text(json.dumps(c, indent=2)); f.chmod(0o600)
PY
  fi
  sudo ufw allow in on tailscale0 to any port "$PORT" proto tcp comment hermes-rc >/dev/null
else
  echo "  skipped (/rc will tell you the rule if the firewall blocks the phone)"
fi

if [[ " $* " == *" --always-on "* ]]; then
  systemctl --user enable --now hermes-rc.service
  echo "› bridge enabled at login"
fi

echo
echo "Done. Restart Hermes sessions (or the gateway: hermes gateway restart), then type /rc."
