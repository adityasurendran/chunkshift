# ChunkShift two-machine deployment

**Status: UNVERIFIED.** These instructions were written from the pinned build
inputs and were syntax-checked, but the full laptop + Raspberry Pi deployment
has **not** been run end-to-end by this document's author. Treat it as a
runbook to execute and correct, not as evidence of a working two-machine test.

Pinned stack:

| Component | Version | File |
| --- | --- | --- |
| Minecraft Java | 1.21.11 | - |
| Paper | 1.21.11 build 132 | `paper-1.21.11-132.jar` |
| Velocity | 3.5.1 build 615 | `velocity-3.5.1-615.jar` |
| Java | 21 (Temurin or Debian OpenJDK 21) | required on both machines |

Topology:

| Machine | Role | Ports |
| --- | --- | --- |
| Laptop (NucBox K10) | Velocity proxy + Paper worker A | 25565 proxy, 8080 admin/status, 8081 worker A status, 25566 worker A Paper |
| Raspberry Pi 5 8GB | Paper worker B | 8082 worker B status, 25567 worker B Paper |
| Players | One address | `<laptop-LAN-IP>:25565` (or Tailscale `100.x.x.x:25565`) |

The Pi may already run a normal Paper server on **25565**. ChunkShift uses
**25567/8082** on the Pi and does not touch that existing server.

---

## 0. Before you start

1. Both machines are on the same LAN, or both are on your Tailscale tailnet.
2. You know the Pi address. Examples below use:
   - LAN example: `192.168.1.50`
   - Tailscale example: `100.64.0.10` (replace with your own tailnet IP)
3. Ports 25567 and 8082 are free on the Pi. 25565 and 8080/8081/25566 are
   free on the laptop (unless the laptop already runs another server).
4. You can SSH to the Pi (`ssh <PI_USER>@<PI_IP>`).
5. On the Pi, install the tools used below if missing:
   `sudo apt install ufw netcat-openbsd`.
6. On Windows, allow Java through Windows Defender Firewall for private
   networks when prompted, or add inbound rules for 25565 (players) and, if
   you want to inspect it remotely, 8080 (admin/status).

The Pi's login throttle is disabled in generated configs (see
[Troubleshooting](#login-throttle--you-are-logging-in-too-fast)). The existing
non-ChunkShift Paper server on 25565 is untouched, including its own configs.

---

## 1. Install Java 21 on the Pi

```bash
ssh <PI_USER>@<PI_IP>
sudo apt update
sudo apt install openjdk-21-jre-headless
java -version
```

Expected: a line containing `openjdk version "21.` .

Notes:

- `jre-headless` is enough to **run** Paper. If you plan to build plugin jars
  on the Pi, install `openjdk-21-jdk-headless` instead (Gradle needs `javac`).
- Debian 13 / current Raspberry Pi OS provide OpenJDK 21. On an older image,
  install the Adoptium Temurin 21 tarball for `aarch64`, extract it, and either
  add it to `PATH` or pass `--java-home /path/to/jdk-21` to `bootstrap.sh`.
  You can also persist it for the Pi user:
  `echo 'export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64' >> ~/.bashrc`
  (adjust the path for a tarball install).
- If `java -version` still shows 17, stop and fix this before bootstrapping.
  Paper 1.21.11 will not start on Java 17.

Verify Home:

```bash
readlink -f "$(command -v java)"
```

---

## 2. Bootstrap the laptop first

Run this on the **laptop**, from the repo root. It downloads/verifies Paper and
Velocity, builds both plugins, generates secrets, and writes the runtime tree.

Windows PowerShell:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1 -WorkerBHost 192.168.1.50
```

Linux laptop:

```bash
./scripts/bootstrap.sh --worker-b-host 192.168.1.50
```

Use the Pi's Tailscale IP here if LAN discovery is unreliable:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1 -WorkerBHost 100.64.0.10
```

Both bootstraps also accept `WORKER_B_HOST` in the environment if you prefer
not to pass the flag (the flag wins). Bash: `export WORKER_B_HOST=100.64.0.10`.
PowerShell: `$env:WORKER_B_HOST = '100.64.0.10'`.

What this produces:

```
runtime/proxy/velocity.toml                         bind 0.0.0.0:25565, worker-b = <PI_IP>:25567
runtime/proxy/forwarding.secret                     shared Velocity modern-forwarding secret
runtime/proxy/plugins/chunkshift/config.yml         worker-b adminUrl = http://<PI_IP>:8082
runtime/secrets/worker-token.txt                    shared worker token
runtime/secrets/admin-token.txt                     laptop admin token
runtime/proxy.env, worker-a.env, worker-b.env       env files for start scripts
runtime/worker-a/...                                eula, server.properties, paper-global.yml, spigot.yml, bukkit.yml
dist/chunkshift-proxy.jar, dist/chunkshift-worker.jar
```

The script prints **fingerprints**, never full secrets:

```
worker token fingerprint:      sha256/xxxxxxxxxxxx len=64
forwarding secret fingerprint: sha256/yyyyyyyyyyyy len=64
```

Bootstrap is safe to re-run. Existing configs/secrets are kept unless you pass
`-Force`/`--force` (configs and jars) or `-RotateSecrets`/`--rotate-secrets`
(secrets). `-Force` deliberately does **not** rotate secrets, because that
would immediately break the Pi until you copy the new files over.

If you change the Pi IP later, regenerate configs without re-downloading
everything:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1 -ConfigOnly -Force -WorkerBHost 100.64.0.10
```

---

## 3. Copy the repo, `dist/`, and the shared secrets to the Pi

Copy from the laptop's repo root. `rsync` is best; install it on the Pi if
needed (`sudo apt install rsync`).

```bash
rsync -av --delete \
  --exclude '.gradle' --exclude 'build' --exclude 'runtime' \
  --exclude 'node_modules' --exclude '*.log' \
  ./ <PI_USER>@<PI_IP>:~/ChunkShift/
```

Then create the runtime secret directories and copy the two shared files
**before** running bootstrap on the Pi:

```bash
ssh <PI_USER>@<PI_IP> 'mkdir -p ~/ChunkShift/runtime/secrets ~/ChunkShift/runtime/proxy'
scp runtime/secrets/worker-token.txt <PI_USER>@<PI_IP>:~/ChunkShift/runtime/secrets/
scp runtime/proxy/forwarding.secret <PI_USER>@<PI_IP>:~/ChunkShift/runtime/proxy/
```

Also copy the built plugin jars so the Pi does not need to run Gradle:

```bash
scp -r dist <PI_USER>@<PI_IP>:~/ChunkShift/
```

Why this order matters: Velocity and Paper must share the forwarding secret,
and both workers must share the worker token. If the Pi bootstraps first and
generates its own secrets, the laptop proxy cannot read worker B telemetry
(HTTP 401) and Paper rejects Velocity's player info. If that already happened,
copy the laptop's two files over and rerun bootstrap/bootstrap with
`--force` on the Pi, or rotate on the laptop and copy again.

---

## 4. Bootstrap the Pi

```bash
ssh <PI_USER>@<PI_IP>
cd ~/ChunkShift
chmod +x scripts/*.sh scripts/two-machine/*.sh
./scripts/bootstrap.sh --skip-build
```

`--skip-build` uses the `dist/` jars copied in step 3. If you did **not** copy
`dist/`, install `openjdk-21-jdk-headless` and run without `--skip-build`.

Verify that the shared secrets were reused, not regenerated. The fingerprints
printed on the Pi must match the laptop's:

```bash
sha256sum runtime/secrets/worker-token.txt runtime/proxy/forwarding.secret
```

If they differ, stop: copy the laptop files again (step 3) and rerun with
`--force`.

### Open the Pi firewall

Only worker B's ports need to be reachable from the laptop. Keep 8082 on the
LAN/Tailscale interface; do not expose it to the internet.

```bash
sudo ufw status
sudo ufw allow 25567/tcp comment 'ChunkShift worker B Paper'
sudo ufw allow 8082/tcp  comment 'ChunkShift worker B status'
sudo ufw reload
```

Do **not** open or change 25565 on the Pi: that belongs to the existing Paper
server. If you use Tailscale, you can restrict the rules to the tailnet/LAN
instead of `Anywhere`.

### Start worker B on the Pi

```bash
cd ~/ChunkShift
./scripts/two-machine/start-pi-worker.sh
```

Equivalent:

```bash
./scripts/start-worker.sh b
```

Check it locally:

```bash
TOKEN=$(cat runtime/secrets/worker-token.txt)
curl -sS -H "X-ChunkShift-Token: $TOKEN" http://127.0.0.1:8082/status
```

Expect JSON with `"workerId":"worker-b"`, `"serverName":"worker-b"`,
`"capacity":3`, and a recent `reportedAtEpochMs`.

Also check the worker’s SQLite evidence mirror:

```bash
curl -sS -H "X-ChunkShift-Token: $TOKEN" http://127.0.0.1:8082/mirror/summary
```

Expect `"ready":true` and a decision count that matches the proxy’s
`stateReplication.localDecisionCount` after a few seconds. The worker keeps a
full copy, so losing the laptop does not lose the decision history.

The SQLite mirror ships inside the worker jar (`sqlite-jdbc`), including the
Linux ARM64 native library; no separate database install is needed on the Pi.
The database file is
`runtime/worker-b/plugins/ChunkShiftWorker/chunkshift-state.db`. If you get `401`, the token
file and the worker's `plugins/ChunkShiftWorker/config.yml` disagree. If you
get connection refused, read `runtime/worker-b/console.log`; first start
generates a world and can take 30-90 seconds.

---

## 5. Start the laptop (worker A + proxy)

If `runtime/` already exists from step 2, this also checks that `velocity.toml`
points at the Pi and regenerates only configs when it does not:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\two-machine\start-laptop.ps1 -WorkerBHost 192.168.1.50
```

Manual equivalent:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\start-worker.ps1 -Worker a
powershell -ExecutionPolicy Bypass -File scripts\start-proxy.ps1
```

Linux laptop:

```bash
./scripts/bootstrap.sh --worker-b-host 192.168.1.50
./scripts/start-worker.sh a
./scripts/start-proxy.sh
```

Players connect to `<laptop-LAN-IP>:25565` (or the laptop's Tailscale IP).

---

## 6. Verify

On the laptop:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\status.ps1
```

or directly:

```bash
curl -sS http://127.0.0.1:8080/api/status
curl -sS -H "X-ChunkShift-Token: $(cat runtime/secrets/worker-token.txt)" http://<PI_IP>:8082/status
```

Expected:

- Both `worker-a` and `worker-b` appear in `/api/status` with fresh telemetry.
- Worker B's direct `/status` is reachable from the laptop.
- A second player can join within 4 seconds of the first without a kick.

Connectivity checks if status is missing:

```powershell
Test-NetConnection <PI_IP> -Port 25567
Test-NetConnection <PI_IP> -Port 8082
```

```bash
nc -vz <PI_IP> 25567
nc -vz <PI_IP> 8082
```

Join a test client, then a second one immediately, and confirm neither gets
`You are logging in too fast, try again later.` (See the throttle section.)

---

## Switching to Mojang authentication

The demo defaults to `online-mode = false` so offline clients/bots can
connect. For a public/authenticated server:

1. In `runtime/proxy/velocity.toml`, set `online-mode = true` and
   `force-key-authentication = true`.
2. In both workers' `runtime/worker-*/config/paper-global.yml`, set
   `proxies.velocity.online-mode: true`.
3. Restart proxy and both workers.
4. Do not expose Paper ports 25566/25567 publicly; only 25565 should be
   internet-facing.

Paper must stay `online-mode=false` in `server.properties` even when Velocity
uses online mode: the proxy authenticates and forwards the profile.

---

## Troubleshooting

### Java mismatch

Symptoms: Paper exits immediately with `UnsupportedClassVersionError`,
`class file version 65.0`, or bootstrap says no Java 21.

```bash
java -version
readlink -f "$(command -v java)"
```

- Install OpenJDK 21 (`sudo apt install openjdk-21-jre-headless` on the Pi) or
  Temurin 21.
- Bootstrap searches `JAVA_HOME`, `runtime/java-home.txt`, `PATH`, and
  `/usr/lib/jvm/*`. If your JDK is elsewhere, rerun with
  `--java-home /path/to/jdk-21` (`-JavaHome` on Windows).
- On Windows, `C:\Users\<you>\.jdks\temurin-21.*` is searched automatically.
- Building plugins needs a **JDK** (`javac`), not just a JRE. On the Pi, either
  copy `dist/` from the laptop and use `--skip-build`, or install
  `openjdk-21-jdk-headless`.

### Velocity modern forwarding secret mismatch

Symptoms: Paper rejects the login, Velocity logs a forwarding/verify error,
players are disconnected during "Encrypting" / "Joining world", or the proxy
works but Paper reports an invalid payload.

Checks:

Do not print the secret. Compare fingerprints instead:

```bash
sha256sum runtime/proxy/forwarding.secret
python3 - <<'PY'
import hashlib, re
from pathlib import Path
secret = Path('runtime/proxy/forwarding.secret').read_text().strip().encode()
for p in ('runtime/worker-a/config/paper-global.yml',
          'runtime/worker-b/config/paper-global.yml'):
    text = Path(p).read_text()
    m = re.search(r'secret:\s*"?([^"\n]+)"?', text)
    value = (m.group(1).strip() if m else '').encode()
    print(p, 'matches' if value == secret else 'MISMATCH')
PY
```

- The file has **no trailing newline**; the value in both `paper-global.yml`
  files must be byte-for-byte the same.
- On the Pi, the file must be the laptop's file, not a Pi-generated one.
- `player-info-forwarding-mode = "modern"` in `velocity.toml`.
- `settings.bungeecord: false` in each `spigot.yml` (legacy forwarding off).
- Restart both Paper workers and the proxy after changing the secret.

If they differ, copy `runtime/proxy/forwarding.secret` from the laptop to the
same path on the Pi, rerun `./scripts/bootstrap.sh --force` on the Pi (configs
are rewritten from the existing secret), and restart worker B.

### Firewall

Symptoms: laptop can join but `/api/status` shows worker B stale/failed;
`curl http://<PI_IP>:8082/status` times out; `Test-NetConnection` fails.

```bash
sudo ufw status verbose
sudo ufw allow 25567/tcp
sudo ufw allow 8082/tcp
```

- Keep 8082 private (LAN or Tailscale only).
- If Tailscale is used, allow traffic on `tailscale0` or the tailnet range.
- Check the laptop can reach the Pi: `ping <PI_IP>`, `nc -vz <PI_IP> 8082`.
- Check the Pi is listening on all interfaces:
  `ss -ltnp | grep -E '25567|8082'`.

### Stale telemetry

Symptoms: `/api/status` shows a worker as failed/stale even though Paper is
running; placement refuses to use the Pi.

- Proxy marks telemetry stale after `staleAfterMs: 4000`. Polling is every
  `pollIntervalMs: 1000`.
- Direct check with the token:
  `curl -sS -H "X-ChunkShift-Token: $TOKEN" http://<PI_IP>:8082/status`.
- `401`/`403`: token mismatch. Compare the fingerprint of
  `runtime/secrets/worker-token.txt` on both machines; the worker config embeds
  the token, so rerun bootstrap after copying it (or use `--rotate-secrets` on
  the laptop and copy again).
- Connection refused: worker B not started / wrong port / firewall.
- Check clock skew. The status payload uses `reportedAtEpochMs`; large skew
  between machines can make freshness checks misleading. Enable NTP
  (`timedatectl`) on both.
- Look at `runtime/proxy/console.log` for the worker's error message and
  `runtime/worker-b/console.log` for the HTTP listener binding.

### Port conflicts

Symptoms: `BindException: Address already in use`, bootstrap/start script says
a port is in use, or players reach the wrong server.

- The Pi already has a Paper server on **25565**. ChunkShift worker B must use
  **25567/8082**; do not stop or reconfigure the existing server.
- Check listeners on the Pi:
  `sudo ss -ltnp | grep -E '25565|25567|8080|8081|8082'`.
- On the laptop, 25565 is the proxy, 25566 worker A Paper, 8080 proxy admin,
  8081 worker A status. Close other Minecraft servers before starting.
- Change ChunkShift ports only by editing the generated configs consistently
  (`server.properties`, worker config `http.port`, Velocity server entry, proxy
  `adminUrl`); the bootstrap defaults are 25566/8081 and 25567/8082.

### Login throttle / "You are logging in too fast"

Symptoms: first player joins, second player (or the benchmark's bots) joining
from the same IP within a few seconds is kicked with
`You are logging in too fast, try again later.`

There are **two** throttles; generated configs disable both:

1. **Velocity per-IP login rate limit** (the usual cause for bots on one
   laptop). In `runtime/proxy/velocity.toml` under `[advanced]`:

   ```toml
   login-ratelimit = 0
   ```

   `0` disables the limit. Raise it (for example `3000` ms) again before
   exposing the proxy to the public internet.

2. **Paper login throttle.** Paper 1.21.11 reads the effective value from
   **`bukkit.yml`** (`settings.connection-throttle`), not from `spigot.yml`.
   Paper also auto-disables this throttle when `proxies.velocity.enabled` is
   true; the explicit value is defense-in-depth (and matters on older builds
   or if Velocity forwarding is temporarily disabled):

   ```yaml
   # runtime/worker-a/bukkit.yml and runtime/worker-b/bukkit.yml
   settings:
     connection-throttle: -1
   ```

   The generated `spigot.yml` also contains `settings.connection-throttle: -1`
   as a legacy no-op for older Paper builds:

   ```yaml
   settings:
     bungeecord: false
     connection-throttle: -1
   ```

   Bootstrap merges both keys into existing Paper-written files without
   disturbing other settings (this targeted safety merge happens even without
   `--force`). Restart the workers after changing them.

Verify on each machine:

```bash
grep -n -A2 '^settings:' runtime/worker-a/bukkit.yml
grep -n 'login-ratelimit' runtime/proxy/velocity.toml
```

If a kick still happens, check for a second Velocity instance/proxy, a
`server.properties` override, or a plugin that re-enables throttling.

### LAN discovery fails: use Tailscale

If `ping <PI_LAN_IP>` or the worker status port does not work (different
subnet, AP isolation, VPN), use Tailscale on both machines:

```bash
# Install once per machine if absent:
curl -fsSL https://tailscale.com/install.sh | sh
sudo tailscale up

tailscale status
tailscale ping <PI_HOSTNAME>
```

Then rerun bootstrap with the tailnet address (example `100.64.0.10`):

```powershell
powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1 -Force -WorkerBHost 100.64.0.10
powershell -ExecutionPolicy Bypass -File scripts\two-machine\start-laptop.ps1 -WorkerBHost 100.64.0.10
```

Ensure the Pi firewall allows 25567/8082 from the tailnet, and the laptop
firewall allows 25565 inbound. Players on the tailnet connect to the laptop's
Tailscale IP on 25565.

### Token mismatch (HTTP 401 from worker status)

```bash
sha256sum runtime/secrets/worker-token.txt
# Do not paste the token into logs. Compare the fingerprint with the token
# value in the worker config using a local script, never by printing it.
```

The worker config embeds the token. Copy the laptop token to the Pi, rerun
`./scripts/bootstrap.sh --force` there (or `--rotate-secrets` on the laptop and
copy both secrets), then restart worker B and the proxy. Do not simply edit one
side.

### Proxy admin API not answering

`/api/status` and `/api/reset` are served by the ChunkShift proxy plugin on
8080. If the plugin failed to load, check:

```bash
tail -n 100 runtime/proxy/console.log
ls -l runtime/proxy/plugins/
java -version
```

The plugin jar must be `runtime/proxy/plugins/chunkshift-proxy.jar` and the
proxy must run with Java 21. `scripts/status.ps1` falls back to direct worker
telemetry when the admin API is unavailable.

### Windows: scripts will not run

```powershell
powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1
```

Use `-ExecutionPolicy Bypass` for each invocation, or set it for the current
user if your policy allows it.

---

## Security notes

- `runtime/` is gitignored and contains tokens, the forwarding secret, worlds,
  and logs. Do not commit or paste it.
- Workers' HTTP status endpoints and admin API bind `0.0.0.0` for LAN demos.
  Firewall them to the LAN/Tailscale interface; never expose 8080/8081/8082 to
  the internet.
- `online-mode = false` means anyone can claim any username. Use it only for
  the isolated demo; switch to authenticated mode for anything public.
- RCON is disabled in generated worker configs.
