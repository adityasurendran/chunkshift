#!/usr/bin/env bash
# Two-machine Pi launcher: start worker B only.
#
# Prerequisites:
#   1. This repo is present on the Pi.
#   2. runtime/secrets/worker-token.txt and runtime/proxy/forwarding.secret were
#      copied from the laptop.
#   3. ./scripts/bootstrap.sh has been run on the Pi (from the laptop's dist/
#      jars with --skip-build is fine).
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$SCRIPT_DIR/../.." && pwd)

if [ ! -f "$ROOT/runtime/secrets/worker-token.txt" ]; then
    printf 'Missing runtime/secrets/worker-token.txt.\n' >&2
    printf 'Copy it from the laptop BEFORE running bootstrap on the Pi:\n' >&2
    printf '  scp runtime/secrets/worker-token.txt pi:~/ChunkShift/runtime/secrets/\n' >&2
    exit 1
fi
if [ ! -f "$ROOT/runtime/proxy/forwarding.secret" ]; then
    printf 'Missing runtime/proxy/forwarding.secret.\n' >&2
    printf 'Copy it from the laptop (Paper workers must match Velocity):\n' >&2
    printf '  scp runtime/proxy/forwarding.secret pi:~/ChunkShift/runtime/proxy/\n' >&2
    exit 1
fi

cd "$ROOT"
exec ./scripts/start-worker.sh b
