#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

DATA_DIR="${ROOT_DIR}/data"
PID_FILE="${DATA_DIR}/cluster.pids"

if [ ! -f "${PID_FILE}" ]; then
  echo "No active PID file found at ${PID_FILE}. Cluster not running."
  exit 0
fi

PIDS=$(cat "${PID_FILE}")
echo "Stopping Sift cluster processes: ${PIDS}..."

for pid in ${PIDS}; do
  if kill -0 "${pid}" 2>/dev/null; then
    echo "Sending SIGTERM to process ${pid} (graceful shutdown)..."
    kill -TERM "${pid}"
  fi
done

# Wait for processes to exit
for pid in ${PIDS}; do
  while kill -0 "${pid}" 2>/dev/null; do
    sleep 0.2
  done
  echo "Process ${pid} terminated."
done

rm -f "${PID_FILE}"
echo "Sift cluster stopped cleanly."
