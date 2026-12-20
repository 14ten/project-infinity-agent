# Relais public

Le relais permet à l'agent de joindre le jeu **sans ouvrir de port** chez le joueur : c'est le client Minecraft qui sort vers le relais (long-poll 20 s), et l'agent interroge le relais.

```
jeu ──POST /push──► relais ◄──POST /action── agent
     ◄── commands ──        ── résultats ──►
```

## Lancer

```bash
AGENT_TOKEN=un-secret PORT=8787 node relay/pi-relay.mjs
# ou
AGENT_TOKEN=un-secret ./scripts/run-relay.sh        # + tunnel Cloudflare auto
```

Avec un tunnel HTTPS (URL publique sans DNS) :

```bash
cloudflared tunnel --url http://127.0.0.1:8787
# -> https://xxx.trycloudflare.com
```

Avec un nom de domaine (Cloudflare proxy) : pointe un A/AAAA vers la machine et sers 8787 derrière un reverse proxy TLS, ou garde le tunnel.

## Brancher le jeu

En jeu :

```
/pi relay https://le-relais.example un-secret
```

ou `config/piagent-client.toml` :

```toml
[relay]
enabled = true
url = "https://le-relais.example"
token = "un-secret"
interval_ms = 1000
```

Le mod pousse le **contexte complet** + les événements, et exécute les commandes reçues. `/pi status` affiche `connected`, `pushes`, `commands`.

## Brancher l'agent

```bash
PIAGENT_RELAY=https://le-relais.example PIAGENT_RELAY_TOKEN=un-secret \
  node bridge/pi.mjs state
```

ou MCP :

```json
{
  "mcp": {
    "piagent": {
      "type": "local",
      "command": ["node", "/chemin/bridge/pi-mcp.mjs"],
      "environment": {
        "PIAGENT_RELAY": "https://le-relais.example",
        "PIAGENT_RELAY_TOKEN": "un-secret"
      }
    }
  }
}
```

## Comportement

- `POST /push` : le mod envoie `state`, `events`, `results` et attend les commandes (20 s).
- `POST /action` : met une action en file, attend le résultat (25 s). Si le jeu est hors ligne, une `query` renvoie le dernier état connu.
- `GET /state` : dernier état poussé (contexte markdown inclus).
- `GET /events?since=` : événements.
- `GET /health` : liveness + âge du dernier push.
- Mémoire seulement, état écrasé à chaque push, pas de disque par défaut.

## Sécurité

- Token obligatoire (header `X-Agent-Token` ou `?token=`), comparaison simple.
- Le relais ne voit que l'état du jeu ; aucune commande shell.
- HTTPS via le tunnel ; sinon le token circule en clair.
- Un seul jeu par relais (dernier push gagne).

## Démo actuelle

Un relais de démonstration tourne avec un client de dev (monde vanilla, sans les mods du pack) :

- URL : `https://predict-reserve-trackback-analyze.trycloudflare.com`
- Token : voir `docs/RELAY.md` dans le dépôt ou la réponse de session.

Le URL `trycloudflare` change si le tunnel redémarre ; pour un usage durable, utilise un tunnel nommé ou un domaine.
