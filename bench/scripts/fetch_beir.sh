#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DATA_DIR="${SCRIPT_DIR}/../data"
mkdir -p "${DATA_DIR}"

fetch_dataset() {
  local name="$1"
  local url="https://public.ukp.informatik.tu-darmstadt.de/thakur/BEIR/datasets/${name}.zip"
  local zip_path="${DATA_DIR}/${name}.zip"
  local out_dir="${DATA_DIR}/${name}"

  if [ -d "${out_dir}" ] && [ -f "${out_dir}/corpus.jsonl" ]; then
    echo "[beir] ${name} already present at ${out_dir}"
    return 0
  fi

  echo "[beir] Downloading ${name} from ${url}..."
  curl -fSL "${url}" -o "${zip_path}"
  local sha
  sha="$(shasum -a 256 "${zip_path}" | awk '{print $1}')"
  echo "[beir] ${name}.zip SHA-256: ${sha}"
  unzip -q -o "${zip_path}" -d "${DATA_DIR}"
  rm -f "${zip_path}"
  echo "[beir] Extracted ${name} -> ${out_dir} ($(wc -l < "${out_dir}/corpus.jsonl" | tr -d ' ') docs)"
}

fetch_dataset scifact
fetch_dataset nfcorpus
