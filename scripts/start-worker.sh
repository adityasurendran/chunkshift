#!/usr/bin/env bash
# Start a ChunkShift Paper worker (a = 25566/8081, b = 25567/8082).
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$SCRIPT_DIR/_common.sh"

WORKER="${1:-}"
case "$WORKER" in
    a|A) WORKER=a; NAME=worker-a; PAPER_PORT=25566; HTTP_PORT=8081; HEAP_MB="${CS_WORKER_HEAP_MB:-2048}" ;;
    b|B) WORKER=b; NAME=worker-b; PAPER_PORT=25567; HTTP_PORT=8082; HEAP_MB="${CS_WORKER_HEAP_MB:-1536}" ;;
    *)
        cs_log "Usage: $0 a|b"
        exit 2
        ;;
esac

DIR="$CS_RUNTIME/$NAME"

if [ ! -f "$DIR/paper.jar" ]; then
    cs_fail "runtime/$NAME/paper.jar is missing. Run ./scripts/bootstrap.sh first."
    exit 1
fi
if [ ! -f "$DIR/plugins/chunkshift-worker.jar" ]; then
    cs_fail "runtime/$NAME/plugins/chunkshift-worker.jar is missing. Run ./scripts/bootstrap.sh first."
    exit 1
fi
if [ ! -f "$DIR/plugins/ChunkShiftWorker/config.yml" ]; then
    cs_fail "runtime/$NAME/plugins/ChunkShiftWorker/config.yml is missing. Run ./scripts/bootstrap.sh first."
    exit 1
fi

if cs_running_pid "$DIR"; then
    cs_ok "$NAME already running (pid $CS_RUNNING_PID)"
    cs_log "  status: http://127.0.0.1:$HTTP_PORT/status"
    exit 0
fi

if cs_port_busy 127.0.0.1 "$PAPER_PORT"; then
    cs_fail "Port $PAPER_PORT is already in use. Stop the other server first ($NAME expects $PAPER_PORT)."
    exit 1
fi

cs_load_env "$CS_RUNTIME/$NAME.env"
WORKER_TOKEN=$(cs_worker_token)
if [ -z "$WORKER_TOKEN" ]; then
    cs_fail "Worker token missing. Run ./scripts/bootstrap.sh."
    exit 1
fi

cs_require_java
export CHUNKSHIFT_WORKER_TOKEN="$WORKER_TOKEN"
export CHUNKSHIFT_WORKER_ID="$NAME"

cs_step "Starting $NAME (Paper, port $PAPER_PORT)"
cs_launch "$NAME" "$DIR" \
    "-Xms512M" "-Xmx${HEAP_MB}M" "-XX:+UseG1GC" \
    "-XX:+ParallelRefProcEnabled" "-XX:MaxGCPauseMillis=200" \
    -jar "$DIR/paper.jar" --nogui

cs_log ""
cs_log "  $NAME Paper port:   $PAPER_PORT"
cs_log "  $NAME status:       http://127.0.0.1:$HTTP_PORT/status"
cs_log "  proxy header:       X-ChunkShift-Token: <runtime/secrets/worker-token.txt>"
cs_log "  log:                $DIR/console.log"
cs_log ""
cs_log "  First Paper start generates the world and can take 30-90 seconds."
