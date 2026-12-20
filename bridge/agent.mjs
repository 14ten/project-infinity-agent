#!/usr/bin/env node
/**
 * Minimal autonomous loop for the agent (Anthropic Messages API, no SDK).
 *
 *   ANTHROPIC_API_KEY=sk-... node bridge/agent.mjs "Construis une plateforme 9x9 et range les coffres"
 *
 * Env:
 *   ANTHROPIC_API_KEY  required
 *   MODEL              default: claude-sonnet-4-5
 *   MAX_STEPS          default: 40
 *   PIAGENT_*          see pi-client.mjs (direct bridge or relay)
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { TOOLS, callTool } from './pi-client.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const promptPath = path.join(here, '..', 'docs', 'AGENT_PROMPT.md');
const system = fs.existsSync(promptPath)
  ? fs.readFileSync(promptPath, 'utf8')
  : 'You are the Project Infinity agent. Observe, plan, act with the pi_* tools.';

const key = process.env.ANTHROPIC_API_KEY;
if (!key) {
  console.error('ANTHROPIC_API_KEY is required');
  process.exit(2);
}
const model = process.env.MODEL || 'claude-sonnet-4-5';
const maxSteps = Number(process.env.MAX_STEPS || 40);
const task = process.argv.slice(2).join(' ') || 'Observe le jeu et résume la situation.';
const tools = TOOLS.map((tool) => ({ name: tool.name, description: tool.description, input_schema: tool.inputSchema }));
const messages = [{ role: 'user', content: task }];

async function callApi() {
  const response = await fetch('https://api.anthropic.com/v1/messages', {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      'x-api-key': key,
      'anthropic-version': '2023-06-01',
    },
    body: JSON.stringify({ model, max_tokens: 4096, system, tools, messages }),
  });
  if (!response.ok) {
    throw new Error(`Anthropic API ${response.status}: ${await response.text()}`);
  }
  return response.json();
}

for (let step = 1; step <= maxSteps; step++) {
  const data = await callApi();
  const content = data.content || [];
  const texts = content.filter((block) => block.type === 'text').map((block) => block.text).join('\n').trim();
  if (texts) console.log(`\n[agent ${step}] ${texts}`);
  const toolUses = content.filter((block) => block.type === 'tool_use');
  messages.push({ role: 'assistant', content });
  if (toolUses.length === 0) {
    break;
  }
  const results = [];
  for (const use of toolUses) {
    const label = use.input && use.input.op ? `${use.name}:${use.input.op}` : use.name;
    process.stdout.write(`  · ${label} ... `);
    let result;
    try {
      result = await callTool(use.name, use.input || {});
    } catch (error) {
      result = { ok: false, error: String(error) };
    }
    const failed = result && result.ok === false;
    console.log(failed ? `failed (${result.error})` : 'ok');
    results.push({ type: 'tool_result', tool_use_id: use.id, content: JSON.stringify(result), is_error: failed });
  }
  messages.push({ role: 'user', content: results });
}

console.log('\nDone.');
