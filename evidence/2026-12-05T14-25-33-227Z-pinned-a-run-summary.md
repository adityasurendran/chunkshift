# ChunkShift benchmark — pinned-a run 1/1

> **Label: BOT / SINGLE-MACHINE. Clients are protocol bots on one host; not a real-player or verified two-machine result.**
>
> This harness uses mineflayer protocol bots. It never claims a real-player result.

- Outcome: **PASS**
- Started: 2026-12-05T14:25:33.227Z
- Duration: 40.3 s
- Git: `unversioned`
- Node: v24.13.0 on win32/x64
- Admin API: http://127.0.0.1:8080
- Proxy target: 127.0.0.1:25565 (Minecraft 1.21.11, offline bots)
- Bots: 1 (prefix `csb`)

## Configuration

| Setting | Value |
| --- | --- |
| Mode | pinned-a |
| Bots | 1 |
| Load worker | worker-a |
| Mobs | 600 |
| Load seconds | 90 |
| Warmup | 10s |
| Sample window | 20s |
| Stagger | 750 ms |
| Repeat | 1 |
| Machine scope | single-machine |

## Workers (initial)

| Worker | Label | Machine | Fresh | OS/Arch | CPUs | RAM MB | Cap | Active | MSPT med | MSPT p95 | TPS | Load |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| worker-a | Worker A (laptop) | laptop-nucbox-k10 | yes | Windows 11/amd64 | 20 | 2048 | 4 | 0 | 0.46 | 0.81 | 19.85 | no |
| worker-b | Worker B (local sandbox) | local-worker-b | yes | Windows 11/amd64 | 20 | 1536 | 3 | 0 | 0.62 | 1.25 | 19.96 | no |

## Placement

| Bot | Worker | Session | Request→spawn (ms) | Spawn (ms) | Request→ACTIVE (ms) | Placement OK | Expected | State at end |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| csbg4hn1 | worker-a | ses-14d30a2d208c-1 | 6818 | 6818 | 6837 | yes | worker-a | ACTIVE |

Placement counts: {"worker-a":1,"worker-b":0} (total 1).

## Measured MSPT (sampled over the window)

| Worker | Machine | Samples | Median of sampled MSPT medians | p95 of sampled MSPT medians | Mean MSPT | Latest MSPT med | Latest TPS | Placements |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| worker-a | laptop-nucbox-k10 | 21 | 9.98 | 10.88 | 9.95 | 9.66 | 18.52 | 1 |
| worker-b | local-worker-b | 21 | 0.20 | 0.24 | 0.21 | 0.19 | 19.99 | 0 |

- Pooled p95 over all worker samples: **10.78 ms**
- Valid samples: 21/21; observed interval 1001 ms
- Time-to-playable (request→ACTIVE): median **6837 ms**, p95 6837 ms, mean 6837 ms (n=1)

## Load verification

| Check | Value |
| --- | --- |
| Requested | 600 mobs for 90s on worker-a |
| Load became active (entities > 0) | true / 600 |
| Active at sample start | true / 600 entities |
| Active at sample end | true / 600 entities |
| Covered every sample | true |

## Placement decisions (from /api/status)

| Snapshot | Mode | Selected worker | Outcome | Reason |
| --- | --- | --- | --- | --- |
| initial | adaptive | worker-b | CONNECTED | lowest pressure 0.0018 (0.23 ms median MSPT, 0/3 slots, 0 pending) among 2 eligible; ties resolve by utilisation then worker id |
| at load start | pinned-a | worker-a | CONNECTED | pinned to worker-a (same path as adaptive; median MSPT 0.78 ms, 0/4 slots used) |
| at load end | pinned-a | worker-a | CONNECTED | pinned to worker-a (same path as adaptive; median MSPT 0.78 ms, 0/4 slots used) |
| final | pinned-a | worker-a | CONNECTED | pinned to worker-a (same path as adaptive; median MSPT 0.78 ms, 0/4 slots used) |

| Player | Worker | Session | State | Mode |
| --- | --- | --- | --- | --- |
| csbg4hn1 | worker-a | ses-14d30a2d208c-1 | ACTIVE | pinned-a |

## Failures and warnings

- Failures: none
- Warnings: none

## Evidence files

- JSON: `<repo>\evidence\2026-12-05T14-25-33-227Z-pinned-a-run.json`
- Summary: `<repo>\evidence\2026-12-05T14-25-33-227Z-pinned-a-run-summary.md`
- Export response: `{"csv":"C:\\Users\\Aditya\\ChunkShift\\runtime\\proxy\\plugins\\chunkshift\\exports\\decisions-20261205-142613.csv","rows":6,"json":"C:\\Users\\Aditya\\ChunkShift\\runtime\\proxy\\plugins\\chunkshift\\exports\\decisions-20261205-142613.json"}`

## Reproduce

```bash
cd tools/bench && node bench.mjs --host 127.0.0.1 --port 25565 --mode pinned-a --bots 1 --load-worker worker-a --mobs 600 --load-seconds 90 --warmup 10 --sample 20
```

