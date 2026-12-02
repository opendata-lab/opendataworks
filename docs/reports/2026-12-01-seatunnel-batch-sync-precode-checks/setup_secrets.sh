#!/usr/bin/env bash
set -euo pipefail

CONTAINER="${1:-odw-pc-dolphin}"

docker exec -i "$CONTAINER" bash -lc '
cat > /etc/odw-sync-secrets.env << "EOF"
export ODW_DS_101_SYNC_PWD=PcDorisSync9k7q
export ODW_DS_102_SYNC_PWD=PcMysqlSync4m9x
export ODW_DS_103_SYNC_PWD=PcPgSync5n3z
EOF
chmod 600 /etc/odw-sync-secrets.env
ls -la /etc/odw-sync-secrets.env
'
