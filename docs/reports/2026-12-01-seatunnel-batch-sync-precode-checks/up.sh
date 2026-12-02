#!/usr/bin/env bash
set -euo pipefail
WORK_DIR="$(cd "$(dirname "$0")" && pwd)"
"$WORK_DIR/setup_seatunnel.sh"
docker compose -f "$WORK_DIR/docker-compose.yml" up -d
"$WORK_DIR/setup_secrets.sh" odw-pc-dolphin
echo "[OK] Stack started and /etc/odw-sync-secrets.env provisioned."
