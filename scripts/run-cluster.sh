#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

DATA_DIR="${ROOT_DIR}/data"
PID_FILE="${DATA_DIR}/cluster.pids"

mkdir -p "${DATA_DIR}/node-0" "${DATA_DIR}/node-1" "${DATA_DIR}/logs"

if [ -f "${PID_FILE}" ]; then
  echo "Cluster appears to be running (PID file exists: ${PID_FILE})."
  echo "Run ./scripts/stop-cluster.sh first, or delete ${PID_FILE} if stale."
  exit 1
fi

echo "=========================================================="
echo " Starting Sift Local Cluster (1 Broker, 2 Shard Nodes)"
echo "=========================================================="

# 1. Start Shard Node 0 (Port 8081)
echo "Starting Shard Node 0 on port 8081..."
java -jar "${ROOT_DIR}/sift-node/target/sift-node-0.1.0-SNAPSHOT.jar" \
  --server.port=8081 \
  --sift.data-dir="${DATA_DIR}/node-0" \
  --sift.security.bearer-token="cluster-secret-token" \
  > "${DATA_DIR}/logs/node-0.log" 2>&1 &
NODE0_PID=$!
echo "Node 0 PID: ${NODE0_PID}"

# 2. Start Shard Node 1 (Port 8082)
echo "Starting Shard Node 1 on port 8082..."
java -jar "${ROOT_DIR}/sift-node/target/sift-node-0.1.0-SNAPSHOT.jar" \
  --server.port=8082 \
  --sift.data-dir="${DATA_DIR}/node-1" \
  --sift.security.bearer-token="cluster-secret-token" \
  > "${DATA_DIR}/logs/node-1.log" 2>&1 &
NODE1_PID=$!
echo "Node 1 PID: ${NODE1_PID}"

# 3. Start Broker (Port 8080)
echo "Starting Broker on port 8080..."
java -jar "${ROOT_DIR}/sift-broker/target/sift-broker-0.1.0-SNAPSHOT.jar" \
  --server.port=8080 \
  --sift.broker.bearer-token="cluster-secret-token" \
  --sift.broker.routing.0=http://localhost:8081 \
  --sift.broker.routing.1=http://localhost:8082 \
  > "${DATA_DIR}/logs/broker.log" 2>&1 &
BROKER_PID=$!
echo "Broker PID: ${BROKER_PID}"

echo "${NODE0_PID} ${NODE1_PID} ${BROKER_PID}" > "${PID_FILE}"

echo "Waiting for all nodes to be UP..."
for port in 8081 8082 8080; do
  READY=0
  for i in {1..30}; do
    if curl -s "http://localhost:${port}/actuator/health" | grep -q '"status":"UP"'; then
      READY=1
      echo "  Service on port ${port} is UP"
      break
    fi
    sleep 0.5
  done
  if [ $READY -eq 0 ]; then
    echo "ERROR: Service on port ${port} failed to report UP within 15 seconds."
    "${SCRIPT_DIR}/stop-cluster.sh" || true
    exit 1
  fi
done

echo "=========================================================="
echo " Sift Distributed Cluster is Ready!"
echo "   Broker:     http://localhost:8080"
echo "   Shard 0:    http://localhost:8081"
echo "   Shard 1:    http://localhost:8082"
echo " Logs located in: ${DATA_DIR}/logs/"
echo " To stop cluster: ./scripts/stop-cluster.sh"
echo "=========================================================="
