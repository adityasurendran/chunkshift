# ChunkShift architecture

## 1. Problem and claim

A small community often has more computers than one Minecraft server can use.
ChunkShift asks a specific question: if a proxy routes each new dungeon session
to the worker with measured spare capacity, does the session stay more
responsive than pinning all sessions to one machine?

The claim under test is:

> ChunkShift measures how busy each Minecraft worker is and sends new dungeon
> sessions to the worker with spare capacity. We test whether that keeps
> sessions responsive compared with putting them all on the same machine.

This is **session distribution**, not a single shared world. Each worker runs
its own Paper server and its own world files. A player connects to one proxy
address and is redirected to exactly one worker for the life of that session.

## 2. Components

### Velocity proxy + `chunkshift` plugin

`ProxyServer` listens on one player-facing port. The plugin:

- polls each worker's embedded HTTP status endpoint;
- owns the `Scheduler` (pure policy) and `ReservationManager` (atomic slots);
- handles `PlayerChooseInitialServerEvent`, `ServerConnectedEvent`,
  `KickedFromServerEvent`, and `DisconnectEvent`;
- logs every terminal placement outcome to `decisions.jsonl`;
- serves the read-only status API/dashboard and token-protected operator API.

### Paper worker + `ChunkShiftWorker` plugin

Each Paper worker:

- owns one dedicated arena world (`chunkshift_arena` by default);
- measures real tick duration with Paper's `ServerTickEndEvent`;
- keeps a rolling ring buffer of tick durations (default 100 ticks = 5 s);
- reports median, p95, mean, TPS, sessions, capacity, arena state, and load;
- exposes `/status`, `/admin/load`, `/admin/reset` on a LAN-only port;
- can spawn a bounded deterministic zombie load in the arena and reset it
  immediately.

The status endpoint is HTTP rather than plugin messaging because idle workers
must be observable when no player is connected. The HTTP server is embedded in
the plugin; there is no separate metrics service or central database. The
optional per-worker SQLite mirror in §9 is an embedded file, not a database
service.

### Shared core

`core/` has no Minecraft dependencies. It contains:

- `Scheduler` — deterministic, unit-tested placement policy;
- `ReservationManager` — capacity-checked, time-limited slot claims;
- `RollingTickWindow` — median/p95/mean over recent ticks;
- `WorkerStatus`, `WorkerState`, `Eligibility`, `PlacementDecision` — wire/log
  DTOs shared by both plugins.

## 3. Session lifecycle

### New session

1. Velocity finishes login and fires `PlayerChooseInitialServerEvent`.
2. The proxy plugin takes an in-process coordinator lock.
3. If no worker has fresh telemetry, it performs a bounded synchronous refresh.
4. It builds active counts from its own session registry and pending counts from
   `ReservationManager`.
5. `Scheduler.choose(...)` returns the selected worker or a precise reason why
   none is eligible.
6. The coordinator asks `ReservationManager.reserve(...)` for the selected
   worker **before** redirecting. The reservation atomically checks
   `activeSessions + pendingReservations < capacity`.
7. It sets the initial Velocity server. Velocity performs the normal backend
   connection and modern-forwarding handshake.
8. `ServerConnectedEvent` confirms the session, releases the reservation, logs
   `CONNECTED` with handoff time, and sends the player a short status message.

### Transfer fails or times out

- If the backend connection fails, Velocity fires `KickedFromServerEvent`. In
  Velocity 3.5.1 the first backend attempt reports
  `kickedDuringServerConnect() == false` because `connectedServer` is still
  null. ChunkShift therefore treats any `PENDING` session kick as a transfer
  failure.
- Adaptive mode releases the failed reservation and retries **once** on another
  eligible worker, excluding the failed one. Pinned mode returns a clear retry
  message.
- A periodic sweep runs every 500 ms. A `PENDING` session past
  `transferConfirmTimeoutMs` (default 12 s) releases its reservation, logs
  `TRANSFER_TIMEOUT`, and disconnects with a retry message.
- `DisconnectEvent` before confirmation releases the reservation and logs
  `PLAYER_LEFT_BEFORE_CONNECT`.

### Existing session

Existing sessions stay on their assigned worker. If the worker dies:

- `KickedFromServerEvent` logs `WORKER_DISCONNECT`;
- the player is disconnected with: “Your dungeon worker went offline. Existing
  sessions are not migrated; reconnect to start a new session.”

The core build does not migrate an active session. The optional checkpoint
stretch goal is described in §9.

## 4. Placement policy

### Inputs

For worker `w` at time `now`:

- `fresh` — last successful status poll is at most `staleAfterMs` old;
- `capacity` — configured session slots for that worker (not assumed equal);
- `activeSessions` — confirmed proxy sessions currently on that worker;
- `pendingReservations` — reserved but not yet confirmed slots;
- `usedSlots = activeSessions + pendingReservations`;
- `msptMedian` — median of the recent tick-duration window.

The worker's own Paper player count (`paperSessions`) is reported for
verification, but the proxy's session registry is authoritative for placement.
This avoids a polling lag where a just-connected player is not yet visible to
the next placement decision.

### Eligibility

A worker is eligible when:

- status is fresh and the last poll did not fail;
- the reported telemetry snapshot is still advancing (a worker that answers
  HTTP but whose main thread stopped publishing is treated as stale);
- the rolling tick window is warm (`windowTicks ≥ minWindowTicks`, default 20);
- `capacity > 0`;
- `usedSlots < capacity`;
- in adaptive mode, `msptMedian ≤ maxMspt` (default 45 ms).

Pinned modes deliberately do **not** apply the MSPT eligibility cap. Otherwise
the pinned-overloaded run would fail instead of showing the degradation the
benchmark is trying to measure. Pinned still requires fresh telemetry and a
free slot.

### Adaptive score

```
pressure = utilizationWeight × (usedSlots / capacity)
         + msptWeight        × min(msptMedian / maxMspt, msptScoreCap)
```

Defaults: `utilizationWeight=0.65`, `msptWeight=0.35`, `maxMspt=45`,
`msptScoreCap=2.0`, `minWindowTicks=20`.

Lower pressure wins. This combines two independent signals:

- **occupancy** spreads sessions across workers even when both are idle;
- **measured tick time** reacts to injected load and hardware differences.

Tie-break: pressure, then utilisation, then worker id ascending. The tie-break
is deterministic and unit-tested. There is no random choice.

### Why median MSPT

A single slow tick (GC pause, chunk save) should not dominate a placement. The
worker keeps a fixed window of the last 100 real tick durations and publishes
the median and p95. Placement uses the median; p95 is retained for evidence and
for spotting tail latency. The window is short (about 5 s at 20 TPS), so the
operator's load starts affecting decisions quickly.

### Pinned modes

`pinned-a` and `pinned-b` are the same coordinator path with a target override.
If the target is fresh and has a free slot, the player is placed there even if
its median MSPT is very high. If the target is stale or full, the player gets a
clear error; pinned mode does not silently fall back, because that would
contaminate the comparison.

## 5. Reservations and concurrency

The coordinator holds a lock around “read counts → choose → reserve” for the
short decision window. `ReservationManager` is additionally synchronized and
tested with 32 concurrent starts against a capacity of 1; exactly one succeeds.

A reservation is released by:

- confirmation on connect;
- explicit release on failed transfer/retry;
- timeout/expiry sweep;
- player disconnect before confirmation.

The worker API does not hold its own reservation state. The proxy is the only
player entry point (backend ports are LAN-only), so it is the authoritative
capacity owner. This keeps the protocol small and avoids two reservation
authorities disagreeing during a partial failure.

If no worker is eligible, the proxy logs the detailed reason and then uses a
short-lived `PROBE` connection to a registered worker purely to make Velocity
deliver a normal backend-kick/disconnect packet (instead of a bare TCP reset).
A probe never takes a reservation and is never counted as a dungeon session; it
is removed immediately on connect, kick, or timeout. If no registered worker
exists at all, Velocity's standard no-available-servers message is the only
fallback.

## 6. Telemetry and health

Every worker exposes:

```
GET /status  (X-ChunkShift-Token)
{
  workerId, label, machine, serverName,
  minecraftVersion, paperVersion, javaVersion, os, arch,
  availableProcessors, maxMemoryMb, capacity, activeSessions,
  tps, msptMean, msptMedian, msptP95, windowTicks,
  arenaLoaded, arenaChunksLoaded,
  loadActive, loadEntityCount, loadRemainingMs,
  mirrorEnabled, mirrorReady, mirrorDecisionCount, mirrorLatestSeq, mirrorDbSizeBytes,
  uptimeSec, reportedAtEpochMs
}
```

The proxy polls every 1 s with a short timeout. A failed poll stores the last
known snapshot for display but marks the state as failed; a stale timestamp
older than 4 s makes the worker ineligible. This is an explicit requirement:
stale telemetry is unavailable, not “probably fine.”

The dashboard shows both proxy-side sessions and Paper-side players, so an
observer can see when they disagree during a handoff. It also shows last poll
age, last error, pressure, load state, arena chunks, CPUs, and memory.

## 7. Arena and load generator

Each worker has its own world directory. The worker plugin creates a small
void/flat `chunkshift_arena` world with:

- a 25×25 stone-brick arena room;
- a central “Chunk Core” objective;
- forced-loaded chunks around the center;
- mob spawning off, daylight cycle off, weather cycle off, fire tick off,
  random tick speed 0, keep-inventory on.

A new player is teleported to the arena spawn and receives a short objective
message. Players are made invulnerable in the disposable arena so the operator's
hostile load cannot kill the session being measured; the arena is not a public
survival server. Reset restores its blocks and removes tagged load entities.

The load command (`POST /admin/load`) spawns a fixed count of zombies in a
fixed grid, tagged `chunkshift_load`, non-persistent, with AI enabled and no
drops. The chunk area is force-loaded so the mobs tick even with zero players.
The load stops automatically after `seconds`, and `/admin/reset` kills all
tagged entities and restores the arena immediately. `maxMobs` is configured per
worker; the proxy also validates the request range. The status endpoint exposes
`loadActive`, `loadEntityCount`, and `remainingMs` so the benchmark can verify
that the workload actually started and is ticking.

This is a synthetic, bounded workload in a disposable world. It must never be
pointed at a public server.

## 8. Security and secrets

- Velocity modern forwarding is enabled; Paper and Velocity share
  `forwarding.secret` generated at bootstrap and gitignored.
- Paper `online-mode=false`, Velocity `online-mode=false` for the LAN/bot demo.
  For a premium event, set both to true and keep
  `proxies.velocity.online-mode` in sync.
- Backend ports `25566`/`25567` and worker admin ports `8081`/`8082` are for the
  trusted LAN / private overlay only. Do not port-forward them.
- Control endpoints require `X-Admin-Token` or `Authorization: Bearer`.
  Read-only status is public on the LAN so judges can watch without a token.
- Tokens are generated into `runtime/secrets/` and injected as environment
  variables. They are never committed. The dashboard stores the token in
  `sessionStorage`, not in a URL.

## 9. Decentralized evidence (every worker keeps a copy)

The proxy’s local `decisions.jsonl` is still the fast path, but it is no longer
the only copy. Every terminal decision is assigned a monotonic `seq` and a
deterministic `eventId`, then replicated to every worker’s SQLite database
(`chunkshift-state.db`). The worker exposes:

- `GET /mirror/summary` — count, latest seq, DB path/size,
- `GET /mirror/decisions?after=N&limit=N` — rows for recovery,
- `POST /mirror/decisions` — idempotent batch upsert.

The proxy pushes missing rows every 2 seconds and pulls newer rows if a worker
is ahead. On startup it pulls the full history from every reachable worker
before serving the admin API. The dashboard shows the proxy’s local count and
each worker’s SQLite count/seq, so “the data is on every PC” is visible, not
just a claim.

If the proxy’s local JSONL is deleted while it is running, an operator can call
`POST /api/state/recover` (or `scripts/state-recover.ps1`) to rebuild it from
the worker copies.

This is **not** live-session migration and **not** a consensus database. It is
evidence/session-metadata replication with a single active proxy. See
[DECENTRALIZED_STATE.md](DECENTRALIZED_STATE.md).

## 10. Game adapter boundary

The scheduler is game-agnostic. Minecraft is the verified adapter because
Velocity provides handoff and Paper provides tick telemetry. Terraria would use
TShock telemetry plus the existing Dimensions router; Hytale would use a server
plugin plus native `referToServer`. Those are documented, not claimed as
working. See [ADAPTERS.md](ADAPTERS.md).

## 11. Explicit checkpoint migration

A small checkpoint transfers inventory, XP, health/food, selected slot, and
progress tags between otherwise identical arenas:

1. operator runs `/chunkshift migrate <player> <worker>` (or `POST /api/migrate`);
2. proxy validates the source session and destination freshness/capacity;
3. proxy reserves the destination and captures the source checkpoint;
4. destination writes the checkpoint to disk and acknowledges staging;
5. proxy asks Velocity to transfer the player;
6. destination applies the checkpoint on join and deletes the staged file;
7. only after `ServerConnectedEvent` does the proxy update the session record
   and release the destination reservation.

Failure behavior: a destination kick/timeout clears the staged checkpoint,
releases the reservation, and leaves the source session active. A staged file
older than five minutes is discarded so a proxy crash cannot apply an old
checkpoint to a much later join. The checkpoint is idempotent per file/UUID.

This is **not** world migration. Terrain, mobs, block changes, and world files
stay on the worker. If the requirement is one shared, constantly updated world,
use MultiPaper or a single-writer world service; live-syncing Paper region files
is unsafe. See [MIGRATION.md](MIGRATION.md) and
[WORLD_SHARING.md](WORLD_SHARING.md).

## 12. Why not MultiPaper / Folia / one faster laptop?

- **MultiPaper** is for scaling one shared world across nodes with synchronized
  chunks and player ownership. ChunkShift solves a different problem: independent
  dungeon sessions behind one proxy. It deliberately avoids shared-world
  consistency, cross-node chunk ownership, and a database.
- **Folia** is Paper's regionized multithreaded server. It changes how one
  server ticks many regions; it does not give a single address two physical
  machines with independent dungeon sessions.
- **Why not just the laptop?** The laptop has more capacity (i9-13900HK, 20
  logical processors, ~64 GB) than the Pi 5 (8 GB). The scheduler reports and
  uses each worker's configured capacity; it does not pretend the machines are
  equal. The Pi adds real session capacity and a second failure domain. The
  benchmark includes a pinned-B control so the Pi's hardware difference is
  visible rather than hidden in an average.
- **Can you move a session people are already playing?** Yes, explicitly, via
  the small checkpoint path; it moves player state between identical arenas, not
  terrain. A worker loss still disconnects its players; automatic failover is
  not claimed.
