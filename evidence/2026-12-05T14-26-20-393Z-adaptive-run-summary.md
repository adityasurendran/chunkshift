# ChunkShift benchmark — adaptive run 1/1

> **Label: BOT / SINGLE-MACHINE. Clients are protocol bots on one host; not a real-player or verified two-machine result.**
>
> This harness uses mineflayer protocol bots. It never claims a real-player result.

- Outcome: **PASS**
- Started: 2026-12-05T14:26:20.393Z
- Duration: 37.1 s
- Git: `unversioned`
- Node: v24.13.0 on win32/x64
- Admin API: http://127.0.0.1:8080
- Proxy target: 127.0.0.1:25565 (Minecraft 1.21.11, offline bots)
- Bots: 1 (prefix `csb`)

## Configuration

| Setting | Value |
| --- | --- |
| Mode | adaptive |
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
| worker-a | Worker A (laptop) | laptop-nucbox-k10 | yes | Windows 11/amd64 | 20 | 2048 | 4 | 0 | 0.18 | 0.41 | 18.73 | no |
| worker-b | Worker B (local sandbox) | local-worker-b | yes | Windows 11/amd64 | 20 | 1536 | 3 | 0 | 0.14 | 0.43 | 20.00 | no |

## Placement

| Bot | Worker | Session | Request→spawn (ms) | Spawn (ms) | Request→ACTIVE (ms) | Placement OK | Expected | State at end |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| csbxt0l1 | worker-b | ses-5dad2aba1b66-2 | 4694 | 4694 | 4702 | yes | either worker | ACTIVE |

Placement counts: {"worker-a":0,"worker-b":1} (total 1).
Adaptive placement is recorded from proxy sessions, never assumed.

## Measured MSPT (sampled over the window)

| Worker | Machine | Samples | Median of sampled MSPT medians | p95 of sampled MSPT medians | Mean MSPT | Latest MSPT med | Latest TPS | Placements |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| worker-a | laptop-nucbox-k10 | 21 | 7.60 | 8.46 | 7.70 | 7.16 | 20.00 | 0 |
| worker-b | local-worker-b | 21 | 0.66 | 0.94 | 0.70 | 0.50 | 19.12 | 1 |

- Pooled p95 over all worker samples: **8.39 ms**
- Valid samples: 21/21; observed interval 1000 ms
- Time-to-playable (request→ACTIVE): median **4702 ms**, p95 4702 ms, mean 4702 ms (n=1)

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
| initial | pinned-a | worker-a | CONNECTED | pinned to worker-a (same path as adaptive; median MSPT 0.78 ms, 0/4 slots used) |
| at load start | adaptive | worker-b | CONNECTED | lowest pressure 0.0011 (0.14 ms median MSPT, 0/3 slots, 0 pending) among 2 eligible; ties resolve by utilisation then worker id |
| at load end | adaptive | worker-b | CONNECTED | lowest pressure 0.0011 (0.14 ms median MSPT, 0/3 slots, 0 pending) among 2 eligible; ties resolve by utilisation then worker id |
| final | adaptive | worker-b | CONNECTED | lowest pressure 0.0011 (0.14 ms median MSPT, 0/3 slots, 0 pending) among 2 eligible; ties resolve by utilisation then worker id |

| Player | Worker | Session | State | Mode |
| --- | --- | --- | --- | --- |
| csbxt0l1 | worker-b | ses-5dad2aba1b66-2 | ACTIVE | adaptive |

## Failures and warnings

- Failures: none
- Warnings: none

## Evidence files

- JSON: `<repo>\evidence\2026-12-05T14-26-20-393Z-adaptive-run.json`
- Summary: `<repo>\evidence\2026-12-05T14-26-20-393Z-adaptive-run-summary.md`
- Export response: `{"csv":"C:\\Users\\Aditya\\ChunkShift\\runtime\\proxy\\plugins\\chunkshift\\exports\\decisions-20261205-142657.csv","rows":7,"json":"C:\\Users\\Aditya\\ChunkShift\\runtime\\proxy\\plugins\\chunkshift\\exports\\decisions-20261205-142657.json"}`

## Reproduce

```bash
cd tools/bench && node bench.mjs --host 127.0.0.1 --port 25565 --mode adaptive --bots 1 --load-worker worker-a --mobs 600 --load-seconds 90 --warmup 10 --sample 20
```

