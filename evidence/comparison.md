# ChunkShift benchmark comparison

> **BOT HARNESS COMPARISON.** These numbers come from mineflayer protocol bots and the
> machine scope recorded in each run JSON. No real-player or two-machine claim is made.

Runs: 3; workers seen: worker-a, worker-b. Lower MSPT / TTP is better.

| Mode | Runs | Bots | Placement counts | worker-a median | worker-a p95 | worker-b median | worker-b p95 | p95 all workers | TTP median (ms) | TTP p95 (ms) | Load entities | Valid samples | Failures |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| pinned-a | 1 | 1 | worker-a: 1 | 9.98 | 10.88 | 0.20 | 0.24 | 10.78 | 6837 | 6837 | 600 | 21 | 0 |
| adaptive | 1 | 1 | worker-b: 1 | 7.60 | 8.46 | 0.66 | 0.94 | 8.39 | 4702 | 4702 | 600 | 21 | 0 |
| pinned-b | 1 | 1 | worker-b: 1 | 8.34 | 8.55 | 0.50 | 0.52 | 8.52 | 1287 | 1287 | 600 | 21 | 0 |

Per-worker MSPT is pooled from every 1 s sample in the mode's run(s), not copied from the final snapshot. Load entities is the median across runs of each run's maximum observed entity count.

## Verdict on adaptive

**Verdict: adaptive improved p95 all-worker MSPT.** Adaptive 8.39 ms vs best pinned (pinned-b) 8.52 ms (-0.13 ms, -1.5%).
Time-to-playable: adaptive median 4702 ms vs best pinned 1287 ms (+3415 ms; lower is better).
Placement note: adaptive put all 1 bot placement(s) on worker-b; this is effectively a pinned workload, so credit for improvement may reflect layout rather than adaptation.

## Runs

| File | Mode | Run | Outcome | Bots | Placements | p95 all | TTP median | Samples | Load entities | Failures |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 2026-12-05T14-25-33-227Z-pinned-a-run.json | pinned-a | 1 | PASS | 1 | worker-a: 1 | 10.78 | 6837 | 21 | 600 | 0 |
| 2026-12-05T14-26-20-393Z-adaptive-run.json | adaptive | 1 | PASS | 1 | worker-b: 1 | 8.39 | 4702 | 21 | 600 | 0 |
| 2026-12-05T14-27-03-785Z-pinned-b-run.json | pinned-b | 1 | PASS | 1 | worker-b: 1 | 8.52 | 1287 | 21 | 600 | 0 |

## Evidence classification

- pinned-a: client=mineflayer-bot; machineScope=single-machine; realPlayer=false (harness bots).
- adaptive: client=mineflayer-bot; machineScope=single-machine; realPlayer=false (harness bots).
- pinned-b: client=mineflayer-bot; machineScope=single-machine; realPlayer=false (harness bots).

> A real-player result requires a human client. A two-machine result requires the operator to
> verify the physical setup; `twoMachineVerified` is false in these bot runs.


