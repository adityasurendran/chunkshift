#!/usr/bin/env bash
# ChunkShift shared bash helpers for Linux / Raspberry Pi.
# Source this file from every .sh script:
#   . "$(dirname "${BASH_SOURCE[0]}")/_common.sh"

set -euo pipefail

CS_SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
CS_ROOT=$(cd "$CS_SCRIPT_DIR/.." && pwd)
CS_RUNTIME="$CS_ROOT/runtime"
CS_SECRETS="$CS_RUNTIME/secrets"

cs_log()  { printf '%s\n' "$*"; }
cs_step() { printf '\n==> %s\n' "$*"; }
cs_ok()   { printf '  ok    %s\n' "$*"; }
cs_info() { printf '  info  %s\n' "$*"; }
cs_warn() { printf '  warn  %s\n' "$*"; }
cs_fail() { printf '  fail  %s\n' "$*" >&2; }

# ---------------------------------------------------------------------------
# Java
# ---------------------------------------------------------------------------

cs_java_major() {
    local exe="$1" out ver
    out=$("$exe" -version 2>&1) || true
    ver=$(printf '%s\n' "$out" | sed -n 's/.*version "\([^"]*\)".*/\1/p' | head -n 1)
    case "$ver" in
        1.*) printf '%s' "${ver#1.}" | cut -d. -f1 ;;
        ''|*[!0-9.]*) printf '0' ;;
        *) printf '%s' "$ver" | cut -d. -f1 ;;
    esac
}

cs_find_java() {
    local candidates=() base dir resolved exe major
    if [ -n "${JAVA_HOME:-}" ]; then candidates+=("$JAVA_HOME"); fi
    if [ -f "$CS_RUNTIME/java-home.txt" ]; then
        candidates+=("$(tr -d '[:space:]' < "$CS_RUNTIME/java-home.txt")")
    fi
    if command -v java >/dev/null 2>&1; then
        resolved=$(readlink -f "$(command -v java)" 2>/dev/null || command -v java)
        candidates+=("$(dirname "$(dirname "$resolved")")")
    fi
    for base in /usr/lib/jvm /usr/java /opt/java "$HOME/.jdks"; do
        if [ -d "$base" ]; then
            for dir in "$base"/*; do
                if [ -d "$dir" ]; then candidates+=("$dir"); fi
            done
        fi
    done

    for dir in "${candidates[@]}"; do
        if [ -z "$dir" ]; then continue; fi
        exe="$dir/bin/java"
        if [ ! -x "$exe" ]; then exe="$dir/bin/java.exe"; fi
        if [ ! -x "$exe" ]; then continue; fi
        major=$(cs_java_major "$exe")
        if [ "$major" -ge 21 ] 2>/dev/null; then
            CS_JAVA="$exe"
            CS_JAVA_HOME="$dir"
            CS_JAVA_VERSION=$("$exe" -version 2>&1 | head -n 1)
            return 0
        fi
    done
    return 1
}

cs_require_java() {
    if ! cs_find_java; then
        cat >&2 <<'EOF'
Java 21 or newer was not found.

Debian 13 / Raspberry Pi OS:
  sudo apt update
  sudo apt install openjdk-21-jre-headless
  java -version

Install openjdk-21-jdk-headless instead if this machine must build plugins.
Or set JAVA_HOME to your JDK 21 folder and rerun.
EOF
        exit 1
    fi
    export JAVA_HOME="$CS_JAVA_HOME"
    export PATH="$JAVA_HOME/bin:$PATH"
    cs_ok "using Java at $CS_JAVA ($CS_JAVA_VERSION)"
}

# ---------------------------------------------------------------------------
# Env and secrets
# ---------------------------------------------------------------------------

cs_load_env() {
    local path="$1"
    if [ -f "$path" ]; then
        set -a
        # shellcheck disable=SC1090
        . "$path"
        set +a
    fi
}

cs_worker_token() {
    if [ -n "${CHUNKSHIFT_WORKER_TOKEN:-}" ]; then
        printf '%s' "$CHUNKSHIFT_WORKER_TOKEN"
    elif [ -f "$CS_SECRETS/worker-token.txt" ]; then
        tr -d '[:space:]' < "$CS_SECRETS/worker-token.txt"
    fi
}

cs_admin_token() {
    if [ -f "$CS_SECRETS/admin-token.txt" ]; then
        tr -d '[:space:]' < "$CS_SECRETS/admin-token.txt"
    elif [ -n "${CHUNKSHIFT_ADMIN_TOKEN:-}" ]; then
        printf '%s' "$CHUNKSHIFT_ADMIN_TOKEN"
    fi
}

# ---------------------------------------------------------------------------
# Ports and managed processes
# ---------------------------------------------------------------------------

cs_port_busy() {
    local host="$1" port="$2"
    if command -v ss >/dev/null 2>&1; then
        if ss -ltn "sport = :$port" 2>/dev/null | grep -q LISTEN; then
            return 0
        fi
    fi
    (exec 3<>"/dev/tcp/$host/$port") >/dev/null 2>&1
}

# cs_running_pid DIR -> returns 0 and sets CS_RUNNING_PID when our process is alive.
cs_running_pid() {
    local dir="$1" pidfile="$1/server.pid" pid cmd
    [ -f "$pidfile" ] || return 1
    pid=$(tr -d '[:space:]' < "$pidfile")
    case "$pid" in
        ''|*[!0-9]*) return 1 ;;
    esac
    if ! kill -0 "$pid" 2>/dev/null; then
        return 1
    fi
    if [ -r "/proc/$pid/cmdline" ]; then
        cmd=$(tr '\0' ' ' < "/proc/$pid/cmdline")
        case "$cmd" in
            *"$CS_RUNTIME"*) ;;
            *) return 1 ;;
        esac
    elif command -v ps >/dev/null 2>&1; then
        cmd=$(ps -p "$pid" -o command= 2>/dev/null || true)
        case "$cmd" in
            *"$CS_RUNTIME"*) ;;
            *) return 1 ;;
        esac
    else
        # No /proc and no ps: only trust the pid file on systems we control.
        return 1
    fi
    CS_RUNNING_PID="$pid"
    return 0
}

# cs_launch NAME DIR [java args...] -> starts detached, writes DIR/server.pid
cs_launch() {
    local name="$1" dir="$2"
    shift 2
    local log="$dir/console.log"
    local err="$dir/console.error.log"
    local pidfile="$dir/server.pid"
    local pid

    mkdir -p "$dir"
    if [ -f "$log" ] && [ "$(wc -c < "$log")" -gt 20971520 ]; then
        mv "$log" "$log.1"
    fi

    if command -v setsid >/dev/null 2>&1; then
        setsid "$CS_JAVA" "$@" >>"$log" 2>&1 </dev/null &
    else
        nohup "$CS_JAVA" "$@" >>"$log" 2>&1 </dev/null &
    fi
    pid=$!
    printf '%s\n' "$pid" > "$pidfile"
    sleep 1

    if ! kill -0 "$pid" 2>/dev/null; then
        cs_fail "$name exited immediately."
        if [ -f "$log" ]; then
            cs_warn "last 30 lines of $log"
            tail -n 30 "$log" || true
        fi
        rm -f "$pidfile"
        return 1
    fi
    cs_ok "$name started (pid $pid)"
    cs_info "log: $log"
}

cs_stop() {
    local name="$1" dir="$2" timeout="${3:-15}" wait_i
    local pidfile="$dir/server.pid"

    if ! cs_running_pid "$dir"; then
        if [ -f "$pidfile" ]; then
            rm -f "$pidfile"
            cs_info "$name not running (removed stale pid file)"
        else
            cs_info "$name not running"
        fi
        return 0
    fi

    local pid="$CS_RUNNING_PID"
    cs_info "stopping $name (pid $pid)"
    kill -TERM "$pid" 2>/dev/null || true
    wait_i=0
    while kill -0 "$pid" 2>/dev/null && [ "$wait_i" -lt "$timeout" ]; do
        sleep 1
        wait_i=$((wait_i + 1))
    done
    if kill -0 "$pid" 2>/dev/null; then
        cs_warn "$name did not stop within ${timeout}s; sending SIGKILL"
        kill -KILL "$pid" 2>/dev/null || true
    fi
    rm -f "$pidfile"
    cs_ok "$name stopped"
}

# ---------------------------------------------------------------------------
# HTTP
# ---------------------------------------------------------------------------

cs_http_ok() {
    local url="$1" header="${2:-}"
    command -v curl >/dev/null 2>&1 || return 1
    if [ -n "$header" ]; then
        curl -fsS --max-time 3 -H "$header" "$url" >/dev/null 2>&1
    else
        curl -fsS --max-time 3 "$url" >/dev/null 2>&1
    fi
}

cs_wait_http() {
    local url="$1" header="$2" timeout="$3" label="$4" i=0
    while [ "$i" -lt "$timeout" ]; do
        if cs_http_ok "$url" "$header"; then
            return 0
        fi
        sleep 1
        i=$((i + 1))
    done
    return 1
}
