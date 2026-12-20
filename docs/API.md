# API — pont HTTP local

Base : `http://127.0.0.1:8765` (configurable). Auth : si `token` est défini, header `X-Agent-Token: <token>` ou `?token=<token>`.

Toutes les réponses sont du JSON. Erreurs : `{ "ok": false, "error": "..." }` (400/401/404/500).

## Lecture

| Endpoint | Description |
| --- | --- |
| `GET /v1/ping` | version, joueur connecté, état du pont/relais |
| `GET /v1/state` | joueur, monde, GUI, tâche, raycast, modèle du monde |
| `GET /v1/context?budget=8000` | **contexte injecté** (markdown + structuré) |
| `GET /v1/inventory` | hotbar, inventaire, armure, offhand, counts, container |
| `GET /v1/screen` | GUI générique : slots, widgets, tooltips, hints |
| `GET /v1/entities?radius=32&hostile=1&type=` | entités proches |
| `GET /v1/blocks?mode=interesting\|counts\|find\|grid` | modèle du monde |
| `GET /v1/changes?since=0&limit=100` | blocs posés/cassés |
| `GET /v1/events?since=0&limit=100` | tous les événements |
| `GET /v1/recipes?q=&type=&output=&limit=` | recherche de recettes |
| `GET /v1/recipes/{id}` | recette précise |
| `GET /v1/recipes/uses?item=` | recettes qui utilisent l'item |
| `GET /v1/recipes/craftable?limit=` | fabricable maintenant |
| `GET /v1/recipes/plan?item=&count=&depth=` | plan de craft récursif |
| `GET /v1/items?q=&limit=` | items du registre |
| `GET /v1/mods` | mods chargés |
| `GET /v1/quests?mode=summary&next=10` | résumé + prochaines quêtes |
| `GET /v1/quests?status=all\|todo\|active\|next\|done&q=&limit=` | quêtes filtrées |
| `GET /v1/quests/{id}` | quête (id hex FTB) |
| `GET /v1/knowledge?q=` | guides mods/menus/tips |
| `GET /v1/knowledge/recipes?q=` | recettes KubeJS du pack (hors-ligne) |
| `GET /v1/tasks` | tâche active + file |
| `GET /v1/task?id=` | statut d'une tâche |
| `GET /v1/stream?since=` | SSE (événements en direct) |

### Blocs

- `mode=interesting` : conteneurs/machines proches, triés par distance (200 max).
- `mode=counts` : bloc → quantité (top 60).
- `mode=find&block=minecraft:chest&radius=48` : positions.
- `mode=grid&from=x,y,z&to=x,y,z` : blocs non-air d'un volume ≤ 32 768.

## Actions

`POST /v1/action?wait_ms=15000` avec un objet action. Réponse :

```json
{ "ok": true, "task": 12, "status": "done", "result": { ... }, "state": { "active": "" } }
```

Si le timeout est atteint : `status: "running"`, `timed_out: true` — poller `GET /v1/task?id=12`.

### Types

| Type | Paramètres | Effet |
| --- | --- | --- |
| `move_to` | `x,y,z,range?,sprint?` | A* + touches jusqu'à `range` blocs |
| `look` | `yaw,pitch` ou `x,y,z` | rotation instantanée |
| `mine` | `x,y,z` | approche + casse (meilleur outil hotbar) |
| `place` | `x,y,z,face?,item?` | pose contre un voisin |
| `place_many` | `blocks:[{x,y,z}],item?` | plateforme / mur, marche et pose |
| `build_platform` | `x,y,z,width,depth,item,hollow?` | génère et pose une plateforme (≤ 1024 blocs) |
| `dig` | `from,to,max_blocks?` | creuse une boîte, bloc par bloc |
| `collect` | `radius?,limit?` | ramasse les items au sol |
| `unstuck` | `ticks?` | saut + strafe pour se décoincer |
| `craft` | `recipe,times?,table?,use_table?` | grille 2x2 ou table 3x3 |
| `open` | `x,y,z` | approche + clic droit, attend la GUI |
| `use` / `use_on` | `x,y,z,face?` | clic droit item / bloc |
| `attack` | `entity?` ou `type?` | attaque l'entité ciblée/proche |
| `click_slot` | `slot,button?,mode?` | `left/right/shift_left/shift_right/swap/drop/all` |
| `ui_click` | `widget` ou `x,y` | clic widget / coordonnée GUI |
| `ui_key` | `key,scan?,mods?` | touche dans l'écran |
| `ui_type` | `text` | remplit le champ focus |
| `close` | — | ferme le container |
| `chat` | `message` | message chat |
| `respawn` | — | réapparaît après une mort |
| `select` | `slot` (0–8) | hotbar |
| `drop` | `all?` | jette l'item en main |
| `wait` | `ticks` | attente |
| `query` | `what` | lecture via le relais (`state`, `inventory`, `recipes`, …) |
| `screenshot` | `name?` | PNG dans `screenshots/` |

`POST /v1/actions` : `{ "actions": [ ... ] }`, même chose en séquence.

## Exemples

```bash
curl -s localhost:8765/v1/context | jq -r .markdown

curl -s -X POST localhost:8765/v1/action \
  -H 'Content-Type: application/json' \
  -d '{"type":"move_to","x":120,"y":65,"z":-40,"range":2}'

curl -s -X POST localhost:8765/v1/action \
  -d '{"type":"craft","recipe":"minecraft:crafting_table","times":1}'

curl -s "localhost:8765/v1/recipes?q=mechanical_sieve"
```

## SSE

```bash
curl -N localhost:8765/v1/stream
```

Chaque événement : `id: <seq>` + `data: {json}`. Heartbeat toutes les 10 s.

## Relais

Le relais expose `/push`, `/state`, `/context`, `/events`, `/action`, `/action/{id}`, `/tasks`, `/health`. Les lectures passent par `POST /action {action:{type:"query",what:"inventory"}}`.
