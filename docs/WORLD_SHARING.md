# Shared Minecraft worlds: what is safe and what is not

The request “world files online all the time, constantly updating, on every PC”
is a different problem from session placement. It needs a shared-world
architecture, not a file copy.

## Why not rsync the world between live Paper servers?

Two live Paper processes writing the same `region/*.mca` files can race:

- both may load and write the same chunk,
- an rsync can copy a partially written region file,
- last-writer-wins overwrites blocks/entities,
- entity and block-entity IDs can collide,
- Paper’s chunk/entity state is not designed for multi-writer files.

A loop of `save-all` + rsync is a backup strategy, not a live shared world. It
can corrupt the world and it does not give one consistent view to players.

## Safe options

### 1. MultiPaper (recommended for one shared live world)

MultiPaper is a Paper fork/ecosystem designed to run one world across multiple
servers, with a master and peers coordinating chunks/players. It is the closest
fit to “one world, online all the time, multiple PCs.”

ChunkShift would then be an **operator/placement layer in front of a MultiPaper
cluster**, not a competitor to it. This is a separate integration project and is
not implemented here.

### 2. One world server + read-only mirrors

Run the authoritative world on one machine and take periodic snapshots for
backup/read-only analysis. This keeps the world online and consistent, but only
one machine writes. It does not add writable capacity.

### 3. Per-worker worlds (current ChunkShift)

Each worker owns its world/arena. Sessions are independent; no shared block
state. This is the safe, verified build. The checkpoint migration path moves a
player’s inventory/XP/flags between identical arenas, not the terrain.

## What this repo actually provides

- separate Paper world files per worker,
- no cross-worker world writes,
- SQLite decision/evidence mirrors on every worker (metadata only),
- optional player checkpoint migration between identical arenas,
- documentation for a future MultiPaper/shared-world integration.

## If shared live world state is a hard requirement

The next concrete step is a MultiPaper proof of concept:

1. Stand up one MultiPaper master and two peers on the laptop/Pi.
2. Put the Velocity/ChunkShift scheduler in front only if it can select a
   MultiPaper peer without breaking chunk ownership.
3. Re-run the same load/placement test.
4. Keep SQLite decision mirrors as the evidence layer.

Do not present file sync as shared-world support. It is not.
