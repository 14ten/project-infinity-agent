package cc.onlymodels.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Builds the live context injected into the agent: player, surroundings, open GUI, quest book,
 * recipes, recent events and current task. This is the "always knows everything" payload.
 */
public final class ContextBuilder {
    private final Minecraft mc;
    private final Snapshot snapshot;
    private final WorldView world;
    private final Quests quests;
    private final RecipeBook recipes;
    private final KnowledgeBase knowledge;
    private final UiInspector ui;
    private final Tasks tasks;
    private final EventLog events;

    public ContextBuilder(Minecraft mc, Snapshot snapshot, WorldView world, Quests quests, RecipeBook recipes,
                          KnowledgeBase knowledge, UiInspector ui, Tasks tasks, EventLog events) {
        this.mc = mc;
        this.snapshot = snapshot;
        this.world = world;
        this.quests = quests;
        this.recipes = recipes;
        this.knowledge = knowledge;
        this.ui = ui;
        this.tasks = tasks;
        this.events = events;
    }

    public JsonObject build(int budget) {
        JsonObject player = snapshot.player();
        JsonObject level = snapshot.world();
        JsonObject screen = snapshot.screen(ui, knowledge);
        JsonObject questSummary = quests.summary(6);
        JsonObject task = tasks.snapshot();
        JsonObject counts = player.has("in_world") && player.get("in_world").getAsBoolean()
                && mc.player != null ? snapshot.counts(mc.player) : new JsonObject();

        StringBuilder md = new StringBuilder(4096);
        md.append("# Project Infinity — contexte live\n");
        md.append("Tu pilotes le joueur. Toutes les actions passent par le client vanilla : pas d'OP, pas de commande, ")
                .append("juste des touches, des clics et des clics de slots. Tu ne vois que les chunks chargés, comme le joueur.\n");

        if (!player.has("in_world") || !player.get("in_world").getAsBoolean()) {
            md.append("\n## État\n- Pas encore dans un monde (menu principal ou chargement).\n");
            JsonObject out = new JsonObject();
            out.addProperty("markdown", md.toString());
            out.add("player", player);
            out.add("world", level);
            out.add("screen", screen);
            out.add("quests", questSummary);
            out.add("task", task);
            out.add("inventory_counts", counts);
            out.add("nearby", new JsonArray());
            out.addProperty("last_event", events.lastSeq());
            return out;
        }

        md.append("\n## Joueur\n");
        md.append("- ").append(player.get("name").getAsString()).append(" · ")
                .append(player.get("dimension").getAsString()).append(" · ")
                .append(fmt(player, "pos")).append(" · vie ").append(player.get("health").getAsString())
                .append("/").append(player.get("max_health").getAsString())
                .append(" · faim ").append(player.get("food").getAsString())
                .append(" · xp ").append(player.get("xp_level").getAsString())
                .append(" · mode ").append(player.get("game_mode").getAsString()).append('\n');
        JsonObject main = player.getAsJsonObject("main_hand");
        md.append("- main : ").append(item(main)).append(" · off : ").append(item(player.getAsJsonObject("off_hand")))
                .append(" · slot ").append(player.get("selected_slot").getAsString()).append('\n');
        if (player.getAsJsonArray("effects").size() > 0) {
            md.append("- effets : ").append(player.getAsJsonObject("effects").toString()).append('\n');
        }

        md.append("\n## Autour de moi\n");
        md.append("- biome ").append(level.get("biome").getAsString())
                .append(" · jour ").append(level.get("day_time").getAsLong())
                .append(level.get("raining").getAsBoolean() ? " · pluie" : "")
                .append(level.get("thundering").getAsBoolean() ? " · orage" : "")
                .append(" · rayon ").append(AgentConfig.RADIUS.get()).append(" blocs\n");
        JsonObject hit = world.raycast();
        if (!"none".equals(hit.get("hit").getAsString())) {
            md.append("- regard : ").append(hit).append('\n');
        }
        JsonArray interesting = world.interesting();
        if (interesting.size() > 0) {
            md.append("- blocs interactifs proches :\n");
            for (int i = 0; i < Math.min(8, interesting.size()); i++) {
                JsonObject it = interesting.get(i).getAsJsonObject();
                md.append("  - ").append(it.get("block").getAsString()).append(" @ ")
                        .append(it.getAsJsonObject("pos").get("x").getAsString()).append(' ')
                        .append(it.getAsJsonObject("pos").get("y").getAsString()).append(' ')
                        .append(it.getAsJsonObject("pos").get("z").getAsString())
                        .append(" (").append(it.get("distance").getAsString()).append("m, ")
                        .append(it.get("kind").getAsString()).append(")\n");
            }
            if (world.interestingTotal() > 8) {
                md.append("  - … ").append(world.interestingTotal()).append(" au total (/v1/blocks?mode=interesting)\n");
            }
        }
        JsonObject countsW = world.counts();
        if (countsW.size() > 0) {
            List<String> top = new ArrayList<>();
            countsW.entrySet().stream().limit(10).forEach(e -> top.add(e.getKey() + " x" + e.getValue().getAsInt()));
            md.append("- blocs comptés : ").append(String.join(", ", top)).append('\n');
        }

        md.append("\n## Inventaire\n");
        md.append("- hotbar : ");
        JsonArray hotbar = snapshot.inventory().getAsJsonArray("hotbar");
        List<String> bar = new ArrayList<>();
        for (var slot : hotbar) {
            JsonObject stack = slot.getAsJsonObject().getAsJsonObject("item");
            if (!"minecraft:air".equals(stack.get("id").getAsString())) {
                bar.add("[" + slot.getAsJsonObject().get("slot").getAsInt() + "] " + item(stack));
            }
        }
        md.append(bar.isEmpty() ? "vide" : String.join(" · ", bar)).append('\n');
        List<Map.Entry<String, com.google.gson.JsonElement>> inv = new ArrayList<>(counts.entrySet());
        inv.sort(Comparator.comparingInt((Map.Entry<String, com.google.gson.JsonElement> e) -> e.getValue().getAsInt()).reversed());
        md.append("- total : ").append(inv.size()).append(" types");
        if (!inv.isEmpty()) {
            md.append(" · ");
            List<String> sample = new ArrayList<>();
            for (int i = 0; i < Math.min(12, inv.size()); i++) {
                sample.add(inv.get(i).getKey() + " x" + inv.get(i).getValue().getAsInt());
            }
            md.append(String.join(", ", sample));
        }
        md.append('\n');

        if (screen.get("open").getAsBoolean()) {
            md.append("\n## Interface ouverte\n");
            md.append("- ").append(screen.get("title").getAsString()).append(" (").append(screen.get("class").getAsString()).append(")\n");
            if (screen.has("menu_type")) {
                md.append("- menu ").append(screen.get("menu_type").getAsString())
                        .append(" · ").append(screen.get("slot_count").getAsInt()).append(" slots");
                JsonObject carried = screen.getAsJsonObject("carried");
                if (!"minecraft:air".equals(carried.get("id").getAsString())) {
                    md.append(" · curseur ").append(item(carried));
                }
                md.append('\n');
            }
            JsonArray widgets = screen.getAsJsonArray("widgets");
            if (widgets.size() > 0) {
                List<String> labels = new ArrayList<>();
                for (var w : widgets) {
                    JsonObject widget = w.getAsJsonObject();
                    if ("button".equals(widget.get("type").getAsString()) && !widget.get("text").getAsString().isBlank()) {
                        labels.add("[" + widget.get("index").getAsInt() + "] " + widget.get("text").getAsString());
                    }
                    if (labels.size() >= 8) {
                        break;
                    }
                }
                if (!labels.isEmpty()) {
                    md.append("- boutons : ").append(String.join(" · ", labels)).append('\n');
                }
            }
            if (screen.has("hints")) {
                JsonArray hints = screen.getAsJsonObject("hints").getAsJsonArray("matches");
                for (var h : hints) {
                    JsonObject hint = h.getAsJsonObject();
                    if (hint.has("hint")) {
                        md.append("- ").append(hint.get("hint").getAsString()).append('\n');
                    }
                }
            }
        }

        if (questSummary.get("quests").getAsInt() > 0) {
            md.append("\n## Quêtes (").append(questSummary.get("chapters").getAsInt()).append(" chapitres, ")
                    .append(questSummary.get("quests").getAsInt()).append(" quêtes, ")
                    .append(questSummary.get("done").getAsInt()).append(" faites");
            md.append(", suivi ").append(questSummary.get("live").getAsString()).append(")\n");
            JsonArray next = questSummary.getAsJsonArray("next");
            if (next.size() > 0) {
                md.append("- à faire ensuite :\n");
                for (var n : next) {
                    JsonObject quest = n.getAsJsonObject();
                    md.append("  - [").append(quest.get("chapter").getAsString()).append("] ")
                            .append(quest.get("title").getAsString()).append(" (").append(quest.get("id").getAsString()).append(")\n");
                }
            }
            JsonArray started = questSummary.getAsJsonArray("in_progress");
            if (started.size() > 0) {
                md.append("- en cours : ");
                List<String> names = new ArrayList<>();
                for (var s : started) {
                    names.add(s.getAsJsonObject().get("title").getAsString());
                }
                md.append(String.join(" · ", names)).append('\n');
            }
        }

        md.append("\n## Recettes\n");
        if (mc.player != null) {
            ItemStack held = mc.player.getMainHandItem();
            if (!held.isEmpty()) {
                String id = JsonUtil.itemId(held);
                md.append("- en main (").append(id).append(") : ")
                        .append(recipes.producedBy(id).size()).append(" recettes, ")
                        .append(recipes.uses(id).size()).append(" usages\n");
                JsonArray produced = recipes.producedBy(id);
                List<String> recipesList = new ArrayList<>();
                for (int i = 0; i < Math.min(3, produced.size()); i++) {
                    recipesList.add(produced.get(i).getAsJsonObject().get("id").getAsString());
                }
                if (!recipesList.isEmpty()) {
                    md.append("  - recettes : ").append(String.join(" · ", recipesList)).append('\n');
                }
            }
            int craftable = recipes.craftable(999).size();
            md.append("- fabricable maintenant : ").append(craftable).append(" recettes (").append(recipes.size())
                    .append(" indexées)\n");
            JsonArray now = recipes.craftable(6);
            if (now.size() > 0) {
                List<String> ids = new ArrayList<>();
                for (var entry : now) {
                    JsonObject e = entry.getAsJsonObject();
                    ids.add(e.get("output").getAsString() + " x" + e.get("crafts").getAsInt());
                }
                md.append("  - ex. : ").append(String.join(", ", ids)).append('\n');
            }
        }

        try {
            JsonArray recent = events.since(Math.max(0, events.lastSeq() - 10), 10);
            if (recent.size() > 0) {
                md.append("\n## Derniers événements\n");
                for (var e : recent) {
                    JsonObject ev = e.getAsJsonObject();
                    md.append("- #").append(ev.get("seq").getAsLong()).append(' ')
                            .append(ev.get("type").getAsString());
                    if (ev.has("kind")) {
                        md.append(' ').append(ev.get("kind").getAsString());
                        if ("broken".equals(ev.get("kind").getAsString()) && ev.has("old")) {
                            md.append(' ').append(ev.get("old").getAsString());
                        } else if (ev.has("new")) {
                            md.append(' ').append(ev.has("old") ? ev.get("old").getAsString() + " -> " : "")
                                    .append(ev.get("new").getAsString());
                        }
                        if (ev.has("pos")) {
                            md.append(' ').append(ev.get("pos").getAsJsonObject().get("x").getAsInt()).append(' ')
                                    .append(ev.get("pos").getAsJsonObject().get("y").getAsInt()).append(' ')
                                    .append(ev.get("pos").getAsJsonObject().get("z").getAsInt());
                        }
                    } else if (ev.has("message")) {
                        md.append(": ").append(JsonUtil.truncate(ev.get("message").getAsString(), 120));
                    } else if (ev.has("type")) {
                        md.append(' ').append(JsonUtil.truncate(ev.toString(), 120));
                    }
                    md.append('\n');
                }
            }
        } catch (Throwable ignored) {
        }

        if (!task.get("active").getAsString().isBlank()) {
            md.append("\n## Tâche en cours\n- ").append(task.getAsJsonObject("current").toString()).append('\n');
        }

        JsonObject pack = knowledge.pack();
        if (pack.has("progression")) {
            md.append("\n## Progression du pack\n");
            for (var line : pack.getAsJsonArray("progression")) {
                md.append("- ").append(line.getAsString()).append('\n');
            }
        }

        String text = md.toString();
        if (budget > 0 && text.length() > budget) {
            text = text.substring(0, budget) + "\n… (contexte tronqué, appelle /v1/state, /v1/inventory, /v1/quests)";
        }

        JsonObject out = new JsonObject();
        out.addProperty("markdown", text);
        out.add("player", player);
        out.add("world", level);
        out.add("screen", screen);
        out.add("quests", questSummary);
        out.add("task", task);
        out.add("inventory_counts", counts);
        out.add("nearby", world.interesting());
        out.addProperty("last_event", events.lastSeq());
        return out;
    }

    private static String fmt(JsonObject o, String key) {
        if (!o.has(key)) {
            return "?";
        }
        JsonObject v = o.getAsJsonObject(key);
        return v.get("x").getAsString() + " " + v.get("y").getAsString() + " " + v.get("z").getAsString();
    }

    private static String item(JsonObject stack) {
        if (stack == null || !stack.has("id")) {
            return "vide";
        }
        String id = stack.get("id").getAsString();
        if ("minecraft:air".equals(id)) {
            return "vide";
        }
        StringBuilder sb = new StringBuilder(id);
        if (stack.has("count") && stack.get("count").getAsInt() > 1) {
            sb.append(" x").append(stack.get("count").getAsInt());
        }
        if (stack.has("damage")) {
            sb.append(" (").append(stack.get("damage").getAsInt()).append('/')
                    .append(stack.get("max_damage").getAsInt()).append(')');
        }
        return sb.toString();
    }
}
