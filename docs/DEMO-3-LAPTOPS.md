# 3-laptop, 2-minute demo

Goal: three laptops on the table, each running a real Paper server, behind one
address, with one control panel that shows every worker's tick time and players.
The line for the audience: **"three machines, one address, and the panel proves
the ticks are still cheap."**

Status: the software supports N workers (scheduler + dashboard are not
two-worker-only). This runbook is the setup. The path has been **validated with
three real Paper processes on one machine** (`evidence/three-worker-demo.txt`):
400 mobs on worker-c, a bot joined and adaptive placed it on worker-b with
`eligibleCount: 3`. It has **not** been run on three physical laptops.

## Layout

| Laptop | Role | Paper | Status HTTP |
|---|---|---:|---:|
| A | Velocity proxy + control panel + worker-a | 25566 | 8081 |
| B | worker-b | 25567 | 8082 |
| C | worker-c | 25568 | 8083 |

Players join `<laptop-A-ip>:25565`. The control panel is
`http://<laptop-A-ip>:8080/`.

## Before the demo (one-time, ~20 min)

1. Install **Java 21** on all three laptops and put the repo on each.
2. All three must share two files from the provisioning machine:
   - `runtime/secrets/worker-token.txt`
   - `runtime/proxy/forwarding.secret` (already embedded in each worker's
     `config/paper-global.yml` if you copy the worker folder)
3. On laptop A, bootstrap once (use B's address as the second host):

   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1 -WorkerBHost <B_IP>
   ```

4. Create worker-c from worker-b (same files, different identity/ports):

   ```powershell
   robocopy runtime\worker-b runtime\worker-c /E /XD logs
   # then edit runtime\worker-c\plugins\ChunkShiftWorker\config.yml:
   #   workerId: worker-c
   #   label: "Worker C (third laptop)"
   #   serverName: worker-c
   #   http.port: 8083
   # and runtime\worker-c\server.properties:
   #   server-port=25568
   ```

   `configs/three-machine/workers/worker-c.yml` is a ready reference for those
   values.

5. Point the proxy at all three. Merge the three-machine templates:
   - `configs/three-machine/velocity.toml` → `runtime/proxy/velocity.toml`
     (set the three `__WORKER_*_HOST__` values)
   - `configs/three-machine/proxy/chunkshift-config.yml` →
     `runtime/proxy/plugins/chunkshift/config.yml`

6. Copy `runtime/worker-a` → laptop A, `runtime/worker-b` → laptop B,
   `runtime/worker-c` → laptop C (each folder already contains `paper.jar`,
   the worker plugin jar, and the forwarding secret). On B and C also copy
   `runtime/secrets/worker-token.txt`.

7. Firewall per laptop: allow inbound `25xx` Paper port + `80xx` status port on
   the private LAN. On A also allow `25565` and `8080`.

## Start order (on the day)

1. Laptops B and C: start their worker.
   (Full repo present) `scripts\start-worker.ps1 -Worker b` / `-Worker c`.
2. Laptop A: start worker a, then the proxy:
   ```powershell
   scripts\start-worker.ps1 -Worker a
   scripts\start-proxy.ps1
   ```
3. Open `http://<A_IP>:8080/`, paste the admin token
   (`runtime/secrets/admin-token.txt`) into the panel.
4. Confirm the top **Cluster health** card: `3/3` healthy workers, `worst p95`
   low, `lowest tps` near 20, verdict **healthy · low lag**.

## The 2-minute script

**0:00–0:20 — The table.**
"This is three laptops, each running its own Minecraft server. A player joins
one address — `25565` — and doesn't know or care which one."

Point at the three server consoles / the three worker cards.

**0:20–0:45 — Prove it's healthy, not hand-waved.**
Point at **Cluster health**: `3/3 healthy`, worst median milliseconds per tick,
lowest TPS ≈ 20, **healthy · low lag**. Say: "TPS 20 is perfect; these are
measured tick times, not a guess."

**0:45–1:15 — The judge breaks one.**
From the panel, pick a worker (say C) and **Start load** (600 mobs, 60 s). The
card's MSPT rises, the cluster banner may flash to *degraded*, but TPS stays ~20
on the others. Have a player join: it lands on a quieter worker, and the
**Last placement decision** box explains why.

**1:15–1:40 — Reset.**
Click **Reset arenas**. Watch C's MSPT drop and the banner return to
**healthy · low lag**. Say: "the control loop reacts to measured load, not
player count."

**1:40–2:00 — Close.**
"One address, three machines, a measured reason for every placement. And every
worker keeps a full copy of the decision history, so losing the leader doesn't
lose the evidence."

## Fallbacks

- **One laptop won't start:** run two workers on one laptop
  (`start-worker.ps1 -Worker a`, `-Worker b`) and one on another. The panel still
  shows all workers; the pitch is unchanged.
- **Network flaky at the venue:** put all three laptops on a phone hotspot or a
  travel router; use IPs, not hostnames.
- **No time to wire 3:** demo the existing two-worker local stack (already
  running) and say the third is the same adapter — but do **not** claim a
  3-machine run.

## What not to say

- Don't say "no lag" as an absolute; say "the panel shows tick times are low."
- Don't claim two/three-machine results unless `3/3` cards are actually live.
- Don't mention shared world files; this demo is placement, not shared terrain.
