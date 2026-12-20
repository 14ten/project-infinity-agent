#!/usr/bin/env bash
# Start the public relay (and optionally a Cloudflare quick tunnel).
#   AGENT_TOKEN=secret ./scripts/run-relay.sh
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
export PORT="${PORT:-8787}"
export BIND="${BIND:-0.0.0.0}"
: "${AGENT_TOKEN:?set AGENT_TOKEN first}"

node "$root/relay/pi-relay.mjs" &
relay=$!
trap 'kill $relay 2>/dev/null || true' EXIT

if [[ "${TUNNEL:-1}" == "1" ]] && command -v cloudflared >/dev/null 2>&1; then
  sleep 1
  cloudflared tunnel --url "http://127.0.0.1:${PORT}" --no-autoupdate
else
  wait $relay
fi
