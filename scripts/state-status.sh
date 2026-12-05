#!/usr/bin/env bash
# Show the replicated evidence state on the proxy and every worker.
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$SCRIPT_DIR/_common.sh"

PROXY_URL='http://127.0.0.1:8080'
if [ "${1:-}" = '--url' ] && [ -n "${2:-}" ]; then
    PROXY_URL="$2"
fi

ADMIN=$(cs_admin_token || true)
WORKER_TOKEN=$(cs_worker_token || true)

cs_step 'Proxy replicated state'
if [ -n "$ADMIN" ]; then
    body=$(curl -fsS --max-time 5 -H "X-Admin-Token: $ADMIN" "$PROXY_URL/api/status" 2>/dev/null) || body=''
else
    body=$(curl -fsS --max-time 5 "$PROXY_URL/api/status" 2>/dev/null) || body=''
fi
if [ -n "$body" ]; then
    if command -v jq >/dev/null 2>&1; then
        printf '%s' "$body" | jq '.stateReplication, .workers[] | {workerId, mirrorReady, mirrorDecisionCount, mirrorLatestSeq, mirrorDbSizeBytes}'
    else
        printf '%s\n' "$body"
    fi
else
    cs_warn 'proxy status unavailable'
fi

cs_step 'Worker SQLite mirrors'
for pair in "worker-a:8081" "worker-b:8082"; do
    name="${pair%%:*}"
    port="${pair##*:}"
    if body=$(curl -fsS --max-time 4 -H "X-ChunkShift-Token: $WORKER_TOKEN" "http://127.0.0.1:$port/mirror/summary" 2>/dev/null); then
        if command -v jq >/dev/null 2>&1; then
            printf '  %-9s ' "$name"
            printf '%s' "$body" | jq -c '{decisionCount, latestSeq, dbSizeBytes}'
        else
            printf '  %-9s %s\n' "$name" "$body"
        fi
    else
        printf '  %-9s unreachable on %s\n' "$name" "$port"
    fi
done
