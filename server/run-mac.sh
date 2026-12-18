#!/bin/bash
# Start the Daylight assistant API on this Mac: llama-server for Flash (and Think if THINK_GGUF is set),
# then the API server in the foreground. Ctrl-C stops everything this script started.
#
#   FLASH_GGUF=/path/to/flash.gguf server/run-mac.sh
#
# Environment:
#   FLASH_GGUF    required  GGUF for Flash (Qwen3 1.7B), served on 127.0.0.1:18794, ctx 1024
#   THINK_GGUF    optional  GGUF for Think (Qwen3 4B), served on 127.0.0.1:18795, ctx 4096
#   LLAMA_SERVER  optional  llama-server binary (default below)
#   STATE_DIR     optional  config, beta key, token secret and logs (default ~/.daylight-server, outside the repo)
#   PYTHON        optional  python3 >= 3.10 (default python3)
set -euo pipefail
umask 077

HERE="$(cd "$(dirname "$0")" && pwd)"
LLAMA_SERVER="${LLAMA_SERVER:-/Users/parvg/Daylight-Training/ckpt1/0.6b/gguf/bin/llama-server}"
STATE_DIR="${STATE_DIR:-$HOME/.daylight-server}"
PYTHON="${PYTHON:-python3}"
CONFIG="$STATE_DIR/config.json"

: "${FLASH_GGUF:?set FLASH_GGUF to the Flash model GGUF}"
test -x "$LLAMA_SERVER" || { echo "llama-server not found at $LLAMA_SERVER (set LLAMA_SERVER)" >&2; exit 1; }
test -f "$FLASH_GGUF" || { echo "FLASH_GGUF not found: $FLASH_GGUF" >&2; exit 1; }
if [ -n "${THINK_GGUF:-}" ] && [ ! -f "$THINK_GGUF" ]; then echo "THINK_GGUF not found: $THINK_GGUF" >&2; exit 1; fi

mkdir -p "$STATE_DIR/logs"
chmod 700 "$STATE_DIR"
if [ ! -f "$CONFIG" ]; then
  cp "$HERE/config.example.json" "$CONFIG"
  echo "created $CONFIG from config.example.json"
fi

PIDS=()
cleanup() {
  for pid in "${PIDS[@]:-}"; do
    [ -n "$pid" ] && kill "$pid" 2>/dev/null || true
  done
  wait 2>/dev/null || true
}
trap cleanup EXIT INT TERM

start_llama() {  # name gguf port ctx
  local name="$1" gguf="$2" port="$3" ctx="$4"
  if lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
    echo "port $port is already in use; stop whatever is on it first" >&2; exit 1
  fi
  # One slot, full GPU offload, no web UI or slots endpoint, local bind only.
  # llama-server's own log goes to a file in STATE_DIR; it never leaves this Mac.
  "$LLAMA_SERVER" -m "$gguf" --host 127.0.0.1 --port "$port" -c "$ctx" -np 1 -ngl 99 \
    --no-webui --no-slots >"$STATE_DIR/logs/llama-$name.log" 2>&1 &
  PIDS+=("$!")
  echo "llama-server $name (pid $!) loading on 127.0.0.1:$port ..."
  for _ in $(seq 1 180); do
    if curl -fsS "http://127.0.0.1:$port/health" >/dev/null 2>&1; then echo "llama-server $name ready"; return 0; fi
    kill -0 "$!" 2>/dev/null || { echo "llama-server $name exited; see $STATE_DIR/logs/llama-$name.log" >&2; exit 1; }
    sleep 1
  done
  echo "llama-server $name did not become healthy in 180 s" >&2; exit 1
}

start_llama flash "$FLASH_GGUF" 18794 1024
if [ -n "${THINK_GGUF:-}" ]; then
  start_llama think "$THINK_GGUF" 18795 4096
fi

"$PYTHON" -B "$HERE/daylight_server.py" --config "$CONFIG" &
PIDS+=("$!")
wait "$!"
