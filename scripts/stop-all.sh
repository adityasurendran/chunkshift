#!/usr/bin/env bash
# Stop the ChunkShift proxy and workers started by these scripts.
# Only PIDs from runtime/<name>/server.pid that point at our runtime are used.
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$SCRIPT_DIR/_common.sh"

GRACE=15
while [ $# -gt 0 ]; do
    case "$1" in
        --grace) shift; GRACE="${1:-15}" ;;
        --grace=*) GRACE="${1#*=}" ;;
        *) cs_fail "Unknown option: $1"; exit 2 ;;
    esac
    shift
done

cs_step 'Stopping ChunkShift services'
for name in proxy worker-a worker-b; do
    cs_stop "$name" "$CS_RUNTIME/$name" "$GRACE"
done

cs_log ""
cs_ok 'Stop pass complete.'
