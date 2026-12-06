# ChunkShift desktop demo app

A JavaFX desktop application that demonstrates ChunkShift's load-aware session
placement. It is **not** a reimplementation: the placement decision is made by
the same `core/` classes the Velocity proxy runs (`Scheduler`,
`ReservationManager`, `RollingTickWindow`, and the `WorkerStatus` / `Eligibility`
DTOs). Only the telemetry source is simulated — there are no Minecraft servers,
no JDK-21-only Paper jars, and no network needed to run the demo.

## What it shows

- Two workers (a fast "laptop" and a slower "Raspberry Pi") with live median/p95
  MSPT, TPS, and slot usage, plus a rolling sparkline.
- **Adaptive / pinned-a / pinned-b** modes.
- Inject a bounded mob load into either worker's arena and watch the next session
  avoid the loaded worker (the score `0.65·util + 0.35·min(mspt/max, 2)` rises).
- **Take down** a worker and watch new sessions avoid it (stale telemetry).
- A decision log with the real reason strings and a full per-worker eligibility
  breakdown, and a JSONL export.

## Run it

```powershell
# from the repo root, with Java 21 installed
.\gradlew.bat :demo-app:run
```

Headless sanity check (no display required):

```powershell
.\gradlew.bat :demo-app:run --args="--smoke"
```

Run the engine tests:

```powershell
.\gradlew.bat :demo-app:test
```

## Layout

```
demo-app/
  build.gradle                 JavaFX + application plugin, depends on :core
  src/main/java/dev/chunkshift/demo/
    Main.java                  entry point (GUI or --smoke)
    DemoApp.java               JavaFX UI
    engine/SimulationEngine.java  tick loop + Scheduler/ReservationManager wiring
    engine/SimulatedWorker.java   per-worker telemetry simulation
  src/test/java/.../SimulationEngineTest.java
```
