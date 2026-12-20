#!/usr/bin/env node
/** MCP stdio server for Project Infinity Agent. Thin wrapper around pi-client.mjs. */
import readline from 'node:readline';
import { MODE, BASE, TOOLS, callTool } from './pi-client.mjs';

const rl = readline.createInterface({ input: process.stdin, terminal: false });

function respond(id, result) {
  process.stdout.write(`${JSON.stringify({ jsonrpc: '2.0', id, result })}\n`);
}

function respondError(id, code, message) {
  process.stdout.write(`${JSON.stringify({ jsonrpc: '2.0', id, error: { code, message } })}\n`);
}

async function handle(message) {
  const { id, method, params } = message;
  if (method === 'initialize') {
    return respond(id, {
      protocolVersion: params?.protocolVersion || '2024-11-05',
      capabilities: { tools: { listChanged: false } },
      serverInfo: { name: 'piagent', version: '1.0.0' },
      instructions: 'Project Infinity Agent. Call pi_observe first. The game is client-side, no OP: actions are keys and clicks. Use pi_screen before clicking a GUI, pi_recipes for recipes, pi_quests for the quest book.',
    });
  }
  if (method === 'notifications/initialized' || method === 'notifications/cancelled') return;
  if (method === 'ping') return respond(id, {});
  if (method === 'tools/list') return respond(id, { tools: TOOLS });
  if (method === 'tools/call') {
    try {
      const result = await callTool(params.name, params.arguments || {});
      return respond(id, {
        content: [{ type: 'text', text: JSON.stringify(result) }],
        isError: result && result.ok === false,
      });
    } catch (error) {
      return respond(id, {
        content: [{ type: 'text', text: JSON.stringify({ ok: false, error: String(error) }) }],
        isError: true,
      });
    }
  }
  return respondError(id, -32601, `method not found: ${method}`);
}

rl.on('line', async (line) => {
  const trimmed = line.trim();
  if (!trimmed) return;
  try {
    await handle(JSON.parse(trimmed));
  } catch (error) {
    process.stderr.write(`pi-mcp: ${error}\n`);
  }
});

process.stderr.write(`pi-mcp ready (${MODE} ${BASE})\n`);
