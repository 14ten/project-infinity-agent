# Project Infinity Agent

Un mod **100 % client** pour le modpack [Project Infinity 0.1](https://github.com/BOLTMAGIC/Project-Infinity-0.1) (Minecraft **1.20.1 / Forge**) qui branche une **IA** sur ton jeu : elle voit ce que tu vois, connaît les **2 765 quêtes** du pack, toutes les **recettes** synchronisées par le client, les **interfaces de tous les mods**, les **blocs posés/cassés** autour d'elle, et elle pilote le joueur avec les **touches et les clics vanilla**.

> **Pas d'installation serveur. Pas d'OP. Pas de commande.** Le serveur voit un joueur normal.

```
┌──────────────────────┐    HTTP local (127.0.0.1:8765)   ┌──────────────┐
│  Minecraft 1.20.1    │ ◄────────────────────────────► │  agent IA     │
│  Forge + piagent     │                                │  (MCP/CLI)    │
│  ─ suivi des blocs   │    ou relais sortant (NAT)     └──────────────┘
│  ─ recettes + quêtes │ ◄────────────────────────────►  relais public
│  ─ GUI de tous mods  │
└──────────────────────┘
```

## Ce que le mod expose

| Contexte | Détail |
| --- | --- |
| **Joueur** | position, dimension, vie, faim, XP, effets, item en main, mode de jeu |
| **Autour** | blocs comptés, conteneurs/machines proches, bloc regardé, entités, rayon 48 blocs |
| **Blocs posés/cassés** | diff des sections 16³, événements horodatés avec acteur (`self`/`unknown`) |
| **Inventaire** | hotbar, inventaire, armure, offhand, curseur, slots du container ouvert |
| **GUI de tous les mods** | classe d'écran, type de menu, slots + tooltips, boutons, champs texte, clics |
| **Recettes** | tout le `RecipeManager` client (vanilla + mods), recherche, usages, plan de craft récursif |
| **Quêtes** | les 43 chapitres / 2 765 quêtes embarqués + progression live via FTB Quests |
| **Interfaces** | base de connaissances par mod (AE2, Mekanism, Thermal, Botania, ProjectE, Avaritia, Draconic, Masterful Machinery, Ex Deorum, etc.) |
| **Événements** | chat reçu, GUI ouverte, tâches, mort, changement de dimension |

## Actions du joueur

`move_to` (A*), `mine`, `place`, `place_many` (plateformes/murs), `craft` (grille 2x2 ou table 3x3, 1..N fois), `click_slot`, `ui_click` / `ui_type` / `ui_key`, `open`, `use`, `use_on`, `attack`, `select`, `drop`, `chat`, `respawn`, `screenshot`, `query`.

Toutes passent par : touches clavier, `MultiPlayerGameMode`, clics de slots vanilla. Le serveur valide comme pour un joueur.

## Installation

1. Récupère `piagent-1.0.0.jar` (build local ou release).
2. Dans l'instance CurseForge de Project Infinity : `mods/piagent-1.0.0.jar`.
3. Lance le jeu. Le pont démarre sur `http://127.0.0.1:8765`.
4. Optionnel : `/pi status` en jeu, et le fichier `config/piagent-client.toml`.

### Pont local

```bash
PIAGENT_URL=http://127.0.0.1:8765 node bridge/pi.mjs state
node bridge/pi.mjs context
node bridge/pi.mjs move 120 65 -40
```

### Relais public (derrière un NAT, sans ouvrir de port)

Sur une machine publique (VPS, ce serveur…) :

```bash
AGENT_TOKEN=un-secret PORT=8787 node relay/pi-relay.mjs
# ou tunnel HTTPS : cloudflared tunnel --url http://127.0.0.1:8787
```

Dans le jeu : `/pi relay https://ton-relais.example un-secret`
(ou `config/piagent-client.toml` → `[relay] enabled=true, url=..., token=...`).

L'agent utilise alors :

```bash
PIAGENT_RELAY=https://ton-relais.example PIAGENT_RELAY_TOKEN=un-secret node bridge/pi.mjs state
```

Le mod **sort** vers le relais (long-poll 20 s) : aucun port entrant chez le joueur.

## Brancher une IA

### OpenCode / Claude Desktop (MCP)

`bridge/opencode.json` :

```json
{
  "mcp": {
    "piagent": {
      "type": "local",
      "command": ["node", "/root/project-infinity-agent/bridge/pi-mcp.mjs"],
      "environment": {
        "PIAGENT_RELAY": "https://ton-relais.example",
        "PIAGENT_RELAY_TOKEN": "un-secret"
      },
      "enabled": true
    }
  }
}
```

Le serveur MCP expose 23 outils (`pi_observe`, `pi_screen`, `pi_recipes`, `pi_quests`, `pi_move`, `pi_build`, `pi_dig`, `pi_craft`, …). `pi_observe` renvoie **tout le contexte injecté** d'un coup.

### Boucle autonome fournie

```bash
ANTHROPIC_API_KEY=sk-... node bridge/agent.mjs \
  "Construis une plateforme 12x12, range les machines par zone et automatise le sieve"
```

Le prompt système est `docs/AGENT_PROMPT.md`.

## Exemple de demande réelle

> « Fais-moi tout le chapitre. Construis une grande plateforme bien rangée, bien espacée, bien câblée, sans superposition inutile. Optimise et rends ça agréable. Automatise les sieves avec ce que j'ai débloqué. »

L'agent va : lire le chapitre (`pi_quests`), inventorier (`pi_inventory`), trouver un biome/zone plate (`pi_blocks`), poser la plateforme par tranches (`pi_place` avec `blocks`), vérifier (`pi_blocks?mode=grid`), brancher l'énergie et les machines (`pi_click`, `pi_ui`), puis automatiser le sifting (`mechanical_sieve` + transport) et relier au stockage.

## Sécurité

- Par défaut : `127.0.0.1` uniquement. Pour le LAN/public : mets un `token` (header `X-Agent-Token`).
- Le relais ne stocke qu'en mémoire, protégé par token ; le mod ne fait que sortir.
- Aucun accès fichier arbitraire : le mod lit le jeu, pas ton disque (hors `config/piagent/recipes.json` et screenshots).

## Limites assumées

- Le client ne voit que les **chunks chargés** (rayon 48 par défaut, configurable 16–128).
- Le pathfinder ne gère ni échelles, ni portes, ni nage profonde.
- `craft` couvre la grille de craft vanilla/3x3 ; les machines custom passent par `click_slot`/`ui_*` (les slots sont génériques).
- Les recettes viennent du `RecipeManager` client : les machines dont les recettes ne sont pas exposées restent lisibles via leur GUI.
- FTB Quests est lu par réflexion : si une version change, le livre embarqué reste disponible et la progression est marquée `unavailable`.

## Build

```bash
./gradlew build          # JDK 17 pour forger, toolchain 21 ok
# -> build/libs/piagent-1.0.0.jar
```

Générer à nouveau le knowledge du pack :

```bash
python3 scripts/pack_knowledge.py /chemin/vers/Project-Infinity-0.1
```

## Structure

```
src/main/java/cc/onlymodels/piagent/   mod (bridge HTTP, relais, monde, recettes, quêtes, tâches)
src/main/resources/assets/piagent/     knowledge (mods, menus, tips, quêtes, recettes du pack)
bridge/                                MCP, CLI, boucle agent
relay/                                 serveur relais public
scripts/pack_knowledge.py              extraction quêtes + recettes du repo du pack
docs/                                  architecture, API, prompt agent, notes du pack
```

## Licence

MIT. Le pack Project Infinity appartient à BOLTMAGIC ; ce mod ne redistribue aucun asset du pack (uniquement des métadonnées de recettes/quêtes générées).
