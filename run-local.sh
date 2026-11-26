#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
WORKER_DIR="$ROOT/document-worker"

if ! command -v mvn >/dev/null 2>&1; then
  echo "Maven is required. Install it (macOS: brew install maven) and run this again." >&2
  exit 1
fi

if [ ! -d "$WORKER_DIR/.venv" ]; then
  python3 -m venv "$WORKER_DIR/.venv"
fi
cd "$WORKER_DIR"
.venv/bin/python -m pip install -r requirements.txt

.venv/bin/python -u worker.py &
WORKER_PID=$!
cleanup() {
  kill "$WORKER_PID" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

cd "$ROOT/backend"
mvn spring-boot:run
