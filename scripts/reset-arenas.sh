#!/usr/bin/env bash
# Reset one or both worker arenas through the ChunkShift admin API.
#
# Usage: ./scripts/reset-arenas.sh [a|b|all] [--admin-url URL] [--dry-run]
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$SCRIPT_DIR/_common.sh"

TARGET='all'
ADMIN_URL="${CHUNKSHIFT_ADMIN_URL:-http://127.0.0.1:8080}"
DRY_RUN=0
while [ $# -gt 0 ]; do
    case "$1" in
        a|b|all) TARGET="$1" ;;
        --admin-url) shift; ADMIN_URL="${1:-}" ;;
        --admin-url=*) ADMIN_URL="${1#*=}" ;;
        --dry-run) DRY_RUN=1 ;;
        *) cs_fail "Unknown option: $1"; exit 2 ;;
    esac
    shift
done

ADMIN_URL="${ADMIN_URL%/}"
case "$TARGET" in
    a) WORKER='worker-a' ;;
    b) WORKER='worker-b' ;;
    all) WORKER='all' ;;
    *) cs_fail "Target must be a, b or all"; exit 2 ;;
esac

TOKEN=$(cs_admin_token)
if [ -z "$TOKEN" ]; then
    cs_fail 'Admin token missing. Run ./scripts/bootstrap.sh (looks for runtime/secrets/admin-token.txt).'
    exit 1
fi

BODY=$(printf '{"worker":"%s"}' "$WORKER")

cs_step "Reset arenas: $WORKER"
cs_info "POST $ADMIN_URL/api/reset"
cs_info "body $BODY"

if [ "$DRY_RUN" -eq 1 ]; then
    cs_ok 'dry run: request not sent'
    exit 0
fi

RESPONSE=$(curl -sS --max-time 30 -w '\n%{http_code}' \
    -X POST \
    -H "Authorization: Bearer $TOKEN" \
    -H "X-Admin-Token: $TOKEN" \
    -H "X-ChunkShift-Token: $TOKEN" \
    -H 'Content-Type: application/json' \
    --data "$BODY" \
    "$ADMIN_URL/api/reset") || {
    cs_fail 'reset request failed (proxy unreachable?)'
    exit 1
}
CODE=${RESPONSE##*$'\n'}
BODY_OUT=${RESPONSE%$'\n'*}

if [ "$CODE" -ge 200 ] && [ "$CODE" -lt 300 ]; then
    cs_ok "reset accepted (HTTP $CODE)"
else
    cs_fail "reset rejected (HTTP $CODE)"
fi
if [ -n "$BODY_OUT" ]; then
    if command -v jq >/dev/null 2>&1; then
        printf '%s' "$BODY_OUT" | jq . || printf '%s\n' "$BODY_OUT"
    else
        printf '%s\n' "$BODY_OUT"
    fi
fi

if [ "$CODE" -ge 200 ] && [ "$CODE" -lt 300 ]; then
    exit 0
else
    exit 1
fi
