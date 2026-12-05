#!/usr/bin/env bash
# Run the Node benchmark harness in tools/bench.
#
# Install dependencies once:  cd tools/bench && npm install
# Any arguments are passed through to tools/bench/bench.mjs.
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$SCRIPT_DIR/_common.sh"

BENCH="$CS_ROOT/tools/bench/bench.mjs"

if ! command -v node >/dev/null 2>&1; then
    cs_fail 'Node.js was not found on PATH. Install Node 20+ and retry.'
    exit 1
fi
if [ ! -f "$BENCH" ]; then
    cs_fail "tools/bench/bench.mjs was not found; see tools/bench/README.md."
    exit 1
fi

cs_load_env "$CS_RUNTIME/proxy.env"
export CHUNKSHIFT_ADMIN_URL="${CHUNKSHIFT_ADMIN_URL:-http://127.0.0.1:8080}"

cs_step 'ChunkShift benchmark'
cs_info "node $(node --version)"
cs_info "script $BENCH"
if [ $# -gt 0 ]; then
    cs_info "args $*"
fi

cd "$CS_ROOT"
exec node "$BENCH" "$@"
