# Evidence

Generated benchmark evidence lives here. New runs are gitignored by default (see
the repo `.gitignore`: `evidence/*` with `!evidence/README.md`). The final
single-machine bot runs, transcripts, and exported decision log in this
directory were deliberately force-added for judging; they contain no secrets.

> **Final labels:** BOT / SINGLE-MACHINE. Both Paper workers ran on the same
> laptop. This is not a real-player or two-machine result. The Raspberry Pi
> Worker B run is **UNVERIFIED**.

These files are produced by `tools/bench/`:

| File | Meaning |
| --- | --- |
| `<timestamp>-<mode>-run.json` | Full machine-readable run record |
| `<timestamp>-<mode>-run-summary.md` | Human-readable run summary |
| `<timestamp>-<mode>-run1.json`, `-run2.json` | Per-repeat files when `--repeat > 1` |
| `<timestamp>-<mode>-combined-summary.md` | Combined table for repeated runs |
| `comparison.md` (optional) | Output of `compare.mjs` |

## What is in a run JSON

- `classification`: `clientType` (`mineflayer-bot`), `realPlayer` (always false),
  `machineScope`, `twoMachineVerified` (always false), and a human-readable note.
- `environment`: git commit (or `unversioned`), Node/platform, host.
- `config`: exact mode, bot count, load request, warmup/sample window, repeat index.
- `workers.initial/loadStart/loadEnd/final`: normalized worker telemetry snapshots.
- `load`: the load request plus verification that `loadActive` and
  `loadEntityCount > 0`, and coverage at sample start/end.
- `bots`: username, worker, session, spawn time, request→ACTIVE time, placement check.
- `samples`: every 1 s `/api/status` sample (per-worker MSPT, TPS, load, sessions).
- `summary`: pooled per-worker MSPT median/p95, pooled p95 across all workers,
  placement counts, time-to-playable stats, load coverage.
- `decisions`: placement decisions from `/api/status` at key stages.
- `failures` / `warnings`: explicit, with stage names.
- `outcome`: `PASS`, `PASS_WITH_WARNINGS`, or `FAIL`.

## Result labeling

Every run from this harness is a **bot** run:

- `clientType = mineflayer-bot`
- `realPlayer = false`
- default `machineScope = single-machine`
- `twoMachineVerified = false`

**Do not describe these as real-player results.** A two-machine claim is only an
operator declaration, never proof. A run with failures, stale workers, missing load,
or load that did not cover the sampling window is diagnostic, not a result.

## Final included results (2026-12-05, same laptop)

Same arena, 600-mob load on Worker A, 90 s load window, 10 s warm-up, 20 s
steady sample, one Mineflayer bot per run. The `MSPT` columns are the median/p95
of the 21 per-second `msptMedian` samples for the hosting worker; the non-host
column shows the same samples for the other worker.

| Metric | pinned-a | adaptive | pinned-b |
| --- | --- | --- | --- |
| Run file | `2026-12-05T14-25-33-227Z-pinned-a-run.json` | `2026-12-05T14-26-20-393Z-adaptive-run.json` | `2026-12-05T14-27-03-785Z-pinned-b-run.json` |
| Outcome | PASS | PASS | PASS |
| Bots | 1 | 1 | 1 |
| Placement counts | A=1, B=0 | A=0, B=1 | A=0, B=1 |
| Median MSPT on worker-a (ms) | 9.98 | 7.60 | 8.34 |
| p95 MSPT on worker-a (ms) | 10.88 | 8.46 | 8.55 |
| Median MSPT on worker-b (ms) | 0.20 | 0.66 | 0.50 |
| p95 MSPT on worker-b (ms) | 0.24 | 0.94 | 0.52 |
| p95 MSPT over all workers (ms) | 10.78 | 8.39 | 8.52 |
| Time-to-playable median (ms) | 6837 | 4702 | 1287 |
| Time-to-playable p95 (ms) | 6837 | 4702 | 1287 |
| Load entity count | 600 | 600 | 600 |
| Valid samples | 21/21 | 21/21 | 21/21 |
| Where adaptive landed | — | worker-b | — |
| Adaptive improved? | — | Yes, in this run (see caveats) | — |
| Client type | BOT | BOT | BOT |
| Machine scope | single-machine | single-machine | single-machine |
| Real-player verified? | No | No | No |
| Two-machine verified? | No | No | No |

## Decentralized evidence check

- Every worker mirror had **20 rows / seq 20** at the first checkpoint.
- The proxy’s local `decisions.jsonl` was moved away and the proxy restarted;
  it recovered **20 rows from worker-a** and recreated the local log.
- A later running-proxy test deleted the local log and rebuilt **21 rows** from
  the worker mirrors via `scripts/state-recover.ps1`.
- Transcript: `decentralized-state.txt`; design: `../docs/DECENTRALIZED_STATE.md`.
- Migration success: `migration.txt`; interrupted rollback:
  `migration-failure.txt`.
- Terraria: `terraria-load.txt` (190 slimes, MSPT), `terraria-placement.txt`
  (two TShock workers, placement shift), `terraria-dimensions.txt` (router up).
- Hytale: `hytale-referral.txt` (HMAC referral tests; runtime unverified).
- Demos: `two-worker-demo.txt` (idle join, load-shift, worker-loss on two real
  Paper workers) and `three-worker-demo.txt` (3 real Paper workers on one host).

Additional development transcripts (not benchmark JSON) are in
`development-transcripts.md`: transfer retry, two-session distribution, and
stale-worker avoidance.

This is evidence recovery, not live-session failover.

Extra demonstration — adaptive with the load moved to Worker B:

| Run | Load | Placement | Host median | Other median | File |
| --- | --- | --- | ---: | ---: | --- |
| Adaptive (load B) | 600 mobs on B | 1/1 → Worker A | **0.54 ms** (A) | 6.48 ms (B) | `2026-12-05T14-36-22-157Z-adaptive-run.json` |

This is the judge-choice demonstration: loading the other worker changed the
adaptive destination from B to A. It is still BOT / SINGLE-MACHINE, 10 s warm-up
and 15 s sample, 16/16 valid samples, load verified at 600 entities.

Caveats:

- The run JSONs were captured from the working tree before the repository's
  first commit, so their `environment.git` field says `unversioned`. The
  placement/telemetry code path measured is the same one committed at
  `11f9dc4`; later commits added documentation, the no-eligible probe message
  path, and the real-client transcript.
- Both workers are processes on the same laptop, so pinned-b is a same-hardware
  no-load control, not the Pi hardware control.
- n=1 per mode; time-to-playable includes first-join chunk/world work and is
  not a scheduler-only claim.
- `decisions-final.json` / `decisions-final.csv` are the proxy's full exported
  decision log from the final sequence. It also contains diagnostic/probe rows
  (`Fail1`, `NoW1`, `ProtoTest`, `Probe1`); use the run JSON files for the
  clean three-mode benchmark placements.
- For the public release, absolute local paths and the generating hostname in
  the run JSON/summary files were replaced with `<repo>`, `<user>`, and
  `chunkshift-laptop`. The measured values, samples, and decisions are
  unchanged; no token or secret value was ever present.
- `comparison.md` compares the three core runs. It correctly notes that adaptive
  picking B with A loaded is effectively a pinned-B workload for that single
  session; the load-B run is the reverse-direction proof that the choice is not
  hard-coded.

## Promotion checklist

A run may be cited only when all of these are true in its JSON:

1. `outcome` is `PASS` (or `PASS_WITH_WARNINGS` with the warning explicitly discussed).
2. `classification.realPlayer === false` is acknowledged in the write-up.
3. `classification.machineScope` matches the physical setup and is labeled as declared.
4. Both required workers are fresh with `windowTicks >= 20` at preflight and fresh throughout sampling.
5. Load verification succeeded (`loadActive` and `loadEntityCount > 0`).
6. Load covered the sampling window.
7. Every bot has an ACTIVE placement on the expected/actual worker.
8. `summary.validSampleCount > 0`; sample interval is ~1000 ms.
9. No stale/mode-mismatch samples.
10. Export succeeded (`cleanup.export`).
11. `compare.mjs` was run over the actual JSON files, and its verdict is quoted as-is.

## Regenerating

```bash
cd tools/bench
node verify.mjs
node bench.mjs --mode pinned-a --out ../../evidence
node bench.mjs --mode adaptive --out ../../evidence
node bench.mjs --mode pinned-b --out ../../evidence
node compare.mjs ../../evidence/<ts>-pinned-a-run.json \
  ../../evidence/<ts>-adaptive-run.json \
  ../../evidence/<ts>-pinned-b-run.json
```

Keep generated evidence local. Never edit a run JSON by hand.
