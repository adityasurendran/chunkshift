#!/usr/bin/env bash
# Print ChunkShift proxy /api/status plus direct worker telemetry.
#
# Usage: ./scripts/status.sh [--url URL] [--raw] [--no-workers]
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$SCRIPT_DIR/_common.sh"

URL='http://127.0.0.1:8080/api/status'
RAW=0
NO_WORKERS=0
while [ $# -gt 0 ]; do
    case "$1" in
        --url) shift; URL="${1:-http://127.0.0.1:8080/api/status}" ;;
        --url=*) URL="${1#*=}" ;;
        --raw) RAW=1 ;;
        --no-workers) NO_WORKERS=1 ;;
        *) cs_fail "Unknown option: $1"; exit 2 ;;
    esac
    shift
done

if ! command -v curl >/dev/null 2>&1; then
    cs_fail 'curl is required. Install it: sudo apt install curl'
    exit 1
fi

cs_log ""
cs_log "ChunkShift status"
cs_log "  $URL"

for name in proxy worker-a worker-b; do
    if cs_running_pid "$CS_RUNTIME/$name"; then
        printf '  %-9s pid %s\n' "$name" "$CS_RUNNING_PID"
    else
        printf '  %-9s not running\n' "$name"
    fi
done

cs_step 'Proxy /api/status'
if body=$(curl -fsS --max-time 5 "$URL" 2>/dev/null); then
    if [ "$RAW" -eq 0 ] && command -v jq >/dev/null 2>&1; then
        printf '%s' "$body" | jq . || printf '%s\n' "$body"
    else
        printf '%s\n' "$body"
    fi
else
    cs_warn 'Proxy status failed. Check runtime/proxy/console.log; the plugin may still be starting.'
fi

if [ "$NO_WORKERS" -eq 0 ]; then
    cs_step 'Direct worker telemetry'
    TOKEN=$(cs_worker_token)
    HEADER="X-ChunkShift-Token: $TOKEN"
    for pair in "worker-a:8081" "worker-b:8082"; do
        name="${pair%%:*}"
        port="${pair##*:}"
        if body=$(curl -fsS --max-time 4 -H "$HEADER" "http://127.0.0.1:$port/status" 2>/dev/null); then
            if command -v jq >/dev/null 2>&1; then
                printf '  %-9s ' "$name"
                printf '%s' "$body" | jq -c '{workerId,activeSessions,capacity,msptMedian,tps,arenaLoaded,reportedAtEpochMs}' \
                    || printf '%s\n' "$body"
            else
                printf '  %-9s %s\n' "$name" "$body"
            fi
        else
            printf '  %-9s unreachable on port %s\n' "$name" "$port"
        fi
    done
fi

cs_log ""
