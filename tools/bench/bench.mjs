#!/usr/bin/env node
// ChunkShift end-to-end benchmark: admin API + real protocol bots + sampling.
//
// The harness is deliberately explicit about what it can prove. Every run is a
// BOT run and defaults to SINGLE-MACHINE unless the operator declares otherwise.

import { mkdirSync, writeFileSync } from 'node:fs';
import { totalmem, cpus, hostname, release, platform, arch } from 'node:os';
import { join, resolve } from 'node:path';

import {
  AdminClient,
  BenchError,
  DEFAULT_ADMIN_URL,
  DEFAULT_MC_VERSION,
  REPO_ROOT,
  TOOL_VERSION,
  collectSamples,
  connectBot,
  fmtNumber,
  gitInfo,
  maskToken,
  mdTable,
  normalizeStatus,
  parseArgs,
  percentile,
  resolveAdminToken,
  sleep,
  summarizeSamples,
  timestampStem,
  waitFor,
  waitForPlacement,
} from './lib.mjs';

const WORKER_A = 'worker-a';
const WORKER_B = 'worker-b';
const REQUIRED_WORKERS = [WORKER_A, WORKER_B];

const schema = {
  host: { type: 'string', default: '127.0.0.1' },
  port: { type: 'number', default: 25565 },
  version: { type: 'string', default: DEFAULT_MC_VERSION },
  admin: { type: 'string', default: process.env.CHUNKSHIFT_ADMIN_URL ?? DEFAULT_ADMIN_URL },
  token: { type: 'string', default: '' },
  'token-file': { type: 'string', default: '' },
  mode: { type: 'string', default: 'adaptive', choices: ['adaptive', 'pinned-a', 'pinned-b'] },
  bots: { type: 'number', default: 2 },
  'load-worker': { type: 'string', default: WORKER_A },
  mobs: { type: 'number', default: 600 },
  'load-seconds': { type: 'number', default: 90 },
  warmup: { type: 'number', default: 10 },
  sample: { type: 'number', default: 30 },
  repeat: { type: 'number', default: 1 },
  stagger: { type: 'number', default: 750 },
  'spawn-timeout': { type: 'number', default: 45000 },
  'active-timeout': { type: 'number', default: 20000 },
  'load-timeout': { type: 'number', default: 30000 },
  'username-prefix': { type: 'string', default: 'csb' },
  out: { type: 'string', default: join(REPO_ROOT, 'evidence') },
  'machine-scope': { type: 'string', default: 'single-machine', choices: ['single-machine', 'two-machine'] },
  'dry-run': { type: 'boolean', default: false },
};

function nowIso() {
  return new Date().toISOString();
}

function log(message) {
  console.log(`[bench] ${message}`);
}

function validateOptions(options) {
  const fail = (message) => {
    throw new BenchError(message, { stage: 'arguments' });
  };
  if (!Number.isInteger(options.port) || options.port < 1 || options.port > 65535) fail(`invalid --port ${options.port}`);
  if (!Number.isInteger(options.bots) || options.bots < 1 || options.bots > 20) fail('--bots must be an integer 1..20');
  if (!Number.isInteger(options.repeat) || options.repeat < 1 || options.repeat > 10) fail('--repeat must be 1..10');
  if (![WORKER_A, WORKER_B].includes(options['load-worker'])) {
    fail(`--load-worker must be ${WORKER_A} or ${WORKER_B}`);
  }
  for (const key of ['warmup', 'sample', 'stagger', 'load-timeout', 'spawn-timeout', 'active-timeout']) {
    if (!Number.isFinite(options[key]) || options[key] < 0) fail(`--${key} must be >= 0`);
  }
  if (options['load-seconds'] <= 0) fail('--load-seconds must be > 0');
  if (options.mobs <= 0) fail('--mobs must be > 0');
  if (!/^[A-Za-z0-9_]{1,12}$/.test(options['username-prefix'])) {
    fail('--username-prefix must be 1..12 letters/digits/underscores (Minecraft names are <=16 chars)');
  }
  if (options.warmup + options.sample > options['load-seconds']) {
    // Not fatal, but sampling would run outside the load window.
    console.warn(
      `[bench] WARNING: warmup (${options.warmup}s) + sample (${options.sample}s) exceeds load-seconds ` +
        `(${options['load-seconds']}s); the load will expire during sampling.`,
    );
  }
}

function snapshotStatus(status, takenAt = Date.now()) {
  const normalized = normalizeStatus(status);
  return {
    takenAt,
    mode: normalized.mode,
    workers: normalized.workers.map(({ raw, ...worker }) => worker),
    sessions: normalized.sessions.map(({ raw, ...session }) => session),
    lastDecision: normalized.lastDecision,
  };
}

function byWorkerId(workers) {
  return new Map(workers.map((worker) => [worker.workerId, worker]));
}

function expectedWorkerForMode(mode) {
  if (mode === 'pinned-a') return WORKER_A;
  if (mode === 'pinned-b') return WORKER_B;
  return null;
}

function checkWorkers(workers, { bots, loadWorker, mode, machineScope }) {
  const issues = [];
  const warnings = [];
  const map = byWorkerId(workers);
  for (const workerId of REQUIRED_WORKERS) {
    const worker = map.get(workerId);
    if (!worker) {
      issues.push(`required worker ${workerId} is missing from /api/status`);
      continue;
    }
    if (!worker.fresh) {
      issues.push(`worker ${workerId} is STALE${worker.lastError ? ` (${worker.lastError})` : ''}`);
    }
    if (!(worker.capacity > 0)) issues.push(`worker ${workerId} reports capacity=${worker.capacity ?? 'null'}`);
    if (!(worker.windowTicks >= 20)) {
      issues.push(
        `worker ${workerId} has windowTicks=${worker.windowTicks ?? 'null'} (need >= 20; worker is still warming up)`,
      );
    }
    if (worker.fresh && worker.lastError) warnings.push(`worker ${workerId} is fresh but has lastError: ${worker.lastError}`);
    if (!worker.machine) warnings.push(`worker ${workerId} did not report a machine label`);
  }
  if (!map.has(loadWorker)) issues.push(`--load-worker ${loadWorker} is not present in /api/status`);
  else if (!map.get(loadWorker).fresh) issues.push(`--load-worker ${loadWorker} is stale`);

  const expected = expectedWorkerForMode(mode);
  if (expected) {
    const worker = map.get(expected);
    if (worker && worker.capacity < bots) {
      issues.push(`${mode} expects all ${bots} bots on ${expected}, but its capacity is ${worker.capacity}`);
    }
  } else {
    const totalCapacity = REQUIRED_WORKERS.reduce((sum, id) => sum + (map.get(id)?.capacity ?? 0), 0);
    if (totalCapacity < bots) issues.push(`combined worker capacity ${totalCapacity} is below --bots ${bots}`);
  }

  if (machineScope === 'two-machine') {
    const machines = [...new Set(workers.map((worker) => worker.machine).filter(Boolean))];
    if (machines.length < 2) {
      issues.push(
        `--machine-scope two-machine was requested, but workers report only ${machines.length} distinct ` +
          `machine label(s): ${machines.join(', ') || '(none)'}`,
      );
    }
  }
  return { issues, warnings };
}

function printWorkerTable(workers) {
  const rows = workers.map((worker) => [
    worker.workerId,
    worker.label || '-',
    worker.machine || '-',
    worker.fresh ? 'yes' : 'NO',
    `${worker.os ?? '?'}/${worker.arch ?? '?'}`,
    worker.availableProcessors ?? '?',
    worker.maxMemoryMb ?? '?',
    worker.capacity ?? '?',
    worker.activeSessions ?? '?',
    fmtNumber(worker.msptMedian),
    fmtNumber(worker.msptP95),
    fmtNumber(worker.tps),
    worker.loadActive ? `yes (${worker.loadEntityCount ?? '?'})` : 'no',
  ]);
  console.log(
    mdTable(
      ['Worker', 'Label', 'Machine', 'Fresh', 'OS/Arch', 'CPUs', 'RAM MB', 'Cap', 'Active', 'MSPT med', 'MSPT p95', 'TPS', 'Load'],
      rows,
    ),
  );
}

function classifyRun({ machineScope, workers, baseUrl }) {
  const machines = [...new Set(workers.map((worker) => worker.machine).filter(Boolean))];
  const declaredTwoMachine = machineScope === 'two-machine' && machines.length >= 2;
  return {
    clientType: 'mineflayer-bot',
    realPlayer: false,
    machineScope: declaredTwoMachine ? 'two-machine-declared' : 'single-machine',
    twoMachineVerified: false,
    machineLabels: machines,
    note: declaredTwoMachine
      ? 'BOT / TWO-MACHINE (operator-declared). Clients are still protocol bots; machine labels are self-reported.'
      : 'BOT / SINGLE-MACHINE. Clients are protocol bots on one host; not a real-player or verified two-machine result.',
    adminBase: baseUrl,
  };
}

async function waitForLoad(client, workerId, timeoutMs) {
  let last = null;
  const started = Date.now();
  while (Date.now() - started <= timeoutMs) {
    const status = await client.status();
    const normalized = normalizeStatus(status);
    const worker = normalized.workers.find((w) => w.workerId === workerId);
    last = worker;
    if (worker?.fresh && worker.loadActive && (worker.loadEntityCount ?? 0) > 0) {
      return { status, snapshot: snapshotStatus(status), worker };
    }
    await sleep(500);
  }
  throw new BenchError(
    `load did not become active on ${workerId} within ${timeoutMs} ms ` +
      `(last: loadActive=${last?.loadActive ?? 'null'}, entities=${last?.loadEntityCount ?? 'null'}, ` +
      `lastError=${last?.lastError ?? 'none'}). Check POST /api/load and the worker's /admin/load.`,
    { stage: 'load', detail: { worker: last, elapsedMs: Date.now() - started } },
  );
}

function commandFailures(response) {
  if (!response) return [];
  const failures = [];
  if (response.ok === false) failures.push(response.error ?? 'response reported ok=false');
  for (const result of Array.isArray(response.results) ? response.results : []) {
    if (result?.error) failures.push(`${result.worker ?? 'worker'}: ${result.error}`);
    else if (result?.status !== undefined && !(Number(result.status) >= 200 && Number(result.status) < 300)) {
      failures.push(`${result.worker ?? 'worker'}: HTTP ${result.status} ${String(result.body ?? '').slice(0, 200)}`);
    }
  }
  return failures;
}

async function waitForReset(client, workerIds, timeoutMs = 20000) {
  let last = null;
  const started = Date.now();
  while (Date.now() - started <= timeoutMs) {
    const status = await client.status();
    const normalized = normalizeStatus(status);
    const workers = normalized.workers.filter((worker) => workerIds.includes(worker.workerId));
    last = workers;
    const clean =
      workers.length === workerIds.length &&
      workers.every(
        (worker) =>
          worker.fresh &&
          (worker.activeSessions ?? 0) === 0 &&
          (worker.pendingReservations ?? 0) === 0 &&
          worker.loadActive === false &&
          (worker.loadEntityCount ?? 0) === 0,
      );
    if (clean) return { status, snapshot: snapshotStatus(status), workers };
    await sleep(500);
  }
  const description = (last ?? [])
    .map(
      (worker) =>
        `${worker.workerId}: fresh=${worker.fresh}, active=${worker.activeSessions}, ` +
        `pending=${worker.pendingReservations}, load=${worker.loadActive}/${worker.loadEntityCount}`,
    )
    .join('; ');
  throw new BenchError(
    `workers did not reach a clean state within ${timeoutMs} ms ` +
      `(need 0 active sessions, 0 pending reservations, no load, fresh telemetry). Last: ${description || 'no workers'}`,
    { stage: 'reset', detail: { last } },
  );
}

async function launchBot({ index, options, runTag, admin, expectedWorker }) {
  const record = {
    index,
    username: `${options['username-prefix'].slice(0, 10)}${runTag}${index}`.slice(0, 16),
    requestAt: Date.now(),
    spawnedAt: null,
    activeAt: null,
    spawnMs: null,
    requestToSpawnMs: null,
    timeToPlayableMs: null,
    workerId: null,
    sessionId: null,
    state: null,
    sessionMode: null,
    expectedWorker,
    placementOk: false,
    sessionActiveAtEnd: null,
    unexpectedDisconnectAt: null,
    kickReason: null,
    error: null,
    botErrors: [],
  };
  let handle = null;
  try {
    handle = await connectBot({
      host: options.host,
      port: options.port,
      username: record.username,
      version: options.version,
      auth: 'offline',
      spawnTimeoutMs: options['spawn-timeout'],
    });
    record.spawnedAt = handle.spawnedAt;
    record.spawnMs = handle.spawnMs;
    record.requestToSpawnMs = handle.spawnedAt - record.requestAt;
    handle.intentionalDisconnect = false;
    handle.bot.once('kicked', (reason) => {
      record.kickReason = typeof reason === 'string' ? reason : JSON.stringify(reason);
      if (!handle.intentionalDisconnect) record.unexpectedDisconnectAt = Date.now();
    });
    handle.bot.once('end', () => {
      if (!handle.intentionalDisconnect) record.unexpectedDisconnectAt = Date.now();
    });

    const placement = await waitForPlacement(admin, record.username, {
      timeoutMs: options['active-timeout'],
    });
    record.activeAt = placement.observedAt;
    record.timeToPlayableMs = placement.observedAt - record.requestAt;
    record.workerId = placement.workerId;
    record.sessionId = placement.sessionId;
    record.state = placement.state;
    record.sessionMode = placement.mode;
    record.placementOk =
      Boolean(record.workerId) &&
      (expectedWorker ? record.workerId === expectedWorker : [WORKER_A, WORKER_B].includes(record.workerId));
    record.botErrors = handle.errors;
    return { record, handle };
  } catch (error) {
    record.error = error.message;
    record.botErrors = handle?.errors ?? [];
    if (handle) {
      handle.intentionalDisconnect = true;
      try {
        await handle.disconnect();
      } catch {
        // Best effort; the run is already aborting.
      }
    }
    return { record, handle: null };
  }
}

async function runOnce({ options, admin, runIndex, runTotal, runStartedAt, outDir }) {
  const runTag = Math.random().toString(36).slice(2, 6);
  const expectedWorker = expectedWorkerForMode(options.mode);
  const state = {
    stage: 'preflight',
    mutationsStarted: false,
    didReset: false,
    didExport: false,
    didDisconnect: false,
    failures: [],
    warnings: [],
    botHandles: [],
  };

  const record = {
    schemaVersion: 1,
    tool: { name: 'chunkshift-bench', version: TOOL_VERSION },
    runId: `${timestampStem(new Date(runStartedAt))}-${options.mode}-${runIndex}`,
    generatedAt: nowIso(),
    runIndex,
    runTotal,
    startedAt: new Date(runStartedAt).toISOString(),
    finishedAt: null,
    durationMs: null,
    environment: {
      node: process.version,
      platform: platform(),
      release: release(),
      arch: arch(),
      hostname: hostname(),
      cpuModel: cpus()[0]?.model ?? null,
      cpuCount: cpus().length,
      totalMemoryMb: Math.round(totalmem() / 1024 / 1024),
      cwd: process.cwd(),
      repoRoot: REPO_ROOT,
      git: gitInfo(REPO_ROOT),
      capturedAt: nowIso(),
    },
    proxy: {
      adminBase: admin.baseUrl,
      host: options.host,
      port: options.port,
      minecraftVersion: options.version,
      tokenSource: admin.tokenSource ?? (admin.token ? 'resolved' : 'none'),
    },
    config: {
      mode: options.mode,
      bots: options.bots,
      loadWorker: options['load-worker'],
      mobs: options.mobs,
      loadSeconds: options['load-seconds'],
      warmupSeconds: options.warmup,
      sampleSeconds: options.sample,
      staggerMs: options.stagger,
      repeat: options.repeat,
      spawnTimeoutMs: options['spawn-timeout'],
      activeTimeoutMs: options['active-timeout'],
      loadTimeoutMs: options['load-timeout'],
      machineScope: options['machine-scope'],
      usernamePrefix: options['username-prefix'],
    },
    classification: null,
    preflight: null,
    mode: options.mode,
    modeVerified: false,
    workers: { initial: null, loadStart: null, loadEnd: null, final: null },
    load: null,
    bots: [],
    samples: [],
    sampling: null,
    decisions: {
      initial: null,
      atModeSwitch: null,
      atLoadStart: null,
      atLoadEnd: null,
      final: null,
      observedSessionsAtEnd: [],
    },
    summary: null,
    cleanup: { disconnected: [], resetBefore: null, resetAfter: null, resetAll: null, export: null },
    failures: state.failures,
    warnings: state.warnings,
    outcome: 'FAIL',
    files: {},
  };

  const fail = (stage, message, detail = null) => {
    state.failures.push({ stage, message, detail, at: nowIso() });
  };
  const warn = (stage, message, detail = null) => {
    state.warnings.push({ stage, message, detail, at: nowIso() });
  };

  try {
    state.stage = 'status-initial';
    log(`run ${runIndex}/${runTotal}: reading /api/status from ${admin.baseUrl}`);
    const initialStatus = await admin.status();
    record.workers.initial = snapshotStatus(initialStatus);
    record.decisions.initial = record.workers.initial.lastDecision;
    const initialWorkers = record.workers.initial.workers;
    log('initial workers:');
    printWorkerTable(initialWorkers);

    record.classification = classifyRun({
      machineScope: options['machine-scope'],
      workers: initialWorkers,
      baseUrl: admin.baseUrl,
    });

    state.stage = 'preflight';
    record.preflight = checkWorkers(initialWorkers, {
      bots: options.bots,
      loadWorker: options['load-worker'],
      mode: options.mode,
      machineScope: options['machine-scope'],
    });
    if (initialStatus.controlEnabled === false) {
      record.preflight.issues.push(
        'admin API reports controlEnabled=false (admin token not configured on the proxy); mutations would return 503',
      );
    }
    if (record.preflight.issues.length > 0) {
      throw new BenchError(`preflight failed: ${record.preflight.issues.join('; ')}`, {
        stage: 'preflight',
        detail: record.preflight,
      });
    }
    for (const warning of record.preflight.warnings) warn('preflight', warning);

    state.stage = 'mode';
    state.mutationsStarted = true;
    log(`POST /api/mode -> ${options.mode}`);
    await admin.setMode(options.mode);
    await waitFor(
      async () => {
        const status = await admin.status();
        return status.mode === options.mode ? status : null;
      },
      { timeoutMs: 8000, intervalMs: 300, label: `proxy mode to become ${options.mode}` },
    );
    record.modeVerified = true;
    const modeStatus = await admin.status();
    record.decisions.atModeSwitch = modeStatus.lastDecision ?? null;

    state.stage = 'reset-before';
    log('POST /api/reset {"worker":"all"}');
    record.cleanup.resetBefore = await admin.reset('all');
    const resetBeforeFailures = commandFailures(record.cleanup.resetBefore);
    if (resetBeforeFailures.length > 0) {
      throw new BenchError(`reset failed before load: ${resetBeforeFailures.join('; ')}`, {
        stage: 'reset-before',
        detail: record.cleanup.resetBefore,
      });
    }
    await waitForReset(admin, REQUIRED_WORKERS, 20000);
    // /admin/reset returns 202 before the worker's main thread rebuilds the
    // room. Give that queued task a moment so the following /admin/load cannot
    // race it.
    await sleep(750);

    state.stage = 'load';
    log(`POST /api/load ${options['load-worker']} mobs=${options.mobs} seconds=${options['load-seconds']}`);
    const loadResponse = await admin.load(options['load-worker'], options.mobs, options['load-seconds']);
    const loadFailures = commandFailures(loadResponse);
    if (loadFailures.length > 0) {
      throw new BenchError(
        `POST /api/load was not accepted: ${loadFailures.join('; ')}. ` +
          `The worker may still be busy from a previous load; reset did not clear it.`,
        { stage: 'load', detail: loadResponse },
      );
    }
    const loadStarted = await waitForLoad(admin, options['load-worker'], options['load-timeout']);
    record.load = {
      requested: {
        worker: options['load-worker'],
        mobs: options.mobs,
        seconds: options['load-seconds'],
        postResponse: loadResponse,
      },
      verification: {
        started: true,
        at: nowIso(),
        worker: loadStarted.worker,
        loadActive: loadStarted.worker.loadActive,
        loadEntityCount: loadStarted.worker.loadEntityCount,
      },
      startSnapshot: loadStarted.snapshot,
      endSnapshot: null,
      activeAtSampleStart: null,
      entitiesAtSampleStart: null,
      activeAtSampleEnd: null,
      entitiesAtSampleEnd: null,
    };
    record.decisions.atLoadStart = loadStarted.snapshot.lastDecision ?? null;
    log(
      `load active on ${options['load-worker']}: entities=${loadStarted.worker.loadEntityCount}, ` +
        `remaining=${loadStarted.worker.loadRemainingMs ?? '?'} ms`,
    );

    state.stage = 'connect-bots';
    log(`connecting ${options.bots} bot(s), stagger ${options.stagger} ms, version ${options.version} (offline)`);
    const launches = [];
    for (let i = 1; i <= options.bots; i++) {
      launches.push(launchBot({ index: i, options, runTag, admin, expectedWorker }));
      if (i < options.bots && options.stagger > 0) await sleep(options.stagger);
    }
    const launched = await Promise.all(launches);
    for (const item of launched) {
      record.bots.push(item.record);
      if (item.handle) {
        state.botHandles.push(item.handle);
        item.handle.record = item.record;
      }
    }
    for (const bot of record.bots) {
      if (bot.error) fail('connect-bots', `bot ${bot.username}: ${bot.error}`);
      else if (!bot.placementOk) {
        fail(
          'connect-bots',
          `bot ${bot.username} landed on ${bot.workerId}, expected ` +
            `${expectedWorker ?? `${WORKER_A} or ${WORKER_B}`}`,
        );
      }
      log(
        `bot ${bot.username}: spawn=${bot.spawnMs ?? 'FAIL'} ms, ACTIVE=${bot.timeToPlayableMs ?? 'FAIL'} ms, ` +
          `worker=${bot.workerId ?? 'none'}, session=${bot.sessionId ?? 'none'}`,
      );
    }
    if (state.failures.length > 0) {
      throw new BenchError('one or more bots failed to connect or landed unexpectedly; aborting before sampling', {
        stage: 'connect-bots',
      });
    }

    state.stage = 'warmup';
    if (options.warmup > 0) {
      log(`warmup ${options.warmup}s`);
      await sleep(options.warmup * 1000);
    }

    state.stage = 'sample-start';
    const startStatus = await admin.status();
    record.workers.loadStart = snapshotStatus(startStatus);
    const startNormalized = normalizeStatus(startStatus);
    const loadWorkerStart = startNormalized.workers.find((w) => w.workerId === options['load-worker']);
    record.load.activeAtSampleStart = loadWorkerStart?.loadActive ?? null;
    record.load.entitiesAtSampleStart = loadWorkerStart?.loadEntityCount ?? null;
    record.decisions.atLoadStart = record.workers.loadStart.lastDecision ?? record.decisions.atLoadStart;
    if (!loadWorkerStart?.loadActive || !((loadWorkerStart?.loadEntityCount ?? 0) > 0)) {
      throw new BenchError(
        `load on ${options['load-worker']} is no longer active at sample start ` +
          `(loadActive=${loadWorkerStart?.loadActive}, entities=${loadWorkerStart?.loadEntityCount}). ` +
          `Increase --load-seconds or reduce --warmup.`,
        { stage: 'sample-start', detail: loadWorkerStart ?? null },
      );
    }
    const staleStart = REQUIRED_WORKERS.filter((id) => {
      const worker = startNormalized.workers.find((w) => w.workerId === id);
      return !worker?.fresh;
    });
    if (staleStart.length > 0) {
      throw new BenchError(`worker(s) stale at sample start: ${staleStart.join(', ')}`, { stage: 'sample-start' });
    }

    state.stage = 'sampling';
    log(`sampling ${options.sample}s every 1000 ms`);
    let collected;
    let samplingError = null;
    try {
      collected = await collectSamples(admin, { durationMs: options.sample * 1000, intervalMs: 1000 });
    } catch (error) {
      samplingError = error;
      collected = error.partial ?? {
        samples: [],
        errors: [{ error: error.message, at: Date.now() }],
        startedAt: Date.now(),
        endedAt: Date.now(),
        intervalMs: 1000,
      };
    }
    record.samples = collected.samples;
    state.stage = 'sample-end';
    if (samplingError) fail('sampling', samplingError.message, samplingError.detail ?? null);

    const endStatus = await admin.status();
    record.workers.loadEnd = snapshotStatus(endStatus);
    const endNormalized = normalizeStatus(endStatus);
    const loadWorkerEnd = endNormalized.workers.find((w) => w.workerId === options['load-worker']);
    record.load.activeAtSampleEnd = loadWorkerEnd?.loadActive ?? null;
    record.load.entitiesAtSampleEnd = loadWorkerEnd?.loadEntityCount ?? null;
    record.load.endSnapshot = record.workers.loadEnd;
    record.decisions.atLoadEnd = record.workers.loadEnd.lastDecision ?? null;
    record.decisions.observedSessionsAtEnd = record.workers.loadEnd.sessions;

    for (const bot of record.bots) {
      const session = endNormalized.sessions.find(
        (candidate) => candidate.player === bot.username || candidate.sessionId === bot.sessionId,
      );
      bot.sessionActiveAtEnd = session?.state === 'ACTIVE' && session.workerId === bot.workerId;
      if (bot.unexpectedDisconnectAt) {
        fail(
          'sampling',
          `bot ${bot.username} disconnected unexpectedly during the run` +
            (bot.kickReason ? `: ${bot.kickReason}` : ''),
        );
      } else if (!bot.sessionActiveAtEnd) {
        fail(
          'sampling',
          `bot ${bot.username} was not ACTIVE on ${bot.workerId} at sample end (last state=${session?.state ?? 'missing'})`,
        );
      }
    }

    const timeToPlayable = record.bots.map((bot) => bot.timeToPlayableMs).filter(Number.isFinite);
    record.summary = summarizeSamples(record.samples, {
      workerIds: REQUIRED_WORKERS,
      placements: record.bots.map((bot) => ({ workerId: bot.workerId, username: bot.username })),
      timeToPlayable,
    });

    const staleSamples = record.samples.filter(
      (sample) =>
        !sample.error &&
        REQUIRED_WORKERS.some((id) => sample.workers?.[id] && sample.workers[id].fresh === false),
    ).length;
    const modeMismatchSamples = record.samples.filter(
      (sample) => !sample.error && sample.mode !== options.mode,
    ).length;
    const missingWorkerSamples = record.samples.filter(
      (sample) => !sample.error && REQUIRED_WORKERS.some((id) => !sample.workers?.[id]),
    ).length;
    record.sampling = {
      requestedSeconds: options.sample,
      intervalMs: 1000,
      collectedAt: new Date(collected.endedAt).toISOString(),
      errors: collected.errors,
      staleSamples,
      modeMismatchSamples,
      missingWorkerSamples,
      loadCoveredAllSamples: Boolean(record.summary.load[options['load-worker']]?.coveredSampling),
      sampleIntervalMsObserved: record.summary.intervalMs,
    };
    if (staleSamples > 0) fail('sampling', `${staleSamples} sample(s) reported a stale worker`);
    if (modeMismatchSamples > 0) fail('sampling', `${modeMismatchSamples} sample(s) reported a mode other than ${options.mode}`);
    if (missingWorkerSamples > 0) {
      warn('sampling', `${missingWorkerSamples} sample(s) omitted one of the required workers`, {
        workers: REQUIRED_WORKERS,
      });
    }
    if (collected.errors.length > 0) {
      warn('sampling', `${collected.errors.length} /api/status poll(s) failed during sampling`, collected.errors);
    }
    if (record.summary.validSampleCount === 0) fail('sampling', 'no valid samples were collected');
    if (record.sampling.loadCoveredAllSamples === false) {
      warn(
        'sampling',
        `load was not active on ${options['load-worker']} for every sample; measured MSPT may include idle periods`,
      );
    }
    log(
      `samples: ${record.summary.validSampleCount}/${record.summary.sampleCount} valid, ` +
        `p95 all workers=${fmtNumber(record.summary.p95AllWorkers)} ms, ` +
        `placements=${JSON.stringify(record.summary.placementCounts.byWorker)}`,
    );

    if (options.mode === 'adaptive') {
      const distribution = REQUIRED_WORKERS.map(
        (id) => `${id}=${record.summary.placementCounts.byWorker[id] ?? 0}`,
      ).join(', ');
      log(`adaptive placement observed (not assumed): ${distribution}`);
    }

    state.stage = 'disconnect';
    log('disconnecting bots');
    const disconnected = await Promise.all(
      state.botHandles.map(async (handle) => {
        handle.intentionalDisconnect = true;
        const result = await handle.disconnect();
        return { username: handle.username, ...result, errors: handle.errors };
      }),
    );
    state.didDisconnect = true;
    record.cleanup.disconnected = disconnected;
    for (const handle of state.botHandles) {
      if (handle.record) handle.record.botErrors = handle.errors;
    }
    for (const item of disconnected) {
      if (!item.clean) warn('disconnect', `bot ${item.username} needed a forced close (${item.reason})`);
      if (item.errors?.length) {
        warn('disconnect', `bot ${item.username} recorded protocol errors`, item.errors);
      }
    }

    state.stage = 'reset-after';
    log('POST /api/reset {"worker":"all"} after run');
    record.cleanup.resetAfter = await admin.reset('all');
    record.cleanup.resetAll = record.cleanup.resetAfter;
    const resetAfterFailures = commandFailures(record.cleanup.resetAfter);
    if (resetAfterFailures.length > 0) {
      throw new BenchError(`reset failed after run: ${resetAfterFailures.join('; ')}`, {
        stage: 'reset-after',
        detail: record.cleanup.resetAfter,
      });
    }
    await waitForReset(admin, REQUIRED_WORKERS, 20000);
    state.didReset = true;

    state.stage = 'export';
    log('POST /api/export');
    record.cleanup.export = await admin.exportDecisions();
    state.didExport = true;
    if (record.cleanup.export?.ok === false || record.cleanup.export?.error) {
      throw new BenchError(`POST /api/export returned an error: ${JSON.stringify(record.cleanup.export)}`, {
        stage: 'export',
        detail: record.cleanup.export,
      });
    }

    state.stage = 'status-final';
    const finalStatus = await admin.status();
    record.workers.final = snapshotStatus(finalStatus);
    record.decisions.final = record.workers.final.lastDecision ?? null;

    state.stage = 'done';
  } catch (error) {
    fail(state.stage, error.message, error.detail ?? null);
    log(`FAIL at ${state.stage}: ${error.message}`);
  } finally {
    // Best-effort cleanup. Any cleanup failure is evidence, not a silent skip.
    if (!state.didDisconnect && state.botHandles.length > 0) {
      try {
        const disconnected = await Promise.all(
          state.botHandles.map(async (handle) => {
            handle.intentionalDisconnect = true;
            const result = await handle.disconnect();
            return { username: handle.username, ...result, errors: handle.errors };
          }),
        );
        state.didDisconnect = true;
        record.cleanup.disconnected = disconnected;
        for (const handle of state.botHandles) {
          if (handle.record) handle.record.botErrors = handle.errors;
        }
      } catch (error) {
        warn('cleanup-disconnect', error.message);
      }
    }
    if (state.mutationsStarted && !state.didReset) {
      try {
        record.cleanup.resetAll = await admin.reset('all');
        const resetFailures = commandFailures(record.cleanup.resetAll);
        if (resetFailures.length > 0) {
          fail('cleanup-reset', `reset returned worker errors: ${resetFailures.join('; ')}`);
        }
        await waitForReset(admin, REQUIRED_WORKERS, 20000);
        state.didReset = true;
      } catch (error) {
        fail('cleanup-reset', error.message, error.detail ?? null);
      }
    }
    if (state.mutationsStarted && !state.didExport) {
      try {
        record.cleanup.export = await admin.exportDecisions();
        state.didExport = true;
        if (record.cleanup.export?.ok === false || record.cleanup.export?.error) {
          fail('cleanup-export', `POST /api/export returned an error: ${JSON.stringify(record.cleanup.export)}`);
        }
      } catch (error) {
        fail('cleanup-export', error.message, error.detail ?? null);
      }
    }
    if (!record.workers.final && state.mutationsStarted) {
      try {
        record.workers.final = snapshotStatus(await admin.status());
        record.decisions.final = record.workers.final.lastDecision ?? null;
      } catch (error) {
        warn('cleanup-status', error.message);
      }
    }
  }

  record.finishedAt = nowIso();
  record.durationMs = Date.now() - runStartedAt;
  record.outcome = state.failures.length > 0 ? 'FAIL' : state.warnings.length > 0 ? 'PASS_WITH_WARNINGS' : 'PASS';

  const fileStem = `${timestampStem(new Date(runStartedAt))}-${options.mode}-${runTotal > 1 ? `run${runIndex}` : 'run'}`;
  const jsonPath = join(outDir, `${fileStem}.json`);
  const mdPath = join(outDir, `${fileStem}-summary.md`);
  record.files = { json: jsonPath, summary: mdPath };
  writeFileSync(jsonPath, `${JSON.stringify(record, null, 2)}\n`, 'utf8');
  writeFileSync(mdPath, renderSummary(record), 'utf8');
  log(`wrote ${jsonPath}`);
  log(`wrote ${mdPath}`);
  log(`run ${runIndex}/${runTotal}: ${record.outcome}`);
  return record;
}

// ---------------------------------------------------------------------------
// Summary rendering
// ---------------------------------------------------------------------------

function workerRows(workers) {
  return workers.map((worker) => [
    worker.workerId,
    worker.label || '-',
    worker.machine || '-',
    worker.fresh ? 'yes' : 'NO',
    `${worker.os ?? '?'}/${worker.arch ?? '?'}`,
    worker.availableProcessors ?? '?',
    worker.maxMemoryMb ?? '?',
    worker.capacity ?? '?',
    worker.activeSessions ?? '?',
    fmtNumber(worker.msptMedian),
    fmtNumber(worker.msptP95),
    fmtNumber(worker.tps),
    worker.loadActive ? `yes (${worker.loadEntityCount ?? '?'})` : 'no',
  ]);
}

function renderSummary(record) {
  const workers = record.workers.initial?.workers ?? [];
  const summary = record.summary;
  const lines = [];
  lines.push(`# ChunkShift benchmark — ${record.config.mode} run ${record.runIndex}/${record.runTotal}`);
  lines.push('');
  lines.push(`> **Label: ${record.classification?.note ?? 'UNVERIFIED'}**`);
  lines.push('>');
  lines.push('> This harness uses mineflayer protocol bots. It never claims a real-player result.');
  lines.push('');
  lines.push(`- Outcome: **${record.outcome}**`);
  lines.push(`- Started: ${record.startedAt}`);
  lines.push(`- Duration: ${(record.durationMs / 1000).toFixed(1)} s`);
  lines.push(`- Git: \`${record.environment.git.commit}\`${record.environment.git.dirty ? ' (dirty tree)' : ''}`);
  lines.push(`- Node: ${record.environment.node} on ${record.environment.platform}/${record.environment.arch}`);
  lines.push(`- Admin API: ${record.proxy.adminBase}`);
  lines.push(`- Proxy target: ${record.proxy.host}:${record.proxy.port} (Minecraft ${record.proxy.minecraftVersion}, offline bots)`);
  lines.push(`- Bots: ${record.config.bots} (prefix \`${record.config.usernamePrefix}\`)`);
  lines.push('');

  lines.push('## Configuration');
  lines.push('');
  lines.push(
    mdTable(
      ['Setting', 'Value'],
      [
        ['Mode', record.config.mode],
        ['Bots', record.config.bots],
        ['Load worker', record.config.loadWorker],
        ['Mobs', record.config.mobs],
        ['Load seconds', record.config.loadSeconds],
        ['Warmup', `${record.config.warmupSeconds}s`],
        ['Sample window', `${record.config.sampleSeconds}s`],
        ['Stagger', `${record.config.staggerMs} ms`],
        ['Repeat', record.config.repeat],
        ['Machine scope', record.config.machineScope],
      ],
    ),
  );
  lines.push('');

  lines.push('## Workers (initial)');
  lines.push('');
  lines.push(
    mdTable(
      ['Worker', 'Label', 'Machine', 'Fresh', 'OS/Arch', 'CPUs', 'RAM MB', 'Cap', 'Active', 'MSPT med', 'MSPT p95', 'TPS', 'Load'],
      workerRows(workers),
    ),
  );
  lines.push('');

  lines.push('## Placement');
  lines.push('');
  lines.push(
    mdTable(
      ['Bot', 'Worker', 'Session', 'Request→spawn (ms)', 'Spawn (ms)', 'Request→ACTIVE (ms)', 'Placement OK', 'Expected', 'State at end'],
      record.bots.map((bot) => [
        bot.username,
        bot.workerId ?? 'MISSING',
        bot.sessionId ?? 'MISSING',
        bot.requestToSpawnMs ?? 'FAIL',
        bot.spawnMs ?? 'FAIL',
        bot.timeToPlayableMs ?? 'FAIL',
        bot.placementOk ? 'yes' : 'NO',
        bot.expectedWorker ?? 'either worker',
        bot.sessionActiveAtEnd === null ? 'UNVERIFIED' : bot.sessionActiveAtEnd ? 'ACTIVE' : 'NOT ACTIVE',
      ]),
    ),
  );
  lines.push('');
  if (summary) {
    lines.push(`Placement counts: ${JSON.stringify(summary.placementCounts.byWorker)} (total ${summary.placementCounts.total}).`);
    if (record.config.mode === 'adaptive') {
      lines.push('Adaptive placement is recorded from proxy sessions, never assumed.');
    }
    lines.push('');
  }

  lines.push('## Measured MSPT (sampled over the window)');
  lines.push('');
  if (summary) {
    lines.push(
      mdTable(
        ['Worker', 'Machine', 'Samples', 'Median of sampled MSPT medians', 'p95 of sampled MSPT medians', 'Mean MSPT', 'Latest MSPT med', 'Latest TPS', 'Placements'],
        REQUIRED_WORKERS.map((id) => {
          const stats = summary.perWorker[id]?.sampledMsptMedian;
          const worker = workers.find((w) => w.workerId === id) ?? {};
          const latest = summary.perWorker[id]?.latest;
          return [
            id,
            worker.machine || '-',
            stats?.count ?? 0,
            fmtNumber(stats?.median),
            fmtNumber(stats?.p95),
            fmtNumber(stats?.mean),
            fmtNumber(latest?.msptMedian),
            fmtNumber(latest?.tps),
            summary.placementCounts.byWorker[id] ?? 0,
          ];
        }),
      ),
    );
    lines.push('');
    lines.push(`- Pooled p95 over all worker samples: **${fmtNumber(summary.p95AllWorkers)} ms**`);
    lines.push(`- Valid samples: ${summary.validSampleCount}/${summary.sampleCount}; observed interval ${fmtNumber(summary.intervalMs, 0)} ms`);
    lines.push(
      `- Time-to-playable (request→ACTIVE): median **${fmtNumber(summary.timeToPlayable.median, 0)} ms**, ` +
        `p95 ${fmtNumber(summary.timeToPlayable.p95, 0)} ms, mean ${fmtNumber(summary.timeToPlayable.mean, 0)} ms ` +
        `(n=${summary.timeToPlayable.count})`,
    );
    lines.push('');
  } else {
    lines.push('_No samples were collected. MSPT values are UNVERIFIED._');
    lines.push('');
  }

  lines.push('## Load verification');
  lines.push('');
  if (record.load) {
    lines.push(
      mdTable(
        ['Check', 'Value'],
        [
          ['Requested', `${record.load.requested.mobs} mobs for ${record.load.requested.seconds}s on ${record.load.requested.worker}`],
          ['Load became active (entities > 0)', `${record.load.verification.loadActive} / ${record.load.verification.loadEntityCount}`],
          ['Active at sample start', `${record.load.activeAtSampleStart} / ${record.load.entitiesAtSampleStart} entities`],
          ['Active at sample end', `${record.load.activeAtSampleEnd} / ${record.load.entitiesAtSampleEnd} entities`],
          ['Covered every sample', record.sampling?.loadCoveredAllSamples ?? 'UNVERIFIED'],
        ],
      ),
    );
    lines.push('');
  } else {
    lines.push('_Load was never verified. This run must not be used as loaded-worker evidence._');
    lines.push('');
  }

  lines.push('## Placement decisions (from /api/status)');
  lines.push('');
  const decisionRows = [
    ['initial', record.decisions.initial],
    ['at load start', record.decisions.atLoadStart],
    ['at load end', record.decisions.atLoadEnd],
    ['final', record.decisions.final],
  ];
  lines.push(
    mdTable(
      ['Snapshot', 'Mode', 'Selected worker', 'Outcome', 'Reason'],
      decisionRows.map(([label, decision]) => [
        label,
        decision?.mode ?? 'UNVERIFIED',
        decision?.selectedWorker ?? decision?.connectedWorker ?? 'UNVERIFIED',
        decision?.outcome ?? 'UNVERIFIED',
        decision?.reason ?? 'UNVERIFIED',
      ]),
    ),
  );
  lines.push('');
  if (record.decisions.observedSessionsAtEnd?.length) {
    lines.push(
      mdTable(
        ['Player', 'Worker', 'Session', 'State', 'Mode'],
        record.decisions.observedSessionsAtEnd.map((session) => [
          session.player ?? '-',
          session.workerId ?? '-',
          session.sessionId ?? '-',
          session.state ?? '-',
          session.mode ?? '-',
        ]),
      ),
    );
    lines.push('');
  }

  lines.push('## Failures and warnings');
  lines.push('');
  if (record.failures.length === 0) lines.push('- Failures: none');
  for (const failure of record.failures) lines.push(`- **FAILURE [${failure.stage}]** ${failure.message}`);
  if (record.warnings.length === 0) lines.push('- Warnings: none');
  for (const warning of record.warnings) lines.push(`- WARNING [${warning.stage}] ${warning.message}`);
  lines.push('');

  lines.push('## Evidence files');
  lines.push('');
  lines.push(`- JSON: \`${record.files.json}\``);
  lines.push(`- Summary: \`${record.files.summary}\``);
  if (record.cleanup.export) {
    lines.push(`- Export response: \`${JSON.stringify(record.cleanup.export)}\``);
  }
  lines.push('');
  lines.push('## Reproduce');
  lines.push('');
  lines.push('```bash');
  lines.push(
    `cd tools/bench && node bench.mjs --host ${record.proxy.host} --port ${record.proxy.port} ` +
      `--mode ${record.config.mode} --bots ${record.config.bots} --load-worker ${record.config.loadWorker} ` +
      `--mobs ${record.config.mobs} --load-seconds ${record.config.loadSeconds} ` +
      `--warmup ${record.config.warmupSeconds} --sample ${record.config.sampleSeconds}`,
  );
  lines.push('```');
  lines.push('');
  if (record.outcome !== 'PASS') {
    lines.push('> Do not cite this run as a benchmark result unless the failures above are resolved.');
    lines.push('');
  }
  return `${lines.join('\n')}\n`;
}

// ---------------------------------------------------------------------------
// Dry run / repeats / main
// ---------------------------------------------------------------------------

async function dryRun(options, admin) {
  log(`DRY RUN — no mode change, no load, no bots`);
  log(`admin: ${admin.baseUrl}, token: ${maskToken(admin.token)}`);
  const status = await admin.status();
  const snapshot = snapshotStatus(status);
  log('current workers:');
  printWorkerTable(snapshot.workers);
  const preflight = checkWorkers(snapshot.workers, {
    bots: options.bots,
    loadWorker: options['load-worker'],
    mode: options.mode,
    machineScope: options['machine-scope'],
  });
  const expected = expectedWorkerForMode(options.mode);
  log('');
  log('planned sequence:');
  log(` 1. preflight /api/status; require ${REQUIRED_WORKERS.join(' + ')} fresh`);
  log(` 2. POST /api/mode {"mode":"${options.mode}"} and verify status.mode`);
  log(` 3. POST /api/reset {"worker":"all"}; wait for 0 active sessions`);
  log(
    ` 4. POST /api/load {"worker":"${options['load-worker']}","mobs":${options.mobs},"seconds":${options['load-seconds']}}; ` +
      `wait for loadActive && loadEntityCount>0`,
  );
  log(
    ` 5. connect ${options.bots} bot(s) with ${options.stagger} ms stagger via ${options.host}:${options.port} ` +
      `(${options.version}, offline); wait for spawn + ACTIVE; ` +
      (expected ? `require ${expected}` : 'record actual adaptive placement'),
  );
  log(` 6. warmup ${options.warmup}s, sample ${options.sample}s`);
  log(` 7. disconnect bots, POST /api/reset all, POST /api/export`);
  log(` 8. write evidence JSON + summary to ${resolve(options.out)}`);
  if (options.repeat > 1) log(` 9. repeat the whole sequence ${options.repeat} times and write a combined summary`);
  log('');
  log(`classification: ${classifyRun({ machineScope: options['machine-scope'], workers: snapshot.workers, baseUrl: admin.baseUrl }).note}`);
  log('token presence checked; the token is not authenticated because /api/status is read-only/public.');
  if (status.controlEnabled === false) {
    preflight.issues.push('admin API reports controlEnabled=false; mutations would return 503');
  }
  if (preflight.warnings.length) for (const warning of preflight.warnings) log(`WARNING: ${warning}`);
  if (preflight.issues.length) {
    for (const issue of preflight.issues) console.error(`[bench] PREFLIGHT ISSUE: ${issue}`);
    process.exitCode = 1;
    log('dry run finished with preflight issues (no changes were made)');
  } else {
    log('dry run OK: admin API reachable, token resolved, workers fresh, plan validated');
  }
}

function renderCombined(runs, mode) {
  const lines = [];
  lines.push(`# ChunkShift benchmark — ${mode}, ${runs.length} repeat(s)`);
  lines.push('');
  lines.push('> **Label: BOT runs.** Not real-player results. Machine scope follows each run\'s classification.');
  lines.push('');
  lines.push(
    mdTable(
      ['Run', 'Outcome', 'Bots', 'Placements', 'Median MSPT (A)', 'p95 MSPT (A)', 'Median MSPT (B)', 'p95 MSPT (B)', 'p95 all', 'TTP median (ms)', 'TTP p95 (ms)', 'Samples', 'Load entities', 'Failures'],
      runs.map((run) => {
        const summary = run.summary ?? {};
        const a = summary.perWorker?.[WORKER_A]?.sampledMsptMedian;
        const b = summary.perWorker?.[WORKER_B]?.sampledMsptMedian;
        return [
          run.runIndex,
          run.outcome,
          run.config.bots,
          JSON.stringify(summary.placementCounts?.byWorker ?? {}),
          fmtNumber(a?.median),
          fmtNumber(a?.p95),
          fmtNumber(b?.median),
          fmtNumber(b?.p95),
          fmtNumber(summary.p95AllWorkers),
          fmtNumber(summary.timeToPlayable?.median, 0),
          fmtNumber(summary.timeToPlayable?.p95, 0),
          summary.validSampleCount ?? 0,
          summary.load?.[run.config.loadWorker]?.maxEntityCount ?? 'UNVERIFIED',
          run.failures.length,
        ];
      }),
    ),
  );
  lines.push('');
  if (runs.length > 1) {
    const p95s = runs.map((run) => run.summary?.p95AllWorkers).filter(Number.isFinite);
    const ttps = runs.map((run) => run.summary?.timeToPlayable?.median).filter(Number.isFinite);
    lines.push(`- p95 all workers across repeats: median ${fmtNumber(percentile(p95s, 50))} ms, spread ${fmtNumber(p95s.length ? Math.max(...p95s) - Math.min(...p95s) : null)} ms`);
    lines.push(`- Time-to-playable median across repeats: median ${fmtNumber(percentile(ttps, 50), 0)} ms, spread ${fmtNumber(ttps.length ? Math.max(...ttps) - Math.min(...ttps) : null, 0)} ms`);
    lines.push('');
  }
  lines.push('Run JSON files:');
  for (const run of runs) lines.push(`- \`${run.files.json}\``);
  lines.push('');
  const failed = runs.filter((run) => run.outcome === 'FAIL');
  if (failed.length > 0) {
    lines.push(`> ${failed.length} of ${runs.length} repeat(s) FAILED. Do not cite the combined run as a benchmark result.`);
    lines.push('');
  }
  return `${lines.join('\n')}\n`;
}

async function main() {
  const { values: options } = parseArgs(process.argv.slice(2), schema);
  validateOptions(options);
  const outDir = resolve(options.out);
  const { token, source } = resolveAdminToken({
    token: options.token,
    tokenFile: options['token-file'] || undefined,
    required: true,
  });
  const admin = new AdminClient({ baseUrl: options.admin, token });
  admin.tokenSource = source;
  log(`ChunkShift bench ${TOOL_VERSION}; token source: ${source}; admin: ${admin.baseUrl}`);

  if (options['dry-run']) {
    await dryRun(options, admin);
    return;
  }

  mkdirSync(outDir, { recursive: true });
  const firstRunAt = Date.now();
  const runs = [];
  for (let i = 1; i <= options.repeat; i++) {
    const run = await runOnce({
      options,
      admin,
      runIndex: i,
      runTotal: options.repeat,
      runStartedAt: Date.now(),
      outDir,
    });
    runs.push(run);
    if (run.outcome === 'FAIL') {
      if (i < options.repeat) log(`stopping repeats after failed run ${i}`);
      break;
    }
  }

  if (options.repeat > 1) {
    const combinedPath = join(
      outDir,
      `${timestampStem(new Date(firstRunAt))}-${options.mode}-combined-summary.md`,
    );
    writeFileSync(combinedPath, renderCombined(runs, options.mode), 'utf8');
    log(`wrote ${combinedPath}`);
  }

  const failed = runs.filter((run) => run.outcome === 'FAIL');
  if (failed.length > 0) {
    console.error(`[bench] FAIL: ${failed.length} run(s) failed. See the run summaries for details.`);
    process.exitCode = 1;
  } else {
    log(`PASS: ${runs.length} run(s) completed. Classification: BOT. Files in ${outDir}`);
  }
}

main().catch((error) => {
  console.error(`[bench] FATAL: ${error.message}`);
  if (error.stage) console.error(`[bench] stage: ${error.stage}`);
  process.exitCode = 1;
});
