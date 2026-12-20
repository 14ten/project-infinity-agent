#!/usr/bin/env node
/**
 * Project Infinity Agent — relay server (zero dependency).
 *
 * The Minecraft client connects OUT to this relay (works behind NAT). An agent talks to the same
 * relay over plain HTTP. One process, one token, in-memory state.
 *
 *   AGENT_TOKEN=secret PORT=8787 node relay/pi-relay.mjs
 *
 * Endpoints (token via ?token= or X-Agent-Token):
 *   POST /push                  mod -> relay, long-polls up to 20s for commands
 *   GET  /state                 last state pushed by the game
 *   GET  /events?since=N        recent events
 *   POST /action {action:{...}} queue an action, waits for the result
 *   GET  /action/{id}           action status
 *   GET  /tasks                 current task snapshot
 *   GET  /health                liveness
 *   GET  /                      tiny status page
 */
import http from 'node:http';
import { randomUUID } from 'node:crypto';

const PORT = Number(process.env.PORT || 8787);
const BIND = process.env.BIND || '0.0.0.0';
const TOKEN = process.env.AGENT_TOKEN || 'change-me';
const PUSH_WAIT_MS = Number(process.env.PUSH_WAIT_MS || 20000);
const ONLINE_MS = PUSH_WAIT_MS + 15000;

const state = { payload: null, receivedAt: 0, player: '', version: '', context: '' };
const events = [];
const MAX_EVENTS = Number(process.env.MAX_EVENTS || 3000);
let eventSeq = 0;
const commands = [];
const results = new Map();
const waiters = new Map();
let lastSeen = 0;
let pushes = 0;

function tokenOf(req, url) {
  return req.headers['x-agent-token'] || url.searchParams.get('token') || '';
}

function send(res, code, body, type = 'application/json; charset=utf-8') {
  const text = typeof body === 'string' ? body : JSON.stringify(body);
  res.writeHead(code, {
    'Content-Type': type,
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Headers': 'Content-Type, X-Agent-Token',
    'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
    'Cache-Control': 'no-store',
  });
  res.end(text);
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let data = '';
    req.on('data', (chunk) => {
      data += chunk;
      if (data.length > 8 * 1024 * 1024) {
        reject(new Error('body too large'));
        req.destroy();
      }
    });
    req.on('end', () => {
      try {
        resolve(data ? JSON.parse(data) : {});
      } catch (error) {
        reject(error);
      }
    });
    req.on('error', reject);
  });
}

function pushEvent(event) {
  event.seq = ++eventSeq;
  event.relay_time = Date.now();
  events.push(event);
  while (events.length > MAX_EVENTS) events.shift();
}

function pendingCommands() {
  return commands.splice(0, commands.length);
}

function resolveWaiter(id, result) {
  results.set(id, { ...result, id, at: Date.now() });
  const waiter = waiters.get(id);
  if (waiter) {
    waiters.delete(id);
    waiter(result);
  }
}

function waitForResult(id, timeoutMs) {
  return new Promise((resolve) => {
    const known = results.get(id);
    if (known) return resolve(known);
    const timer = setTimeout(() => {
      waiters.delete(id);
      resolve({ id, status: 'pending', note: 'the game did not answer in time; poll GET /state' });
    }, timeoutMs);
    waiters.set(id, (result) => {
      clearTimeout(timer);
      resolve(result);
    });
  });
}

const server = http.createServer(async (req, res) => {
  try {
    if (req.method === 'OPTIONS') return send(res, 204, '');
    const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
    if (tokenOf(req, url) !== TOKEN) {
      return send(res, 401, { ok: false, error: 'invalid token' });
    }
    const path = url.pathname.replace(/\/+$/, '') || '/';

    if (path === '/' && req.method === 'GET') {
      const age = lastSeen ? Math.round((Date.now() - lastSeen) / 1000) : null;
      const online = lastSeen && Date.now() - lastSeen < ONLINE_MS;
      return send(res, 200, `<!doctype html><meta charset="utf-8"><title>PI Agent relay</title>
<style>body{font:15px system-ui;background:#0d1117;color:#e6edf3;padding:2rem;max-width:48rem;margin:auto}
code{background:#161b22;padding:.1rem .3rem;border-radius:4px}.ok{color:#3fb950}.bad{color:#f85149}</style>
<h1>Project Infinity Agent</h1>
<p>Game: ${online ? '<b class="ok">connected</b>' : '<b class="bad">waiting</b>'}${age !== null ? ` (last push ${age}s ago)` : ''}</p>
<p>Player: <code>${state.player || '—'}</code> · version <code>${state.version || '—'}</code> · pushes ${pushes}</p>
<p>Endpoints: <code>/state</code> <code>/context</code> <code>/events</code> <code>/action</code> <code>/tasks</code></p>`, 'text/html; charset=utf-8');
    }

    if (path === '/health') {
      return send(res, 200, { ok: true, connected: lastSeen > 0 && Date.now() - lastSeen < ONLINE_MS, age_ms: lastSeen ? Date.now() - lastSeen : null });
    }

    if (path === '/push' && req.method === 'POST') {
      const body = await readBody(req);
      state.payload = body.state || null;
      state.player = body.player || '';
      state.version = body.version || '';
      state.receivedAt = Date.now();
      lastSeen = Date.now();
      pushes++;
      if (body.state && body.state.context) state.context = body.state.context;
      for (const event of body.events || []) pushEvent(event);
      for (const result of body.results || []) {
        if (result && result.id !== undefined) resolveWaiter(result.id, result);
      }
      const deliver = pendingCommands();
      if (deliver.length === 0) {
        await new Promise((resolve) => {
          let done = false;
          const finish = () => {
            if (done) return;
            done = true;
            resolve();
          };
          const timer = setTimeout(finish, PUSH_WAIT_MS);
          const check = setInterval(() => {
            if (commands.length > 0) {
              clearInterval(check);
              clearTimeout(timer);
              finish();
            }
          }, 25);
          res.on('close', () => {
            clearInterval(check);
            clearTimeout(timer);
            finish();
          });
        });
      }
      const out = deliver.length ? deliver : pendingCommands();
      lastSeen = Date.now();
      return send(res, 200, { ok: true, commands: out, server_time: Date.now(), pending: commands.length });
    }

    if (path === '/state') {
      return send(res, 200, {
        ok: true,
        connected: lastSeen > 0 && Date.now() - lastSeen < ONLINE_MS,
        age_ms: lastSeen ? Date.now() - lastSeen : null,
        player: state.player,
        state: state.payload,
        context: state.context,
      });
    }

    if (path === '/events') {
      const since = Number(url.searchParams.get('since') || 0);
      const limit = Math.min(500, Number(url.searchParams.get('limit') || 200));
      const list = events.filter((event) => event.seq > since).slice(-limit);
      return send(res, 200, { last: eventSeq, count: list.length, events: list });
    }

    if (path === '/context') {
      return send(res, 200, { context: state.context, player: state.player });
    }

    if (path === '/tasks') {
      return send(res, 200, { state: state.payload ? state.payload.task : null });
    }

    if (path === '/action' && req.method === 'POST') {
      const body = await readBody(req);
      const action = body.action || body;
      if (!action || !action.type) return send(res, 400, { ok: false, error: 'missing action.type' });
      const online = lastSeen > 0 && Date.now() - lastSeen < ONLINE_MS;
      if (!online && action.type === 'query' && state.payload) {
        const cached = action.what === 'context' ? { context: state.context, markdown: state.context } : state.payload;
        return send(res, 200, { ok: true, cached: true, status: 'offline', result: cached, state: state.payload });
      }
      const id = randomUUID();
      commands.push({ id, action });
      const wait = body.wait !== false;
      if (!wait) return send(res, 200, { ok: true, id, queued: true, pending: commands.length });
      const result = await waitForResult(id, Number(body.wait_ms || 25000));
      return send(res, 200, { ok: result.status !== 'failed', ...result });
    }

    if (path.startsWith('/action/')) {
      const id = path.slice('/action/'.length);
      const result = results.get(id);
      if (!result) return send(res, 404, { ok: false, error: 'unknown action id' });
      return send(res, 200, { ok: true, ...result });
    }

    if (path === '/reset' && req.method === 'POST') {
      commands.length = 0;
      results.clear();
      events.length = 0;
      return send(res, 200, { ok: true });
    }

    return send(res, 404, { ok: false, error: `unknown endpoint ${path}` });
  } catch (error) {
    return send(res, 500, { ok: false, error: String(error && error.message ? error.message : error) });
  }
});

server.listen(PORT, BIND, () => {
  console.log(`PI relay listening on http://${BIND}:${PORT} (token ${TOKEN === 'change-me' ? 'change-me' : 'set'})`);
});
