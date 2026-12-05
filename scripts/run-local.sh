#!/usr/bin/env bash
# Start proxy + worker A + worker B on this machine (single-machine demo).
#
# Usage: ./scripts/run-local.sh [--no-wait] [--timeout SECONDS]
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$SCRIPT_DIR/_common.sh"

NO_WAIT=0
TIMEOUT=180
while [ $# -gt 0 ]; do
    case "$1" in
        --no-wait|-NoWait) NO_WAIT=1 ;;
        --timeout) shift; TIMEOUT="${1:-180}" ;;
        --timeout=*) TIMEOUT="${1#*=}" ;;
        *) cs_fail "Unknown option: $1"; exit 2 ;;
    esac
    shift
done

for required in \
    "proxy/velocity.jar" \
    "proxy/plugins/chunkshift-proxy.jar" \
    "worker-a/paper.jar" \
    "worker-b/paper.jar" \
    "worker-a/plugins/chunkshift-worker.jar" \
    "worker-b/plugins/chunkshift-worker.jar"; do
    if [ ! -f "$CS_RUNTIME/$required" ]; then
        cs_fail "runtime/$required is missing. Run ./scripts/bootstrap.sh first."
        exit 1
    fi
done

cs_step 'Starting local ChunkShift stack'
bash "$SCRIPT_DIR/start-worker.sh" a
bash "$SCRIPT_DIR/start-worker.sh" b
bash "$SCRIPT_DIR/start-proxy.sh"

if [ "$NO_WAIT" -eq 1 ]; then
    cs_log ""
    cs_ok 'Processes launched (--no-wait).'
    cs_log "  status: ./scripts/status.sh"
    exit 0
fi

TOKEN=$(cs_worker_token)
HEADER="X-ChunkShift-Token: $TOKEN"

cs_step 'Waiting for worker status endpoints'
if cs_wait_http 'http://127.0.0.1:8081/status' "$HEADER" "$TIMEOUT" 'worker-a'; then
    cs_ok 'worker-a /status is answering'
else
    cs_warn 'worker-a did not answer; check runtime/worker-a/console.log'
fi
if cs_wait_http 'http://127.0.0.1:8082/status' "$HEADER" "$TIMEOUT" 'worker-b'; then
    cs_ok 'worker-b /status is answering'
else
    cs_warn 'worker-b did not answer; check runtime/worker-b/console.log'
fi

cs_step 'Waiting for proxy admin API'
if cs_wait_http 'http://127.0.0.1:8080/api/status' '' 90 'proxy'; then
    cs_ok 'proxy /api/status is answering'
else
    cs_warn 'proxy /api/status did not answer. If the plugin is still starting, check runtime/proxy/console.log.'
fi

cs_log ""
cs_log "  Players:  <this-machine-LAN-IP>:25565"
cs_log "  Status:   http://127.0.0.1:8080/api/status"
cs_log "  Workers:  http://127.0.0.1:8081/status  http://127.0.0.1:8082/status"
cs_log "  Logs:     runtime/proxy/console.log, runtime/worker-a/console.log, runtime/worker-b/console.log"
cs_log "  Stop:     ./scripts/stop-all.sh"
