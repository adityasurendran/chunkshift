#!/usr/bin/env bash
# Ask the running proxy to pull decision history from every worker mirror.
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$SCRIPT_DIR/_common.sh"

PROXY_URL='http://127.0.0.1:8080'
ADMIN=$(cs_admin_token || true)
if [ -z "$ADMIN" ]; then
    cs_fail 'Admin token missing. Run scripts/bootstrap.sh.'
    exit 1
fi

cs_step 'Recovering proxy decision history from worker mirrors'
curl -fsS --max-time 15 -X POST -H "X-Admin-Token: $ADMIN" \
    -H 'Content-Type: application/json' -d '{}' \
    "$PROXY_URL/api/state/recover"
printf '\n'
