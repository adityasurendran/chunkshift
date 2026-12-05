#!/usr/bin/env bash
# Start the ChunkShift Velocity proxy on port 25565.
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$SCRIPT_DIR/_common.sh"

DIR="$CS_RUNTIME/proxy"

if [ ! -f "$DIR/velocity.jar" ]; then
    cs_fail "runtime/proxy/velocity.jar is missing. Run ./scripts/bootstrap.sh first."
    exit 1
fi
if [ ! -f "$DIR/plugins/chunkshift-proxy.jar" ]; then
    cs_fail "runtime/proxy/plugins/chunkshift-proxy.jar is missing. Run ./scripts/bootstrap.sh first."
    exit 1
fi

if cs_running_pid "$DIR"; then
    cs_ok "proxy already running (pid $CS_RUNNING_PID)"
    cs_log "  status: http://127.0.0.1:8080/api/status"
    exit 0
fi

if cs_port_busy 127.0.0.1 25565; then
    cs_fail "Port 25565 is already in use. Stop the other server or proxy first."
    exit 1
fi

cs_load_env "$CS_RUNTIME/proxy.env"
WORKER_TOKEN=$(cs_worker_token)
ADMIN_TOKEN=$(cs_admin_token)
if [ -z "$WORKER_TOKEN" ]; then
    cs_fail "Worker token missing. Run ./scripts/bootstrap.sh."
    exit 1
fi
if [ -z "$ADMIN_TOKEN" ]; then
    cs_fail "Admin token missing. Run ./scripts/bootstrap.sh."
    exit 1
fi

cs_require_java
export CHUNKSHIFT_WORKER_TOKEN="$WORKER_TOKEN"
export CHUNKSHIFT_ADMIN_TOKEN="$ADMIN_TOKEN"

HEAP_MB="${CS_PROXY_HEAP_MB:-1024}"
cs_step "Starting proxy (Velocity)"
cs_launch proxy "$DIR" "-Xms256M" "-Xmx${HEAP_MB}M" "-XX:+UseG1GC" -jar "$DIR/velocity.jar"

cs_log ""
cs_log "  players connect to: 0.0.0.0:25565 (use this machine's LAN/Tailscale IP)"
cs_log "  admin/status API:   http://127.0.0.1:8080/api/status"
cs_log "  log:                $DIR/console.log"
