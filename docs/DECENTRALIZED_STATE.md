# Decentralized evidence state

## The problem

The original design kept `decisions.jsonl` only on the proxy laptop. If that
machine was lost, the historical evidence was lost with it, even though the
workers were still running. That is a bad property for an event or a hackathon
demo: the “leader” laptop becomes a single point of data loss.

## The design

Every worker now keeps a **full local SQLite copy** of the proxy’s terminal
decision/evidence stream.

```
                 proxy (leader)
                 decisions.jsonl + in-memory tail
                    │        │
          push rows │        │ push rows
                    ▼        ▼
          Worker A SQLite  Worker B SQLite
          chunkshift-state.db
```

Each row has:

- `eventId` — deterministic idempotency key
  (`sessionId#attempt#timestamp#outcome`),
- `seq` — monotonically increasing replication sequence,
- the full decision JSON, including every worker’s measurements, eligibility,
  selected worker, reason, outcome, and handoff time.

The proxy:

1. assigns `seq`/`eventId` when it appends a decision,
2. pushes missing rows to every worker every 2 seconds,
3. pulls newer rows back if a worker has a higher sequence,
4. on startup, pulls the full history from every reachable worker before the
   admin API starts serving.

The worker:

- stores rows in `plugins/ChunkShiftWorker/chunkshift-state.db`,
- exposes `GET /mirror/summary`,
- exposes `GET /mirror/decisions?after=N&limit=N`,
- accepts `POST /mirror/decisions` with a batch,
- never touches Bukkit state from the HTTP thread.

## What this guarantees

- Every running worker has a complete copy of the decision/evidence history.
- If the proxy laptop is lost, a new proxy can recover from any worker.
- If the proxy’s local JSONL is deleted while it is running, the operator can
  call `POST /api/state/recover` (dashboard button or
  `scripts/state-recover.ps1`) to rebuild it from the worker copies. Explicit
  recovery **replaces** the local log with the union of worker rows; it is not a
  merge that preserves local-only rows.
- The local JSONL is rewritten with stable `seq`/`eventId` values, so future
  syncs are idempotent.
- Replication is idempotent: re-sending the same row does not duplicate it.

## What this does not guarantee

- **Live sessions are not migrated.** The proxy is still the live entry point;
  if it dies, players disconnect. A new proxy can recover the evidence history
  and accept new sessions, but not resurrect an in-flight session.
- This is **not a consensus database** and does not implement leader election,
  quorum, or multi-writer conflict resolution. It assumes one active proxy.
- A worker disk failure loses that worker’s copy. Other workers still have a
  copy. If every copy is lost, the data is lost.
- The mirror endpoint is HTTP on the trusted LAN with the worker token. Do not
  expose it publicly.
- The SQLite mirror is evidence/session metadata, not a replacement for the
  actual Minecraft world saves. World data is per worker and is not replicated.

## Verified locally

The local run had both workers on the laptop. After 20 decisions:

- proxy local: **20 rows, latest seq 20**
- worker-a mirror: **20 rows, latest seq 20**
- worker-b mirror: **20 rows, latest seq 20**

Then the proxy was stopped and its local `decisions.jsonl` was moved away.
On restart:

```
[state] recovered 20 decision row(s) from worker-a
```

The proxy dashboard showed 20 rows again, and the local JSONL was recreated.

A second test deleted the local JSONL **while the proxy was still running**
(the harder case, because the in-memory index still knew the rows). The explicit
recovery endpoint rebuilt the file from the worker copies:

```
[state] explicit recovery rebuilt 21 row(s) from worker mirrors
[state] operator recovery rebuilt 21 row(s)
```

The recreated local file had 21 lines. This verifies leader-loss **evidence
recovery**, not live-session failover.

## Operator commands

```powershell
powershell -ExecutionPolicy Bypass -File scripts\state-status.ps1
powershell -ExecutionPolicy Bypass -File scripts\state-recover.ps1
```

```bash
./scripts/state-status.sh
./scripts/state-recover.sh
```

## Why SQLite instead of a central database?

SQLite is a normal embedded database, and it fits the goal “the data lives on
everyone’s PC”:

- no separate database host,
- no new network service to secure,
- one file per worker,
- survives the leader laptop,
- works on the Pi with the bundled ARM64 native library.

If the project later needs multi-proxy concurrent writers, the mirror interface
can be backed by Postgres or a replicated store, but that is a different
consistency problem and was not needed for this build.
