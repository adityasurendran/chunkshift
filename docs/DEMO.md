# ChunkShift — 90-second live demo + judge Q&A

## Pre-flight (before the timer starts)

- Both workers running; `/api/status` shows `fresh: true` and arena loaded.
- Dashboard open on the projector: `http://LAPTOP:8080/`.
- Admin token pasted into the dashboard.
- Minecraft 1.21.11 client ready with the server entry `LAPTOP:25565`.
- Mob counts calibrated so the loaded worker is visibly slower but still
  answers HTTP. The recorded single-machine run used **600 mobs on Worker A**:
  pinned-A host median was **9.98 ms** versus **0.66 ms** when adaptive sent
  the same session to Worker B. Use the number recorded in
  `docs/RESULTS.md` and state the label (BOT / single-machine unless the Pi was
  actually used).
- Decision log empty or at least at a known point (`chunkshift decisions 5`).
- Do not claim two-machine numbers unless the Pi was actually used in this run.

## 90 seconds

**0:00–0:10 — The setup.**
“This is one Minecraft address. Behind it are two Paper workers. Each one owns
its own world and simulator. The proxy is deciding where each new dungeon
session goes.”

Show the dashboard: Worker A = laptop, Worker B = Pi (or labeled worker). Point
at median MSPT, p95, slots, and “arena loaded.” Show the real client connected
to the same address.

**0:10–0:25 — Judge chooses the victim.**
“Which worker should I make busy?” Load the chosen worker from the dashboard or
console:

```text
chunkshift load worker-a 600 60
```

Show `loadActive`, the mob count, and the real MSPT rising. Say: “This is a
bounded zombie workload in a disposable arena. It expires on its own and reset
is immediate.”

**0:25–0:40 — Pinned baseline.**
Switch to pinned-A (the loaded worker). Connect the client (or a fresh bot).
Show the dashboard/log: the session lands on A, with its measured tick time.
“This is the baseline: new sessions go to the loaded machine.”

**0:40–0:55 — Adaptive.**
Reset the arenas, reload the same worker with the same workload, switch to
adaptive, connect again. Show the decision:

```text
adaptive ... -> worker-b
reason: lowest pressure ... (mspt ..., slots ...)
```

“The new session avoided the loaded worker. The player connected through the
same address; the proxy only changed the destination.”

**0:55–1:10 — Evidence and “the data stays with everyone.”**
Run:

```text
chunkshift export
```

Show the exported JSON/CSV fields: timestamp, session ID, mode, every worker's
measurements and eligibility, selected worker, reason, outcome, handoff time.
Then point at the dashboard’s **Replicated evidence** card: the proxy plus both
worker SQLite mirrors show the same decision count and sequence (current count
on screen; it grows with each session).

“Every worker keeps a full copy in its own SQLite database. If this laptop is
lost, a new proxy recovers the history from either worker. Live sessions are
not migrated; the evidence is.”

If you have 10 extra seconds: stop the proxy, delete/move its local
`decisions.jsonl`, restart, and show the startup recovery line
(“recovered N decision rows from worker-a”). Only do this after the
load/placement demo is already secure.

**1:10–1:23 — Failure mode.**
If the core demo is stable, stop Worker B (or block its telemetry). Wait past
the 4-second stale window, connect again. New sessions avoid B; the decision log
shows “stale telemetry” or “poll failed.” Be explicit: “A player already on B
would disconnect; automatic failover is not claimed. We can explicitly
checkpoint-migrate one player’s inventory/XP to the other arena, but not the
world.”

**1:23–1:30 — Close.**
“ChunkShift lets a small community reuse spare computers as extra dungeon
capacity behind one address. It measures real tick performance, reserves a slot
before redirecting, and logs why every session went where it did. We report
where adaptive helped and where it did not.”

## Judge Q&A

**“What about MultiPaper or Folia?”**
They change one server's world/tick model. ChunkShift makes the *session* the
unit of scale and places it across machines and games behind one address. We
built the control plane rather than forking the server. For one shared writable
world you need a single-writer chunk authority with leases — a subsystem we
would own, not a file-copy loop, and not something we claim today.

**“What if the leader laptop leaves?”**
The live proxy is still a single entry point, so in-flight players disconnect.
But the decision/evidence history is replicated to a full SQLite copy on every
worker. A new proxy pulls that history from any worker at startup; we verified
deleting the local log and recovering all 20 rows. This is data survivability,
not live-session failover.

**“Can this work for Terraria or Hytale?”**
The scheduler is game-agnostic; the adapter is not. Terraria would use TShock
plus the existing Dimensions router. Hytale has native `referToServer` and a
Java plugin API, so it maps naturally, but it is early access and we did not
run it. The pitch claims one verified adapter, not four shallow ones.

**“Why not just use the faster laptop?”**
The laptop is faster, and we report its specs and the Pi's separately. The Pi
still adds session capacity and a second failure domain. The scheduler uses
each worker's configured capacity and measured MSPT instead of assuming equal
machines. The pinned-B control run shows the hardware difference directly. If
the laptop alone meets demand, adaptive placement is not magic; it is useful
when the demand exceeds one machine or when one machine is degraded.

**“Can you move a session that people are already playing?”**
Yes, explicitly, with a small checkpoint: inventory, XP, health/food, selected
slot, and progress tags. The destination is staged before transfer; on failure
the source session stays. We tested a bot with `3 emeralds + wooden sword`
moving A → B. This is not terrain/world migration, and it is not automatic
failover. A dead worker still disconnects its players.

**“How do you stop two players claiming the last slot?”**
The proxy reserves a slot before redirecting. The reservation manager is
synchronized and unit-tested with 32 concurrent starts against capacity 1. The
worker's capacity and the proxy's active + pending counts are both checked. A
failed or timed-out transfer releases the reservation.

**“What happens if telemetry is stale?”**
The worker is unavailable, not “probably fine.” After 4 seconds without a
successful poll, it is ineligible. If no worker is eligible, the player gets a
retry message; we do not guess.

**“How do you know the load is real?”**
The worker reports `loadActive`, `loadEntityCount`, arena loaded chunks, and the
rolling tick duration from Paper's real `ServerTickEndEvent`. The benchmark
aborts if the load did not start or if the worker is stale. We also report the
raw sample rows.

**“Did adaptive actually improve the measurement?”**
In the recorded single-machine bot run, yes: same 600-mob load on A, pinned-A
host median 9.98 ms / p95 10.88 ms; adaptive host median 0.66 ms / p95 0.94 ms.
That is bot/single-machine evidence, not two-machine. The Pi run is unverified.
See `docs/RESULTS.md` for the full caveats. If a run does not improve, we say so
and explain (load not heavy enough, both workers equivalent, or hardware not
saturated).

**“Why offline mode in the demo?”**
So we can reconnect quickly and run bot-driven repeatable measurements without
Microsoft account churn. The proxy is still using Velocity modern forwarding;
the setup script documents switching both sides to online mode for a premium
event.
