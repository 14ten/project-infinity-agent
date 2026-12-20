package cc.onlymodels.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;

/** Wires every subsystem together. Lives only on the client. */
public final class AgentRuntime {
    public final Minecraft mc;
    public final GameThread gameThread = new GameThread();
    public final EventLog events = new EventLog();
    public final WorldView world;
    public final RecipeBook recipes;
    public final UiInspector ui;
    public final Actions actions;
    public final Tasks tasks;
    public final KnowledgeBase knowledge = new KnowledgeBase();
    public final Quests quests;
    public final Snapshot snapshot;
    public final ContextBuilder context;
    public final HttpBridge http;
    public final RelayClient relay;
    public final Hud hud;

    private boolean initialized;
    private Object dimension;
    private int joinedTicks;

    public AgentRuntime(Minecraft mc) {
        this.mc = mc;
        this.world = new WorldView(mc, events);
        this.recipes = new RecipeBook(mc);
        this.ui = new UiInspector(mc, events);
        this.actions = new Actions(mc, events);
        this.tasks = new Tasks(mc, actions, ui, recipes, world, events, this::query);
        this.quests = new Quests(mc, knowledge);
        this.snapshot = new Snapshot(mc);
        this.context = new ContextBuilder(mc, snapshot, world, quests, recipes, knowledge, ui, tasks, events);
        this.http = new HttpBridge(this);
        this.relay = new RelayClient(this);
        this.hud = new Hud(this);
    }

    public void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        knowledge.load();
        events.setMax(AgentConfig.MAX_EVENTS.get());
        http.start();
        relay.start();
        if (mc.player != null) {
            onJoin();
        }
    }

    public void tick() {
        gameThread.drain(150);
        tasks.tick();
        if (mc.player == null || mc.level == null) {
            return;
        }
        if (dimension == null) {
            dimension = mc.level.dimension();
        } else if (dimension != mc.level.dimension()) {
            dimension = mc.level.dimension();
            events.simple("dimension", mc.level.dimension().location().toString());
            world.reset();
            tasks.clear();
        }
        ui.tick();
        world.tick();
        quests.tick();
        joinedTicks++;
        if (!recipes.ready() && joinedTicks > 20 && joinedTicks % 100 == 0) {
            recipes.rebuild();
        }
    }

    public void onJoin() {
        events.clear();
        world.reset();
        quests.reset();
        tasks.clear();
        dimension = null;
        joinedTicks = 0;
        events.add("join", mc.player == null ? new JsonObject() : JsonUtil.obj("player",
                mc.player.getGameProfile().getName()));
        if (mc.level != null) {
            try {
                recipes.rebuild();
            } catch (Throwable t) {
                events.simple("recipe_error", t.getMessage());
            }
        }
    }

    public void onLeave() {
        events.simple("leave", "world left");
        tasks.clear();
        world.reset();
        quests.reset();
        dimension = null;
        joinedTicks = 0;
    }

    public void chat(String message) {
        events.add("chat", JsonUtil.obj("message", message));
    }

    public void death(String message) {
        events.add("death", JsonUtil.obj("message", message));
    }

    public void restartHttp() {
        http.stop();
        http.start();
    }

    public void restartRelay() {
        relay.start();
    }

    /** Read-only queries, also usable as an action ({@code {"type":"query","what":"inventory"}}) through the relay. */
    public JsonObject query(JsonObject a) {
        String what = a.has("what") ? a.get("what").getAsString() : "state";
        switch (what) {
            case "state" -> {
                return state();
            }
            case "context" -> {
                return context.build(a.has("budget") ? a.get("budget").getAsInt() : 8000);
            }
            case "inventory" -> {
                JsonObject inv = snapshot.inventory();
                JsonObject screen = ui.snapshot();
                if (screen.get("open").getAsBoolean()) {
                    inv.add("container", screen);
                }
                return inv;
            }
            case "screen" -> {
                return snapshot.screen(ui, knowledge);
            }
            case "tasks", "task" -> {
                if (a.has("id")) {
                    return tasks.status(a.get("id").getAsLong());
                }
                return tasks.snapshot();
            }
            case "events", "changes" -> {
                JsonObject o = new JsonObject();
                long since = a.has("since") ? a.get("since").getAsLong() : 0;
                int limit = a.has("limit") ? a.get("limit").getAsInt() : 100;
                JsonArray batch = events.since(since, limit);
                o.addProperty("last", events.lastSeq());
                o.addProperty("count", batch.size());
                o.add("events", batch);
                return o;
            }
            case "blocks" -> {
                String mode = a.has("mode") ? a.get("mode").getAsString() : "interesting";
                JsonObject o = new JsonObject();
                o.addProperty("mode", mode);
                if ("find".equals(mode)) {
                    o.add("found", world.find(a.get("block").getAsString(),
                            a.has("radius") ? a.get("radius").getAsInt() : 48,
                            a.has("limit") ? a.get("limit").getAsInt() : 100));
                } else if ("counts".equals(mode)) {
                    o.add("counts", world.counts());
                } else {
                    o.add("interesting", world.interesting());
                    o.addProperty("total", world.interestingTotal());
                }
                return o;
            }
            case "recipes" -> {
                JsonObject o = new JsonObject();
                o.add("recipes", recipes.search(a.has("q") ? a.get("q").getAsString() : "",
                        a.has("limit") ? a.get("limit").getAsInt() : 20,
                        a.has("type") ? a.get("type").getAsString() : null,
                        a.has("output") ? a.get("output").getAsString() : null));
                o.addProperty("total_indexed", recipes.size());
                return o;
            }
            case "recipe" -> {
                JsonObject recipe = recipes.get(a.get("id").getAsString());
                if (recipe == null) {
                    throw new BridgeException("recipe not found");
                }
                return recipe;
            }
            case "uses" -> {
                JsonObject o = new JsonObject();
                o.add("recipes", recipes.uses(a.get("item").getAsString()));
                return o;
            }
            case "plan" -> {
                JsonObject o = new JsonObject();
                o.add("plan", recipes.plan(a.get("item").getAsString(),
                        a.has("count") ? a.get("count").getAsInt() : 1,
                        a.has("depth") ? a.get("depth").getAsInt() : 4));
                return o;
            }
            case "items" -> {
                JsonObject o = new JsonObject();
                o.add("items", recipes.items(a.has("q") ? a.get("q").getAsString() : "",
                        a.has("limit") ? a.get("limit").getAsInt() : 50));
                return o;
            }
            case "mods" -> {
                return snapshot.mods();
            }
            case "knowledge" -> {
                JsonObject o = new JsonObject();
                if (a.has("q")) {
                    o.add("results", knowledge.search(a.get("q").getAsString(), 20));
                } else {
                    o.add("pack", knowledge.pack());
                    o.add("mods", knowledge.mods());
                    o.add("menus", knowledge.menus());
                    o.add("tips", knowledge.tips());
                }
                return o;
            }
            case "knowledge_recipes" -> {
                JsonObject o = new JsonObject();
                o.add("recipes", knowledge.packRecipes(a.has("q") ? a.get("q").getAsString() : "",
                        a.has("limit") ? a.get("limit").getAsInt() : 50));
                return o;
            }
            case "quests" -> {
                if ("summary".equals(a.has("mode") ? a.get("mode").getAsString() : "")) {
                    return quests.summary(a.has("next") ? a.get("next").getAsInt() : 10);
                }
                return quests.all(a.has("q") ? a.get("q").getAsString() : "",
                        a.has("status") ? a.get("status").getAsString() : "all",
                        a.has("limit") ? a.get("limit").getAsInt() : 500);
            }
            case "quest" -> {
                JsonObject quest = quests.one(a.get("id").getAsString());
                if (quest == null) {
                    throw new BridgeException("quest not found");
                }
                return quest;
            }
            case "entities" -> {
                JsonObject o = new JsonObject();
                o.add("entities", snapshot.entities(
                        a.has("radius") ? a.get("radius").getAsDouble() : 32,
                        a.has("hostile") && a.get("hostile").getAsBoolean(),
                        a.has("type") ? a.get("type").getAsString() : null,
                        a.has("limit") ? a.get("limit").getAsInt() : 100));
                return o;
            }
            case "raycast" -> {
                return world.raycast();
            }
            default -> throw new BridgeException("unknown query '" + what + "'");
        }
    }

    public JsonObject state() {
        JsonObject o = new JsonObject();
        o.add("player", snapshot.player());
        o.add("world", snapshot.world());
        o.add("screen", snapshot.screen(ui, knowledge));
        o.add("task", tasks.snapshot());
        o.add("raycast", world.raycast());
        JsonObject model = new JsonObject();
        model.addProperty("radius", AgentConfig.RADIUS.get());
        model.addProperty("sections", world.trackedSections());
        model.addProperty("changes", world.changes());
        model.addProperty("interesting_total", world.interestingTotal());
        o.add("world_model", model);
        o.add("counts", world.counts());
        o.add("keys", actions.keys());
        JsonObject bridge = new JsonObject();
        bridge.addProperty("http", http.running());
        bridge.addProperty("url", http.url());
        bridge.add("relay", relay.status());
        bridge.addProperty("recipes", recipes.size());
        bridge.addProperty("events", events.lastSeq());
        o.add("bridge", bridge);
        return o;
    }
}
