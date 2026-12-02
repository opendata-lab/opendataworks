#!/usr/bin/env bash
set -euo pipefail
WORK_DIR="$(cd "$(dirname "$0")" && pwd)"
docker compose -f "$WORK_DIR/docker-compose.yml" down -v --remove-orphans
echo "[OK] Pre-coding check containers stopped and removed."
