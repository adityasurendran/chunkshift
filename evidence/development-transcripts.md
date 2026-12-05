# Development transcripts

These are console/log excerpts from development runs, included so the public
repo does not contain unsupported “PASS” claims. They are **not** benchmark JSON
and they are not a substitute for the measured run files.

All tests below were single-machine; the two Paper workers were local processes.

## 1. Failed-transfer retry path

From a real-protocol-login test with two registered but unreachable fake
backends. The player was reserved to Worker A, the connection failed, and the
adaptive path retried Worker B before returning a clear message.

```text
[decision] adaptive session=ses-1de3239ad428-1 worker=worker-a outcome=TRANSFER_FAILED detail=kicked while connecting from worker-a: no reason supplied
[place] session=ses-1de3239ad428-1 retry -> worker-b after worker-a failed: no reason supplied
[decision] adaptive session=ses-1de3239ad428-1 worker=worker-b outcome=TRANSFER_FAILED detail=kicked while connecting from worker-b: no reason supplied
BOT_KICKED {"type":"compound","value":{"color":{"type":"string","value":"red"},"text":{"type":"string","value":"The dungeon worker did not accept the session. Please reconnect and ChunkShift will try again."}}}
```

This verifies the retry-once path and the player-facing message; it does not
claim a successful second backend because both fake backends were down.

## 2. Two live sessions distributed one per worker

From an idle two-worker run:

```text
SPAWN Idle1 at 1796479943019 pos=0.5,71.0,8.5
SPAWN Idle2 at 1796479944523 pos=0.5,71.0,8.5
proxy sessions:
  Idle1 -> worker-b ACTIVE adaptive
  Idle2 -> worker-a ACTIVE adaptive
```

Both sessions spawned in the arena, one on each worker.

## 3. New session avoids a stopped worker

Worker B was stopped, its telemetry went stale, and the next adaptive bot join
was placed on Worker A:

```text
[verify] proxy mode before join: adaptive
[verify] spawned in 1126 ms
[verify] placement: worker=worker-a session=ses-b5fae049411b-9 state=ACTIVE mode=adaptive
[verify] last placement decision: worker=worker-a outcome=CONNECTED
  reason="lowest pressure 0.0005 (0.07 ms median MSPT, 0/4 slots, 0 pending)
  among 1 eligible; ties resolve by utilisation then worker id"
[verify] disconnect: clean (end event)
PASS verify: ... ACTIVE on worker-a ... mode=adaptive
```

The “among 1 eligible” phrase is the stale-worker exclusion: only Worker A was
eligible at decision time.

## 4. Real client join

See [real-client-join.txt](real-client-join.txt). That check used no injected
load; the loaded measurements used protocol bots.
