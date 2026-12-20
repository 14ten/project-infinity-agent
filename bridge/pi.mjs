#!/usr/bin/env node
/** Small CLI: node bridge/pi.mjs state|context|screen|quests|recipes|do '{"type":"chat"...}' */
import { read, act, actMany, MODE, BASE } from './pi-client.mjs';

const [command, ...args] = process.argv.slice(2);

function print(value) {
  console.log(JSON.stringify(value, null, 2));
}

async function main() {
  switch (command) {
    case 'state':
      return print(await read('state'));
    case 'context':
      return print(await read('context', { budget: Number(args[0] || 8000) }));
    case 'inventory':
    case 'inv':
      return print(await read('inventory'));
    case 'screen':
      return print(await read('screen'));
    case 'quests':
      return print(await read('quests', {
        mode: args[0] === 'all' ? 'all' : 'summary',
        q: args[1],
        status: args[2] || 'all',
        limit: 500,
      }));
    case 'recipes':
      return print(await read('recipes', { op: args[0] || 'search', q: args[1], item: args[1], id: args[1] }));
    case 'blocks':
      return print(await read('blocks', { mode: args[0] || 'interesting', block: args[1], radius: Number(args[2] || 48) }));
    case 'events':
      return print(await read('events', { since: Number(args[0] || 0), limit: 100 }));
    case 'move':
      return print(await act({ type: 'move_to', x: Number(args[0]), y: Number(args[1]), z: Number(args[2]), range: Number(args[3] || 1.5) }));
    case 'mine':
      return print(await act({ type: 'mine', x: Number(args[0]), y: Number(args[1]), z: Number(args[2]) }));
    case 'build':
      return print(await act({ type: 'build_platform', x: Number(args[0]), y: Number(args[1]), z: Number(args[2]), width: Number(args[3] || 9), depth: Number(args[4] || 9), item: args[5], hollow: args.includes('hollow') }));
    case 'dig':
      return print(await act({ type: 'dig', from: args[0], to: args[1], max_blocks: Number(args[2] || 256) }));
    case 'unstuck':
      return print(await act({ type: 'unstuck', ticks: Number(args[0] || 20) }));
    case 'place':
      return print(await act({ type: 'place', x: Number(args[0]), y: Number(args[1]), z: Number(args[2]), face: args[3], item: args[4] }));
    case 'craft':
      return print(await act({ type: 'craft', recipe: args[0], times: Number(args[1] || 1) }));
    case 'click':
      return print(await act({ type: 'click_slot', slot: Number(args[0]), mode: args[1] || 'left' }));
    case 'chat':
      return print(await act({ type: 'chat', message: args.join(' ') }));
    case 'shot':
      return print(await act({ type: 'screenshot', name: args[0] }));
    case 'do': {
      const actions = JSON.parse(args.join(' '));
      return print(Array.isArray(actions) ? await actMany(actions) : await act(actions));
    }
    case 'watch': {
      let since = Number(args[0] || 0);
      setInterval(async () => {
        const batch = await read('events', { since, limit: 100 });
        if (batch.events) {
          for (const event of batch.events) {
            since = Math.max(since, event.seq);
            console.log(JSON.stringify(event));
          }
        }
      }, 1500);
      return;
    }
    default:
      console.log(`PI Agent (${MODE} ${BASE})

node bridge/pi.mjs state
node bridge/pi.mjs context [budget]
node bridge/pi.mjs inventory | screen
node bridge/pi.mjs quests [summary|all] [query] [status]
node bridge/pi.mjs recipes search <q> | get <id> | uses <item> | plan <item> <count>
node bridge/pi.mjs blocks [interesting|counts|find] [block] [radius]
node bridge/pi.mjs move <x> <y> <z> [range]
node bridge/pi.mjs mine <x> <y> <z>
node bridge/pi.mjs build <x> <y> <z> [width] [depth] [item] [hollow]
node bridge/pi.mjs dig <x1,y1,z1> <x2,y2,z2> [max]
node bridge/pi.mjs unstuck [ticks]
node bridge/pi.mjs place <x> <y> <z> [face] [item]
node bridge/pi.mjs craft <recipe> [times]
node bridge/pi.mjs click <slot> [mode]
node bridge/pi.mjs chat <message>
node bridge/pi.mjs shot [name]
node bridge/pi.mjs do '[{"type":"chat","message":"hi"}]'
node bridge/pi.mjs watch [since]

Env: PIAGENT_URL + PIAGENT_TOKEN (direct) or PIAGENT_RELAY + PIAGENT_RELAY_TOKEN (relay).`);
  }
}

main().catch((error) => {
  console.error(error.message || error);
  process.exit(1);
});
