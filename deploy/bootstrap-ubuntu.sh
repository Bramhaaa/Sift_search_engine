#!/usr/bin/env bash
set -euo pipefail

# Bootstraps a fresh Ubuntu 22.04/24.04 VM (e.g. Oracle Cloud Always Free ARM) for Sift.
if [ "$(id -u)" -ne 0 ]; then
  echo "Run as root: sudo ./deploy/bootstrap-ubuntu.sh"
  exit 1
fi

apt-get update
apt-get install -y ca-certificates curl gnupg git python3 unzip

if ! command -v docker >/dev/null 2>&1; then
  curl -fsSL https://get.docker.com | sh
fi

systemctl enable --now docker

echo "Docker installed. Next steps:"
echo "  1. Set SIFT_DOMAIN and SIFT_BEARER_TOKEN in .env"
echo "  2. docker compose up -d --build"
echo "  3. ./deploy/seed.sh http://localhost:8080"
echo "  4. ./deploy/smoke.sh http://localhost:8080"
