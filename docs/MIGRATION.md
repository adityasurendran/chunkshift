# Live session migration (explicit checkpoint transfer)

This is the stretch path, not the default behavior. Normal sessions stay on
their assigned worker. An operator can explicitly migrate one player between
otherwise identical arenas.

## Command

```text
/chunkshift migrate <player> <worker-a|worker-b>
```

or:

```http
POST /api/migrate
X-Admin-Token: <token>
Content-Type: application/json

{"player":"Name","worker":"worker-b"}
```

## Flow

1. Validate the source session is ACTIVE on its recorded worker.
2. Validate the destination is fresh and has a free slot.
3. **Reserve** the destination slot before any transfer.
4. Capture a checkpoint from the source worker:
   - inventory contents,
   - XP level/total experience/progress,
   - health, food, saturation,
   - selected hotbar slot,
   - scoreboard tags (progress flags),
   - session ID / player UUID / source worker.
5. Write the checkpoint to `plugins/ChunkShiftWorker/checkpoints/<uuid>.json`
   on the destination. The destination is now staged, not yet in use.
6. Ask Velocity to transfer the player.
7. On destination `PlayerJoinEvent`, the worker applies the checkpoint and
   deletes the file. Same-file overwrite makes retries idempotent: applying the
   same checkpoint twice yields the same inventory, not duplicates.
8. Only after `ServerConnectedEvent` confirms the destination does the proxy
   update the session record and release the destination reservation.

## Failure behavior

- Destination kick or connection failure: destination checkpoint is cleared,
  reservation is released, the proxy keeps the source session and sends a
  “migration failed; session stays on …” message.
- Timeout: same rollback path.
- Source worker dies during the attempt: the target checkpoint is cleared and
  the player is disconnected with the normal worker-lost message.
- Proxy dies after staging but before transfer: the destination file is
  ignored after 5 minutes, so it cannot be applied to a much later join.
- Player disconnects during migration: checkpoint/reservation are cleared.

## What is intentionally not migrated

- Minecraft world/terrain state. Both workers keep their own world/arena; only
  the small player session checkpoint moves.
- Loaded mobs, redstone, block changes, or per-worker plugin state.
- Full inventories from external plugins with their own databases.
- A live player connection without a staged destination. The source player is
  not released until the destination confirms.

## Why world files are not simply synced

Copying live Paper region files between two running servers is unsafe: both
servers can write the same region/chunk at the same time, and last-writer-wins
copies can corrupt chunk data. Continuous rsync of a live world is not a
supported Minecraft topology.

If the requirement is one **shared, always-updating world** across machines, the
solution is a single-writer chunk authority with versioned chunk leases — a
separate subsystem, not a file-copy loop. ChunkShift currently distributes
separate sessions/worlds and migrates small player checkpoints. It does not claim
shared-world consistency.

## Current verification

Local single-machine test (`evidence/migration.txt`), bot `Migrate1`,
`worker-a -> worker-b`:

- [x] inventory before/after matches (`3 emeralds + wooden sword`),
- [x] same session ID is ACTIVE on destination after transfer,
- [x] destination applied the checkpoint and deleted the staged file,
- [x] proxy logged `MIGRATED` only after destination connection,
- [x] interrupted transfer rollback exercised end-to-end
  (`evidence/migration-failure.txt`): destination was stageable but its
  Minecraft backend was down; source stayed active and inventory intact,
  destination checkpoint was cleared,
- [ ] stale checkpoint expiry exercised end-to-end (5-minute guard implemented;
  not waited out in a test).

The test harness used for this run is a temporary Mineflayer script; the
reusable benchmark harness is in `tools/bench`. Both workers were on the same
laptop, so this is **not** a two-machine migration claim.
