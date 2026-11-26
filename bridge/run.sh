#!/usr/bin/env bash
# Runs the bridge with Hermes's own Python so it can talk to the local gateway.
# Looks the interpreter up on every start, so it keeps working after `hermes update`.
set -euo pipefail
AGENT="${HERMES_AGENT_DIR:-$HOME/.hermes/hermes-agent}"
# newest Hermes environment wins (old ones linger after updates)
PY="$(ls -t "$HOME"/.hermes/installs/*/environments/*/venv/bin/python "$AGENT"/venv/bin/python "$AGENT"/.venv/bin/python 2>/dev/null | head -1 || true)"
[ -n "$PY" ] || { echo "hermes-rc: can't find Hermes's Python" >&2; exit 1; }
cd "$AGENT"
export PYTHONPATH="$AGENT"
exec "$PY" "$(dirname "$(readlink -f "$0")")/../plugin/hermes-rc/rc_bridge.py"
