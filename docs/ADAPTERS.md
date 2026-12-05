# Multi-game adapters: Terraria, Hytale, and generic workers

ChunkShift’s core is a capacity-aware **session router**, not a Minecraft-only
plugin. The current, verified adapter is Minecraft (Velocity + Paper). This
document describes what a real Terraria or Hytale adapter would use, and what
must not be claimed until it is actually run.

## The adapter boundary

Reusable core:

- worker registry, freshness, and health;
- rolling performance window;
- capacity, reservations, and deterministic placement;
- decision log, SQLite mirrors, recovery, dashboard, exports;
- benchmark harness and evidence format.

Per-platform adapter:

| Concern | Minecraft (implemented) | Terraria | Hytale |
|---|---|---|---|
| Initial handoff | Velocity initial server/transfer | Dimensions proxy routing | native `PlayerRef.referToServer` |
| Mid-session move | not in core | Dimensions can switch worlds | referral packet / QUIC proxy |
| Auth/forwarding | Velocity modern forwarding | proxy/TShock policy | Hytale JWT/auth mode |
| Tick/health source | Paper `ServerTickEndEvent` | TShock update/tick timing | server plugin metrics |
| Player capacity | proxy session count + Paper players | TShock player list | plugin player list |
| Load generator | tagged zombies | mob/event workload | NPC/entity workload |
| Reset | arena rebuild | world/event cleanup | instance/entity cleanup |

A useful internal shape is:

```java
interface GameAdapter {
    String id();
    List<WorkerView> observe();
    Handoff reserveAndPrepare(SessionRequest request, WorkerView destination);
    void release(SessionRequest request);
    LoadResult load(WorkerView worker, LoadSpec spec);
    void reset(WorkerView worker);
}
```

The scheduler does not need to know which game produced the `WorkerView`.

## Terraria

The ecosystem already has the hard part:

- **Dimensions** is a Terraria routing/load-balancing proxy. It routes new
  clients to a backend, tracks player counts, supports server groups, and can
  switch players between worlds.
- **TShock** provides the server plugin API, player/capacity data, REST, and
  world commands.

A realistic ChunkShift Terraria adapter:

1. TShock plugin measures update/tick time, players, capacity, and arena state.
2. It exposes a worker status endpoint in the same `WorkerStatus` shape.
3. ChunkShift chooses the worker by measured headroom, not just player count.
4. A Dimensions controller/adapter applies the routing decision (or a small
   patch to Dimensions if it lacks a control hook).
5. A TShock command injects a bounded mob/event load and resets it.

What not to do: write a new Terraria protocol proxy from scratch. Dimensions
already handles login/world switching; a hackathon should integrate rather than
reimplement it. Initial TCP placement is easier than safe mid-session switching,
but still not a 24-hour add-on.

## Hytale

Hytale is a better architectural fit than Terraria because it has native
multiserver mechanics:

- `PlayerRef.referToServer(host, port, payload)` transfers a connected player.
- The client opens a new QUIC connection to the target.
- Hytale uses QUIC/UDP (default port 5520), not TCP.
- Servers run on Java 25 and expose a Java plugin API.
- Proxies such as Numdrassl and Lineage exist, but the ecosystem is early
  access and APIs are still moving.

A realistic adapter:

1. Hytale server plugin reports tick health, players, capacity, arena state.
2. On join, it asks the scheduler for a destination.
3. It calls `referToServer` with a signed/opaque payload containing the
   session/placement context.
4. The destination verifies the payload, prepares the arena, and confirms.
5. A plugin command injects/resets a bounded NPC/entity load.

The referral payload is passed through the client and can be tampered with.
The official guidance is to sign it (for example HMAC with a shared secret) and
verify at the destination. That is the same trust boundary as Minecraft’s
modern forwarding secret, but the payload is application-defined.

What not to claim: that ChunkShift is a Hytale proxy or that referral has been
tested here. It has not. Hytale was not installed or run on this machine.

## Generic workers and “normal databases”

If “normal databases” means **ChunkShift’s own state**, this build now uses
SQLite on every worker and can recover from any worker; see
[DECENTRALIZED_STATE.md](DECENTRALIZED_STATE.md). A Postgres-backed mirror is a
possible future backend for multi-proxy writes, but it adds a central service
and a consistency problem.

If “normal databases” means **load-balancing database connections**, that is a
different product. Database routing needs read/write splitting, transaction
affinity, pool saturation, replication lag, and query latency. PgBouncer,
ProxySQL, or a query router already solve that. ChunkShift’s “session” model
does not map cleanly to database transactions, and the demo should not conflate
the two.

If it means **generic dedicated servers**, the core can accept an HTTP worker
agent that reports CPU, memory, latency, and capacity and exposes a handoff
hook. The game-specific handoff remains the adapter’s job.

## Pitch wording

Use:

> “The control plane is game-agnostic. Minecraft is the verified adapter.
> Terraria maps to TShock plus the existing Dimensions router. Hytale maps to a
> server plugin plus its native player referral. Every worker also keeps a full
> SQLite copy of the evidence, so losing the leader laptop does not lose the
> data.”

Do not say:

- “We support Terraria/Hytale” unless the adapter has been run.
- “We move live sessions” for Minecraft; only the checkpoint stretch goal would.
- “We are a distributed database”; we replicate evidence, not transactions.
- “We replace MultiPaper/Folia.”

## References checked

- Dimensions, Terraria routing/load-balancing proxy:
  <https://github.com/popstarfreas/Dimensions>
- Terre, older Terraria proxy:
  <https://github.com/LanternPowered/Terre>
- TShock: <https://github.com/Pryaxis/TShock>
- Hytale Server Manual (multiserver/referral/proxy):
  <https://support.hytale.com/hc/en-us/articles/45326769420827-Hytale-Server-Manual>
- Lineage Hytale proxy: <https://github.com/hytalemoddingru/lineage>

## Effort guide

- Terraria initial placement + TShock telemetry + load/reset: **days**, using
  Dimensions rather than a new proxy.
- Terraria safe mid-session world switching: **weeks**, because inventory,
  world state, and proxy handoff must agree.
- Hytale plugin + native referral prototype: **days**, but requires a Hytale
  license, a running server, and acceptance of early-access API churn.
- SQLite evidence mirror: **done** in this build.
- Postgres/multi-writer state: **separate consistency project**, not needed for
  the exhibition.
