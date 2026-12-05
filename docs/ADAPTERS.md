# Multi-game adapters: Terraria, Hytale, and generic workers

ChunkShift’s core is a capacity-aware **session router**, not a Minecraft-only
plugin. The verified adapters now are Minecraft (Velocity + Paper) and Terraria
(TShock telemetry + load + load-aware placement, with Dimensions as the
transport router). Hytale has a verified referral-signing library, but its
runtime integration is **unverified** because no Hytale server/license exists on
this machine. This document states exactly what has been run.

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

## Terraria — implemented and run

Verified here (see `evidence/terraria-load.txt`, `terraria-placement.txt`,
`terraria-dimensions.txt`):

- **TShock plugin** `adapters/terraria/ChunkShiftTerraria.cs` (C#, .NET 9)
  compiled against the shipped `TShockAPI.dll` and deployed to a real TShock
  6.2.1 / Terraria 1.4.5.8 server. It exposes a token-protected `GET /status`
  in the shared `WorkerStatus` shape (`platform: "terraria-tshock"`), plus
  `POST /admin/load` and `POST /admin/reset`.
- **Load** is real: `POST /admin/load {mobs:190}` spawns slimes with
  `NPC.NewNPC`, holds them alive for the window, and reports `loadEntityCount`.
  A bench run held 190/190 entities and raised per-update processing time from
  ~0.65 ms to ~2.78 ms median. (Terraria culls NPCs with no nearby player, so
  the benchmark worker sets a documented phantom anchor player; the raw tick
  interval is frame-capped, so MSPT is CPU-derived.)
- **Placement** is real: the `terraria-adapter` Gradle module polls two live
  TShock workers, ranks eligible workers by `p95 + 0.5*median + 0.05*load`, and
  exposes `/workers` and `/place`. Tests pass. In a live run it selected
  `terraria-b`, then switched to `terraria-a` after 190 slimes were loaded onto
  B (score 3.07 → 14.30).
- **Transport**: **Dimensions 7.2.0** starts with a two-backend config, listens
  on 7776, and serves its REST status on 7880.

Not verified:

- a full Terraria **client handshake** through Dimensions (no Terraria client is
  installed here), so Dimensions routing is configured and running but not
  client-tested;
- safe **mid-session world switching** (inventory/world state handoff);
- two-machine behaviour.

What not to do: write a new Terraria protocol proxy from scratch. Dimensions
already handles login/world switching; integrate rather than reimplement.

## Hytale — referral library verified, runtime unverified

Hytale is a good architectural fit because it has native multiserver mechanics:

- `PlayerRef.referToServer(host, port, payload)` transfers a connected player.
- The client opens a new QUIC connection to the target.
- Hytale uses QUIC/UDP (default port 5520), not TCP.
- Servers run on Java 25 and expose a Java plugin API.

Implemented and unit-tested here (`hytale-adapter`, `evidence/hytale-referral.txt`):

- `Referral` — the transfer instruction (player, source, destination, issue/
  expiry, single-use nonce).
- `ReferralSigner` — HMAC-SHA256 sign/verify over a base64url payload;
  constant-time compare; rejects tampered payloads, wrong secret, expired or
  not-yet-valid tokens, wrong destination, and replays via `NonceStore`.
- 7 JUnit tests pass.

This is the trust boundary the Hytale manual recommends (sign the referral
payload; verify at the destination). It is transport-agnostic: the token can
travel in the `referToServer` payload or a control-plane call.

Not verified (and not claimed):

- the native server plugin that calls `PlayerRef.referToServer`. **No Hytale
  server, license, or Java 25 runtime is present on this machine**, so that
  plugin was not compiled or run. The adapter is a verified protocol library,
  not a working Hytale server integration.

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

> “The control plane is game-agnostic. Minecraft and Terraria are verified
> adapters: Terraria runs a real TShock plugin, sustained load, and load-aware
> placement across two live servers, with Dimensions as the transport. Hytale
> has a tested HMAC referral library; its native plugin is not run yet because
> there is no Hytale server on this machine. Every worker also keeps a full
> SQLite copy of the evidence, so losing the leader laptop does not lose the
> data.”

Do not say:

- “We support Hytale” — only the referral protocol is verified; the server
  plugin has not been compiled or run.
- “We route Terraria clients through Dimensions” — Dimensions is running and
  configured, but no client handshake was completed here.
- “We move live Minecraft sessions” — only the explicit checkpoint path is
  tested, not world state.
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
