# Architecture

## Contraintes

- **Client only** : le mod est chargé par Forge côté client (`mods.toml`, `side="CLIENT"`). Il ne s'installe pas sur le serveur et ne demande aucune permission.
- **Pas d'OP** : aucune commande n'est exécutée. Le joueur est déplacé avec `KeyMapping` (WASD/saut), casse/pose via `MultiPlayerGameMode` (paquets vanilla), et interagit avec les containers via `handleInventoryMouseClick` (paquets vanilla aussi). Le serveur valide distance, protection et GUI comme pour un joueur normal.
- **Même information qu'un joueur** : le client ne connaît que les chunks chargés. Le modèle du monde est donc borné par le rayon configuré (48 blocs par défaut).

## Threading

Tout l'état Minecraft est manipulé sur le thread client. Les requêtes HTTP et le thread du relais passent par `GameThread` :

```
HTTP thread ──► GameThread.call(supplier) ──► file ──► ClientTick (drain 12 ms) ──► résultat
```

- `GameThread.drain` exécute les jobs au début de chaque tick client (budget 12 ms, max 150 jobs).
- Une requête bloquée au-delà de 8 s renvoie une erreur propre (`BridgeException`).
- Le serveur HTTP utilise un pool de threads daemon ; `HttpServer` (JDK) ne dépend d'aucune lib.

## Modules

| Classe | Rôle |
| --- | --- |
| `AgentRuntime` | assemble tout, tick, jointure/départ, requêtes (`query`) |
| `HttpBridge` | routes JSON, SSE, auth token, CORS |
| `RelayClient` | long-poll sortant vers le relais public |
| `WorldView` | snapshot 16³ par section, diff, compteurs, blocs interactifs, grille |
| `UiInspector` | introspection générique des GUI + clics de slots/widgets |
| `RecipeBook` | index de toutes les recettes client, recherche, usages, plan de craft, dump |
| `Quests` | livre embarqué + progression FTB Quests par réflexion |
| `KnowledgeBase` | guides mods/menus/tips + recettes KubeJS embarquées |
| `Tasks` | moteur de tâches (une à la fois, tick) + craft |
| `Pathfinder` / `PathFollower` | A* 3D simple + suivi avec touches |
| `Actions` | actions unitaires (regarder, cliquer, utiliser, attaquer, screenshot) |
| `ContextBuilder` | concatène le contexte injecté (markdown) |
| `Snapshot` | JSON joueur/monde/inventaire/entités/mods |
| `EventLog` | anneau borné d'événements numérotés |

## Modèle du monde

- `ClientLevel` → `LevelChunk` → `LevelChunkSection` (16³). Le mod garde un `BlockState[4096]` par section.
- Balayage round-robin : `sections_per_tick` (12) sections par tick, ~1–4 s pour un cycle complet.
- Premier scan d'une section : pas d'événements (chargement de chunk). Ensuite chaque différence produit `{kind: placed|broken|replaced, pos, old, new, actor}`.
- `actor` = `self` si le bloc est à moins de 6 blocs du joueur, sinon `unknown` (le client ne sait pas qui a cassé).
- Compteurs et blocs interactifs recalculés en fin de cycle (blocs avec block entity, classés `container_or_storage` / `machine_or_energy` / `block_entity`).
- `grid` renvoie les blocs non-air d'un volume ≤ 32 768, pour vérifier une plateforme/multibloc.

## GUI génériques

`/v1/screen` sérialise :

- `class`, `title`, `menu_type`, `container_id`, `gui_left/top`.
- `slots[]` : index, coordonnées GUI absolues, `container` (classe), item, tooltip.
- `widgets[]` : index, classe, x/y/w/h, texte, actif, type (`button`, `text_field`, `widget`).
- `carried` (curseur).

Clics : `slot` → `handleInventoryMouseClick` ; `widget` → `onPress`/`mouseClicked` ; `ui_click x/y` → clic GUI ; `ui_type` → `EditBox.setValue`.

Cela couvre AE2, Mekanism, Thermal, Botania, ProjectE, Extended Crafting, FTB Quests, etc. sans code par mod.

## Recettes

- `mc.level.getRecipeManager().getRecipes()` contient **toutes** les recettes synchronisées (vanilla + mods + KubeJS).
- Chaque recette est indexée : id, type, sortie, ingrédients (alternatives), dimensions shaped, `hasBlockEntity`.
- Index inverses : par sortie, par ingrédient → `uses`.
- `craftable` compare l'inventaire ; `plan` construit un arbre récursif (profondeur 4 par défaut) avec `have/craft/missing`.
- Dump automatique à la connexion : `config/piagent/recipes.json` (le CLI peut le lire hors-ligne).

## Quêtes

- `scripts/pack_knowledge.py` parse les 85 fichiers SNBT du pack (43 chapitres, 2 765 quêtes), résout les clés de langue (`kubejs/assets/ftbquestlocalizer/lang/en_us.json`), et génère `assets/piagent/knowledge/quests.json` (titre, description, tasks, rewards, dépendances, coordonnées).
- Au runtime, `Quests.probe()` lit `ftbquests.client.ClientQuestFile.INSTANCE` par réflexion (aucune dépendance de compile), récupère le `TeamData` du joueur, et fusionne `completed`/`progress` par id FTB (hex 16).
- Si FTB Quests change, le livre embarqué reste utilisable (`live=unavailable`).

## Tâches

- File unique, une tâche active, timeout 1 200 ticks (60 s) par défaut, `timeout_ticks` paramétrable.
- Chaque tâche tick une étape : approche (path), rotation, clic, attente de GUI.
- `craft` : ouvre une table 3x3 proche si besoin, remplit la grille par clics `PICKUP`/right-click, vérifie le slot résultat, prend la sortie en `QUICK_MOVE`, nettoie la grille, répète `times`.
- Les clics sont prédits côté client ; la vérification se fait au tick suivant sur le menu.

## Relais

```
mod ──POST /push (long-poll 20 s)──► relais ──GET /state ──► agent
      ◄──── commands [{id, action}] ──      ◄── POST /action ──
      ── résultats (results) ─────────►
```

- Le mod pousse `state` (contexte markdown + structuré), les événements depuis le dernier push, et les résultats des commandes précédentes.
- Le relais garde l'état en mémoire, distribue les commandes et attend le résultat (25 s).
- Aucun port entrant côté joueur ; l'URL publique peut être un tunnel Cloudflare.

## Pannes / robustesse

- Une recette cassée ne tue pas l'index (try/catch par recette).
- Les actions échouent avec `reason` (portée, outil, GUI, ingrédient) plutôt que d'expulser.
- Le pont redémarre avec `/pi restart`, le relais avec `/pi relayoff` / `/pi relay <url> <token>`.
- Aucun mixin, aucun accès serveur : le mod peut être ajouté/retiré sans corrompre une sauvegarde.
