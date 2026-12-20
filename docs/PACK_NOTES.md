# Notes Project Infinity 0.1

- Minecraft **1.20.1**, Forge **47.x**, skyblock expert.
- Source du pack : `github.com/BOLTMAGIC/Project-Infinity-0.1` (config, KubeJS, `defaultconfigs`, `config/ftbquests/quests`).
- Le livre de quêtes complet est extrait dans `assets/piagent/knowledge/quests.json` (43 chapitres, 2 765 quêtes) et fusionné avec la progression live.
- Les recettes KubeJS du repo (201 entrées exploitables) sont dans `pack_recipes.json` ; les recettes runtime (toutes les mods) sont indexées à la connexion et dumpées dans `config/piagent/recipes.json`.

## Chapitres

| Chapitre | Quêtes |
| --- | ---: |
| Extended Crafting | 240 |
| Mystical Agriculture | 204 |
| Hostile Neural Networks | 156 |
| JustDireThings | 139 |
| ProjectE Philo Stone | 113 |
| Sophisticated and Dank | 104 |
| Mekanism | 97 |
| Powah | 96 |
| Botania | 80 |
| EnderIO | 77 |
| Mob Grinding Utilities | 76 |
| Botanical Machinery + Extra | 74 |
| Applied Energistics 2 | 73 |
| EndGame | 69 |
| Woot ?!? | 67 |
| Blood Magic | 61 |
| Nether | 60 |
| Draconic Evolution | 60 |
| Nuclear Energy | 59 |
| The Beginning | 58 |
| Neo ECO AE Extension | 58 |
| Avaritia | 51 |
| AllTheModium | 50 |
| Industrial Foregoing | 47 |
| Kill Trophies | 44 |
| AE2 Addons | 42 |
| Legendary Challenges | 42 |
| Voidminer | 42 |
| Epic Challenges | 41 |
| Smelters | 41 |
| Useful mods and Items | 36 |
| Crazy AE2 Addon | 36 |
| SolarFlux Reborn | 36 |
| Masterful Machinery | 35 |
| Packaged | 35 |
| Kill, Kill, KILL!!!!!! | 32 |
| PneumaticCraft | 30 |
| Shop | 29 |
| Functional Storage | 26 |
| ProjectE | 23 |
| End | 12 |
| Flux Networks | 11 |
| Welcome ! | 3 |

Total : **2765 quêtes** dans **43 chapitres**.


## Boucle de progression

1. **Îlot** : arbre → planches → table → hammer + sieve Ex Deorum.
2. **Premiers minerais** : gravel/sand/dust → sieve → chunks → furnace.
3. **Traitement** : Thermal (pulverizer/furnace) ou Mekanism (enrichment) pour doubler.
4. **Énergie** : dynamos/générateurs → Powah/Mekanism → Flux Networks.
5. **Stockage** : Functional Storage/Sophisticated → AE2 (ME) → autocrafting.
6. **Automatisation** : Modular Routers/EnderIO/AE2 (providers, interfaces, buses).
7. **EMC** : ProjectE (table, condensers) + AppliedE.
8. **Magic** : Botania (mana, autel runique) + Blood Magic (LP).
9. **Endgame** : Draconic (fusion), NuclearCraft (réacteurs), Masterful Machinery (multiblocs), AE2 addons (ExtendedAE/AdvancedAE/NeoECOAE), Avaritia (Dire Crafting 9x9 → Infinity).

## Automatiser les sieves (Ex Deorum)

- Chaîne : minerai → **hammer** → gravel → **sieve** (mesh) → chunks/poussières → furnace.
- `mechanical_sieve` : entrée + mesh + énergie, sortie latérale → automatique.
- Alimentation : hopper / Modular Router (module pull + filtre) / AE2 export bus.
- Sortie : Functional Storage (drawer) ou AE2 storage bus / import bus.
- Vérifier la recette exacte et les meshes au runtime : `pi_recipes op=plan item=exdeorum:mechanical_sieve`.
- Ne pas empiler les sieves : une allée par type (gravel, sand, dust), 3 blocs d'espace, câbles sous le sol.

## Repères GUI

| Mod | Repère |
| --- | --- |
| AE2 | terminaux = slots virtuels du réseau ; recherche = text_field ; pattern provider + molecular assembler |
| Mekanism | entrée gauche, sortie droite, énergie bas, boutons de faces, upgrades |
| Thermal | une entrée, une sortie, augment slot, onglets de config |
| Botania | pas de GUI : mana dans les pools, clic droit baguette sur l'autel runique |
| ProjectE | table de transmutation : grille apprise + slot de conversion |
| Extended/Dire Crafting | grille 9x9, résultat au centre-droit |
| Draconic | fusion : core + 4 injecteurs + barre de progression |
| Masterful Machinery | contrôleur + ports ; la structure doit être complète |
| FTB Quests | livre : chapitres à gauche, tasks à cliquer pour réclamer |

## Requêtes utiles

```bash
node bridge/pi.mjs quests summary          # où j'en suis, prochaines quêtes
node bridge/pi.mjs quests all "AE2" next   # quêtes AE2 disponibles
node bridge/pi.mjs recipes plan ae2:controller 4
node bridge/pi.mjs blocks interesting
node bridge/pi.mjs blocks grid 0,64,0 16,70,16
```
