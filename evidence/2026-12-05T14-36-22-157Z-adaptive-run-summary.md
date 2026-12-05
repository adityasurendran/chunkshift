# ChunkShift benchmark — adaptive run 1/1

> **Label: BOT / SINGLE-MACHINE. Clients are protocol bots on one host; not a real-player or verified two-machine result.**
>
> This harness uses mineflayer protocol bots. It never claims a real-player result.

- Outcome: **PASS**
- Started: 2026-12-05T14:36:22.157Z
- Duration: 31.7 s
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
| Load worker | worker-b |
| Mobs | 600 |
| Load seconds | 90 |
| Warmup | 10s |
| Sample window | 15s |
| Stagger | 750 ms |
| Repeat | 1 |
| Machine scope | single-machine |

## Workers (initial)

| Worker | Label | Machine | Fresh | OS/Arch | CPUs | RAM MB | Cap | Active | MSPT med | MSPT p95 | TPS | Load |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| worker-a | Worker A (laptop) | laptop-nucbox-k10 | yes | Windows 11/amd64 | 20 | 2048 | 4 | 0 | 0.07 | 0.10 | 20.00 | no |
| worker-b | Worker B (local sandbox) | local-worker-b | yes | Windows 11/amd64 | 20 | 1536 | 3 | 0 | 0.09 | 0.22 | 20.00 | no |

## Placement

| Bot | Worker | Session | Request→spawn (ms) | Spawn (ms) | Request→ACTIVE (ms) | Placement OK | Expected | State at end |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| csbkyhp1 | worker-a | ses-ea1c94f2fcd3-5 | 4277 | 4277 | 4283 | yes | either worker | ACTIVE |

Placement counts: {"worker-a":1,"worker-b":0} (total 1).
Adaptive placement is recorded from proxy sessions, never assumed.

## Measured MSPT (sampled over the window)

| Worker | Machine | Samples | Median of sampled MSPT medians | p95 of sampled MSPT medians | Mean MSPT | Latest MSPT med | Latest TPS | Placements |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| worker-a | laptop-nucbox-k10 | 16 | 0.54 | 0.71 | 0.56 | 0.44 | 20.00 | 1 |
| worker-b | local-worker-b | 16 | 6.48 | 6.87 | 6.37 | 6.55 | 19.78 | 0 |

- Pooled p95 over all worker samples: **6.79 ms**
- Valid samples: 16/16; observed interval 1000 ms
- Time-to-playable (request→ACTIVE): median **4283 ms**, p95 4283 ms, mean 4283 ms (n=1)

## Load verification

| Check | Value |
| --- | --- |
| Requested | 600 mobs for 90s on worker-b |
| Load became active (entities > 0) | true / 600 |
| Active at sample start | true / 600 entities |
| Active at sample end | true / 600 entities |
| Covered every sample | true |

## Placement decisions (from /api/status)

| Snapshot | Mode | Selected worker | Outcome | Reason |
| --- | --- | --- | --- | --- |
| initial | adaptive | worker-a | CONNECTED | lowest pressure 0.0013 (0.17 ms median MSPT, 0/4 slots, 0 pending) among 2 eligible; ties resolve by utilisation then worker id |
| at load start | adaptive | worker-a | CONNECTED | lowest pressure 0.0009 (0.11 ms median MSPT, 0/4 slots, 0 pending) among 2 eligible; ties resolve by utilisation then worker id |
| at load end | adaptive | worker-a | CONNECTED | lowest pressure 0.0009 (0.11 ms median MSPT, 0/4 slots, 0 pending) among 2 eligible; ties resolve by utilisation then worker id |
| final | adaptive | worker-a | CONNECTED | lowest pressure 0.0009 (0.11 ms median MSPT, 0/4 slots, 0 pending) among 2 eligible; ties resolve by utilisation then worker id |

| Player | Worker | Session | State | Mode |
| --- | --- | --- | --- | --- |
| csbkyhp1 | worker-a | ses-ea1c94f2fcd3-5 | ACTIVE | adaptive |

## Failures and warnings

- Failures: none
- Warnings: none

## Evidence files

- JSON: `<repo>\evidence\2026-12-05T14-36-22-157Z-adaptive-run.json`
- Summary: `<repo>\evidence\2026-12-05T14-36-22-157Z-adaptive-run-summary.md`
- Export response: `{"json":"C:\\Users\\Aditya\\ChunkShift\\runtime\\proxy\\plugins\\chunkshift\\exports\\decisions-20261205-143653.json","csv":"C:\\Users\\Aditya\\ChunkShift\\runtime\\proxy\\plugins\\chunkshift\\exports\\decisions-20261205-143653.csv","rows":15}`

## Reproduce

```bash
cd tools/bench && node bench.mjs --host 127.0.0.1 --port 25565 --mode adaptive --bots 1 --load-worker worker-b --mobs 600 --load-seconds 90 --warmup 10 --sample 15
```

