/**
 * Shared HTTP client for the Project Infinity Agent (direct bridge or public relay).
 * No dependencies: Node 18+.
 */
const DIRECT = process.env.PIAGENT_URL || 'http://127.0.0.1:8765';
const DIRECT_TOKEN = process.env.PIAGENT_TOKEN || '';
const RELAY = (process.env.PIAGENT_RELAY || '').replace(/\/+$/, '');
const RELAY_TOKEN = process.env.PIAGENT_RELAY_TOKEN || '';

export const MODE = RELAY ? 'relay' : 'direct';
export const BASE = RELAY || DIRECT;

function endpoint(path) {
  return `${BASE.replace(/\/+$/, '')}${path}`;
}

async function httpJson(url, options = {}) {
  const response = await fetch(url, {
    ...options,
    headers: {
      'Content-Type': 'application/json',
      'X-Agent-Token': RELAY ? RELAY_TOKEN : DIRECT_TOKEN,
      ...(options.headers || {}),
    },
  });
  const text = await response.text();
  let body;
  try {
    body = text ? JSON.parse(text) : {};
  } catch {
    body = { raw: text };
  }
  if (!response.ok) {
    return { ok: false, error: body.error || `HTTP ${response.status}`, status: response.status, body };
  }
  return body;
}

function qs(params) {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params || {})) {
    if (value === undefined || value === null || value === '') continue;
    search.set(key, String(value));
  }
  const text = search.toString();
  return text ? `?${text}` : '';
}

export async function read(what, params = {}) {
  if (RELAY) {
    const response = await httpJson(endpoint('/action'), {
      method: 'POST',
      body: JSON.stringify({ action: { type: 'query', what, ...params }, wait: true, wait_ms: 20000 }),
    });
    if (response.ok === false) return response;
    return response.result && typeof response.result === 'object' ? response.result : response;
  }
  switch (what) {
    case 'state': return httpJson(endpoint('/v1/state'));
    case 'context': return httpJson(endpoint(`/v1/context${qs(params)}`));
    case 'inventory': return httpJson(endpoint('/v1/inventory'));
    case 'screen': return httpJson(endpoint('/v1/screen'));
    case 'blocks': return httpJson(endpoint(`/v1/blocks${qs(params)}`));
    case 'events': return httpJson(endpoint(`/v1/events${qs(params)}`));
    case 'entities': return httpJson(endpoint(`/v1/entities${qs(params)}`));
    case 'quests': {
      if (params.mode === 'summary') return httpJson(endpoint('/v1/quests?mode=summary'));
      if (params.id) return httpJson(endpoint(`/v1/quests/${encodeURIComponent(params.id)}`));
      return httpJson(endpoint(`/v1/quests${qs({ q: params.q, status: params.status, limit: params.limit })}`));
    }
    case 'recipes': {
      if (params.op === 'get') return httpJson(endpoint(`/v1/recipes/${encodeURIComponent(params.id)}`));
      if (params.op === 'uses') return httpJson(endpoint(`/v1/recipes/uses${qs({ item: params.item })}`));
      if (params.op === 'plan') return httpJson(endpoint(`/v1/recipes/plan${qs({ item: params.item, count: params.count, depth: params.depth })}`));
      if (params.op === 'craftable') return httpJson(endpoint(`/v1/recipes/craftable${qs({ limit: params.limit })}`));
      return httpJson(endpoint(`/v1/recipes${qs({ q: params.q, limit: params.limit, type: params.type, output: params.output })}`));
    }
    case 'items': return httpJson(endpoint(`/v1/items${qs({ q: params.q, limit: params.limit })}`));
    case 'mods': return httpJson(endpoint('/v1/mods'));
    case 'knowledge':
      if (params.op === 'recipes') return httpJson(endpoint(`/v1/knowledge/recipes${qs({ q: params.q, limit: params.limit })}`));
      return httpJson(endpoint(`/v1/knowledge${qs({ q: params.q, limit: params.limit })}`));
    case 'tasks': return httpJson(endpoint('/v1/tasks'));
    default: return { ok: false, error: `unknown read ${what}` };
  }
}

export async function act(action, waitMs = 20000) {
  if (RELAY) {
    return httpJson(endpoint('/action'), {
      method: 'POST',
      body: JSON.stringify({ action, wait: true, wait_ms: waitMs }),
    });
  }
  return httpJson(endpoint(`/v1/action?wait_ms=${waitMs}`), {
    method: 'POST',
    body: JSON.stringify(action),
  });
}

export async function actMany(actions, waitMs = 30000) {
  if (RELAY) {
    const results = [];
    for (const action of actions) results.push(await act(action, waitMs));
    return { ok: results.every((r) => r.ok !== false), results };
  }
  return httpJson(endpoint(`/v1/actions?wait_ms=${waitMs}`), {
    method: 'POST',
    body: JSON.stringify({ actions }),
  });
}

export function actionsFromTool(name, args) {
  switch (name) {
    case 'pi_move':
      return [{ type: 'move_to', x: args.x, y: args.y, z: args.z, range: args.range ?? 1.5, sprint: args.sprint ?? true }];
    case 'pi_mine':
      return [{ type: 'mine', x: args.x, y: args.y, z: args.z }];
    case 'pi_place':
      if (Array.isArray(args.blocks) && args.blocks.length) return [{ type: 'place_many', blocks: args.blocks, item: args.item }];
      return [{ type: 'place', x: args.x, y: args.y, z: args.z, face: args.face, item: args.item }];
    case 'pi_craft':
      return [{ type: 'craft', recipe: args.recipe, times: args.times ?? 1, table: args.table, use_table: args.use_table }];
    case 'pi_click':
      return [{ type: 'click_slot', slot: args.slot, button: args.button ?? 0, mode: args.mode ?? 'left' }];
    case 'pi_ui': {
      if (args.widget !== undefined) return [{ type: 'ui_click', widget: args.widget }];
      if (args.text !== undefined) return [{ type: 'ui_type', text: args.text }];
      if (args.key !== undefined) return [{ type: 'ui_key', key: args.key }];
      if (args.close) return [{ type: 'close' }];
      return [{ type: 'ui_click', x: args.x, y: args.y }];
    }
    case 'pi_chat':
      return [{ type: 'chat', message: args.message }];
    case 'pi_screenshot':
      return [{ type: 'screenshot', name: args.name }];
    case 'pi_respawn':
      return [{ type: 'respawn' }];
    case 'pi_build':
      return [{ type: 'build_platform', x: args.x, y: args.y, z: args.z, width: args.width ?? 9, depth: args.depth ?? 9, item: args.item, hollow: args.hollow ?? false }];
    case 'pi_dig':
      return [{ type: 'dig', from: args.from, to: args.to, max_blocks: args.max_blocks ?? 256 }];
    case 'pi_unstuck':
      return [{ type: 'unstuck', ticks: args.ticks ?? 20 }];
    case 'pi_collect':
      return [{ type: 'collect', radius: args.radius ?? 12, limit: args.limit ?? 64 }];
    default:
      return null;
  }
}

export async function callTool(name, args = {}) {
  switch (name) {
    case 'pi_observe': {
      const [context, state] = await Promise.all([read('context', { budget: args.budget || 8000 }), read('state')]);
      return { ...state, context: context.markdown || context.context, context_data: context };
    }
    case 'pi_state': return read('state');
    case 'pi_inventory': return read('inventory');
    case 'pi_screen': return read('screen');
    case 'pi_blocks': return read('blocks', args);
    case 'pi_events': return read('events', args);
    case 'pi_entities': return read('entities', args);
    case 'pi_quests': return read('quests', args);
    case 'pi_recipes': return read('recipes', args);
    case 'pi_knowledge': return read('knowledge', args);
    case 'pi_do': return actMany(args.actions, args.wait_ms || 30000);
    default: {
      const actions = actionsFromTool(name, args);
      if (actions) return act(actions[0], args.wait_ms || 20000);
      return { ok: false, error: `unknown tool ${name}` };
    }
  }
}

export const TOOLS = [
  {
    name: 'pi_observe',
    description: 'Everything at once: live context (player, surroundings, open GUI, quests, recipes, events, task) + structured state. Call first and after any action.',
    inputSchema: { type: 'object', properties: { budget: { type: 'integer', default: 8000 } } },
  },
  {
    name: 'pi_state',
    description: 'Structured state: player, dimension, inventory summary, open screen, task, raycast, tracked world model.',
    inputSchema: { type: 'object', properties: {} },
  },
  {
    name: 'pi_inventory',
    description: 'Full inventory: hotbar, main, armor, offhand, counts, open container if any.',
    inputSchema: { type: 'object', properties: {} },
  },
  {
    name: 'pi_screen',
    description: 'Generic GUI introspection for all mods: slots, items, tooltips, widgets, menu type, hints. Use before clicking.',
    inputSchema: { type: 'object', properties: {} },
  },
  {
    name: 'pi_blocks',
    description: 'World model: interesting containers/machines, counts, find a block, or exact grid.',
    inputSchema: {
      type: 'object',
      properties: {
        mode: { type: 'string', enum: ['interesting', 'counts', 'find', 'grid'], default: 'interesting' },
        block: { type: 'string' },
        radius: { type: 'integer', default: 48 },
        from: { type: 'string' },
        to: { type: 'string' },
        limit: { type: 'integer', default: 100 },
      },
    },
  },
  {
    name: 'pi_events',
    description: 'Events: blocks placed/broken, chat, screens, tasks. Poll with since.',
    inputSchema: { type: 'object', properties: { since: { type: 'integer', default: 0 }, limit: { type: 'integer', default: 100 } } },
  },
  {
    name: 'pi_entities',
    description: 'Nearby entities: distance, health, hostile.',
    inputSchema: {
      type: 'object',
      properties: {
        radius: { type: 'number', default: 32 },
        hostile: { type: 'boolean', default: false },
        type: { type: 'string' },
        limit: { type: 'integer', default: 100 },
      },
    },
  },
  {
    name: 'pi_quests',
    description: 'Quest book: summary (next objectives), all (filters), or one by id. 43 chapters / 2765 quests shipped offline + live progress.',
    inputSchema: {
      type: 'object',
      properties: {
        mode: { type: 'string', enum: ['summary', 'all'], default: 'summary' },
        id: { type: 'string' },
        status: { type: 'string', enum: ['all', 'todo', 'active', 'next', 'done'], default: 'all' },
        q: { type: 'string' },
        limit: { type: 'integer', default: 500 },
      },
    },
  },
  {
    name: 'pi_recipes',
    description: 'Recipe manager: search q, get id, uses item, plan item (recursive), craftable.',
    inputSchema: {
      type: 'object',
      properties: {
        op: { type: 'string', enum: ['search', 'get', 'uses', 'plan', 'craftable'], default: 'search' },
        q: { type: 'string' }, id: { type: 'string' }, item: { type: 'string' },
        count: { type: 'integer', default: 1 }, depth: { type: 'integer', default: 4 }, limit: { type: 'integer', default: 20 },
      },
    },
  },
  {
    name: 'pi_knowledge',
    description: 'Pack knowledge: mod guides, GUI hints, tips. op=recipes for offline KubeJS recipes.',
    inputSchema: { type: 'object', properties: { op: { type: 'string', enum: ['mods', 'recipes'], default: 'mods' }, q: { type: 'string' }, limit: { type: 'integer', default: 20 } } },
  },
  {
    name: 'pi_move',
    description: 'Walk to x,y,z with A* and normal keys.',
    inputSchema: {
      type: 'object', required: ['x', 'y', 'z'],
      properties: { x: { type: 'integer' }, y: { type: 'integer' }, z: { type: 'integer' }, range: { type: 'number', default: 1.5 }, sprint: { type: 'boolean', default: true } },
    },
  },
  {
    name: 'pi_mine',
    description: 'Walk near then break a block with the best hotbar tool.',
    inputSchema: { type: 'object', required: ['x', 'y', 'z'], properties: { x: { type: 'integer' }, y: { type: 'integer' }, z: { type: 'integer' } } },
  },
  {
    name: 'pi_place',
    description: 'Place a block, or a list of blocks (walks to each).',
    inputSchema: {
      type: 'object',
      properties: {
        x: { type: 'integer' }, y: { type: 'integer' }, z: { type: 'integer' },
        face: { type: 'string' }, item: { type: 'string' }, blocks: { type: 'array', items: { type: 'object' } },
      },
    },
  },
  {
    name: 'pi_craft',
    description: 'Craft a recipe by id (N times), opening a nearby crafting table for 3x3.',
    inputSchema: {
      type: 'object', required: ['recipe'],
      properties: { recipe: { type: 'string' }, times: { type: 'integer', default: 1 }, table: { type: 'object' }, use_table: { type: 'boolean', default: false } },
    },
  },
  {
    name: 'pi_click',
    description: 'Click a container slot by index (from pi_screen).',
    inputSchema: {
      type: 'object', required: ['slot'],
      properties: { slot: { type: 'integer' }, button: { type: 'integer', default: 0 }, mode: { type: 'string', default: 'left' } },
    },
  },
  {
    name: 'pi_ui',
    description: 'Click a widget/coordinate, type in a focused text field, press a key, or close the screen.',
    inputSchema: {
      type: 'object',
      properties: { widget: { type: 'integer' }, x: { type: 'number' }, y: { type: 'number' }, text: { type: 'string' }, key: { type: 'integer' }, close: { type: 'boolean' } },
    },
  },
  {
    name: 'pi_chat',
    description: 'Send a chat message (no OP needed).',
    inputSchema: { type: 'object', required: ['message'], properties: { message: { type: 'string' } } },
  },
  {
    name: 'pi_respawn',
    description: 'Respawn after death (works from the death screen).',
    inputSchema: { type: 'object', properties: {} },
  },
  {
    name: 'pi_build',
    description: 'Build a floor/platform from an origin: places width*depth blocks (hollow=perimeter only). Much faster than one place at a time.',
    inputSchema: {
      type: 'object', required: ['x', 'y', 'z', 'item'],
      properties: {
        x: { type: 'integer' }, y: { type: 'integer' }, z: { type: 'integer' },
        width: { type: 'integer', default: 9 }, depth: { type: 'integer', default: 9 },
        item: { type: 'string' }, hollow: { type: 'boolean', default: false },
      },
    },
  },
  {
    name: 'pi_dig',
    description: 'Dig a whole box from "x,y,z" to "x,y,z", skipping air, one block at a time.',
    inputSchema: {
      type: 'object', required: ['from', 'to'],
      properties: { from: { type: 'string' }, to: { type: 'string' }, max_blocks: { type: 'integer', default: 256 } },
    },
  },
  {
    name: 'pi_unstuck',
    description: 'Jump + strafe for a few ticks to get out of a hole or off a block.',
    inputSchema: { type: 'object', properties: { ticks: { type: 'integer', default: 20 } } },
  },
  {
    name: 'pi_collect',
    description: 'Walk over nearby dropped items so they are picked up.',
    inputSchema: { type: 'object', properties: { radius: { type: 'number', default: 12 }, limit: { type: 'integer', default: 64 } } },
  },
  {
    name: 'pi_do',
    description: 'Run a sequence of actions in order (same JSON as the other tools).',
    inputSchema: { type: 'object', required: ['actions'], properties: { actions: { type: 'array', items: { type: 'object' } }, wait_ms: { type: 'integer', default: 30000 } } },
  },
  {
    name: 'pi_screenshot',
    description: 'Save a screenshot PNG in the instance folder.',
    inputSchema: { type: 'object', properties: { name: { type: 'string' } } },
  },
];
