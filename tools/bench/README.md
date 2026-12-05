# ChunkShift benchmark harness

End-to-end verification and measurement for ChunkShift:

- connects **real Minecraft protocol clients** (`mineflayer` bots) through the single Velocity proxy;
- drives the ChunkShift **admin API** (mode, reset, load, export);
- records per-worker **MSPT samples**, placement decisions, load state, and time-to-playable;
- writes JSON + markdown evidence under `evidence/`.

The harness is small on purpose and does not modify core, proxy, or worker code.

> **Labeling rule:** every run produced by this tool is a **BOT** run. It is **not** a
> real-player result. By default it is also labeled **single-machine**. A two-machine
> label requires an explicit operator declaration and is still not independently
> verified (`twoMachineVerified=false`). Never present these files as real-player or
> verified two-machine evidence.

## Requirements

| Component | Expected |
| --- | --- |
| Node.js | >= 20 (verified on v24.13.0) |
| Minecraft server | 1.21.11 behind Velocity |
| Proxy | `127.0.0.1:25565`, **offline mode** for bots |
| Admin API | `http://127.0.0.1:8080` |
| Admin token | `runtime/secrets/admin-token.txt` |
| Workers | `worker-a` and `worker-b`, fresh, reachable by the proxy |
| Worker admin | `http://127.0.0.1:8081` and `:8082` (used by the proxy) |

If a local test runtime binds a different Minecraft port or admin port, pass
`--port` and `--admin` explicitly. Always point both at the same deployment.

Mineflayer version: **4.39.0** is pinned in `package.json`. Its tested-version list
includes `1.21.11`, so no version workaround is needed:

```bash
cd tools/bench
npm install
node -e "const v=require('./node_modules/mineflayer/lib/version.js'); console.log(v.testedVersions.join(', '))"
```

## Install and syntax gate

```bash
cd tools/bench
npm install
node --check lib.mjs
node --check verify.mjs
node --check bench.mjs
node --check compare.mjs
```

## 1. One-machine bot verification (quick gate)

Start the proxy, both workers, and the admin API first. Then:

```bash
cd tools/bench
node verify.mjs --host 127.0.0.1 --port 25565 --version 1.21.11
```

Optional overrides:

```bash
node verify.mjs \
  --admin http://127.0.0.1:8080 \
  --token-file ../../runtime/secrets/admin-token.txt \
  --username cs_verify \
  --spawn-timeout 45000 \
  --active-timeout 20000
```

It prints:

- spawn time;
- the worker and session the bot landed on;
- the proxy mode and last placement reason;
- clean disconnect status.

It exits non-zero on connection, spawn, placement, or admin failure. This is the
end-to-end gate: a green `verify` means a real protocol client completed the full
login → placement → ACTIVE path.

## 2. Dry run (validate admin API only)

This never changes mode, never starts load, and never connects a bot:

```bash
cd tools/bench
node bench.mjs --dry-run --admin http://127.0.0.1:8080
```

It validates:

- admin API reachability and JSON shape;
- token resolution;
- both required workers present and `fresh`;
- capacity for the requested bot count;
- the load worker;
- the planned sequence.

It exits non-zero if preflight issues are found. Use it before every benchmark
session and after restarting the proxy.

## 3. Benchmark run

One pinned run:

```bash
cd tools/bench
node bench.mjs \
  --host 127.0.0.1 --port 25565 \
  --mode pinned-a \
  --bots 2 \
  --load-worker worker-a \
  --mobs 600 \
  --load-seconds 90 \
  --warmup 10 \
  --sample 30 \
  --out ../../evidence
```

Adaptive run (same command, mode changed):

```bash
node bench.mjs --mode adaptive --bots 2 --load-worker worker-a \
  --mobs 600 --load-seconds 90 --warmup 10 --sample 30 --out ../../evidence
```

Pinned-b run:

```bash
node bench.mjs --mode pinned-b --bots 2 --load-worker worker-b \
  --mobs 600 --load-seconds 90 --warmup 10 --sample 30 --out ../../evidence
```

The exact sequence:

1. `GET /api/status`; require both workers fresh with `windowTicks >= 20`; print
   hardware, labels, capacities.
2. `POST /api/mode`; verify `status.mode` matches.
3. `POST /api/reset {"worker":"all"}`; verify worker responses, zero active sessions,
   zero pending reservations, and no load before proceeding.
4. `POST /api/load`; reject an inner worker error and wait until `loadActive` **and**
   `loadEntityCount > 0`.
5. Connect N bots with 750 ms stagger; record request→spawn and request→ACTIVE.
6. Warmup, then sample `/api/status` every 1000 ms for `--sample` seconds.
7. Disconnect bots; `POST /api/reset {"worker":"all"}`; `POST /api/export`.
8. Write `evidence/<timestamp>-<mode>-run.json` and `-summary.md`.

The harness aborts and exits non-zero if:

- a required worker is stale, missing, or still warming up (`windowTicks < 20`);
- reset leaves active sessions, pending reservations, or load behind;
- the load request is rejected or never becomes active / never has entities;
- a bot fails to spawn or has no ACTIVE placement;
- a pinned bot lands on the wrong worker, or an adaptive bot lands outside
  `worker-a`/`worker-b`;
- a bot disconnects or is not ACTIVE on its worker at the end of sampling;
- a sample reports a stale worker or the wrong mode;
- export fails.

### Repeat runs

```bash
node bench.mjs --mode adaptive --repeat 2 \
  --mobs 600 --load-seconds 90 --warmup 10 --sample 30 --out ../../evidence
```

Writes one JSON/summary per repeat plus
`evidence/<timestamp>-<mode>-combined-summary.md`. Repeats stop early if a run fails.

### Useful options

| Option | Default | Meaning |
| --- | --- | --- |
| `--host`, `--port` | `127.0.0.1`, `25565` | Velocity endpoint |
| `--version` | `1.21.11` | Protocol version used by bots |
| `--admin` | `http://127.0.0.1:8080` | Admin API base |
| `--token` / `--token-file` | secret file / env | Admin token override |
| `--mode` | `adaptive` | `adaptive`, `pinned-a`, `pinned-b` |
| `--bots` | `2` | Bot count (1–20) |
| `--load-worker` | `worker-a` | Worker that receives the mob load |
| `--mobs`, `--load-seconds` | `600`, `90` | Load request |
| `--warmup`, `--sample` | `10`, `30` | Seconds |
| `--repeat` | `1` | Repeat count (1–10) |
| `--stagger` | `750` | Join stagger in ms |
| `--out` | repo `evidence/` | Output directory |
| `--machine-scope` | `single-machine` | `single-machine` or `two-machine` |
| `--dry-run` | off | Preflight only |

## 4. Compare runs

```bash
cd tools/bench
node compare.mjs \
  ../../evidence/<ts>-pinned-a-run.json \
  ../../evidence/<ts>-adaptive-run.json \
  ../../evidence/<ts>-pinned-b-run.json
```

Optional output file:

```bash
node compare.mjs --out ../../evidence/comparison.md <runs...>
```

The comparison pools every 1 s sample per mode (not just the final snapshot) and
shows placement counts, median/p95 MSPT per hosting worker, p95 over all workers,
time-to-playable median/p95, load entity count, sample count, and failures. It
prints an explicit verdict when adaptive did **not** improve the measurement,
including the case where adaptive simply placed every bot on one worker.

## Labeling results

| Field in run JSON | Meaning |
| --- | --- |
| `classification.clientType` | Always `mineflayer-bot` here |
| `classification.realPlayer` | Always `false` |
| `classification.machineScope` | `single-machine` by default |
| `classification.twoMachineVerified` | Always `false` |
| `classification.note` | Human-readable label |

Rules:

1. **Bot ≠ real player.** Do not cite a bot run as a human-player result.
2. **Single-machine is the default.** Use `--machine-scope two-machine` only when the
   proxy/workers actually run on separate machines; the harness requires two distinct
   worker `machine` labels, but still records the claim as operator-declared and
   unverified.
3. Worker `machine` labels are self-reported telemetry, not proof of physical topology.
4. A run with `outcome != PASS` is diagnostic only.
5. A run where load coverage is false is not loaded-worker evidence.

## Troubleshooting

### Mineflayer protocol / version mismatch

Check the installed tested versions:

```bash
cd tools/bench
node -e "const f=require('./node_modules/mineflayer/lib/version.js'); console.log(f.testedVersions)"
```

- This repo pins **mineflayer 4.39.0**, which lists **1.21.11**. Use
  `--version 1.21.11` for a 1.21.11 server.
- Error like `unsupported protocol version` or an immediate login/configuration
  failure: the server and mineflayer disagree. Verify the server's actual version and
  set `--version` accordingly. Do not claim support that mineflayer does not list.
- As of mineflayer 4.39.0, newer versions (for example 26.x) are **not** supported by
  the tested-version list, even if some protocol data exists. Use a supported server
  version, ViaVersion/ViaBackwards, or a real client. Do not edit the harness to
  pretend a version works.
- `npm install` must be run inside `tools/bench`; the dependency is local to this tool.

### Offline-mode login

- Velocity must run with `online-mode = false` for bot tests.
- The harness always passes `auth: 'offline'`.
- `Failed to verify username` / online-mode error: the proxy is still in online mode,
  or a backend is rejecting offline UUIDs.
- Username must be 3–16 characters, letters/digits/underscore. The harness generates
  unique `csb<tag><n>` names.
- Duplicate usernames cause a disconnect. Wait for the previous bot to leave or use a
  different `--username-prefix`.
- Some servers require the player to be whitelisted even in offline mode.

### Admin API

| Symptom | Likely cause |
| --- | --- |
| `ECONNREFUSED` | Proxy/admin listener not running, or wrong `--admin` |
| `HTTP 401/403` | Wrong/missing `X-Admin-Token`; check `runtime/secrets/admin-token.txt` |
| `HTTP 404` | Wrong base URL, or the proxy does not implement that endpoint yet |
| `missing workers[]` | The URL is not the ChunkShift admin API |
| token not found | Generate the secret, set `CHUNKSHIFT_ADMIN_TOKEN`, or pass `--token-file` |

### Stale workers

`/api/status` shows `fresh=false` with `lastError`. Common causes: worker admin URL
unreachable from the proxy, worker token mismatch, or the worker process is down.
Fix the worker before running; the harness will not benchmark stale telemetry.

A fresh worker that just started can still be warming up: `windowTicks` below 20 means
the MSPT window is not full yet. The harness rejects it in preflight. Wait a few
seconds and retry the dry run.

### Load did not start

`POST /api/load` succeeded but `loadActive` stayed false or `loadEntityCount` stayed 0,
or the proxy reported an inner worker error such as HTTP 409 (worker already busy).
Check the worker plugin's load command/endpoint and the worker console. The harness
verifies that reset cleared the previous load before starting a new one, then aborts
before connecting bots if the load does not become active.

### Bot spawns but never reaches ACTIVE

- The proxy may have no ACTIVE session for the bot's exact player name; check
  `/api/status.sessions`.
- A transfer timeout or backend kick will appear in the run JSON as a failed
  placement and non-zero exit.
- If spawn works but placement lookup stalls, increase `--active-timeout`.

### Load expires during sampling

Keep `--warmup + --sample` comfortably below `--load-seconds` (for example 10 + 30
inside 90). The summary records whether load covered every sample and warns when it
did not.

### Port conflicts

Do not point the harness at a different proxy than the one the admin API controls.
Both the Minecraft port and admin port must belong to the same ChunkShift deployment.
