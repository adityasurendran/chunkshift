#!/usr/bin/env bash
# ChunkShift bootstrap for Linux / Raspberry Pi.
#
# Downloads pinned Paper/Velocity jars (SHA256 verified), builds plugin jars
# with the Gradle wrapper, generates secrets and per-server configs, and
# installs everything into runtime/. Safe to re-run.
#
# Secrets are preserved unless --rotate-secrets is given, because rotating
# them breaks the other machine until the new files are copied over.
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$SCRIPT_DIR/.." && pwd)
RUNTIME="$ROOT/runtime"
SECRETS_DIR="$RUNTIME/secrets"
DOWNLOADS_DIR="$RUNTIME/downloads"

PAPER_URL='https://fill-data.papermc.io/v1/objects/5ffef465eeeb5f2a3c23a24419d97c51afd7dbb4923ff42df9a3f58bba1ccfba/paper-1.21.11-132.jar'
PAPER_SHA='5ffef465eeeb5f2a3c23a24419d97c51afd7dbb4923ff42df9a3f58bba1ccfba'
VELOCITY_URL='https://fill-data.papermc.io/v1/objects/b4e3164df5377346854dc6cb9e6a78022b1946ff69e89676313f5f6f1c6f0fb3/velocity-3.5.1-615.jar'
VELOCITY_SHA='b4e3164df5377346854dc6cb9e6a78022b1946ff69e89676313f5f6f1c6f0fb3'

FORCE=0
ROTATE=0
SKIP_BUILD=0
SKIP_DOWNLOAD=0
CONFIG_ONLY=0
WORKER_B_HOST="${WORKER_B_HOST:-127.0.0.1}"
JAVA_HOME_ARG="${JAVA_HOME:-}"
WORKER_TOKEN_IN="${CHUNKSHIFT_WORKER_TOKEN:-}"
FORWARDING_IN="${CHUNKSHIFT_FORWARDING_SECRET:-}"

usage() {
    cat <<'EOF'
Usage: ./scripts/bootstrap.sh [options]

Options:
  -f, --force                 Overwrite generated configs and re-download jars.
                              Secrets are still preserved (use --rotate-secrets).
      --rotate-secrets        Generate new worker/admin tokens and forwarding
                              secret, then regenerate every file that contains
                              them. Copy the new secrets to the other machine.
      --skip-build            Do not run Gradle; require dist/ jars.
      --skip-download         Do not use the network; require cached jars.
      --config-only           Only generate configs/env/secrets (no jars/build).
      --worker-b-host HOST    Pi LAN/Tailscale IP for worker B (default 127.0.0.1).
      --java-home PATH        Java 21 home if auto-detection fails.
      --worker-token VALUE    Use this shared token when creating the file.
      --forwarding-secret V   Use this Velocity forwarding secret when creating it.
  -h, --help                  Show this help.
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        -f|--force) FORCE=1 ;;
        --rotate-secrets) ROTATE=1 ;;
        --skip-build) SKIP_BUILD=1 ;;
        --skip-download) SKIP_DOWNLOAD=1 ;;
        --config-only) CONFIG_ONLY=1 ;;
        --worker-b-host) shift; WORKER_B_HOST="${1:-}" ;;
        --worker-b-host=*) WORKER_B_HOST="${1#*=}" ;;
        --java-home) shift; JAVA_HOME_ARG="${1:-}" ;;
        --java-home=*) JAVA_HOME_ARG="${1#*=}" ;;
        --worker-token) shift; WORKER_TOKEN_IN="${1:-}" ;;
        --worker-token=*) WORKER_TOKEN_IN="${1#*=}" ;;
        --forwarding-secret) shift; FORWARDING_IN="${1:-}" ;;
        --forwarding-secret=*) FORWARDING_IN="${1#*=}" ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
    shift
done

FORCE_CONFIGS=$FORCE
if [ "$ROTATE" -eq 1 ]; then FORCE_CONFIGS=1; fi

log()  { printf '%s\n' "$*"; }
step() { printf '\n==> %s\n' "$*"; }
ok()   { printf '  ok    %s\n' "$*"; }
info() { printf '  info  %s\n' "$*"; }
warn() { printf '  warn  %s\n' "$*"; }
die()  { printf '  fail  %s\n' "$*" >&2; exit 1; }

# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------

read_secret_file() {
    if [ -f "$1" ]; then tr -d '[:space:]' < "$1"; fi
}

gen_secret() {
    local bytes="$1"
    if command -v openssl >/dev/null 2>&1; then
        openssl rand -hex "$bytes"
    else
        od -An -N "$bytes" -tx1 /dev/urandom | tr -d ' \n'
    fi
}

sha256_str() {
    if command -v sha256sum >/dev/null 2>&1; then
        printf '%s' "$1" | sha256sum | awk '{print $1}'
    elif command -v shasum >/dev/null 2>&1; then
        printf '%s' "$1" | shasum -a 256 | awk '{print $1}'
    else
        printf '%s' "$1" | openssl dgst -sha256 | awk '{print $NF}'
    fi
}

fingerprint() {
    if [ -z "$1" ]; then
        printf 'empty'
    else
        printf 'sha256/%s len=%s' "$(sha256_str "$1" | cut -c1-12)" "${#1}"
    fi
}

sha256_file() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    elif command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" | awk '{print $1}'
    else
        openssl dgst -sha256 "$1" | awk '{print $NF}'
    fi
}

file_matches() {
    local path="$1" expected="$2"
    [ -f "$path" ] || return 1
    [ "$(sha256_file "$path" | tr 'A-Z' 'a-z')" = "$(printf '%s' "$expected" | tr 'A-Z' 'a-z')" ]
}

# write_generated PATH FORCE DERIVED < content
write_generated() {
    local path="$1" force="${2:-0}" derived="${3:-0}"
    local tmp
    tmp=$(mktemp)
    cat > "$tmp"
    if [ -e "$path" ] && [ "$force" -ne 1 ] && [ "$derived" -ne 1 ]; then
        if cmp -s "$tmp" "$path"; then
            info "unchanged $path"
        else
            warn "kept existing $path (content differs; rerun with --force to regenerate)"
        fi
        rm -f "$tmp"
        return 0
    fi
    if [ -e "$path" ] && cmp -s "$tmp" "$path"; then
        info "unchanged $path"
        rm -f "$tmp"
        return 0
    fi
    mkdir -p "$(dirname "$path")"
    mv "$tmp" "$path"
    ok "wrote     $path"
}

# resolve_secret PATH BYTES LABEL HINT PROVIDED -> sets RESOLVED_SECRET
resolve_secret() {
    local path="$1" bytes="$2" label="$3" hint="$4" provided="$5"
    local existing value
    existing=$(read_secret_file "$path")
    if [ -n "$existing" ] && [ "$ROTATE" -eq 0 ]; then
        [ "${#existing}" -ge 32 ] || die "Existing $label in $path is shorter than 32 characters. Rerun with --rotate-secrets (then update the other machine)."
        if [ -n "$provided" ] && [ "$provided" != "$existing" ]; then
            warn "Provided $label differs from $path; keeping the existing file. Use --rotate-secrets to replace it."
        fi
        info "$label existing: $path ($(fingerprint "$existing"))"
        RESOLVED_SECRET="$existing"
        return 0
    fi
    if [ -n "$provided" ]; then value="$provided"; else value=$(gen_secret "$bytes"); fi
    [ "${#value}" -ge 32 ] || die "$label must be at least 32 characters (got ${#value})."
    mkdir -p "$(dirname "$path")"
    printf '%s' "$value" > "$path"
    chmod 600 "$path" 2>/dev/null || true
    ok "$label generated: $path ($(fingerprint "$value"))"
    info "$hint"
    RESOLVED_SECRET="$value"
}

sed_escape() {
    printf '%s' "$1" | sed -e 's/[\\/&|]/\\&/g'
}

# Merges a direct child key under the top-level `settings:` block. Used for
# spigot.yml/bukkit.yml because Paper rewrites them with its own defaults.
ensure_yaml_settings() {
    local path="$1" key="$2" value="$3"
    [ -f "$path" ] || return 0
    local tmp
    tmp=$(mktemp)
    awk -v key="$key" -v val="$value" '
        { sub(/\r$/, "") }
        { lines[NR] = $0 }
        END {
            settings = 0
            for (i = 1; i <= NR; i++) {
                if (lines[i] ~ /^settings:[[:space:]]*(#.*)?$/) { settings = i; break }
            }
            if (settings == 0) {
                for (i = 1; i <= NR; i++) print lines[i]
                print ""
                print "settings:"
                print "  " key ": " val
                exit
            }
            end = NR + 1
            for (i = settings + 1; i <= NR; i++) {
                if (lines[i] !~ /^[[:space:]]*$/ && lines[i] !~ /^[[:space:]]/) { end = i; break }
            }
            ind = 2
            for (i = settings + 1; i < end; i++) {
                if (lines[i] !~ /^[[:space:]]*$/) {
                    match(lines[i], /^[ ]*/)
                    ind = RLENGTH
                    break
                }
            }
            found = 0
            pat = "^" sprintf("%*s", ind, "") key ":[[:space:]]*.*$"
            for (i = settings + 1; i < end; i++) {
                if (lines[i] ~ pat) {
                    lines[i] = sprintf("%*s", ind, "") key ": " val
                    found = 1
                    break
                }
            }
            for (i = 1; i <= NR; i++) {
                print lines[i]
                if (i == settings && !found) print sprintf("%*s", ind, "") key ": " val
            }
        }
    ' "$path" > "$tmp"
    if cmp -s "$tmp" "$path"; then
        rm -f "$tmp"
        return 0
    fi
    mv "$tmp" "$path"
    ok "merged $key = $value into $path"
}

# Ensures login-ratelimit = 0 under [advanced]. Velocity defaults to 3000 ms
# per IP, which rejects bots/players joining from the same laptop IP.
ensure_velocity_login_ratelimit() {
    local path="$1"
    [ -f "$path" ] || return 0
    local tmp
    tmp=$(mktemp)
    awk '
        {
            sub(/\r$/, "")
            lines[NR] = $0
            if ($0 ~ /^[ \t]*login-ratelimit[ \t]*=/) exists = 1
        }
        END {
            if (exists) {
                for (i = 1; i <= NR; i++) {
                    if (lines[i] ~ /^[ \t]*login-ratelimit[ \t]*=/) {
                        print "login-ratelimit = 0"
                    } else {
                        print lines[i]
                    }
                }
                exit
            }
            inserted = 0
            for (i = 1; i <= NR; i++) {
                print lines[i]
                if (!inserted && lines[i] ~ /^\[advanced\][ \t]*$/) {
                    print "login-ratelimit = 0"
                    inserted = 1
                }
            }
            if (!inserted) {
                print ""
                print "[advanced]"
                print "login-ratelimit = 0"
            }
        }
    ' "$path" > "$tmp"
    if cmp -s "$tmp" "$path"; then
        rm -f "$tmp"
        return 0
    fi
    mv "$tmp" "$path"
    ok "merged login-ratelimit = 0 into $path"
}

# ---------------------------------------------------------------------------
# 1. Java
# ---------------------------------------------------------------------------

java_major() {
    local exe="$1" out ver
    out=$("$exe" -version 2>&1) || true
    ver=$(printf '%s\n' "$out" | sed -n 's/.*version "\([^"]*\)".*/\1/p' | head -n 1)
    case "$ver" in
        1.*) printf '%s' "${ver#1.}" | cut -d. -f1 ;;
        ''|*[!0-9.]*) printf '0' ;;
        *) printf '%s' "$ver" | cut -d. -f1 ;;
    esac
}

find_java() {
    local candidates=() base dir resolved exe major
    if [ -n "$JAVA_HOME_ARG" ]; then candidates+=("$JAVA_HOME_ARG"); fi
    if [ -f "$RUNTIME/java-home.txt" ]; then
        candidates+=("$(tr -d '[:space:]' < "$RUNTIME/java-home.txt")")
    fi
    if [ -n "${JAVA_HOME:-}" ]; then candidates+=("$JAVA_HOME"); fi
    if command -v java >/dev/null 2>&1; then
        resolved=$(readlink -f "$(command -v java)" 2>/dev/null || command -v java)
        candidates+=("$(dirname "$(dirname "$resolved")")")
    fi
    for base in /usr/lib/jvm /usr/java /opt/java "$HOME/.jdks"; do
        [ -d "$base" ] || continue
        for dir in "$base"/*; do
            if [ -d "$dir" ]; then candidates+=("$dir"); fi
        done
    done

    for dir in "${candidates[@]}"; do
        [ -n "$dir" ] || continue
        exe="$dir/bin/java"
        if [ ! -x "$exe" ]; then
            exe="$dir/bin/java.exe"
        fi
        [ -x "$exe" ] || continue
        major=$(java_major "$exe")
        if [ "$major" -ge 21 ] 2>/dev/null; then
            FOUND_JAVA="$exe"
            FOUND_JAVA_HOME="$dir"
            FOUND_JAVA_VERSION=$("$exe" -version 2>&1 | head -n 1)
            return 0
        fi
        warn "Found Java but not 21+: $exe ($("$exe" -version 2>&1 | head -n 1))"
    done
    return 1
}

print_java_instructions() {
    cat >&2 <<'EOF'
Java 21 or newer is required (Minecraft 1.21.11 / Paper 1.21.11).

Debian 13 / Raspberry Pi OS:
  sudo apt update
  sudo apt install openjdk-21-jre-headless
  java -version

If you will build plugins on this machine, install the JDK instead:
  sudo apt install openjdk-21-jdk-headless

Alternative (Adoptium/Temurin): download the Linux tarball for your
architecture from https://adoptium.net/temurin/releases/?version=21, extract
it, and pass --java-home /path/to/jdk-21 (or set JAVA_HOME).

Then rerun: ./scripts/bootstrap.sh
EOF
}

step 'Checking Java 21'
command -v java >/dev/null 2>&1 || true
if ! find_java; then
    print_java_instructions
    exit 1
fi
export JAVA_HOME="$FOUND_JAVA_HOME"
export PATH="$JAVA_HOME/bin:$PATH"
ok "using Java $("$FOUND_JAVA" -version 2>&1 | head -n 1) at $FOUND_JAVA"
mkdir -p "$RUNTIME"
printf '%s' "$FOUND_JAVA_HOME" > "$RUNTIME/java-home.txt"

# ---------------------------------------------------------------------------
# 2. Parse host
# ---------------------------------------------------------------------------

WORKER_B_HOST=$(printf '%s' "$WORKER_B_HOST" | tr -d '[:space:]')
case "$WORKER_B_HOST" in
    ''|*[!A-Za-z0-9.-]*|.*|*.)
        die "Invalid worker B host '$WORKER_B_HOST'. Use a hostname or IPv4 address without scheme/port." ;;
esac

log ""
log "ChunkShift bootstrap (Linux/Pi)"
log "repo:        $ROOT"
log "worker-b:    ${WORKER_B_HOST}:25567 (status 8082)"
log "pinned:      Paper 1.21.11 build 132 / Velocity 3.5.1 build 615 / Java 21"

# ---------------------------------------------------------------------------
# 3. Directories
# ---------------------------------------------------------------------------

mkdir -p \
    "$SECRETS_DIR" "$DOWNLOADS_DIR" \
    "$RUNTIME/proxy/plugins/chunkshift" \
    "$RUNTIME/worker-a/plugins/ChunkShiftWorker" "$RUNTIME/worker-a/config" \
    "$RUNTIME/worker-b/plugins/ChunkShiftWorker" "$RUNTIME/worker-b/config"

# ---------------------------------------------------------------------------
# 4. Secrets
# ---------------------------------------------------------------------------

step 'Secrets (existing files are preserved unless --rotate-secrets)'

resolve_secret "$SECRETS_DIR/worker-token.txt" 32 'worker token' \
    'Copy this file to the Pi before bootstrapping it, or both sides will use different tokens.' \
    "$WORKER_TOKEN_IN"
WORKER_TOKEN="$RESOLVED_SECRET"

resolve_secret "$SECRETS_DIR/admin-token.txt" 32 'admin token' \
    'Only the proxy uses the admin token. Keep it on the laptop.' \
    ''
ADMIN_TOKEN="$RESOLVED_SECRET"

resolve_secret "$RUNTIME/proxy/forwarding.secret" 32 'Velocity forwarding secret' \
    'Copy this file to the Pi before bootstrapping it; Paper workers must use the same secret as Velocity.' \
    "$FORWARDING_IN"
FORWARDING_SECRET="$RESOLVED_SECRET"

log ""
log "  worker token fingerprint:      $(fingerprint "$WORKER_TOKEN")"
log "  admin token fingerprint:       $(fingerprint "$ADMIN_TOKEN")"
log "  forwarding secret fingerprint: $(fingerprint "$FORWARDING_SECRET")"
log "  (full secrets live in runtime/secrets and runtime/proxy; they are never printed)"

# ---------------------------------------------------------------------------
# 5. Env files (derived)
# ---------------------------------------------------------------------------

step 'Environment files'
{
    printf '# Generated by scripts/bootstrap.sh. Do not commit. Source this before starting.\n'
    printf 'CHUNKSHIFT_WORKER_TOKEN=%s\n' "$WORKER_TOKEN"
    printf 'CHUNKSHIFT_ADMIN_TOKEN=%s\n' "$ADMIN_TOKEN"
    printf 'CHUNKSHIFT_ADMIN_URL=http://127.0.0.1:8080\n'
    printf 'CHUNKSHIFT_PROXY_BIND=0.0.0.0:25565\n'
} | write_generated "$RUNTIME/proxy.env" 0 1

{
    printf '# Generated by scripts/bootstrap.sh. Do not commit.\n'
    printf 'CHUNKSHIFT_WORKER_TOKEN=%s\n' "$WORKER_TOKEN"
    printf 'CHUNKSHIFT_WORKER_ID=worker-a\n'
    printf 'CHUNKSHIFT_WORKER_STATUS_URL=http://127.0.0.1:8081/status\n'
} | write_generated "$RUNTIME/worker-a.env" 0 1

{
    printf '# Generated by scripts/bootstrap.sh. Do not commit.\n'
    printf 'CHUNKSHIFT_WORKER_TOKEN=%s\n' "$WORKER_TOKEN"
    printf 'CHUNKSHIFT_WORKER_ID=worker-b\n'
    printf 'CHUNKSHIFT_WORKER_STATUS_URL=http://127.0.0.1:8082/status\n'
} | write_generated "$RUNTIME/worker-b.env" 0 1

chmod 600 "$RUNTIME"/*.env 2>/dev/null || true

# ---------------------------------------------------------------------------
# 6. Jars
# ---------------------------------------------------------------------------

ensure_artifact() {
    local name="$1" url="$2" sha="$3" cache="$4"
    shift 4
    local destinations=("$@")
    local dest all_ok temp

    if [ "$CONFIG_ONLY" -eq 1 ]; then
        info "config-only: skipping $name"
        return 0
    fi

    if [ "$FORCE" -eq 1 ] || ! file_matches "$cache" "$sha"; then
        if [ "$SKIP_DOWNLOAD" -eq 1 ]; then
            if ! file_matches "$cache" "$sha"; then
                all_ok=1
                for dest in "${destinations[@]}"; do
                    file_matches "$dest" "$sha" || all_ok=0
                done
                [ "$all_ok" -eq 1 ] || die "$name is missing and --skip-download was specified."
                warn "--skip-download: using existing copies of $name"
                return 0
            fi
        else
            info "GET $url"
            temp="$cache.download"
            rm -f "$temp"
            if command -v curl >/dev/null 2>&1; then
                curl -fL --retry 3 --connect-timeout 20 --progress-bar -o "$temp" "$url" \
                    || die "download failed for $url"
            elif command -v wget >/dev/null 2>&1; then
                wget -O "$temp" "$url" || die "download failed for $url"
            else
                die "Neither curl nor wget is available; install one to download $name."
            fi
            if ! file_matches "$temp" "$sha"; then
                actual=$(sha256_file "$temp" 2>/dev/null || printf 'missing')
                rm -f "$temp"
                die "$name SHA256 mismatch. expected $sha got $actual"
            fi
            mv "$temp" "$cache"
            ok "$name downloaded and verified"
        fi
    else
        ok "$name cached and verified"
    fi

    for dest in "${destinations[@]}"; do
        if [ "$FORCE" -eq 1 ] || ! file_matches "$dest" "$sha"; then
            mkdir -p "$(dirname "$dest")"
            cp "$cache" "$dest"
            ok "installed $dest"
        else
            info "verified  $dest"
        fi
    done
}

step 'Paper + Velocity jars (SHA256 verified)'
PAPER_CACHE="$DOWNLOADS_DIR/paper-1.21.11-132.jar"
VELOCITY_CACHE="$DOWNLOADS_DIR/velocity-3.5.1-615.jar"

ensure_artifact 'Paper 1.21.11 build 132' "$PAPER_URL" "$PAPER_SHA" "$PAPER_CACHE" \
    "$RUNTIME/worker-a/paper.jar" "$RUNTIME/worker-b/paper.jar"
ensure_artifact 'Velocity 3.5.1 build 615' "$VELOCITY_URL" "$VELOCITY_SHA" "$VELOCITY_CACHE" \
    "$RUNTIME/proxy/velocity.jar"

# ---------------------------------------------------------------------------
# 7. Build plugins
# ---------------------------------------------------------------------------

step 'Plugin jars'
DIST_DIR="$ROOT/dist"
PROXY_DIST="$DIST_DIR/chunkshift-proxy.jar"
WORKER_DIST="$DIST_DIR/chunkshift-worker.jar"
PROXY_BUILD="$ROOT/proxy-plugin/build/libs/chunkshift-proxy.jar"
WORKER_BUILD="$ROOT/worker-plugin/build/libs/chunkshift-worker.jar"

install_plugin() {
    local source="$1" destination="$2" pattern="$3"
    mkdir -p "$destination"
    rm -f "$destination"/$pattern
    cp "$source" "$destination/$(basename "$source")"
    ok "installed $destination/$(basename "$source")"
}

if [ "$CONFIG_ONLY" -eq 1 ]; then
    info 'config-only: skipping Gradle build and plugin copy'
else
    NEED_BUILD=0
    if [ "$FORCE" -eq 1 ] || [ ! -f "$PROXY_DIST" ] || [ ! -f "$WORKER_DIST" ]; then
        NEED_BUILD=1
    fi

    if [ "$SKIP_BUILD" -eq 1 ]; then
        info '--skip-build: not invoking Gradle'
    elif [ "$NEED_BUILD" -eq 1 ]; then
        [ -d "$ROOT/worker-plugin" ] || die "worker-plugin/ does not exist yet, so the worker plugin cannot be built. Rerun later, copy dist/ from the laptop with --skip-build, or use --config-only."
        [ -f "$ROOT/gradlew" ] || die "gradlew not found in $ROOT"
        [ -x "$JAVA_HOME/bin/javac" ] || die "Java 21 JDK (javac) is required to build plugins. Install openjdk-21-jdk-headless, or copy dist/ from the laptop and use --skip-build."
        chmod +x "$ROOT/gradlew" 2>/dev/null || true
        info 'running ./gradlew shadowJar --console=plain'
        (cd "$ROOT" && ./gradlew shadowJar --console=plain)
        [ -f "$PROXY_BUILD" ] || die "Build succeeded but $PROXY_BUILD is missing."
        [ -f "$WORKER_BUILD" ] || die "Build succeeded but $WORKER_BUILD is missing."
        mkdir -p "$DIST_DIR"
        cp "$PROXY_BUILD" "$PROXY_DIST"
        cp "$WORKER_BUILD" "$WORKER_DIST"
        ok "dist jars refreshed in $DIST_DIR"
    else
        info 'dist jars already present (use --force to rebuild)'
    fi

    if [ -f "$PROXY_DIST" ]; then PROXY_ARTIFACT="$PROXY_DIST"
    elif [ -f "$PROXY_BUILD" ]; then PROXY_ARTIFACT="$PROXY_BUILD"
    else die "No proxy plugin jar found. Run ./gradlew shadowJar (or drop --skip-build)."
    fi

    if [ -f "$WORKER_DIST" ]; then WORKER_ARTIFACT="$WORKER_DIST"
    elif [ -f "$WORKER_BUILD" ]; then WORKER_ARTIFACT="$WORKER_BUILD"
    else die "No worker plugin jar found. Run ./gradlew shadowJar (or drop --skip-build)."
    fi

    install_plugin "$PROXY_ARTIFACT" "$RUNTIME/proxy/plugins" 'chunkshift-proxy*.jar'
    install_plugin "$WORKER_ARTIFACT" "$RUNTIME/worker-a/plugins" 'chunkshift-worker*.jar'
    install_plugin "$WORKER_ARTIFACT" "$RUNTIME/worker-b/plugins" 'chunkshift-worker*.jar'
fi

# ---------------------------------------------------------------------------
# 8. Velocity
# ---------------------------------------------------------------------------

step 'Proxy configuration (Velocity + ChunkShift plugin)'
HOST_ESC=$(sed_escape "$WORKER_B_HOST")

render_velocity() {
    sed -e "s|__WORKER_B_HOST__|$HOST_ESC|g" <<'EOF'
# ChunkShift Velocity configuration.
# Generated by scripts/bootstrap.sh. Re-run with --force to regenerate.
#
# Demo defaults use online-mode = false (offline LAN). To require Mojang
# authentication, set online-mode = true here AND set proxies.velocity.online-mode
# to true in every worker's config/paper-global.yml, then restart everything.

config-version = "2.8"
bind = "0.0.0.0:25565"
motd = "<aqua>ChunkShift</aqua> <gray>Dungeon Network</gray>"
show-max-players = 100

online-mode = false
force-key-authentication = false
prevent-client-proxy-connections = false
player-info-forwarding-mode = "modern"
forwarding-secret-file = "forwarding.secret"
announce-forge = false
kick-existing-players = false
ping-passthrough = "DISABLED"
enable-player-address-logging = true

[servers]
# Worker Paper servers. worker-b is the Raspberry Pi in the two-machine setup;
# in the single-machine demo it runs locally on 127.0.0.1.
worker-a = "127.0.0.1:25566"
worker-b = "__WORKER_B_HOST__:25567"
# ChunkShift handles initial placement, so Velocity must not pick a default.
try = []

[forced-hosts]

[advanced]
compression-threshold = 256
compression-level = -1
# LAN demo / benchmark: several bots or players connect from the same laptop
# IP, so Velocity's per-IP login rate limit must be off. Raise this (for
# example 3000) again before exposing the proxy to the public internet.
login-ratelimit = 0
connection-timeout = 5000
read-timeout = 30000
haproxy-protocol = false
tcp-fast-open = false
bungee-plugin-message-channel = true
show-ping-requests = false
failover-on-unexpected-server-disconnect = true
announce-proxy-commands = true
log-command-executions = false
log-player-connections = true
accepts-transfers = false

[query]
enabled = false
port = 25565
map = "ChunkShift"
show-plugins = false
EOF
}

render_velocity | write_generated "$RUNTIME/proxy/velocity.toml" "$FORCE_CONFIGS" 0
ensure_velocity_login_ratelimit "$RUNTIME/proxy/velocity.toml"

render_proxy_config() {
    sed -e "s|__WORKER_B_HOST__|$HOST_ESC|g" <<'EOF'
# ChunkShift proxy plugin configuration.
# Generated by scripts/bootstrap.sh. Secrets are resolved from environment
# variables by the plugin: start the proxy through scripts/start-proxy.sh,
# which loads runtime/proxy.env.

mode: adaptive

# Telemetry / scheduler
pollIntervalMs: 1000
staleAfterMs: 4000
minWindowTicks: 20
httpTimeoutMs: 750
maxMspt: 45.0
utilizationWeight: 0.65
msptWeight: 0.35
pinnedAWorkerId: worker-a
pinnedBWorkerId: worker-b
reservationTtlMs: 15000
transferConfirmTimeoutMs: 12000
retryAlternativeOnFailedConnect: true

# Worker status endpoints. Tokens are never written here.
workers:
  worker-a:
    server: worker-a
    adminUrl: http://127.0.0.1:8081
    token: ${CHUNKSHIFT_WORKER_TOKEN}
  worker-b:
    server: worker-b
    adminUrl: http://__WORKER_B_HOST__:8082
    token: ${CHUNKSHIFT_WORKER_TOKEN}

admin:
  bind: 0.0.0.0
  port: 8080
  token: ${CHUNKSHIFT_ADMIN_TOKEN}
  dashboard: true
  publicStatus: true

decisionLog: decisions.jsonl
exportDir: exports
EOF
}

render_proxy_config | write_generated "$RUNTIME/proxy/plugins/chunkshift/config.yml" "$FORCE_CONFIGS" 0

# ---------------------------------------------------------------------------
# 9. Paper workers
# ---------------------------------------------------------------------------

render_paper_global() {
    sed -e "s|__FORWARDING_SECRET__|$FORWARDING_SECRET|g" <<'EOF'
# Generated by scripts/bootstrap.sh.
# Paper fills in the remaining defaults on first start. Keep this secret in
# sync with runtime/proxy/forwarding.secret (Velocity's secret file).
proxies:
  velocity:
    enabled: true
    online-mode: false
    secret: "__FORWARDING_SECRET__"
EOF
}

render_spigot() {
    cat <<'EOF'
# Generated by scripts/bootstrap.sh.
# Velocity modern forwarding is used, so legacy BungeeCord forwarding must be off.
#
# connection-throttle used to live here. Paper 1.21.11 reads the effective
# value from bukkit.yml (settings.connection-throttle) and also auto-disables
# it when Velocity forwarding is enabled. This copy is defense-in-depth for
# older Paper builds and for operators who look here first.
settings:
  bungeecord: false
  connection-throttle: -1
EOF
}

render_bukkit() {
    cat <<'EOF'
# Generated by scripts/bootstrap.sh.
# Paper 1.21.11 reads the login throttle from bukkit.yml and also auto-disables
# it when Velocity forwarding is enabled. All players reach Paper through
# Velocity, so they share the proxy IP; -1 is explicit defense-in-depth against
# the "You are logging in too fast" kick for the LAN demo and benchmark.
settings:
  connection-throttle: -1
EOF
}

render_server_properties() {
    local motd="$1" paper_port="$2" capacity="$3"
    cat <<EOF
# Minecraft server properties. Generated by scripts/bootstrap.sh.
server-ip=0.0.0.0
server-port=$paper_port
motd=$motd
max-players=$((capacity + 2))
online-mode=false
enforce-secure-profile=false
allow-nether=false
generate-structures=false
spawn-protection=0
view-distance=6
simulation-distance=4
difficulty=normal
gamemode=survival
enable-rcon=false
enable-query=false
enable-status=true
network-compression-threshold=256
sync-chunk-writes=false
level-name=world
white-list=false
EOF
}

render_worker_config() {
    local id="$1" label="$2" machine="$3" capacity="$4" http_port="$5"
    cat <<EOF
# ChunkShift worker plugin configuration.
# Generated by scripts/bootstrap.sh.
#
# The worker's HTTP status endpoint is read by the proxy with the header
# X-ChunkShift-Token. Keep the token identical on both machines.

workerId: $id
label: "$label"
machine: "$machine"
serverName: $id
platform: minecraft-paper
capacity: $capacity

http:
  # Bind all interfaces so the laptop proxy can reach the Pi over the LAN or
  # Tailscale. Protect this port with a firewall; it is not internet-facing.
  bind: 0.0.0.0
  port: $http_port
  token: "$WORKER_TOKEN"

telemetry:
  # Rolling median/p95 window. Minimum effective value is 20 ticks.
  windowTicks: 100

mirror:
  # Every worker keeps a full SQLite copy of proxy decisions. If the leader
  # laptop dies, a new proxy can recover the history from any worker.
  enabled: true
  path: chunkshift-state.db

arena:
  # Dedicated world owned by this worker. Never point this at a shared world.
  world: chunkshift_arena
  centerX: 0
  centerY: 70
  centerZ: 0
  gamemode: survival

load:
  # The arena is disposable; the proxy/operator chooses a bounded count.
  maxMobs: 5000
  defaultMobs: 600
  defaultSeconds: 60
EOF
}

render_eula() {
    cat <<'EOF'
# Generated by scripts/bootstrap.sh.
# eula=true means the server operator accepts the Minecraft EULA:
# https://aka.ms/MinecraftEULA
eula=true
EOF
}

write_worker() {
    local letter="$1" name="$2" id="$3" label="$4" machine="$5"
    local capacity="$6" paper_port="$7" http_port="$8" motd="$9"
    local dir="$RUNTIME/$name"

    render_eula | write_generated "$dir/eula.txt" "$FORCE_CONFIGS" 0
    warn "EULA notice: eula=true in $dir/eula.txt means you accept https://aka.ms/MinecraftEULA"

    render_server_properties "$motd" "$paper_port" "$capacity" |
        write_generated "$dir/server.properties" "$FORCE_CONFIGS" 0
    render_paper_global | write_generated "$dir/config/paper-global.yml" "$FORCE_CONFIGS" 0
    render_spigot | write_generated "$dir/spigot.yml" "$FORCE_CONFIGS" 0
    render_bukkit | write_generated "$dir/bukkit.yml" "$FORCE_CONFIGS" 0
    render_worker_config "$id" "$label" "$machine" "$capacity" "$http_port" |
        write_generated "$dir/plugins/ChunkShiftWorker/config.yml" "$FORCE_CONFIGS" 0

    ensure_yaml_settings "$dir/spigot.yml" 'bungeecord' 'false'
    ensure_yaml_settings "$dir/spigot.yml" 'connection-throttle' '-1'
    ensure_yaml_settings "$dir/bukkit.yml" 'connection-throttle' '-1'
}

step 'Worker A + B configuration (Paper)'
if [ "$WORKER_B_HOST" = "127.0.0.1" ] || [ "$WORKER_B_HOST" = "localhost" ] || [ "$WORKER_B_HOST" = "::1" ]; then
    WORKER_B_LABEL='Worker B (local sandbox)'
    WORKER_B_MACHINE='local-worker-b'
else
    WORKER_B_LABEL='Worker B (Raspberry Pi 5)'
    WORKER_B_MACHINE='raspberry-pi-5-8gb'
fi
write_worker a worker-a worker-a 'Worker A (laptop)' 'laptop-nucbox-k10' 4 25566 8081 'ChunkShift Worker A'
write_worker b worker-b worker-b "$WORKER_B_LABEL" "$WORKER_B_MACHINE" 3 25567 8082 'ChunkShift Worker B'

# ---------------------------------------------------------------------------
# 10. Summary
# ---------------------------------------------------------------------------

chmod +x "$ROOT"/scripts/*.sh 2>/dev/null || true
chmod +x "$ROOT"/scripts/two-machine/*.sh 2>/dev/null || true

step 'Done'
log "  Player address:   <this-machine-LAN-IP>:25565  (or Tailscale IP:25565)"
log "  Proxy admin API:  http://127.0.0.1:8080/api/status"
log "  Worker A status:  http://127.0.0.1:8081/status"
log "  Worker B status:  http://${WORKER_B_HOST}:8082/status"
log ""
log "  Secrets (never commit/copy into docs):"
log "    $SECRETS_DIR/worker-token.txt"
log "    $SECRETS_DIR/admin-token.txt"
log "    $RUNTIME/proxy/forwarding.secret"
log ""
log "  Next (single machine):"
log "    ./scripts/run-local.sh"
log "  Next (two machines):"
log "    1. copy runtime/secrets/worker-token.txt and runtime/proxy/forwarding.secret to the Pi"
log "    2. on the Pi: ./scripts/bootstrap.sh --skip-build   then   ./scripts/start-worker.sh b"
log "    3. on the laptop: ./scripts/start-worker.sh a  and  ./scripts/start-proxy.sh"
log ""
log "  online-mode is false for the LAN demo. See docs/TWO-MACHINE.md to enable Mojang auth."
