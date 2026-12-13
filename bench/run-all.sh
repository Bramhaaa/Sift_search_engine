#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

SCALE_DOCS="${1:-25000}"
if [ "${SCALE_DOCS}" = "--quick" ]; then
  SCALE_DOCS=5000
fi

cd "${ROOT_DIR}"

# 1. Ensure BEIR datasets are downloaded
"${SCRIPT_DIR}/scripts/fetch_beir.sh"

# 2. Build and install benchmark dependencies locally
./mvnw -q -B -pl sift-benchmarks -am install -DskipTests

# 3. Build classpath and run FullEvaluationCli
CP_FILE="$(mktemp)"
./mvnw -q -B -pl sift-benchmarks dependency:build-classpath -Dmdep.outputFile="${CP_FILE}"
CP="sift-benchmarks/target/classes:sift-core/target/classes:$(cat "${CP_FILE}")"
rm -f "${CP_FILE}"
GIT_SHA="$(git rev-parse --short HEAD 2>/dev/null || echo unknown)"

java -Xmx2g -cp "${CP}" io.sift.benchmark.FullEvaluationCli "${SCRIPT_DIR}" "${SCALE_DOCS}" "${GIT_SHA}"

# 4. Generate charts if python3 + matplotlib available
if command -v python3 >/dev/null 2>&1; then
  python3 "${SCRIPT_DIR}/analysis/plot.py" || true
fi
