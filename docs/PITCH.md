# ChunkShift — exhibition pitch notes

These are speaker notes and content beats, not a mandatory word-for-word
script. Keep the live interaction longer than the slides.

## One sentence

> **ChunkShift turns spare computers into extra Minecraft dungeon capacity behind one address, places each new session on the worker with the most measured headroom, and leaves a full copy of the evidence on every machine.**

## The four things the audience should remember

1. **One address, many machines.** Players never see the workers.
2. **Measured, not guessed.** Placement uses real tick time, slot capacity, and freshness; stale telemetry is unavailable.
3. **The judge controls the experiment.** Load a worker, switch pinned vs adaptive, and watch the destination change.
4. **The data does not live on the leader alone.** Every worker has a full SQLite copy; the proxy recovers from any worker.

## 3-minute structure

### 0:00–0:25 — Hook

“A small Minecraft community usually has more computers than its server can use. One Paper server is stuck on one machine while other laptops, lab PCs, or Raspberry Pis sit idle. ChunkShift asks: what if new dungeon sessions could use that spare capacity without players changing addresses?”

### 0:25–0:55 — Idea

“We built a Velocity proxy with two Paper workers. Each worker runs its own world and arena. A small scheduler reads each worker’s rolling tick time and slot usage, reserves a destination before redirecting, and logs why it chose that worker. Pinned and adaptive modes use the same handoff path, so the comparison isolates placement.”

Show: `one client address → Velocity + scheduler → Worker A / Worker B`.

### 0:55–1:50 — Live judge interaction

Ask the judge which worker to load. From the dashboard:

1. Load the chosen worker with 600 mobs.
2. Pin new sessions to the loaded worker; connect a client; show where it lands and its MSPT.
3. Reset, reload, switch to adaptive; connect again; show the decision reason and the other worker.
4. Export the decision row.

If the judge picks B, the reverse-direction result is already recorded: adaptive
then chooses A.

### 1:50–2:25 — Evidence

“Same arena, same 600-mob load, same session path, one bot per run: pinned to A
gave a 9.98 ms hosting median and 10.88 ms p95. Adaptive sent the session to B:
0.66 ms median, 0.94 ms p95. Loading B instead moved the session to A, so the
destination follows the measured load.

These are bot, single-machine measurements because both workers ran on the
laptop. The Pi deployment is built and documented but was not executed; the
physical two-machine run is the remaining validation.”

### 2:25–2:45 — “The data stays with everyone”

Point at the dashboard’s **Replicated evidence** card:

“Every worker keeps a full SQLite copy of the decision history. We deleted the
proxy’s local log and recovered all 21 rows from a worker on restart. This is
evidence survivability, not live-session failover; players on a dead proxy
still disconnect.”

### 2:45–3:00 — Impact and close

“Schools, clubs, LAN parties, and game jams already have computers in the room.
ChunkShift lets them pool those machines for independent dungeon or minigame
sessions instead of buying one bigger box. The address stays stable; the
compute is elastic, and the evidence survives the leader.”

Close:

> “One address, many machines, a measured reason for every placement, and a copy of the data on every PC.”

## What to put on screen

At most three visuals:

1. **Architecture diagram** — one address → proxy/scheduler → two workers.
2. **Live dashboard** — two worker cards, MSPT/slots/load, last decision, replicated evidence.
3. **One evidence table** — pinned-A vs adaptive vs pinned-B, with **BOT / SINGLE-MACHINE** visible.

Keep the Pi board on the table, but do not imply it already ran. Say “this is the
target for the remaining two-machine run.”

## The multi-game line

> “The scheduler is game-agnostic. Minecraft and Terraria are verified adapters:
> Terraria runs a real TShock plugin with sustained load and load-aware placement,
> and Dimensions runs in front of it. Hytale has a tested HMAC referral library;
> its native plugin isn’t run yet because there’s no Hytale server here. We don’t
> claim the Hytale runtime.”

Terraria and Hytale details are in [ADAPTERS.md](ADAPTERS.md).

## Q&A one-liners

**“What about MultiPaper or Folia?”**
They scale one shared world or one server’s ticking; we make the *session* the
unit of scale and place it across machines and games. A single shared writable
world needs a single-writer chunk authority with chunk leases — that’s a
subsystem we’d build, not a file-copy loop. Live-syncing Paper region files
corrupts the world, so we don’t do it and don’t claim it.

**“Why not just use the faster laptop?”**
More capacity, but finite and one failure domain. We report and use each
worker’s capacity separately; the Pi is the second failure domain and the
hardware control.

**“Can you move a session people are already playing?”**
Yes, explicitly, as a small checkpoint: inventory, XP, health/food, selected
slot, and progress tags. The destination is staged before transfer; on failure
the source session stays. We tested `3 emeralds + wooden sword` from A to B.
This is not terrain/world migration, and it is not automatic failover.

**“How do you stop two players claiming the last slot?”**
Proxy-side reservation before redirect, synchronized and unit-tested with 32
concurrent starts against capacity 1.

**“What happens when a worker dies?”**
Stale telemetry is unavailable; new sessions avoid it. Existing sessions
disconnect with a clear message.

**“What if the leader laptop leaves?”**
Live players disconnect; the decision/evidence history survives in every
worker’s SQLite mirror and a new proxy recovers it.

**“Did adaptive actually help?”**
Yes in the recorded single-machine bot run: 9.98 ms → 0.66 ms hosting median.
Adaptive matching pinned-B is expected because both chose the idle worker; the
load-B run proves the choice follows the load. We do not claim a two-machine
result.

**“Terraria/Hytale?”**
Terraria is a verified adapter: real TShock plugin, sustained load, and
load-aware placement across two live servers, with Dimensions running as the
transport. Hytale has a tested HMAC referral library; the native plugin is not
run (no Hytale server/license here).

## What not to say

- “Two-machine benchmark” unless it was actually run.
- “Real-player result” for the bot runs. The real client join is separate and had no injected load.
- “Live migration” or “seamless failover.”
- “We scale one Minecraft world.” We distribute independent sessions.
- “We route Terraria clients through Dimensions.” Dimensions runs and is
  configured, but no client handshake was completed here.
- “We support Hytale.” Only the referral protocol is verified; the server plugin
  is not run.
- “We are a distributed database.” We replicate evidence, not transactions.

## The emotional frame

> “The computers are already in the room. ChunkShift makes them usable — and
> keeps the evidence on every one of them.”

That is the Imagined pitch: not a bigger server, but a more resilient use of the
machines a community already owns.
