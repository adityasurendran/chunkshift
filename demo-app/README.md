# Aether desktop demo app

A JavaFX desktop application that demonstrates Aether's load-aware session
placement. It is **not** a reimplementation: the placement decision is made by
the same `core/` classes the Velocity proxy runs (`Scheduler`,
`ReservationManager`, `RollingTickWindow`, and the `WorkerStatus` / `Eligibility`
DTOs). Only the telemetry source is simulated — there are no Minecraft servers,
no JDK-21-only Paper jars, and no network needed to run the demo.

## What it shows

- A cluster of workers (a fast "laptop" and a slower "Raspberry Pi") with live
  median/p95 MSPT, TPS, slot usage and RAM (red above 70%), plus sparklines.
- **Adaptive / pinned-a / pinned-b** modes.
- Inject a bounded mob load and watch the next session avoid the loaded worker.
- **Link device** by IP + access key, with a real `Test connection` probe and a
  SHA-256 key fingerprint; linked devices appear in a "Linked devices" list
  sorted by name.
- Take a worker down, remove a device, clear all sessions, or disconnect a
  single session from its chip.
- A decision log with the real reason strings, a full per-worker breakdown, and
  a JSONL export.

## Linking another computer

The access key is a **shared token**, not a login. On the other computer you run
the worker plugin configured with the same key (`config.yml` → `http.token`), and
then register its **IP + status port + key** here with **+ Link device…**. The
proxy (and this demo) polls that address's `/status` endpoint with the key header
(`X-ChunkShift-Token`). The demo simulates a linked device's load because it
cannot host real Paper, but **Test connection** performs a real HTTP probe.

## Run it

```powershell
# from the repo root, with Java 21 installed
.\gradlew.bat :demo-app:run
```

Headless sanity check (no display required):

```powershell
.\gradlew.bat :demo-app:run --args="--smoke"
```

Run the tests:

```powershell
.\gradlew.bat :demo-app:test
```

## Layout

```
demo-app/
  build.gradle                 JavaFX + application plugin, depends on :core
  src/main/resources/.../demo.css
  src/main/java/dev/chunkshift/demo/
    Main.java                  entry point (GUI or --smoke)
    DemoApp.java               JavaFX UI
    WorkerProbe.java           real /status HTTP probe + key helpers
    engine/SimulationEngine.java  tick loop + Scheduler/ReservationManager wiring
    engine/SimulatedWorker.java   per-worker telemetry simulation
  src/test/java/.../           engine + probe tests
```
