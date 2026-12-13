#!/usr/bin/env bash
set -euo pipefail

BROKER_URL="${1:-http://localhost:8080}"
TOKEN="${SIFT_BEARER_TOKEN:-demo-write-token}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

"${ROOT_DIR}/bench/scripts/fetch_beir.sh"

CORPUS="${ROOT_DIR}/bench/data/scifact/corpus.jsonl"

echo "[seed] Waiting for broker at ${BROKER_URL} to report UP..."
READY=0
for i in $(seq 1 30); do
  if curl -fsS "${BROKER_URL}/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then
    READY=1
    break
  fi
  sleep 1
done
if [ "${READY}" -ne 1 ]; then
  echo "[seed] ERROR: Broker at ${BROKER_URL} did not become healthy within 30s"
  exit 1
fi

echo "[seed] Indexing BEIR SciFact corpus into ${BROKER_URL}..."

python3 - "${CORPUS}" "${BROKER_URL}" "${TOKEN}" <<'PY'
import json, sys, urllib.request

corpus_path, broker_url, token = sys.argv[1], sys.argv[2], sys.argv[3]
batch = []
total = 0

def flush(items):
    global total
    payload = json.dumps({"documents": items}).encode("utf-8")
    req = urllib.request.Request(
        f"{broker_url}/api/v1/index/bulk",
        data=payload,
        headers={"Content-Type": "application/json", "Authorization": f"Bearer {token}"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=30) as resp:
        if resp.status != 200:
            raise RuntimeError(f"Bulk failed: {resp.status}")
    total += len(items)

with open(corpus_path, "r", encoding="utf-8") as f:
    for line in f:
        if not line.strip():
            continue
        row = json.loads(line)
        batch.append({"id": row["_id"], "title": row.get("title", ""), "body": row.get("text", ""), "fields": {}})
        if len(batch) >= 250:
            flush(batch)
            batch = []
if batch:
    flush(batch)

req = urllib.request.Request(
    f"{broker_url}/api/v1/admin/refresh",
    headers={"Authorization": f"Bearer {token}"},
    method="POST",
)
with urllib.request.urlopen(req, timeout=30) as resp:
    print(f"[seed] Indexed {total} docs and refreshed cluster (HTTP {resp.status})")
PY
