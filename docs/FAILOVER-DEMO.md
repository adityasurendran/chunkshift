# Failover demo: one world, three laptops, kill a server

Goal: three accounts see the same minecart/redstone in one world, and when you
switch off the active server, the world continues on a standby.

This is **single-writer with a warm standby**, not a multi-writer shared world.
On failover you can lose up to one replication interval of recent changes.

## Topology

| Laptop | Role | Ports |
|---|---|---|
| A | active Paper world (`worker-a`) | 25566 Paper, 8081 status, 25575 RCON |
| B | standby (clone of A, same id/ports) | started only after A dies |
| C | Velocity proxy + control panel | 25565 players, 8080 panel |
| clients | 3 accounts | connect to C:25565 |

All three accounts connect through C to A's world, so the cart is identical for
everyone. Judges can walk around; it is one real world.

## One-time setup

1. On A, bootstrap and start `worker-a` (normal ChunkShift worker).
2. Enable RCON in `runtime/worker-a/server.properties`:
   ```
   enable-rcon=true
   rcon.port=25575
   rcon.password=<random>
   ```
   Store the password at `runtime/secrets/rcon.txt`.
3. Clone A to B's standby directory (same id/ports so it can take over):
   ```powershell
   # on the build machine, then copy runtime/worker-standby to B
   robocopy runtime\worker-a runtime\worker-standby /E /XD logs cache world world_nether world_the_end chunkshift_arena
   # junction libraries/versions/cache; copy config + plugins
   ```
4. Put the standby on B and **do not start it** while A runs.
5. Open firewall on A: 25566, 8081, 25575 (LAN only). On B: same, used after
   promotion.

## Build the contraption (once, and again after every server start)

```powershell
python scripts\failover\build_rail.py --pass-file runtime\secrets\rcon.txt
```

This builds a powered-rail square loop with a minecart in `chunkshift_arena`
where players spawn.

**Important:** the worker plugin rebuilds the arena room on every server start,
which clears the rails. Re-run `build_rail.py` after any start or promotion
(it takes under a second). The cart entity itself persists, but the track must
be re-laid.

## During the pitch

1. Start the replication loop on C (or A):
   ```powershell
   python scripts\failover\sync_world.py --src runtime\worker-a --dst runtime\worker-standby `
     --rcon-pass-file runtime\secrets\rcon.txt --loop 3
   ```
   It prints `snapshot [...]` every ~3 s.
2. Three accounts join `C:25565`; all see the same cart moving.
3. **Kill A** (switch the laptop off, or stop the Java process).
4. On B, promote the standby:
   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts\failover\promote_standby.ps1
   ```
   Once its RCON is up (~15–30 s), re-lay the track:
   ```powershell
   python scripts\failover\build_rail.py --pass-file runtime\secrets\rcon.txt
   ```
5. Point the proxy at B and reconnect:
   - If B can take A's IP (same machine or a floating IP), nothing else changes.
   - Otherwise edit `runtime\proxy\velocity.toml` and the proxy config so
     `worker-a` points at `B_IP:25566`, restart the proxy, and reconnect the
     clients. Budget ~20–40 s.
6. The cart is still there (up to the last snapshot). Clients walk around the
   same world.

## What to say

> "One world, three machines. The cart you see is the same cart on every screen.
> We just switched off the machine hosting it; the standby took over from a
> replicated world. It's single-writer with a snapshot standby — not magic
> multi-writer — so a second or two of recent changes can roll back."

## What not to claim

- Not a fully distributed multi-writer world.
- Not zero-downtime: clients reconnect, and the standby takes time to load.
- Not a two/three-machine benchmark unless all three were actually used.
