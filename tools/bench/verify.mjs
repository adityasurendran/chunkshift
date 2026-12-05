#!/usr/bin/env node
// Quick end-to-end gate: connect one real protocol bot through the proxy,
// wait for spawn + ACTIVE placement, print where it landed and why, disconnect.

import {
  AdminClient,
  BenchError,
  DEFAULT_ADMIN_URL,
  DEFAULT_MC_VERSION,
  connectBot,
  parseArgs,
  resolveAdminToken,
  waitForPlacement,
} from './lib.mjs';

const schema = {
  host: { type: 'string', default: '127.0.0.1' },
  port: { type: 'number', default: 25565 },
  username: { type: 'string', default: `cs_v_${Date.now().toString(36).slice(-6)}` },
  version: { type: 'string', default: DEFAULT_MC_VERSION },
  admin: { type: 'string', default: process.env.CHUNKSHIFT_ADMIN_URL ?? DEFAULT_ADMIN_URL },
  token: { type: 'string', default: '' },
  'token-file': { type: 'string', default: '' },
  'spawn-timeout': { type: 'number', default: 45000 },
  'active-timeout': { type: 'number', default: 20000 },
  json: { type: 'boolean', default: false },
};

function log(message) {
  if (!options.json) console.log(`[verify] ${message}`);
}

let options;
let admin;
let botHandle = null;
let result = null;

try {
  options = parseArgs(process.argv.slice(2), schema).values;
  if (!Number.isInteger(options.port) || options.port < 1 || options.port > 65535) {
    throw new BenchError(`invalid port: ${options.port}`);
  }
  if (!/^[A-Za-z0-9_]{3,16}$/.test(options.username)) {
    throw new BenchError(
      `invalid username "${options.username}": Minecraft offline names must be 3..16 letters/digits/underscores`,
    );
  }
  const { token, source } = resolveAdminToken({
    token: options.token,
    tokenFile: options['token-file'] || undefined,
    required: false,
  });
  admin = new AdminClient({ baseUrl: options.admin, token });

  log(`admin ${admin.baseUrl} (token: ${source})`);
  log(`connecting ${options.username} to ${options.host}:${options.port} as ${options.version} (auth=offline)`);

  // Fail fast with a clear error if the admin API is not the expected shape.
  const before = await admin.status();
  log(`proxy mode before join: ${before.mode ?? 'UNKNOWN'}`);

  botHandle = await connectBot({
    host: options.host,
    port: options.port,
    username: options.username,
    version: options.version,
    auth: 'offline',
    spawnTimeoutMs: options['spawn-timeout'],
  });
  log(`spawned in ${botHandle.spawnMs} ms`);

  const placement = await waitForPlacement(admin, options.username, {
    timeoutMs: options['active-timeout'],
  });
  log(`placement: worker=${placement.workerId} session=${placement.sessionId} state=${placement.state} mode=${placement.mode ?? 'UNKNOWN'}`);

  const after = await admin.status();
  const reason = after.lastDecision ?? null;
  log(`proxy mode after join: ${after.mode ?? 'UNKNOWN'}`);
  if (reason) {
    log(
      `last placement decision: worker=${reason.selectedWorker ?? '?'} outcome=${reason.outcome ?? '?'} ` +
        `reason="${reason.reason ?? ''}"`,
    );
  } else {
    log('last placement decision: not exposed by GET /api/status');
  }

  result = {
    ok: true,
    host: options.host,
    port: options.port,
    username: options.username,
    version: options.version,
    admin: admin.baseUrl,
    proxyMode: after.mode ?? null,
    spawnMs: botHandle.spawnMs,
    timeToPlayableMs: placement.observedAt - botHandle.startedAt,
    workerId: placement.workerId,
    sessionId: placement.sessionId,
    sessionState: placement.state,
    sessionMode: placement.mode ?? null,
    lastDecision: reason,
    botErrors: botHandle.errors,
  };
} catch (error) {
  result = {
    ok: false,
    error: error.message,
    stage: error.stage ?? null,
    botErrors: botHandle?.errors ?? [],
  };
  if (!options?.json) console.error(`[verify] FAIL: ${error.message}`);
  process.exitCode = 1;
} finally {
  if (botHandle) {
    const disconnect = await botHandle.disconnect();
    if (!options?.json) {
      console.log(`[verify] disconnect: ${disconnect.clean ? 'clean' : 'forced'} (${disconnect.reason})`);
    }
    result.disconnect = disconnect;
    result.botErrors = botHandle.errors;
  }
}

if (options?.json) {
  console.log(JSON.stringify(result, null, 2));
} else if (result?.ok) {
  console.log(
    `PASS verify: ${result.username} spawned in ${result.spawnMs} ms and reached ACTIVE on ` +
      `${result.workerId} (${result.sessionId}) in ${result.timeToPlayableMs} ms; mode=${result.proxyMode}`,
  );
  console.log(`       label: BOT / protocol client — not a real-player result.`);
} else {
  console.error('FAIL verify: see the error above. Is the proxy up on 127.0.0.1:25565 and the admin API on :8080?');
}

// Exit code is set above; cleanup in finally has already closed the bot.
