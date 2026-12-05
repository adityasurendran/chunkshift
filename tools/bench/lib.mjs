// Shared ChunkShift benchmark helpers: admin API, mineflayer bot lifecycle,
// placement lookup, and per-worker MSPT sampling.
//
// Everything here is intentionally dependency-light (Node built-ins + mineflayer
// loaded lazily only when a bot is actually created).

import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const HERE = dirname(fileURLToPath(import.meta.url));
export const REPO_ROOT = resolve(HERE, '..', '..');
export const DEFAULT_ADMIN_URL = 'http://127.0.0.1:8080';
export const DEFAULT_TOKEN_FILE = join(REPO_ROOT, 'runtime', 'secrets', 'admin-token.txt');
export const DEFAULT_MC_VERSION = '1.21.11';
export const TOOL_VERSION = '0.1.0';

export class BenchError extends Error {
  constructor(message, options = {}) {
    super(message);
    this.name = 'BenchError';
    this.stage = options.stage ?? null;
    this.detail = options.detail ?? null;
    this.cause = options.cause;
  }
}

export class AdminError extends BenchError {
  constructor(message, options = {}) {
    super(message, options);
    this.name = 'AdminError';
    this.url = options.url ?? null;
    this.method = options.method ?? null;
    this.status = options.status ?? null;
    this.body = options.body ?? null;
  }
}

export function sleep(ms) {
  return new Promise((resolvePromise) => setTimeout(resolvePromise, ms));
}

// ---------------------------------------------------------------------------
// CLI parsing
// ---------------------------------------------------------------------------

/**
 * schema: { name: { type: 'string'|'number'|'boolean', default, alias?, choices? } }
 * Supports --name value, --name=value, --no-name for booleans, and -x aliases.
 * Unknown arguments throw instead of being silently ignored.
 */
export function parseArgs(argv, schema = {}) {
  const values = {};
  const positionals = [];
  const byAlias = new Map();
  for (const [name, spec] of Object.entries(schema)) {
    values[name] = spec.default;
    if (spec.alias) byAlias.set(spec.alias, name);
  }
  for (let i = 0; i < argv.length; i++) {
    const token = argv[i];
    if (token === '--') {
      positionals.push(...argv.slice(i + 1));
      break;
    }
    if (!token.startsWith('-') || token === '-') {
      positionals.push(token);
      continue;
    }
    const long = token.startsWith('--');
    let raw = long ? token.slice(2) : token.slice(1);
    let inlineValue;
    const eq = raw.indexOf('=');
    if (eq >= 0) {
      inlineValue = raw.slice(eq + 1);
      raw = raw.slice(0, eq);
    }
    let negated = false;
    if (long && raw.startsWith('no-')) {
      negated = true;
      raw = raw.slice(3);
    }
    const name = byAlias.get(raw) ?? raw;
    const spec = schema[name];
    if (!spec) throw new BenchError(`unknown option: ${token}`);
    if (spec.type === 'boolean') {
      if (inlineValue !== undefined) {
        values[name] = !['0', 'false', 'no', 'off'].includes(inlineValue.toLowerCase());
      } else {
        values[name] = !negated;
      }
      continue;
    }
    const value = inlineValue !== undefined ? inlineValue : argv[++i];
    if (value === undefined) throw new BenchError(`option --${name} needs a value`);
    if (spec.type === 'number') {
      const parsed = Number(value);
      if (!Number.isFinite(parsed)) throw new BenchError(`option --${name} must be a number, got "${value}"`);
      values[name] = parsed;
    } else {
      values[name] = value;
    }
    if (spec.choices && !spec.choices.includes(values[name])) {
      throw new BenchError(`option --${name} must be one of ${spec.choices.join(', ')}; got "${values[name]}"`);
    }
  }
  return { values, positionals };
}

// ---------------------------------------------------------------------------
// Small utilities
// ---------------------------------------------------------------------------

export function normalizeBaseUrl(value) {
  const url = String(value ?? '').trim();
  if (!url) throw new BenchError('admin base URL is empty');
  let parsed;
  try {
    parsed = new URL(url);
  } catch {
    throw new BenchError(`invalid admin base URL "${url}" (expected e.g. http://127.0.0.1:8080)`);
  }
  if (!['http:', 'https:'].includes(parsed.protocol)) {
    throw new BenchError(`admin base URL must be http or https, got ${parsed.protocol}`);
  }
  return parsed.toString().replace(/\/$/, '');
}

export function timestampStem(date = new Date()) {
  return date.toISOString().replace(/[:.]/g, '-');
}

export function percentile(values, p) {
  const sorted = values.filter((v) => Number.isFinite(v)).sort((a, b) => a - b);
  if (sorted.length === 0) return null;
  if (sorted.length === 1) return sorted[0];
  const rank = ((sorted.length - 1) * p) / 100;
  const lower = Math.floor(rank);
  const upper = Math.ceil(rank);
  if (lower === upper) return sorted[lower];
  const weight = rank - lower;
  return sorted[lower] * (1 - weight) + sorted[upper] * weight;
}

export function statsOf(values) {
  const clean = values.filter((v) => Number.isFinite(v));
  if (clean.length === 0) {
    return { count: 0, median: null, p95: null, mean: null, min: null, max: null };
  }
  const sum = clean.reduce((a, b) => a + b, 0);
  return {
    count: clean.length,
    median: percentile(clean, 50),
    p95: percentile(clean, 95),
    mean: sum / clean.length,
    min: Math.min(...clean),
    max: Math.max(...clean),
  };
}

export function round(value, digits = 3) {
  if (!Number.isFinite(value)) return null;
  const factor = 10 ** digits;
  return Math.round(value * factor) / factor;
}

export function csvCell(value) {
  if (value === null || value === undefined) return '';
  return String(value).replaceAll('|', '/').replaceAll('\n', ' ');
}

export function mdTable(headers, rows) {
  const head = `| ${headers.map((h) => csvCell(h)).join(' | ')} |`;
  const sep = `| ${headers.map(() => '---').join(' | ')} |`;
  const body = rows.map((row) => `| ${row.map((cell) => csvCell(cell)).join(' | ')} |`);
  return [head, sep, ...body].join('\n');
}

export function fmtNumber(value, digits = 2) {
  return Number.isFinite(value) ? value.toFixed(digits) : 'UNVERIFIED';
}

export function maskToken(token) {
  if (!token) return '(none)';
  if (token.length <= 6) return '*'.repeat(token.length);
  return `${token.slice(0, 3)}...${token.slice(-3)} (${token.length} chars)`;
}

// ---------------------------------------------------------------------------
// Token / environment
// ---------------------------------------------------------------------------

/**
 * Resolve the admin token from CLI, env, or the generated secret file.
 * Returns { token, source }. With required=false a missing token yields null.
 */
export function resolveAdminToken({ token, tokenFile, required = true } = {}) {
  if (token && String(token).trim()) {
    return { token: String(token).trim(), source: 'cli' };
  }
  const envToken = process.env.CHUNKSHIFT_ADMIN_TOKEN;
  if (envToken && envToken.trim()) {
    return { token: envToken.trim(), source: 'env:CHUNKSHIFT_ADMIN_TOKEN' };
  }
  const file = tokenFile
    ? resolve(String(tokenFile))
    : process.env.CHUNKSHIFT_ADMIN_TOKEN_FILE
      ? resolve(process.env.CHUNKSHIFT_ADMIN_TOKEN_FILE)
      : DEFAULT_TOKEN_FILE;
  if (existsSync(file)) {
    const value = readFileSync(file, 'utf8').trim();
    if (value) return { token: value, source: `file:${file}` };
  }
  if (!required) return { token: null, source: 'none' };
  throw new BenchError(
    `admin token not found. Generate runtime/secrets/admin-token.txt, set CHUNKSHIFT_ADMIN_TOKEN, ` +
      `or pass --token/--token-file. Looked at: ${file}`,
  );
}

export function gitInfo(cwd = REPO_ROOT) {
  const run = (args) => {
    try {
      return execFileSync('git', args, { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
    } catch {
      return null;
    }
  };
  const commit = run(['rev-parse', 'HEAD']);
  if (!commit) {
    return { available: false, commit: 'unversioned', branch: null, dirty: null, note: 'not a git repository' };
  }
  const status = run(['status', '--porcelain']);
  return {
    available: true,
    commit,
    short: commit.slice(0, 12),
    branch: run(['rev-parse', '--abbrev-ref', 'HEAD']),
    dirty: status === null ? null : status.length > 0,
  };
}

// ---------------------------------------------------------------------------
// Admin API client
// ---------------------------------------------------------------------------

export class AdminClient {
  constructor({ baseUrl = DEFAULT_ADMIN_URL, token = null, timeoutMs = 8000 } = {}) {
    this.baseUrl = normalizeBaseUrl(baseUrl);
    this.token = token;
    this.timeoutMs = timeoutMs;
  }

  async request(method, path, body) {
    const url = `${this.baseUrl}${path.startsWith('/') ? path : `/${path}`}`;
    const headers = { Accept: 'application/json' };
    if (this.token) headers['X-Admin-Token'] = this.token;
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), this.timeoutMs);
    let response;
    try {
      response = await fetch(url, {
        method,
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
        signal: controller.signal,
      });
    } catch (cause) {
      const timedOut = cause?.name === 'AbortError';
      throw new AdminError(
        timedOut
          ? `${method} ${url} timed out after ${this.timeoutMs} ms. Is the proxy admin listener up?`
          : `${method} ${url} failed: ${cause?.message ?? cause}. Is the proxy running on ${this.baseUrl}?`,
        { url, method, cause, detail: timedOut ? 'timeout' : 'network' },
      );
    } finally {
      clearTimeout(timer);
    }

    const text = await response.text();
    let parsed = null;
    if (text) {
      try {
        parsed = JSON.parse(text);
      } catch {
        parsed = text;
      }
    }
    if (!response.ok) {
      const snippet = typeof parsed === 'string' ? parsed.slice(0, 400) : JSON.stringify(parsed ?? {}).slice(0, 400);
      let hint = '';
      if (response.status === 401 || response.status === 403) {
        hint = ' Check X-Admin-Token (runtime/secrets/admin-token.txt or --token).';
      } else if (response.status === 404) {
        hint = ` Check that ${this.baseUrl} is the ChunkShift admin API and the endpoint exists.`;
      }
      throw new AdminError(`${method} ${url} -> HTTP ${response.status}${hint} ${snippet}`, {
        url,
        method,
        status: response.status,
        body: parsed,
      });
    }
    return { status: response.status, body: parsed, headers: response.headers };
  }

  async status() {
    const { body } = await this.request('GET', '/api/status');
    assertStatusShape(body);
    return body;
  }

  async setMode(mode) {
    const { body } = await this.request('POST', '/api/mode', { mode });
    return body;
  }

  async load(worker, mobs, seconds) {
    const { body } = await this.request('POST', '/api/load', { worker, mobs, seconds });
    return body;
  }

  async reset(worker = 'all') {
    const { body } = await this.request('POST', '/api/reset', { worker });
    return body;
  }

  async exportDecisions() {
    const { body } = await this.request('POST', '/api/export', {});
    return body;
  }
}

export function assertStatusShape(status) {
  if (!status || typeof status !== 'object') {
    throw new BenchError('GET /api/status returned no JSON object');
  }
  if (!Array.isArray(status.workers)) {
    throw new BenchError('GET /api/status is missing workers[]; unexpected admin API shape');
  }
  if (status.sessions !== undefined && !Array.isArray(status.sessions)) {
    throw new BenchError('GET /api/status sessions must be an array');
  }
}

// ---------------------------------------------------------------------------
// Status normalization
// ---------------------------------------------------------------------------

export function normalizeWorker(raw = {}) {
  return {
    workerId: raw.workerId ?? raw.id ?? '',
    serverName: raw.serverName ?? '',
    label: raw.label ?? '',
    machine: raw.machine ?? '',
    fresh: raw.fresh === true,
    lastError: raw.lastError ?? null,
    msptMedian: numOrNull(raw.msptMedian),
    msptP95: numOrNull(raw.msptP95),
    msptMean: numOrNull(raw.msptMean),
    tps: numOrNull(raw.tps),
    capacity: numOrNull(raw.capacity),
    activeSessions: numOrNull(raw.activeSessions),
    paperSessions: numOrNull(raw.paperSessions),
    pendingReservations: numOrNull(raw.pendingReservations),
    loadActive: raw.loadActive === true,
    loadEntityCount: numOrNull(raw.loadEntityCount),
    // Identity/telemetry fields the worker may expose; kept when present.
    minecraftVersion: raw.minecraftVersion ?? null,
    paperVersion: raw.paperVersion ?? null,
    javaVersion: raw.javaVersion ?? null,
    os: raw.os ?? null,
    arch: raw.arch ?? null,
    availableProcessors: numOrNull(raw.availableProcessors),
    maxMemoryMb: numOrNull(raw.maxMemoryMb),
    windowTicks: numOrNull(raw.windowTicks),
    arenaLoaded: raw.arenaLoaded ?? null,
    arenaChunksLoaded: numOrNull(raw.arenaChunksLoaded),
    loadRemainingMs: numOrNull(raw.loadRemainingMs),
    uptimeSec: numOrNull(raw.uptimeSec),
    reportedAtEpochMs: numOrNull(raw.reportedAtEpochMs),
    raw,
  };
}

function numOrNull(value) {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

export function normalizeSession(raw = {}) {
  return {
    sessionId: raw.sessionId ?? null,
    player: raw.player ?? raw.playerName ?? raw.username ?? null,
    workerId: raw.workerId ?? null,
    serverName: raw.serverName ?? null,
    state: String(raw.state ?? 'UNKNOWN').toUpperCase(),
    mode: raw.mode ?? null,
    attempt: numOrNull(raw.attempt),
    connectedAtMs: numOrNull(raw.connectedAtMs),
    raw,
  };
}

export function normalizeStatus(status) {
  return {
    mode: status?.mode ?? null,
    workers: Array.isArray(status?.workers) ? status.workers.map(normalizeWorker) : [],
    sessions: Array.isArray(status?.sessions) ? status.sessions.map(normalizeSession) : [],
    lastDecision: status?.lastDecision ?? null,
  };
}

export function workerById(status, workerId) {
  const workers = Array.isArray(status?.workers) ? status.workers : [];
  return workers.find((worker) => (worker.workerId ?? worker.id) === workerId) ?? null;
}

export function findSessionForPlayer(status, player) {
  const sessions = Array.isArray(status?.sessions) ? status.sessions.map(normalizeSession) : [];
  const exact = sessions.find((session) => session.player === player);
  if (exact) return exact;
  const lower = String(player).toLowerCase();
  return sessions.find((session) => String(session.player ?? '').toLowerCase() === lower) ?? null;
}

// ---------------------------------------------------------------------------
// Polling helpers
// ---------------------------------------------------------------------------

export async function waitFor(fn, { timeoutMs = 15000, intervalMs = 250, label = 'condition' } = {}) {
  const deadline = Date.now() + timeoutMs;
  let last;
  let lastError;
  while (Date.now() <= deadline) {
    try {
      last = await fn();
      if (last) return last;
    } catch (error) {
      lastError = error;
    }
    await sleep(intervalMs);
  }
  const suffix = lastError ? ` Last error: ${lastError.message}` : '';
  throw new BenchError(`timed out after ${timeoutMs} ms waiting for ${label}.${suffix}`);
}

export async function waitForPlacement(client, player, { timeoutMs = 20000, intervalMs = 250 } = {}) {
  let lastSession = null;
  const result = await waitFor(
    async () => {
      const status = await client.status();
      const session = findSessionForPlayer(status, player);
      if (session) lastSession = session;
      if (session?.state === 'ACTIVE' && session.workerId) {
        return {
          player,
          sessionId: session.sessionId,
          workerId: session.workerId,
          state: session.state,
          mode: session.mode,
          session,
          observedAt: Date.now(),
        };
      }
      if (session?.state === 'FAILED') {
        // Sentinel so waitFor does not swallow a terminal state as "not yet".
        return { failedSession: session };
      }
      return null;
    },
    { timeoutMs, intervalMs, label: `ACTIVE placement for ${player}` },
  ).catch((error) => {
    throw new BenchError(
      `no ACTIVE placement for ${player} within ${timeoutMs} ms` +
        (lastSession
          ? ` (last seen: state=${lastSession.state}, worker=${lastSession.workerId ?? 'none'})`
          : ' (player never appeared in proxy sessions)'),
      { stage: 'placement', cause: error },
    );
  });

  if (result.failedSession) {
    throw new BenchError(
      `placement for ${player} is FAILED${result.failedSession.workerId ? ` on ${result.failedSession.workerId}` : ''}`,
      { stage: 'placement', detail: result.failedSession },
    );
  }
  return result;
}

export async function waitForWorkerFresh(client, workerId, { timeoutMs = 15000, intervalMs = 500 } = {}) {
  return waitFor(
    async () => {
      const status = await client.status();
      const worker = normalizeWorker(status.workers.find((w) => (w.workerId ?? w.id) === workerId));
      return worker.fresh ? worker : null;
    },
    { timeoutMs, intervalMs, label: `worker ${workerId} to become fresh` },
  );
}

export async function waitForIdle(client, workerIds, { timeoutMs = 15000, intervalMs = 500 } = {}) {
  return waitFor(
    async () => {
      const status = await client.status();
      const workers = status.workers.map(normalizeWorker).filter((w) => workerIds.includes(w.workerId));
      const busy = workers.filter((w) => (w.activeSessions ?? 0) > 0);
      return busy.length === 0 && workers.length === workerIds.length ? workers : null;
    },
    { timeoutMs, intervalMs, label: `workers to be idle (${workerIds.join(', ')})` },
  );
}

// ---------------------------------------------------------------------------
// mineflayer bot lifecycle
// ---------------------------------------------------------------------------

function clearProtocolTimers(bot) {
  // minecraft-protocol keeps a 30 s close timer after end(); that is longer
  // than a CLI should wait, so clear it once the bot is done.
  const timer = bot?._client?.closeTimer;
  if (timer) {
    clearTimeout(timer);
    bot._client.closeTimer = null;
  }
}

function friendlyConnectError(error) {
  const message = error?.message ? String(error.message) : String(error);
  if (/ECONNREFUSED/i.test(message)) {
    return `connection refused. Is the Velocity proxy listening on the requested host/port? (${message})`;
  }
  if (/ETIMEDOUT|timeout/i.test(message)) {
    return `connection timed out. Check host/port/firewall. (${message})`;
  }
  if (/unsupported protocol|version/i.test(message)) {
    return (
      `protocol/version mismatch. This mineflayer build and the server must agree; ` +
      `check --version and the proxy's Minecraft version. (${message})`
    );
  }
  if (/Failed to verify username|online mode|not authenticated/i.test(message)) {
    return (
      `offline-mode login rejected. The proxy is probably in online-mode. ` +
      `Set Velocity online-mode=false for bot tests and pass auth:'offline'. (${message})`
    );
  }
  return message;
}

export async function connectBot({
  host = '127.0.0.1',
  port = 25565,
  username,
  version = DEFAULT_MC_VERSION,
  auth = 'offline',
  spawnTimeoutMs = 45000,
} = {}) {
  if (!username) throw new BenchError('connectBot requires a username');
  const startedAt = Date.now();
  let mineflayer;
  try {
    const module = await import('mineflayer');
    mineflayer = module.default ?? module;
  } catch (error) {
    throw new BenchError(
      `could not load mineflayer. Run "npm install" in tools/bench. (${error.message})`,
      { cause: error },
    );
  }

  let bot;
  try {
    bot = mineflayer.createBot({
      host,
      port: Number(port),
      username,
      version,
      auth,
      // Keep protocol logs out of benchmark output; errors are surfaced explicitly.
      hideErrors: true,
    });
  } catch (error) {
    throw new BenchError(`could not create bot ${username}: ${friendlyConnectError(error)}`, { cause: error });
  }

  const errors = [];
  bot.on('error', (error) => {
    const message = friendlyConnectError(error);
    errors.push({ at: Date.now(), message });
  });
  bot.on('kicked', (reason) => {
    errors.push({ at: Date.now(), message: `kicked: ${typeof reason === 'string' ? reason : JSON.stringify(reason)}` });
  });

  const spawnMs = await new Promise((resolvePromise, rejectPromise) => {
    let settled = false;
    const finish = (fn, value) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      bot.removeListener('spawn', onSpawn);
      bot.removeListener('error', onError);
      bot.removeListener('end', onEnd);
      bot.removeListener('kicked', onKicked);
      fn(value);
    };
    const onSpawn = () => finish(resolvePromise, Date.now() - startedAt);
    const onError = (error) => finish(rejectPromise, new BenchError(`bot ${username} error: ${friendlyConnectError(error)}`, { cause: error }));
    const onEnd = (reason) => finish(rejectPromise, new BenchError(`bot ${username} disconnected before spawn (${reason ?? 'end'})`));
    const onKicked = (reason) => {
      const text = typeof reason === 'string' ? reason : JSON.stringify(reason);
      finish(rejectPromise, new BenchError(`bot ${username} was kicked before spawn: ${text}`));
    };
    const timer = setTimeout(
      () => finish(rejectPromise, new BenchError(`bot ${username} did not spawn within ${spawnTimeoutMs} ms`)),
      spawnTimeoutMs,
    );
    bot.once('spawn', onSpawn);
    bot.once('error', onError);
    bot.once('end', onEnd);
    bot.once('kicked', onKicked);
  }).catch((error) => {
    // A bot that never spawned must not be left connected in the background.
    try {
      bot.end();
    } catch {
      // Already closed.
    }
    clearProtocolTimers(bot);
    throw error;
  });

  const spawnedAt = startedAt + spawnMs;
  return {
    bot,
    username,
    version,
    host,
    port: Number(port),
    startedAt,
    spawnedAt,
    spawnMs,
    errors,
    async disconnect(timeoutMs = 5000) {
      return disconnectBot(bot, { timeoutMs });
    },
  };
}

export async function disconnectBot(bot, { timeoutMs = 5000 } = {}) {
  if (!bot) return { clean: true, reason: 'no bot' };
  if (bot._client?.ended === true || bot._client?.socket?.destroyed) {
    clearProtocolTimers(bot);
    return { clean: true, reason: 'already closed' };
  }
  return new Promise((resolvePromise) => {
    let done = false;
    const finish = (result) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      bot.removeListener('end', onEnd);
      clearProtocolTimers(bot);
      resolvePromise(result);
    };
    const onEnd = () => finish({ clean: true, reason: 'end event' });
    const timer = setTimeout(() => {
      try {
        bot.end();
      } catch {
        // Already closed.
      }
      clearProtocolTimers(bot);
      finish({ clean: false, reason: `forced close after ${timeoutMs} ms` });
    }, timeoutMs);
    bot.once('end', onEnd);
    try {
      if (typeof bot.quit === 'function') bot.quit();
      else bot.end();
    } catch {
      try {
        bot.end();
      } catch {
        finish({ clean: false, reason: 'close threw' });
      }
    }
  });
}

// ---------------------------------------------------------------------------
// Sampling
// ---------------------------------------------------------------------------

function sampleWorkers(status) {
  const workers = {};
  for (const worker of status.workers.map(normalizeWorker)) {
    workers[worker.workerId] = {
      msptMedian: worker.msptMedian,
      msptP95: worker.msptP95,
      msptMean: worker.msptMean,
      tps: worker.tps,
      loadActive: worker.loadActive,
      loadEntityCount: worker.loadEntityCount,
      loadRemainingMs: worker.loadRemainingMs,
      activeSessions: worker.activeSessions,
      paperSessions: worker.paperSessions,
      pendingReservations: worker.pendingReservations,
      capacity: worker.capacity,
      fresh: worker.fresh,
      lastError: worker.lastError,
    };
  }
  return workers;
}

function sessionSummary(status) {
  const sessions = status.sessions.map(normalizeSession);
  const byWorker = {};
  for (const session of sessions) {
    if (session.state !== 'ACTIVE') continue;
    const key = session.workerId ?? 'unknown';
    byWorker[key] = (byWorker[key] ?? 0) + 1;
  }
  return {
    activeTotal: Object.values(byWorker).reduce((a, b) => a + b, 0),
    byWorker,
    placements: sessions
      .filter((session) => session.state === 'ACTIVE')
      .map((session) => ({
        player: session.player,
        workerId: session.workerId,
        sessionId: session.sessionId,
        mode: session.mode,
      })),
  };
}

/**
 * Poll /api/status every intervalMs for durationMs and record a compact sample.
 * Sampling errors are recorded; after maxConsecutiveErrors the collector throws
 * with the partial result attached so the caller can still write evidence.
 */
export async function collectSamples(client, { durationMs, intervalMs = 1000, maxConsecutiveErrors = 3 } = {}) {
  if (!(durationMs >= 0)) throw new BenchError('collectSamples needs a non-negative durationMs');
  const startedAt = Date.now();
  const samples = [];
  const errors = [];
  let consecutiveErrors = 0;
  let index = 0;

  while (true) {
    const target = startedAt + index * intervalMs;
    if (index > 0 && target - startedAt > durationMs) break;
    const waitMs = target - Date.now();
    if (waitMs > 0) await sleep(waitMs);

    const t = Date.now();
    try {
      const status = await client.status();
      const normalized = normalizeStatus(status);
      samples.push({
        index,
        t,
        elapsedMs: t - startedAt,
        mode: normalized.mode,
        workers: sampleWorkers(normalized),
        sessions: sessionSummary(normalized),
        lastDecision: normalized.lastDecision,
      });
      consecutiveErrors = 0;
    } catch (error) {
      const entry = { index, t, elapsedMs: t - startedAt, error: error.message };
      samples.push(entry);
      errors.push(entry);
      consecutiveErrors += 1;
      if (consecutiveErrors >= maxConsecutiveErrors) {
        const failure = new BenchError(
          `sampling aborted after ${consecutiveErrors} consecutive /api/status failures: ${error.message}`,
          { stage: 'sampling', cause: error },
        );
        failure.partial = { samples, errors, startedAt, endedAt: Date.now() };
        throw failure;
      }
    }
    // Skip slots missed by a slow /api/status call instead of bursting to catch up.
    index = Math.floor((Date.now() - startedAt) / intervalMs) + 1;
    if (index * intervalMs > durationMs) break;
  }

  return { samples, errors, startedAt, endedAt: Date.now(), intervalMs };
}

/**
 * Summarize samples: per-worker median/p95 of the sampled msptMedian values,
 * pooled p95 across all workers, placements, and time-to-playable stats.
 */
export function summarizeSamples(samples, { workerIds = [], placements = [], timeToPlayable = [] } = {}) {
  const okSamples = samples.filter((sample) => !sample.error && sample.workers);
  const ids = [...new Set([...workerIds, ...okSamples.flatMap((s) => Object.keys(s.workers))])].sort();

  const perWorker = {};
  for (const workerId of ids) {
    const medians = okSamples.map((s) => s.workers[workerId]?.msptMedian).filter(Number.isFinite);
    const p95s = okSamples.map((s) => s.workers[workerId]?.msptP95).filter(Number.isFinite);
    const entityCounts = okSamples.map((s) => s.workers[workerId]?.loadEntityCount).filter(Number.isFinite);
    const activeCounts = okSamples.map((s) => s.workers[workerId]?.activeSessions).filter(Number.isFinite);
    const latest = [...okSamples].reverse().find((s) => s.workers[workerId])?.workers[workerId] ?? null;
    perWorker[workerId] = {
      sampledMsptMedian: statsOf(medians),
      sampledMsptP95: statsOf(p95s),
      sampledLoadEntities: statsOf(entityCounts),
      sampledActiveSessions: statsOf(activeCounts),
      latest,
    };
  }

  const pooledMedians = ids.flatMap((workerId) =>
    okSamples.map((s) => s.workers[workerId]?.msptMedian).filter(Number.isFinite),
  );

  const counts = {};
  for (const workerId of workerIds) counts[workerId] = 0;
  let other = 0;
  let effectivePlacements = placements;
  let placementSource = 'caller';
  if (effectivePlacements.length === 0) {
    // Fall back to unique ACTIVE sessions observed in the samples themselves.
    const seen = new Map();
    for (const sample of okSamples) {
      for (const placement of sample.sessions?.placements ?? []) {
        const key = placement.sessionId ?? `${placement.player}:${placement.workerId}`;
        if (!seen.has(key)) seen.set(key, placement);
      }
    }
    effectivePlacements = [...seen.values()];
    placementSource = 'samples';
  }
  for (const placement of effectivePlacements) {
    if (!placement?.workerId) continue;
    if (workerIds.includes(placement.workerId)) counts[placement.workerId] += 1;
    else {
      counts[placement.workerId] = (counts[placement.workerId] ?? 0) + 1;
      other += 1;
    }
  }

  const load = {};
  for (const workerId of ids) {
    const activeSamples = okSamples.filter((s) => s.workers[workerId]?.loadActive === true);
    const entities = okSamples.map((s) => s.workers[workerId]?.loadEntityCount).filter(Number.isFinite);
    const first = okSamples.find((s) => s.workers[workerId])?.workers[workerId] ?? null;
    const last = [...okSamples].reverse().find((s) => s.workers[workerId])?.workers[workerId] ?? null;
    load[workerId] = {
      samplesWithLoadActive: activeSamples.length,
      totalSamples: okSamples.length,
      activeAtStart: first?.loadActive ?? null,
      activeAtEnd: last?.loadActive ?? null,
      entitiesAtStart: first?.loadEntityCount ?? null,
      entitiesAtEnd: last?.loadEntityCount ?? null,
      maxEntityCount: entities.length ? Math.max(...entities) : null,
      coveredSampling: okSamples.length > 0 && activeSamples.length === okSamples.length,
    };
  }

  return {
    sampleCount: samples.length,
    validSampleCount: okSamples.length,
    samplingErrors: samples.length - okSamples.length,
    intervalMs: samples.length > 1 ? (samples.at(-1).t - samples[0].t) / (samples.length - 1) : null,
    mode: okSamples.at(-1)?.mode ?? null,
    perWorker,
    p95AllWorkers: percentile(pooledMedians, 95),
    medianAllWorkers: percentile(pooledMedians, 50),
    placementCounts: { byWorker: counts, other, total: effectivePlacements.length, source: placementSource },
    timeToPlayable: statsOf(timeToPlayable),
    load,
  };
}
