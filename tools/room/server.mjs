// Aether session room — standalone, no dependencies.
// Serves a join page, a live device roster, and the addresses for each game.
// It reads live Minecraft players from the ChunkShift proxy's /api/status.
import http from 'node:http';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const PORT = Number(process.env.ROOM_PORT || 8789);
const PROXY = process.env.PROXY_URL || 'http://127.0.0.1:8080';
const ROOM_NAME = process.env.ROOM_NAME || 'Aether session';
const PUBLIC_MC = process.env.PUBLIC_MC || '';
const TERRARIA = process.env.TERRARIA_ADDRESS || '';
const OTHER = process.env.OTHER_ADDRESS || '';
const NOTE = process.env.PUBLIC_NOTE || 'Public tunnel - works from any network';
const CODE = (process.env.ROOM_CODE || crypto.randomBytes(3).toString('hex')).toUpperCase();
const MC_PORT = Number(process.env.MC_PORT || 25565);

const ONLINE_MS = 25_000;
const PURGE_MS = 10 * 60_000;
const devices = new Map(); // token -> device
let players = [];
let statusOk = false;

function lanIp() {
  for (const list of Object.values(os.networkInterfaces())) {
    for (const net of list || []) {
      if (net.family === 'IPv4' && !net.internal) return net.address;
    }
  }
  return '';
}
const LAN_IP = lanIp();
const LAN_ADDR = LAN_IP ? `${LAN_IP}:${MC_PORT}` : '';

async function pollPlayers() {
  try {
    const res = await fetch(`${PROXY}/api/status`, { signal: AbortSignal.timeout(2500) });
    if (!res.ok) { statusOk = false; return; }
    const s = await res.json();
    statusOk = true;
    players = (s.sessions || [])
      .filter((x) => x.state === 'ACTIVE' || x.state === 'PENDING')
      .map((x) => ({ name: x.player, workerId: x.workerId, state: x.state, connectedAgeMs: x.connectedAgeMs }));
  } catch { statusOk = false; }
}
setInterval(pollPlayers, 2000);
pollPlayers();

function purge() {
  const now = Date.now();
  for (const [token, d] of devices) if (now - d.lastSeen > PURGE_MS) devices.delete(token);
}
setInterval(purge, 30_000);

const clean = (v, max, fallback) => {
  const s = String(v ?? '').replace(/[\u0000-\u001f\u007f]/g, '').trim();
  return (s || fallback).slice(0, max);
};
const KIND = new Set(['laptop', 'desktop', 'phone', 'tablet', 'console', 'other']);
const GAME = new Set(['minecraft', 'terraria', 'other', 'watching']);
const kindOf = (v) => (KIND.has(String(v)) ? String(v) : 'other');
const gameOf = (v) => (GAME.has(String(v)) ? String(v) : 'watching');
const maskIp = (ip) => {
  if (!ip) return '';
  if (ip.includes(':')) return 'IPv6';
  const p = ip.split('.');
  return p.length === 4 ? `${p[0]}.${p[1]}.x.x` : 'hidden';
};

function addresses() {
  return [
    {
      game: 'minecraft', label: 'Minecraft: Java Edition', transport: 'TCP',
      address: PUBLIC_MC || LAN_ADDR, source: PUBLIC_MC ? 'public' : (LAN_ADDR ? 'lan' : 'none'),
      note: PUBLIC_MC ? NOTE : '',
    },
    { game: 'terraria', label: 'Terraria', transport: 'TCP + UDP', address: TERRARIA, source: TERRARIA ? 'public' : 'none', note: '' },
    { game: 'other', label: 'Anything else', transport: 'any TCP or UDP app', address: OTHER, source: OTHER ? 'public' : 'none', note: '' },
  ];
}

function snapshot() {
  const now = Date.now();
  const list = [...devices.values()].sort((a, b) => a.joinedAt - b.joinedAt).map((d) => ({
    id: d.id, name: d.name, kind: d.kind, game: d.game, via: d.via, ip: maskIp(d.ip),
    joinedAt: d.joinedAt, ageMs: now - d.joinedAt, idleMs: now - d.lastSeen,
    online: now - d.lastSeen <= ONLINE_MS,
  }));
  return {
    room: {
      name: ROOM_NAME, code: CODE, createdAt: now, onlineWindowMs: ONLINE_MS,
      lan: { host: LAN_IP, port: MC_PORT, address: LAN_ADDR }, addresses: addresses(),
      proxy: statusOk ? 'live' : 'offline',
    },
    devices: list,
    players,
    counts: {
      devices: list.length,
      online: list.filter((d) => d.online).length,
      players: players.length,
    },
  };
}

function readBody(req) {
  return new Promise((resolve) => {
    let raw = '';
    req.on('data', (c) => { raw += c; if (raw.length > 32_000) req.destroy(); });
    req.on('end', () => {
      try { resolve(raw ? JSON.parse(raw) : {}); } catch { resolve({}); }
    });
  });
}
const send = (res, code, obj) => {
  const body = JSON.stringify(obj);
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(body);
};
const clientIp = (req) => (req.headers['cf-connecting-ip'] || String(req.headers['x-forwarded-for'] || '').split(',')[0] || req.socket.remoteAddress || '').replace(/^::ffff:/, '');

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
  const route = url.pathname;

  if (req.method === 'GET' && (route === '/' || route === '/room')) {
    const html = fs.readFileSync(path.join(here, 'room.html'));
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
    res.end(html);
    return;
  }
  if (req.method === 'GET' && route === '/api/room') { send(res, 200, snapshot()); return; }

  if (req.method === 'POST' && route === '/api/room/join') {
    purge();
    if (devices.size >= 250) { send(res, 503, { error: 'room is full' }); return; }
    const body = await readBody(req);
    const now = Date.now();
    const d = {
      id: crypto.randomBytes(4).toString('hex'),
      token: crypto.randomBytes(16).toString('hex'),
      name: clean(body.name, 40, 'Guest device'),
      kind: kindOf(body.kind),
      game: gameOf(body.game),
      ip: clientIp(req),
      via: req.headers['cf-connecting-ip'] ? 'internet' : 'lan',
      joinedAt: now,
      lastSeen: now,
    };
    devices.set(d.token, d);
    send(res, 200, { ok: true, token: d.token, device: { id: d.id, name: d.name, kind: d.kind, game: d.game }, room: snapshot().room });
    return;
  }

  if (req.method === 'POST' && route === '/api/room/heartbeat') {
    const body = await readBody(req);
    const d = devices.get(body.token);
    if (!d) { send(res, 404, { error: 'unknown device', code: 'rejoin' }); return; }
    d.lastSeen = Date.now();
    if (body.name) d.name = clean(body.name, 40, d.name);
    if (body.game) d.game = gameOf(body.game);
    send(res, 200, { ok: true, device: { id: d.id, name: d.name, kind: d.kind, game: d.game } });
    return;
  }

  if (req.method === 'POST' && route === '/api/room/leave') {
    const body = await readBody(req);
    send(res, 200, { ok: true, left: devices.delete(body.token) });
    return;
  }

  if (req.method === 'GET' && route === '/health') {
    send(res, 200, { ok: true, devices: devices.size, players: players.length, proxy: statusOk });
    return;
  }

  send(res, 404, { error: 'not found' });
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`[room] http://0.0.0.0:${PORT}/room name="${ROOM_NAME}" code=${CODE}`);
  console.log(`[room] proxy=${PROXY} lan=${LAN_ADDR || 'unknown'} public=${PUBLIC_MC || 'none'}`);
});
