# ChunkShift

**Load-aware dungeon sessions across two Minecraft workers behind one address.**

ChunkShift is a Velocity proxy plus two Paper workers. A new player session is
placed on the worker that currently has the most measured headroom, then the
player is redirected through the normal Velocity transfer path. An operator can
inject a bounded, repeatable tick load into a disposable arena on either worker
and watch the placement decision change. The same session path is used in
pinned-A, pinned-B, and adaptive modes so the comparison isolates placement.

> Status: **built and locally verified on one laptop with two Paper workers.**
> The Raspberry Pi worker and the real two-machine run are **unverified** until
> SSH access is available. See [Results](#results) and
> [docs/RESULTS.md](docs/RESULTS.md) for exactly what was measured and what is
> still a command-for-later.

## What is actually original here

ChunkShift does not modify Minecraft, Paper, or Velocity internals. It is a
small Velocity placement plugin and a small Paper worker plugin:

- `proxy-plugin/` — watches worker telemetry, applies the placement policy,
  reserves a slot, redirects the player, logs the outcome, and serves the
  operator API/dashboard.
- `worker-plugin/` — measures real server tick duration, exposes an embedded
  status endpoint, owns a disposable per-worker arena, and applies a bounded
  deterministic mob load.
- `core/` — pure Java scheduler, reservation manager, telemetry DTOs, and
  rolling tick window, with unit tests.
- **Decentralized evidence:** every worker keeps a full SQLite copy of the
  decision/session history. If the leader laptop is lost, a new proxy recovers
  the history from any worker. Live sessions are not automatically migrated,
  but an operator can explicitly checkpoint-migrate one player between
  identical arenas (`/chunkshift migrate <player> <worker>`).

Existing components are attributed accurately: **Velocity 3.5.1** is the proxy,
**Paper 1.21.11** is the Minecraft server, and **Mineflayer** is used only for
the bot-based verification harness. MultiPaper and Folia are **not** used.

## Pinned stack

| Component | Version | Why |
|---|---|---|
| Minecraft Java | **1.21.11** | One version everywhere; installed client is 1.21.11. |
| Paper | **1.21.11 build 132** | Current stable 1.21.11 build at time of build; requires Java 21. |
| Velocity | **3.5.1 build 615** | Stable Velocity line that runs on Java 21; supports 1.21.11. |
| Java | **21 (Temurin 21.0.10 locally)** | Paper 1.21.11 requires Java 21. Velocity 4.x / Paper 26.x require Java 25, so they were not chosen. |
| Gradle | **8.14.3** (wrapper committed) | Reproducible plugin build. |

The download URLs and SHA-256 checksums are pinned in
`scripts/bootstrap.ps1` / `scripts/bootstrap.sh`.

## Architecture in one picture

```
                         one address: laptop:25565
                         ┌───────────────────────┐
  Minecraft client ─────▶│ Velocity 3.5.1        │
                         │ + ChunkShift proxy    │
                         │   scheduler/reserve   │
                         └───────┬───────┬───────┘
                                 │       │
                 modern forwarding       │ modern forwarding
                                 │       │
                    ┌────────────▼──┐  ┌─▼─────────────┐
                    │ Paper Worker A│  │ Paper Worker B│
                    │ laptop        │  │ Raspberry Pi 5│
                    │ own world     │  │ own world     │
                    │ own arena     │  │ own arena     │
                    │ tick telemetry│  │ tick telemetry│
                    └───────▲───────┘  └───────▲───────┘
                            │ HTTP /status      │
                            └────────┬──────────┘
                                     │
                         proxy polls 8081/8082
```

Worker ports `25566`/`25567` stay on the trusted LAN and are never advertised
to players. The proxy uses Velocity **modern forwarding** with a shared secret;
Paper runs `online-mode=false` behind the proxy. Tokens are generated into
`runtime/secrets/`; the forwarding secret is `runtime/proxy/forwarding.secret`.
Both are gitignored.

## Placement rule

For every new session:

1. Read fresh worker telemetry (stale after `staleAfterMs`, default 4 s).
2. Build eligibility:
   - telemetry must be fresh;
   - `activeSessions + pendingReservations < capacity`;
   - adaptive mode also requires rolling **median** MSPT ≤ `maxMspt`.
3. Adaptive score (lower wins):
   `0.65 × usedSlots/capacity + 0.35 × min(medianMSPT / maxMspt, 2.0)`
4. Tie-break deterministically by score, then utilisation, then worker id.
5. Reserve the destination slot **before** redirecting.
6. Set the initial Velocity server; on connection, confirm and log.
7. On initial transfer failure, adaptive retries once on another eligible
   worker. Pinned mode returns a clear retry message. Timeouts release the
   reservation.

Pinned-A and pinned-B use the **same** session creation, reservation, redirect,
confirmation, timeout, and logging code. Only step 2/3 differ. That is what
makes the benchmark a fair comparison.

Full details: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

### Shared-world requirement

ChunkShift keeps one world per worker today. It does **not** live-sync Paper
`region/*.mca` files between running servers — that corrupts chunks. A single
shared writable world is a separate subsystem: a **single-writer chunk authority
with chunk leases**, not a file-copy loop. That is not implemented here and is
not claimed. Details: [docs/WORLD_SHARING.md](docs/WORLD_SHARING.md) and
[docs/MIGRATION.md](docs/MIGRATION.md).

### Multi-game adapters

The scheduler core is game-agnostic. **Minecraft** and **Terraria** are verified
adapters; **Hytale** has a verified referral library but its native plugin is not
run here.

- **Terraria** — a real TShock 6.2.1 plugin (`adapters/terraria`) reports the
  shared `WorkerStatus` shape, holds a bounded slime load, and a new
  `terraria-adapter` module performs load-aware placement across two live
  servers. Dimensions 7.2.0 runs in front of them. Evidence:
  `evidence/terraria-load.txt`, `terraria-placement.txt`,
  `terraria-dimensions.txt`.
- **Hytale** — `hytale-adapter` implements and tests the HMAC-signed,
  expiring, single-use referral protocol (`PlayerRef.referToServer` payload
  trust boundary). The native server plugin is **not compiled or run** because
  no Hytale server/license exists here. Evidence: `evidence/hytale-referral.txt`.

Concrete mapping, boundaries, and “do not claim” notes:
[docs/ADAPTERS.md](docs/ADAPTERS.md).

## Quick start (one machine)

Prerequisites:

- **JDK 21** (not just a JRE; bootstrap/Gradle need `javac`). Set `JAVA_HOME` or put `java`/`javac` on PATH.
- **Git**.
- Windows: PowerShell 5.1; Linux/Pi: bash, `curl` or `wget`, `tar`.
- **Node.js 20+** for the benchmark harness (`tools/bench`).
- Network access on first bootstrap to download Paper, Velocity, and Gradle.

```powershell
cd C:\path\to\ChunkShift
powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1
powershell -ExecutionPolicy Bypass -File scripts\run-local.ps1
powershell -ExecutionPolicy Bypass -File scripts\state-status.ps1
```

Open the dashboard at <http://127.0.0.1:8080/>. Read the admin token from
`runtime/secrets/admin-token.txt` and paste it into the dashboard.

![ChunkShift dashboard, single-machine two-worker run](evidence/dashboard.png)

Connect a Minecraft 1.21.11 client to `127.0.0.1:25565` (or the laptop LAN IP).
The player is placed automatically; there is no lobby.

Operator commands in the proxy console:

```text
chunkshift status
chunkshift mode adaptive
chunkshift mode pinned-a
chunkshift load worker-a 600 60
chunkshift migrate PlayerName worker-b
chunkshift reset all
chunkshift decisions 10
chunkshift export
```

The exact Pi/laptop split, firewall ports, and two-machine commands are in
[docs/TWO-MACHINE.md](docs/TWO-MACHINE.md).

## Demo

A 90-second live script and judge Q&A are in
[docs/DEMO.md](docs/DEMO.md); the longer exhibition speaker notes are in
[docs/PITCH.md](docs/PITCH.md). The short version:

1. Show both workers healthy and a real client connected.
2. Ask the judge which worker to load; inject load into that worker's arena.
3. Pin new sessions to the loaded worker and show where the session lands.
4. Reset, reload, switch to adaptive, and show the new session landing on the
   other worker with the measured reason.
5. Export the decision log and benchmark evidence.
6. Stop the other worker and show new sessions avoiding it; existing sessions
   on that worker may disconnect (this is explicitly not migrated).

## Results

**Local, one laptop, two Paper workers, bot clients:** recorded in
[docs/RESULTS.md](docs/RESULTS.md). Numbers are labeled **MEASURED
(single-machine)** or **UNVERIFIED (two-machine)**. Sample or simulated numbers
are never presented as measured.

Current verification status:

- Scheduler/reservation/mirror unit tests: **PASS** (21 tests).
- Velocity plugin loads, polls workers, serves dashboard/API: **PASS**.
- Select → reserve → redirect → failed-transfer retry path: **PASS** (fake
  backends; real protocol login; development transcript in
  `evidence/development-transcripts.md`, not a benchmark JSON).
- Two real Paper backends through one proxy, real bot spawn, adaptive
  distribution, pinned placement: **PASS (single machine, bot)**.
- Two simultaneous live sessions distributed one per worker: **PASS** (manual
  single-machine bot run: `Dist1 -> worker-a`, `Dist2 -> worker-b`;
  development transcript in `evidence/development-transcripts.md`).
- A real Minecraft Java 1.21.11 client connected through the proxy and reached
  the adaptive worker: **PASS** (offline auth; `RealClient -> worker-b`; see
  `evidence/real-client-join.txt`).
- Stopping Worker B made adaptive place the next new session on Worker A:
  **PASS** (manual single-machine bot; development transcript in
  `evidence/development-transcripts.md`). Existing B sessions would disconnect;
  this build does not migrate them.
- Bounded mob load and real MSPT under load: **PASS (single machine, bot)**.
- Explicit checkpoint migration preserved inventory and moved the session from
  Worker A to Worker B: **PASS (local, bot)**; see `evidence/migration.txt`.
- Interrupted migration rollback: **PASS (local, bot)** — destination was
  stageable but its backend was down; source stayed active, inventory intact,
  target checkpoint cleared. See `evidence/migration-failure.txt`.
- Terraria TShock telemetry + bounded load: **PASS (local, real TShock 6.2.1)**
  — 190/190 slimes held; per-update processing time 0.65 → 2.78 ms median. See
  `evidence/terraria-load.txt`.
- Terraria load-aware placement across two live TShock workers: **PASS (local)**
  — selected B, loaded B, then shifted to A. See `evidence/terraria-placement.txt`.
- Dimensions 7.2.0 running with two-backend config: **PASS (local, listens)**
  — `evidence/terraria-dimensions.txt`; full client handshake unverified.
- Hytale HMAC referral library: **PASS (7 JUnit tests)** — tamper/expiry/replay
  rejected. Native Hytale plugin: **UNVERIFIED** (no server/license).
- Raspberry Pi Worker B and the physical two-machine benchmark: **UNVERIFIED**.

Measured result, same 600-mob load on Worker A, one protocol bot per run,
10 s warm-up / 20 s steady sample, three separate runs:

| Run | Session lands | Host median MSPT | Host p95 MSPT | Other worker median | Request→ACTIVE |
|---|---|---:|---:|---:|---:|
| Pinned A | Worker A | **9.98 ms** | 10.88 ms | 0.20 ms | 6837 ms |
| Adaptive | Worker B | **0.66 ms** | 0.94 ms | 7.60 ms (A) | 4702 ms |
| Pinned B | Worker B | **0.50 ms** | 0.52 ms | 8.34 ms (A) | 1287 ms |

**Label: BOT / SINGLE-MACHINE.** Both workers ran on the same laptop; this is
not a real-player or two-machine result. Under this workload adaptive reduced
the hosting worker's median sampled MSPT from 9.98 ms to 0.66 ms and p95 from
10.88 ms to 0.94 ms by avoiding loaded Worker A. A fourth run loaded Worker B
instead; adaptive then placed the session on Worker A (0.54 ms host median vs
6.48 ms on loaded B), so the destination follows the operator's choice. The
pinned-B row is a same-hardware, no-load control, not the Pi hardware control.
Raw evidence and caveats: [docs/RESULTS.md](docs/RESULTS.md).

## Final status (2026-12-05)

**Ran on real hardware:**

- Laptop GMKtec NucBox K10 (i9-13900HK, 20 logical CPUs, ~64 GB RAM,
  Windows 11 Pro, Temurin Java 21.0.10) ran the Velocity proxy, Worker A, and a
  second local Paper process as Worker B.
- Both Paper workers actually simulated their own worlds/arenas; 600-mob loads
  were verified at 600 entities; bot sessions spawned in the arenas.
- One-address transfer, pinned A/B, adaptive in both load directions, retry on
  unavailable target, stale-worker avoidance, and capacity reservations were
  exercised. 21 unit tests pass.
- Decision history replicated to both workers’ SQLite mirrors; the proxy’s
  local JSONL was deleted and the proxy recovered the history from a worker on
  restart. A second test rebuilt 21 rows from the workers while the proxy was
  running. See [docs/DECENTRALIZED_STATE.md](docs/DECENTRALIZED_STATE.md).

**Tested locally but not on two physical machines:**

- All four measured runs are **BOT / SINGLE-MACHINE**. The second worker was a
  second Paper process on the same laptop, not the Pi.
- A vanilla Minecraft 1.21.11 client was launched directly and joined through
  the proxy in adaptive mode (`RealClient -> worker-b`), receiving ChunkShift's
  arena messages. This used a dummy offline session (expected profile-key/Realms
  401s) and no injected mob load during that particular join. The measured load
  runs used Mineflayer bots and are labeled separately. A judge can connect a
  real 1.21.11 client to `<laptop-LAN-IP>:25565`.

**Unverified:**

- Raspberry Pi 5 Worker B. The Pi was reachable on the LAN/tailnet and already
  runs Paper 26.2 on `25565` (Debian 13 SSH banner), but SSH key authentication
  was rejected and no password was available, so ChunkShift was **not**
  deployed or benchmarked there. Exact addresses are kept out of this public
  repository.
- The physical two-machine adaptive benchmark and the Pi hardware control.
- A real human client under the injected 600-mob demo workload (the real-client
  join check had no load; the loaded runs used protocol bots).

**Remaining two-machine test:** follow
[docs/TWO-MACHINE.md](docs/TWO-MACHINE.md). Short version: bootstrap the laptop
with `-WorkerBHost <PI_IP>`, copy `runtime/secrets/worker-token.txt` and
`runtime/proxy/forwarding.secret` plus `dist/` to the Pi, install Java 21, run
`./scripts/bootstrap.sh --skip-build`, open `25567/tcp` and `8082/tcp`, start
`./scripts/two-machine/start-pi-worker.sh`, then start the laptop services, check
`/api/status` for two fresh workers, then run the benchmark from `tools/bench`
for each mode, for example:

```powershell
cd tools\bench
node bench.mjs --mode adaptive --bots 1 --load-worker worker-a --mobs 600 `
  --load-seconds 90 --warmup 10 --sample 20 --machine-scope two-machine
```

See [tools/bench/README.md](tools/bench/README.md) for all modes.

## License

MIT. See [LICENSE](LICENSE).

## Known limits

- Existing sessions are **not automatically migrated**. If a worker dies, its
  players disconnect. An explicit operator checkpoint migration exists for
  inventory/XP/health/progress flags between identical arenas; it does not move
  world/terrain state and was tested only on the local two-worker setup.
- A worker can host several sessions in one shared arena. This distributes
  **dungeon sessions across workers**, not a single shared persistent world.
  Players in the disposable test arena are invulnerable so injected hostile
  load cannot kill the session under measurement.
- Telemetry is polled over HTTP once per second; a worker that dies is treated
  as unavailable after `staleAfterMs`.
- The admin HTTP endpoint is plain HTTP on the trusted LAN and protected by a
  bearer token. Do not expose ports `8080`–`8082` to the public internet.
- The demo uses proxy `online-mode=false` for bot/reconnect convenience. Set it
  to `true` and keep Paper's `proxies.velocity.online-mode` in sync for a
  premium-account event.
- Mob load is intentionally synthetic and disposable. It is not a public
  server workload.
- The replicated state is **evidence/session metadata**, not live-session
  failover. The proxy is still the live entry point; players disconnect if it
  dies. A new proxy recovers history and accepts new sessions.
- The SQLite mirror is one copy per worker. It is not a consensus database and
  assumes a single active proxy. World saves are still per-worker and are not
  replicated.

## Troubleshooting

See [docs/TWO-MACHINE.md](docs/TWO-MACHINE.md) for LAN, Java, forwarding,
firewall, and stale-telemetry checks. The fastest diagnostic is:

```bash
curl -s http://PROXY:8080/api/status | python -m json.tool
curl -s -H "X-ChunkShift-Token: $WORKER_TOKEN" http://PI:8082/status | python -m json.tool
```

## Repository map

```
core/                 scheduler, reservations, tick window, DTOs, tests
proxy-plugin/         Velocity plugin, admin API, dashboard
worker-plugin/        Paper telemetry, arena, load/reset
demo-app/             JavaFX desktop demo of placement (reuses core/; no servers)
scripts/              bootstrap, run, stop, status, benchmark wrappers
configs/              one-machine and two-machine examples
tools/bench/          Mineflayer end-to-end + benchmark harness
docs/                 architecture, results, demo/Q&A, two-machine runbook,
                      decentralized state, migration, world-sharing limits,
                      multi-game adapters
evidence/             final evidence force-added for judging; new runs ignored
```
