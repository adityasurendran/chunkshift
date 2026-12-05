# Shared Minecraft worlds — ChunkShift's own position

ChunkShift is **not** a Paper fork, and it is **not** a front-end for someone
else's shared-world product. It is a session control plane. This file states what
that means for the "one world, online all the time, constantly updating" ask so
the pitch does not accidentally endorse a competitor.

## The requirement, stated honestly

"World files online all the time, constantly updating, on every PC" is a
**shared writable world**. It is a different subsystem from session placement:

- placement decides *which machine runs a player*;
- shared world decides *who may write a chunk, and when*.

ChunkShift today does the first (per-worker sessions + checkpoint migration). It
does **not** claim the second.

## Why not just rsync `region/*.mca` between live servers

This is a correctness issue, not a "use the other product" issue. Two live
servers writing the same region files will race: partial region copies,
last-writer-wins block loss, colliding entity ids, and corrupt chunk palettes.
A `save-all` + rsync loop is a backup strategy; it is not a live shared world.

So the honest answer is **no live region-file sync** — ever. That is not
deference to MultiPaper; it is refusing to ship a world-corrupting feature.

## If ChunkShift competes on shared worlds, this is the design

Build a **single-writer chunk authority** instead of copying files:

1. One authority owns chunk-write leases. Only the lease holder may persist a
   chunk version.
2. Any worker may *read* chunks; writes go through the authority (or a leased
   worker) and are sequenced by chunk version.
3. A player session stays on one worker; crossing a chunk boundary is a data
   request, not a server transfer.
4. Rebalancing moves chunk **leases**, not whole region files, so there is never
   a two-writer window for the same chunk.
5. The same chunk-version log is the replication/evidence stream.

That is a real competitor to a shared-world system, and it is a real subsystem:
chunk versioning, lease handoff, and conflict-free merge. It is **not
implemented** in this build. Do not demo it as if it is.

## What this repo provides right now

- one world/arena per worker (no cross-worker world writes),
- explicit player checkpoint migration between identical arenas,
- SQLite decision/evidence mirrors on every worker (metadata only),
- a verified Terraria adapter and a verified Hytale referral library.

## What to say if asked about MultiPaper/Folia

> "They scale the world or one server's tick loop. We scale *sessions* across
> machines and games. For a single shared writable world you need a
> single-writer chunk authority with leases — that's a subsystem we'd build, not
> a file-copy loop, and we don't claim it today."

Do not say "use MultiPaper." If the hackathon needs a shared-world demo, scope
the chunk-authority prototype explicitly; do not fake it with rsync.
