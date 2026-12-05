# Results

> **Read the labels.** Every row below must say whether it is a real two-machine
> measurement, a single-machine measurement, a bot-client measurement, or
> unverified. Sample/simulated numbers are never “measured.”

## Hardware used

| Machine | Role | CPU | RAM | OS / Java | Notes |
|---|---|---|---|---|---|
| GMKtec NucBox K10 (laptop-class mini PC) | Proxy + Worker A | Intel Core i9-13900HK, 14 cores / 20 logical processors | ~64 GB (68,480,249,856 bytes) | Windows 11 Pro 26300; Temurin 21.0.10 | Local build/test machine |
| Raspberry Pi 5, 8 GB | Worker B | ARM Cortex-A76 quad-core (expected) | 8 GB (expected) | Debian 13 (SSH banner); exact Java version **unverified** | Reachable on the LAN/tailnet; already runs Paper 26.2 on `25565` (implies a recent Java runtime), but SSH key auth was rejected and no password was available. ChunkShift was **not** deployed there; two-machine results are **UNVERIFIED**. Exact addresses are kept out of this public repository. |

The Pi already runs a Paper 26.2 server on port `25565`. ChunkShift Worker B
uses `25567` and `8082`; the existing server is not touched.

ARM64 note: the Pi host already runs Paper 26.2 (ARM64 Debian), and the pinned
Velocity 3.5.1 jar ships `linux_aarch64` cipher/compression natives. The pinned
Paper 1.21.11 ChunkShift Worker B was **not executed on the Pi**, so ARM64
end-to-end behavior remains unverified even though the platform is plausible.

## Verification status

| Check | Status | Evidence |
|---|---|---|
| Scheduler unit tests (tie-break, stale, full, pinned, reservations, rolling window) | **PASS (local)** | `./gradlew test` (21 tests; generated report is not committed) |
| Velocity plugin loads and polls two workers | **PASS (local, fake status)** | proxy console + `/api/status` |
| Dashboard and operator API | **PASS (local)** | `/api/status`, `/api/mode`, `/api/export` |
| Select → reserve → redirect → failed-transfer logging/retry | **PASS (local, real protocol login, unreachable backends)** | `evidence/development-transcripts.md`; both backends down, retry attempted |
| Two real Paper backends through one proxy, real bot spawn | **PASS (local, bot)** | `evidence/*-run.json`; bot spawned in Worker A/B arena |
| Real Minecraft 1.21.11 client through one address | **PASS (local, real client)** | `evidence/real-client-join.txt`; `RealClient -> worker-b`, adaptive; offline auth |
| New session avoids a stopped worker | **PASS (local, bot, manual)** | Worker B stopped; `evidence/development-transcripts.md` shows Worker A with “among 1 eligible” |
| Explicit checkpoint migration | **PASS (local, bot)** | `evidence/migration.txt`: inventory preserved, session moved A→B, checkpoint applied/deleted |
| Interrupted migration rollback | **PASS (local, bot)** | `evidence/migration-failure.txt`: destination staged but its backend was down; source stayed active, inventory intact, target checkpoint cleared |
| Every worker keeps a full SQLite decision mirror | **PASS (local)** | 20 rows / seq 20 on proxy, worker-a, and worker-b |
| Adaptive distribution of two live sessions | **PASS (local, bot, manual)** | `Dist1 -> worker-a`, `Dist2 -> worker-b`; both ACTIVE in the arena (development transcript, not benchmark JSON) |
| Pinned-A and pinned-B placement | **PASS (local, bot)** | 1/1 placement as expected |
| Bounded mob load and real MSPT under load | **PASS (local, bot)** | 600 mobs, `loadActive` true, 600 entities at sample start/end |
| Physical two-machine adaptive benchmark | **UNVERIFIED** | requires Pi SSH/deploy |

## Benchmark protocol (as run)

Three runs, same arena, game settings, workload, warm-up, sample duration, and
scripted session starts:

1. **Pinned A** — load Worker A; new sessions forced to A.
2. **Adaptive** — same load on A; new sessions follow the scheduler.
3. **Pinned B** — same load on A; new sessions forced to B (hardware control).

For each run record:

- load worker and mob count, verified `loadActive`/`loadEntityCount`;
- warm-up seconds and steady sampling seconds;
- number of sessions, where each landed;
- hosting worker's median and p95 MSPT over the steady window;
- both workers' MSPT (so an idle worker cannot hide an overloaded one);
- request-to-spawn and request-to-active time (bot clients only; label as such);
- decision-log rows exported to `evidence/`.

## Measured results

Run date: 2026-12-05. Label: **BOT / SINGLE-MACHINE** (Mineflayer protocol
clients; both Paper workers on the same laptop). Same arena, 600-mob load on
Worker A, 90 s load window, 10 s warm-up, 20 s steady sample (21 status polls),
one bot per run. Raw files are in `evidence/`.

| Run | Placement | Host median MSPT | Host p95 MSPT | Other worker median | Request→ACTIVE | Outcome |
|---|---|---:|---:|---:|---:|---|
| Pinned A | 1/1 → Worker A | **9.98 ms** | 10.88 ms | 0.20 ms (B) | 6837 ms | PASS |
| Adaptive | 1/1 → Worker B | **0.66 ms** | 0.94 ms | 7.60 ms (A) | 4702 ms | PASS |
| Pinned B | 1/1 → Worker B | **0.50 ms** | 0.52 ms | 8.34 ms (A) | 1287 ms | PASS |

“Host” is the worker that hosted the session. “Other worker median” is the
median of the same per-second `msptMedian` samples on the non-hosting worker, so
an idle worker cannot hide the loaded one. Source summaries:

- `evidence/2026-12-05T14-25-33-227Z-pinned-a-run-summary.md`
- `evidence/2026-12-05T14-26-20-393Z-adaptive-run-summary.md`
- `evidence/2026-12-05T14-27-03-785Z-pinned-b-run-summary.md`

### Adaptive responds to which worker the operator loads

A fourth run changed only the load target: **600 mobs on Worker B**, same
adaptive mode, 10 s warm-up / 15 s sample. The new session landed on **Worker A**
and A's sampled median was **0.54 ms** (p95 0.71 ms) while loaded B sampled
6.48 ms (p95 6.87 ms); 16/16 valid samples, load verified at 600 entities. This
is the live-demo mechanism: the judge chooses the loaded worker and the adaptive
destination moves to the other one. It is still BOT / SINGLE-MACHINE.

Evidence: `evidence/2026-12-05T14-36-22-157Z-adaptive-run.json` and summary.

### Real client check

A vanilla Minecraft 1.21.11 client was launched with the installed client jar
and quick-play multiplayer args, connected to `127.0.0.1:25565`, and reached
Worker B in adaptive mode. The client log shows the ChunkShift arena messages
and “RealClient joined the game”; `/api/status` showed the session ACTIVE on
`worker-b`. This was a **real client / single-machine** check with a dummy
offline session and no injected load. Transcript:
`evidence/real-client-join.txt`.

### Checkpoint migration check

A bot with `3 emeralds + wooden sword` was migrated from Worker A to Worker B
with `/api/migrate`. The same session ID became ACTIVE on B, the inventory was
identical, the destination applied and deleted the staged checkpoint, and the
proxy logged `MIGRATED` after destination connection. Transcript:
`evidence/migration.txt`. This is **not** world migration and not a two-machine
result; see [WORLD_SHARING.md](WORLD_SHARING.md).

### Terraria adapter check

A real TShock 6.2.1 server (Terraria 1.4.5.8) ran the adapter plugin
(`adapters/terraria`) and reported the shared `WorkerStatus` shape on `:7781`.

- **Load:** `POST /admin/load {mobs:190}` held 190/190 slimes for the window.
  Per-update processing time (CPU-derived, because the 60 fps loop caps the
  wall interval) rose from ~0.65 ms idle to ~2.78 ms median under load, p95
  ~5.64 ms. `evidence/terraria-load.txt`.
- **Placement:** a second TShock worker (`:7782`) plus the new
  `terraria-adapter` module. The adapter selected `terraria-b`, then switched
  to `terraria-a` after 190 slimes were loaded onto B (score 3.07 → 14.30).
  `evidence/terraria-placement.txt`; 5 placement unit tests pass.
- **Transport:** Dimensions 7.2.0 started with a two-backend config, listened
  on 7776, and served REST status on 7880. `evidence/terraria-dimensions.txt`.
- **Not verified:** a full Terraria client handshake through Dimensions (no
  client installed), safe mid-session world switching, and two-machine runs.

### Hytale referral check

`hytale-adapter` implements HMAC-SHA256 referral tokens (base64url payload +
signature) with expiry, destination pinning, constant-time comparison, and a
single-use nonce store. Seven JUnit tests pass: valid token accepts; tampered
payload, wrong secret, expired token, wrong destination, replay, and malformed
tokens all reject. `evidence/hytale-referral.txt`.

The native Hytale plugin (`PlayerRef.referToServer`) is **not compiled or run**:
there is no Hytale server, license, or Java 25 runtime on this machine. The
adapter is a verified protocol library, not a working Hytale integration.

### Decentralized evidence check

After the replication feature was added, both workers had a local SQLite mirror:

```
proxy      20 rows, latest seq 20
worker-a   20 rows, latest seq 20
worker-b   20 rows, latest seq 20
```

The proxy was then stopped and its local `decisions.jsonl` was moved away. On
restart:

```
[state] recovered 20 decision row(s) from worker-a
```

The proxy recreated its local log with 20 rows. A later test deleted the local
JSONL while the proxy was running; `scripts/state-recover.ps1` rebuilt **21
rows** from the worker mirrors and recreated the file. This proves leader-loss
**evidence recovery**, not live-session failover. Details and limits:
`docs/DECENTRALIZED_STATE.md`.

### What this does and does not show

- **Does:** with the same 600-mob load on Worker A, adaptive placement avoided A
  and the hosting worker's median sampled MSPT was 0.66 ms versus 9.98 ms when
  pinned to A. P95 was 0.94 ms versus 10.88 ms. All three core runs verified
  `loadActive=true` and 600 entities at sample start/end.
- **Does:** the choice is not hard-coded to B. Loading Worker B instead made
  adaptive place the new session on Worker A (0.54 ms on A versus 6.48 ms on
  loaded B).
- **Compare verdict:** `evidence/comparison.md` says adaptive improved pooled
  p95 all-worker MSPT by 1.5% versus the best pinned mode (pinned-B, the idle
  same-hardware worker), which is essentially noise. The larger, relevant
  comparison is host median versus pinned-A: 9.98 ms → 0.66 ms. We quote both
  and do not claim a broad multi-player speedup.
- **Does not:** prove a two-machine result. Both Paper workers were processes on
  the same laptop, so the pinned-B row is a same-hardware no-load control, not a
  Raspberry Pi hardware control. The Pi run is **UNVERIFIED**.
- **Does not:** establish a stable request→ACTIVE latency claim. The 6837 ms
  pinned-A arrival includes first-join chunk/world work and n=1; it is reported,
  not treated as a scheduler effect.
- **Does not:** show behavior with many simultaneous players. The unit tests
  cover concurrent reservation capacity; the live benchmark used one bot.

## Interpretation

- With Worker A loaded, adaptive avoided A: hosting median fell from **9.98 ms**
  (pinned-A) to **0.66 ms**, and hosting p95 fell from **10.88 ms** to
  **0.94 ms**. This is the observed single-machine bot result, not a general
  speedup claim.
- Adaptive matching pinned-B (0.66 ms vs 0.50 ms) is expected: both chose the
  idle worker. The load-B run is the reverse-direction proof that the choice
  follows the measured load rather than a hard-coded worker.
- Report per-worker numbers. A global average across an idle and a loaded
  worker is misleading.
- Pinned-B in this run is a same-hardware, no-load control. It is **not** the
  Pi hardware control; the physical two-machine comparison remains unverified.
- n=1 per mode; request→ACTIVE includes first-join world/chunk work and should
  not be read as a scheduler-only latency claim.

## Raw artifacts

The included `evidence/` contains:

- `*-run.json` — metadata, worker snapshots, per-second samples, placements,
  time-to-playable;
- `*-summary.md` — human-readable summary;
- `decisions-*.json` / `decisions-*.csv` from the proxy export.

New `evidence/` runs are gitignored; the final run files and transcripts were
force-added for this submission. The included evidence also contains
`real-client-join.txt`, `decentralized-state.txt`, and
`development-transcripts.md`.

## Two-machine test (unverified)

Exact commands are in [TWO-MACHINE.md](TWO-MACHINE.md). Until that run is
executed on the Pi, do not describe any result as two-machine. The intended
labels are:

- `MEASURED (two-machine)` — real laptop Worker A + real Pi Worker B + real
  client/bot through one proxy.
- `MEASURED (single-machine)` — both workers on the laptop.
- `BOT` — Mineflayer client, not a human client.
- `UNVERIFIED` — command exists but was not executed.
