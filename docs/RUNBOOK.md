# ChunkShift runbook (single machine)

Quick commands for the one-machine demo: Velocity proxy + worker A + worker B
all on the laptop. For the Raspberry Pi deployment see
[TWO-MACHINE.md](TWO-MACHINE.md).

Pinned: Minecraft 1.21.11, Paper 1.21.11 build 132, Velocity 3.5.1 build 615,
Java 21.

Use the `.ps1` scripts on Windows and the `.sh` scripts on Linux / Raspberry Pi.
The shell scripts assume a Linux path layout and a native Linux Java/Node
install; do not run them through Windows Git Bash.

## 1. Bootstrap once

Windows:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1
```

Linux:

```bash
./scripts/bootstrap.sh
```

The first run downloads Paper (~54 MB) and Velocity (~18 MB), verifies SHA256,
downloads the Gradle distribution, builds
`dist/chunkshift-proxy.jar` and `dist/chunkshift-worker.jar`, then writes the
runtime tree. Later runs are fast and idempotent.

Stop running services before a rebuild (`-Force` / `--force`) so Windows can
replace the loaded plugin jars.

Flags:

| Windows | Linux | Effect |
| --- | --- | --- |
| `-Force` | `--force` | Rebuild/re-download and overwrite generated configs. Secrets are kept. |
| `-RotateSecrets` | `--rotate-secrets` | New worker/admin tokens + forwarding secret; regenerates files containing them. Copy them to the other machine. |
| `-SkipBuild` | `--skip-build` | Require `dist/` jars; do not run Gradle. |
| `-SkipDownload` | `--skip-download` | Require cached jars; do not use the network. |
| `-ConfigOnly` | `--config-only` | Only generate configs/env/secrets (no jars/build). |
| `-WorkerBHost HOST` | `--worker-b-host HOST` | Pi address used in `velocity.toml` and proxy config. |
| `-JavaHome PATH` | `--java-home PATH` | Java 21 home if auto-detection fails. |

Example: regenerate configs after changing the Pi address without
re-downloading jars:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1 -ConfigOnly -Force -WorkerBHost 100.64.0.10
```

If Java 21 is not on `PATH` on Linux, either pass `--java-home /path/to/jdk-21`
or persist it: `echo 'export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64' >> ~/.bashrc`.

## 2. Start / stop

Windows:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\run-local.ps1
powershell -ExecutionPolicy Bypass -File scripts\run-local.ps1 -NoWait
powershell -ExecutionPolicy Bypass -File scripts\stop-all.ps1
```

Linux:

```bash
./scripts/run-local.sh
./scripts/run-local.sh --no-wait
./scripts/stop-all.sh
```

Individual services:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\start-worker.ps1 -Worker a
powershell -ExecutionPolicy Bypass -File scripts\start-worker.ps1 -Worker b
powershell -ExecutionPolicy Bypass -File scripts\start-proxy.ps1
```

```bash
./scripts/start-worker.sh a
./scripts/start-worker.sh b
./scripts/start-proxy.sh
```

Stop is graceful first (SIGTERM/close) and forced after the grace period. Only
PIDs recorded in `runtime/<name>/server.pid` that point at this repo's runtime
are stopped; unrelated Java processes are untouched.

## 3. Ports and addresses

| Service | Port |
| --- | --- |
| Players connect to Velocity | 25565 |
| Proxy admin/status API | 8080 |
| Worker A status (HTTP) | 8081 |
| Worker A Paper | 25566 |
| Worker B status (HTTP) | 8082 |
| Worker B Paper | 25567 |

Status:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\status.ps1
```

```bash
./scripts/status.sh
```

The proxy API is `GET http://127.0.0.1:8080/api/status`. Worker endpoints are
`GET http://127.0.0.1:8081/status` and `:8082/status` with header
`X-ChunkShift-Token: <runtime/secrets/worker-token.txt>`.

## 4. Logs, PIDs, and secrets

```
runtime/proxy/console.log              proxy console
runtime/worker-a/console.log           worker A console
runtime/worker-b/console.log           worker B console
runtime/<name>/server.pid              PID files
runtime/secrets/worker-token.txt       shared worker token
runtime/secrets/admin-token.txt        admin bearer token
runtime/proxy/forwarding.secret        Velocity modern forwarding secret
runtime/proxy.env, worker-*.env        env loaded by start scripts
```

Secrets are never printed in full. Bootstrap prints a SHA256 fingerprint and
length. Compare fingerprints when debugging a token mismatch.

## 5. Reset arenas

```powershell
powershell -ExecutionPolicy Bypass -File scripts\reset-arenas.ps1 -Target all
powershell -ExecutionPolicy Bypass -File scripts\reset-arenas.ps1 -Target b
```

```bash
./scripts/reset-arenas.sh all
./scripts/reset-arenas.sh b
```

This sends `POST /api/reset` with `{"worker":"worker-a"|"worker-b"|"all"}` and
the admin bearer token. Add `-DryRun`/`--dry-run` to print the request without
sending it.

## 5b. Replicated evidence state

Every worker keeps a full SQLite copy of the decision history. Inspect all
copies:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\state-status.ps1
```

```bash
./scripts/state-status.sh
```

If the proxy's local JSONL is lost while the proxy is still running, rebuild it
from any worker mirror:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\state-recover.ps1
```

```bash
./scripts/state-recover.sh
```

If the whole proxy is lost, start a new proxy; it recovers automatically before
serving the admin API. Live sessions are not migrated; only the evidence/session
history is. See [DECENTRALIZED_STATE.md](DECENTRALIZED_STATE.md).

## 6. Benchmark

The benchmark harness lives in `tools/bench` and needs Node.js 20+.

```powershell
cd tools\bench
npm install
cd ..\..
powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 --bots 4 --dry-run
```

```bash
cd tools/bench && npm install && cd ../..
./scripts/benchmark.sh --bots 4 --dry-run
```

Arguments are passed through to `node tools/bench/bench.mjs`. The wrapper
loads `runtime/proxy.env` so the tool can query the proxy and workers.

## 7. Login throttle (important for demos and benchmarks)

Every player reaches Paper through the proxy, so Paper sees one IP for the
whole server and Velocity sees one IP for local bots. Both throttles are
disabled in generated configs:

- `runtime/proxy/velocity.toml`, `[advanced]`: `login-ratelimit = 0`
  (Velocity's per-IP limit; the observed cause of
  `You are logging in too fast, try again later.` when several clients join
  from the laptop).
- `runtime/worker-*/bukkit.yml`: `settings.connection-throttle: -1`
  (Paper 1.21.11 reads the effective login throttle here; it also
  auto-disables it when Velocity forwarding is enabled, so this is
  defense-in-depth).
- `runtime/worker-*/spigot.yml`: `settings.connection-throttle: -1`
  (legacy location, harmless no-op on 1.21.11) and
  `settings.bungeecord: false`.

Bootstrap merges existing Paper-written `bukkit.yml`/`spigot.yml` without
disturbing other keys, and pins `login-ratelimit = 0` in an existing
`velocity.toml`. This targeted safety merge happens even without `--force`;
all other generated files are still kept unless `--force` is given. Restart
the services after changing these files. Raise `login-ratelimit` again (for
example 3000) before exposing the proxy publicly.

## 8. Changing configuration

1. Preferred: edit the repository's bootstrap templates
   (`scripts/bootstrap.ps1`, `scripts/bootstrap.sh`) and rerun with `-Force` /
   `--force`, so future runs stay reproducible.
2. Or edit `runtime/...` directly, then restart the affected service.
3. Never edit secrets on only one machine. If you rotate, use
   `-RotateSecrets`/`--rotate-secrets`, then copy
   `runtime/secrets/worker-token.txt` and `runtime/proxy/forwarding.secret` to
   the Pi before restarting it.

`online-mode` is `false` in the LAN demo. To require Mojang auth, set
`online-mode = true` in `velocity.toml` **and**
`proxies.velocity.online-mode: true` in each worker's `paper-global.yml`, then
restart everything. Paper's `server.properties` stays `online-mode=false`
because Velocity authenticates and forwards the profile.

## 9. Troubleshooting quick table

| Symptom | Check |
| --- | --- |
| `Java 21+ was not found` | Install Temurin/OpenJDK 21, or pass `-JavaHome`/`--java-home`. |
| Paper exits with `UnsupportedClassVersionError` | Wrong Java on PATH; bootstrap's `runtime/java-home.txt` records the chosen JDK. |
| Worker status 401 | Token mismatch; copy `runtime/secrets/worker-token.txt` and rerun bootstrap. |
| Players kicked during login / forwarding error | Forwarding secret mismatch or `spigot.yml` bungeecord not false; see TWO-MACHINE.md. |
| Worker shows stale in `/api/status` | Firewall/port, worker not running, or token; test the worker `/status` directly. |
| Port already in use | 25565/25566/25567/8080/8081/8082; check `ss -ltnp` (Linux) or `Get-NetTCPConnection` (Windows). |
| `logging in too fast` | Get `login-ratelimit = 0` in Velocity and `settings.connection-throttle: -1` in `bukkit.yml`; restart. |
| Admin API 404 | Proxy plugin not loaded or old build; check `runtime/proxy/console.log` and `runtime/proxy/plugins/`. |

See [TWO-MACHINE.md](TWO-MACHINE.md) for the full troubleshooting sections.

## 10. Validation performed

- PowerShell syntax: `[scriptblock]::Create(...)` for every `scripts/**/*.ps1`.
- Bash syntax: `bash -n` for every `scripts/**/*.sh`.
- Bootstrap config generation: exercised with `-ConfigOnly`/`--config-only`
  in a temporary tree, including re-run idempotence, secret preservation,
  secret rotation, and merge of existing Paper-style `spigot.yml`/`bukkit.yml`.
- The actual Minecraft servers were **not** started as part of that
  validation. The two-machine path is unverified; see TWO-MACHINE.md.
