#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${1:-http://localhost:8080}"

echo "[smoke] Checking health..."
curl -fsS "${BASE_URL}/actuator/health" | grep -q '"status":"UP"'

echo "[smoke] Checking cluster topology..."
curl -fsS "${BASE_URL}/api/v1/cluster" | grep -q '"shardCount"'

echo "[smoke] Running search query..."
SEARCH_OUT="$(curl -fsS "${BASE_URL}/api/v1/search?q=microRNA&limit=5")"
echo "${SEARCH_OUT}" | grep -q '"shardsQueried"'

echo "[smoke] All end-to-end checks passed against ${BASE_URL}."
