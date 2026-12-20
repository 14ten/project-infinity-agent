package cc.onlymodels.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/** Embedded HTTP bridge on the player's machine. JSON only, localhost by default. */
public final class HttpBridge {
    private static final Logger LOG = com.mojang.logging.LogUtils.getLogger();

    private final AgentRuntime rt;
    private HttpServer server;
    private ExecutorService executor;
    private volatile boolean running;
    private volatile String lastError = "";
    private int boundPort;
    private String boundBind;

    public HttpBridge(AgentRuntime rt) {
        this.rt = rt;
    }

    public synchronized JsonObject start() {
        if (running) {
            return status();
        }
        String bind = AgentConfig.bind();
        int port = AgentConfig.PORT.get();
        try {
            server = HttpServer.create(new InetSocketAddress(bind, port), 0);
            executor = Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "piagent-http");
                t.setDaemon(true);
                return t;
            });
            server.setExecutor(executor);
            server.createContext("/", this::handle);
            server.start();
            running = true;
            boundPort = port;
            boundBind = bind;
            lastError = "";
            LOG.info("PI Agent bridge listening on http://{}:{}", bind, port);
            rt.events.add("bridge_started", JsonUtil.obj("url", url()));
        } catch (Throwable t) {
            lastError = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            LOG.warn("PI Agent bridge could not start on {}:{} ({})", bind, port, lastError);
            stop();
        }
        return status();
    }

    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
        }
        if (executor != null) {
            executor.shutdownNow();
        }
        server = null;
        executor = null;
        running = false;
    }

    public boolean running() {
        return running;
    }

    public String url() {
        return "http://" + (boundBind == null ? AgentConfig.bind() : boundBind) + ":" + (boundPort == 0 ? AgentConfig.PORT.get() : boundPort);
    }

    public JsonObject status() {
        JsonObject o = new JsonObject();
        o.addProperty("running", running);
        o.addProperty("url", url());
        o.addProperty("bind", boundBind);
        o.addProperty("port", boundPort);
        o.addProperty("token", !AgentConfig.token().isEmpty());
        if (!lastError.isEmpty()) {
            o.addProperty("last_error", lastError);
        }
        return o;
    }

    // ---------------------------------------------------------------- routing

    private void handle(HttpExchange exchange) throws IOException {
        try {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                cors(exchange);
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
                return;
            }
            if (!authorized(exchange)) {
                send(exchange, 401, JsonUtil.error("invalid or missing token (X-Agent-Token or ?token=)"));
                return;
            }
            String path = exchange.getRequestURI().getPath();
            if (path.length() > 1 && path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
            String method = exchange.getRequestMethod().toUpperCase();
            if ("GET".equals(method)) {
                handleGet(exchange, path, query);
            } else if ("POST".equals(method)) {
                handlePost(exchange, path, query);
            } else {
                send(exchange, 405, JsonUtil.error("method not allowed"));
            }
        } catch (BridgeException e) {
            send(exchange, 400, JsonUtil.error(e.getMessage()));
        } catch (Throwable t) {
            LOG.warn("PI Agent request failed", t);
            send(exchange, 500, JsonUtil.error(t.getClass().getSimpleName() + ": " + t.getMessage()));
        }
    }

    private void handleGet(HttpExchange ex, String path, Map<String, String> q) {
        JsonElement result;
        switch (path) {
            case "/", "/health", "/v1/ping" -> result = ping();
            case "/v1/state" -> result = state();
            case "/v1/context" -> result = context(intParam(q, "budget", 8000, 500, 40000));
            case "/v1/inventory" -> result = inventory();
            case "/v1/entities" -> result = entities(doubleParam(q, "radius", 32), flag(q, "hostile"),
                    q.get("type"), intParam(q, "limit", 100, 1, 500));
            case "/v1/blocks" -> result = blocks(q);
            case "/v1/changes" -> result = changes(longParam(q, "since", 0), intParam(q, "limit", 100, 1, 500));
            case "/v1/events" -> result = events(longParam(q, "since", 0), intParam(q, "limit", 100, 1, 500));
            case "/v1/screen" -> result = call(() -> rt.snapshot.screen(rt.ui, rt.knowledge));
            case "/v1/recipes" -> result = recipes(q);
            case "/v1/recipes/craftable" -> result = call(() -> rt.recipes.craftable(intParam(q, "limit", 50, 1, 500)));
            case "/v1/recipes/uses" -> result = call(() -> rt.recipes.uses(required(q, "item")));
            case "/v1/recipes/plan" -> result = plan(q);
            case "/v1/recipes/categories" -> result = call(rt.recipes::categories);
            case "/v1/items" -> result = call(() -> rt.recipes.items(q.get("q"), intParam(q, "limit", 50, 1, 500)));
            case "/v1/mods" -> result = call(rt.snapshot::mods);
            case "/v1/knowledge" -> result = knowledge(q);
            case "/v1/knowledge/recipes" -> {
                JsonObject o = new JsonObject();
                o.addProperty("count", rt.knowledge.summary().get("pack_recipes").getAsInt());
                o.add("recipes", rt.knowledge.packRecipes(q.get("q"), intParam(q, "limit", 50, 1, 500)));
                result = o;
            }
            case "/v1/quests" -> result = quests(q);
            case "/v1/tasks" -> result = call(rt.tasks::snapshot);
            case "/v1/task" -> result = task(q);
            case "/v1/stream" -> {
                stream(ex, longParam(q, "since", 0));
                return;
            }
            default -> {
                if (path.startsWith("/v1/recipes/")) {
                    String id = decode(path.substring("/v1/recipes/".length()));
                    JsonObject recipe = call(() -> rt.recipes.get(id));
                    if (recipe == null) {
                        send(ex, 404, JsonUtil.error("recipe '" + id + "' not found"));
                        return;
                    }
                    result = recipe;
                } else if (path.startsWith("/v1/quests/")) {
                    String id = decode(path.substring("/v1/quests/".length()));
                    JsonObject quest = call(() -> rt.quests.one(id));
                    if (quest == null) {
                        send(ex, 404, JsonUtil.error("quest '" + id + "' not found"));
                        return;
                    }
                    result = quest;
                } else if (path.startsWith("/v1/block/")) {
                    String[] parts = path.substring("/v1/block/".length()).split("/");
                    if (parts.length != 3) {
                        send(ex, 400, JsonUtil.error("use /v1/block/x/y/z"));
                        return;
                    }
                    result = call(() -> rt.snapshot.blockAt(new net.minecraft.core.BlockPos(
                            Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]))));
                } else {
                    send(ex, 404, JsonUtil.error("unknown endpoint " + path));
                    return;
                }
            }
        }
        send(ex, 200, result);
    }

    private void handlePost(HttpExchange ex, String path, Map<String, String> q) throws IOException {
        JsonObject body = body(ex);
        JsonElement result;
        switch (path) {
            case "/v1/action" -> result = action(body, q);
            case "/v1/actions" -> result = actions(body, q);
            case "/v1/chat" -> result = chat(body);
            case "/v1/click" -> result = click(body);
            case "/v1/ui" -> result = ui(body);
            case "/v1/screenshot" -> result = screenshot(body);
            case "/v1/task/cancel" -> result = cancel(body);
            default -> {
                send(ex, 404, JsonUtil.error("unknown endpoint " + path));
                return;
            }
        }
        send(ex, 200, result);
    }

    // ---------------------------------------------------------------- handlers

    private JsonObject ping() {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        o.addProperty("mod", PiAgent.MODID);
        o.addProperty("version", PiAgent.version());
        o.addProperty("mc", "1.20.1");
        o.addProperty("in_world", rt.mc.player != null);
        o.addProperty("time", System.currentTimeMillis());
        o.add("bridge", status());
        o.add("relay", rt.relay.status());
        return o;
    }

    private JsonObject state() {
        return call(rt::state);
    }

    private JsonObject context(int budget) {
        return call(() -> rt.context.build(budget));
    }

    private JsonObject inventory() {
        return call(() -> {
            JsonObject o = rt.snapshot.inventory();
            JsonObject screen = rt.ui.snapshot();
            if (screen.get("open").getAsBoolean()) {
                o.add("container", screen);
            }
            return o;
        });
    }

    private JsonObject entities(double radius, boolean hostile, String type, int limit) {
        return call(() -> {
            JsonObject o = new JsonObject();
            o.add("entities", rt.snapshot.entities(radius, hostile, type, limit));
            o.addProperty("radius", radius);
            return o;
        });
    }

    private JsonObject blocks(Map<String, String> q) {
        String mode = q.getOrDefault("mode", "interesting");
        String block = q.get("block");
        int limit = intParam(q, "limit", 100, 1, 500);
        return call(() -> {
            JsonObject o = new JsonObject();
            o.addProperty("mode", mode);
            switch (mode) {
                case "counts" -> o.add("counts", rt.world.counts());
                case "find" -> {
                    if (block == null) {
                        throw new BridgeException("mode=find needs ?block=minecraft:chest");
                    }
                    o.addProperty("block", block);
                    o.add("found", rt.world.find(block, intParam(q, "radius", 48, 1, 128), limit));
                }
                case "grid" -> {
                    String[] from = required(q, "from").split(",");
                    String[] to = required(q, "to").split(",");
                    o.add("blocks", rt.world.grid(
                            new net.minecraft.core.BlockPos(Integer.parseInt(from[0]), Integer.parseInt(from[1]),
                                    Integer.parseInt(from[2])),
                            new net.minecraft.core.BlockPos(Integer.parseInt(to[0]), Integer.parseInt(to[1]),
                                    Integer.parseInt(to[2])), limit));
                }
                default -> {
                    o.add("interesting", rt.world.interesting());
                    o.addProperty("total", rt.world.interestingTotal());
                }
            }
            return o;
        });
    }

    private JsonObject changes(long since, int limit) {
        JsonArray all = events(since, limit * 3).getAsJsonArray("events");
        JsonArray out = new JsonArray();
        for (JsonElement e : all) {
            if (out.size() >= limit) {
                break;
            }
            if ("block".equals(e.getAsJsonObject().get("type").getAsString())) {
                out.add(e);
            }
        }
        JsonObject o = new JsonObject();
        o.addProperty("count", out.size());
        o.add("changes", out);
        return o;
    }

    private JsonObject events(long since, int limit) {
        JsonArray all = call(() -> rt.events.since(since, limit));
        JsonObject o = new JsonObject();
        o.addProperty("last", rt.events.lastSeq());
        o.addProperty("count", all.size());
        o.add("events", all);
        return o;
    }

    private JsonObject recipes(Map<String, String> q) {
        String query = q.getOrDefault("q", "");
        String type = q.get("type");
        String output = q.get("output");
        int limit = intParam(q, "limit", 20, 1, 500);
        return call(() -> {
            JsonObject o = new JsonObject();
            o.addProperty("query", query);
            o.addProperty("total_indexed", rt.recipes.size());
            o.add("recipes", rt.recipes.search(query, limit, type, output));
            return o;
        });
    }

    private JsonObject plan(Map<String, String> q) {
        String item = required(q, "item");
        int count = intParam(q, "count", 1, 1, 4096);
        int depth = intParam(q, "depth", 4, 1, 8);
        return call(() -> {
            JsonObject o = new JsonObject();
            o.add("plan", rt.recipes.plan(item, count, depth));
            o.add("inventory", rt.snapshot.counts(rt.mc.player));
            return o;
        });
    }

    private JsonObject knowledge(Map<String, String> q) {
        String query = q.get("q");
        if (query != null && !query.isBlank()) {
            JsonObject o = new JsonObject();
            o.add("results", rt.knowledge.search(query, intParam(q, "limit", 20, 1, 100)));
            return o;
        }
        JsonObject o = new JsonObject();
        o.add("pack", rt.knowledge.pack());
        o.add("mods", rt.knowledge.mods());
        o.add("menus", rt.knowledge.menus());
        o.add("tips", rt.knowledge.tips());
        return o;
    }

    private JsonObject quests(Map<String, String> q) {
        int limit = intParam(q, "limit", 500, 1, 2000);
        if ("summary".equals(q.get("mode"))) {
            return call(() -> rt.quests.summary(intParam(q, "next", 10, 1, 50)));
        }
        return call(() -> rt.quests.all(q.get("q"), q.getOrDefault("status", "all"), limit));
    }

    private JsonObject task(Map<String, String> q) {
        long id = longParam(q, "id", -1);
        if (id < 0) {
            return call(rt.tasks::snapshot);
        }
        return call(() -> rt.tasks.status(id));
    }

    private JsonObject action(JsonObject body, Map<String, String> q) {
        long waitMs = longParam(q, "wait_ms", 15000);
        boolean wait = !"0".equals(q.getOrDefault("wait", "1"));
        JsonObject submitted = call(() -> rt.tasks.submit(body));
        long id = submitted.get("task").getAsLong();
        JsonObject out = submitted;
        out.addProperty("ok", true);
        if (wait) {
            JsonObject status = await(id, waitMs);
            out.add("status", status.get("status"));
            if (status.has("result")) {
                out.add("result", status.get("result"));
            }
            if (status.has("reason")) {
                out.add("reason", status.get("reason"));
                out.addProperty("ok", !"failed".equals(status.get("status").getAsString()));
            }
            out.add("state", call(rt.tasks::snapshot));
        }
        return out;
    }

    private JsonObject actions(JsonObject body, Map<String, String> q) {
        JsonArray list = body.has("actions") ? body.getAsJsonArray("actions") : new JsonArray();
        long waitMs = longParam(q, "wait_ms", 20000);
        boolean wait = !"0".equals(q.getOrDefault("wait", "1"));
        JsonArray submitted = new JsonArray();
        long last = -1;
        for (JsonElement element : list) {
            JsonObject s = call(() -> rt.tasks.submit(element.getAsJsonObject()));
            submitted.add(s);
            last = s.get("task").getAsLong();
        }
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        o.add("submitted", submitted);
        if (wait && last >= 0) {
            JsonObject status = await(last, waitMs);
            o.add("last_status", status);
        }
        return o;
    }

    private JsonObject chat(JsonObject body) {
        JsonObject action = new JsonObject();
        action.addProperty("type", "chat");
        action.addProperty("message", body.get("message").getAsString());
        return action(action, Map.of());
    }

    private JsonObject click(JsonObject body) {
        JsonObject action = new JsonObject();
        action.addProperty("type", "click_slot");
        action.addProperty("slot", body.get("slot").getAsInt());
        action.addProperty("button", body.has("button") ? body.get("button").getAsInt() : 0);
        action.addProperty("mode", body.has("mode") ? body.get("mode").getAsString() : "left");
        return action(action, Map.of());
    }

    private JsonObject ui(JsonObject body) {
        JsonObject action = new JsonObject();
        if (body.has("widget")) {
            action.addProperty("type", "ui_click");
            action.addProperty("widget", body.get("widget").getAsInt());
        } else if (body.has("text")) {
            action.addProperty("type", "ui_type");
            action.addProperty("text", body.get("text").getAsString());
        } else if (body.has("key")) {
            action.addProperty("type", "ui_key");
            action.addProperty("key", body.get("key").getAsInt());
            action.addProperty("scan", body.has("scan") ? body.get("scan").getAsInt() : 0);
            action.addProperty("mods", body.has("mods") ? body.get("mods").getAsInt() : 0);
        } else if (body.has("close") && body.get("close").getAsBoolean()) {
            action.addProperty("type", "close");
        } else {
            action.addProperty("type", "ui_click");
            action.addProperty("x", body.get("x").getAsDouble());
            action.addProperty("y", body.get("y").getAsDouble());
            action.addProperty("button", body.has("button") ? body.get("button").getAsInt() : 0);
        }
        return action(action, Map.of());
    }

    private JsonObject screenshot(JsonObject body) {
        JsonObject action = new JsonObject();
        action.addProperty("type", "screenshot");
        if (body.has("name")) {
            action.addProperty("name", body.get("name").getAsString());
        }
        return action(action, Map.of("wait_ms", "5000"));
    }

    private JsonObject cancel(JsonObject body) {
        long id = body.has("task") ? body.get("task").getAsLong() : -1;
        if (id < 0) {
            return call(() -> {
                rt.tasks.clear();
                return JsonUtil.ok();
            });
        }
        return call(() -> rt.tasks.cancel(id));
    }

    private JsonObject await(long id, long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(100, timeoutMs);
        JsonObject last = null;
        while (System.currentTimeMillis() < deadline) {
            last = call(() -> rt.tasks.status(id));
            String status = last.get("status").getAsString();
            if (!"running".equals(status) && !"queued".equals(status)) {
                return last;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (last == null) {
            last = call(() -> rt.tasks.status(id));
        }
        last.addProperty("timed_out", true);
        return last;
    }

    private <T> T call(Supplier<T> supplier) {
        return rt.gameThread.call(supplier, 8000);
    }

    // ---------------------------------------------------------------- helpers

    private boolean authorized(HttpExchange exchange) {
        String token = AgentConfig.token();
        if (token.isEmpty()) {
            return true;
        }
        Headers headers = exchange.getRequestHeaders();
        String given = headers.getFirst("X-Agent-Token");
        if (given == null) {
            Map<String, String> q = query(exchange.getRequestURI().getRawQuery());
            given = q.get("token");
        }
        return token.equals(given);
    }

    private void stream(HttpExchange exchange, long since) {
        try {
            Headers headers = exchange.getResponseHeaders();
            headers.add("Content-Type", "text/event-stream; charset=utf-8");
            headers.add("Cache-Control", "no-cache");
            headers.add("Connection", "keep-alive");
            headers.add("Access-Control-Allow-Origin", "*");
            exchange.sendResponseHeaders(200, 0);
            OutputStream out = exchange.getResponseBody();
            long cursor = since > 0 ? since : rt.events.lastSeq();
            out.write((": connected last=" + cursor + "\n\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            long heartbeat = System.currentTimeMillis();
            while (running) {
                final long from = cursor;
                JsonArray batch = call(() -> rt.events.since(from, 50));
                for (JsonElement element : batch) {
                    JsonObject event = element.getAsJsonObject();
                    cursor = event.get("seq").getAsLong();
                    out.write(("id: " + cursor + "\ndata: " + event + "\n\n").getBytes(StandardCharsets.UTF_8));
                }
                if (!batch.isEmpty()) {
                    out.flush();
                    heartbeat = System.currentTimeMillis();
                } else if (System.currentTimeMillis() - heartbeat > 10000) {
                    out.write((": ping " + System.currentTimeMillis() + "\n\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    heartbeat = System.currentTimeMillis();
                }
                Thread.sleep(250);
            }
        } catch (Throwable ignored) {
            // Client disconnected.
        } finally {
            exchange.close();
        }
    }

    private JsonObject body(HttpExchange exchange) throws IOException {
        String text = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (text.isBlank()) {
            return new JsonObject();
        }
        JsonElement element = JsonParser.parseString(text);
        if (!element.isJsonObject()) {
            throw new BridgeException("JSON object expected in the request body");
        }
        return element.getAsJsonObject();
    }

    private void send(HttpExchange exchange, int code, JsonElement body) {
        try {
            cors(exchange);
            byte[] bytes = JsonUtil.GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(code, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        } catch (Throwable ignored) {
        } finally {
            exchange.close();
        }
    }

    private void cors(HttpExchange exchange) {
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type, X-Agent-Token");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> map = new HashMap<>();
        if (raw == null || raw.isBlank()) {
            return map;
        }
        for (String part : raw.split("&")) {
            int eq = part.indexOf('=');
            String key = eq < 0 ? part : part.substring(0, eq);
            String value = eq < 0 ? "" : part.substring(eq + 1);
            map.put(decode(key), decode(value));
        }
        return map;
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String required(Map<String, String> q, String key) {
        String value = q.get(key);
        if (value == null || value.isBlank()) {
            throw new BridgeException("missing ?" + key + "=");
        }
        return value;
    }

    private static int intParam(Map<String, String> q, String key, int def, int min, int max) {
        String value = q.get(key);
        if (value == null) {
            return def;
        }
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(value)));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static long longParam(Map<String, String> q, String key, long def) {
        String value = q.get(key);
        if (value == null) {
            return def;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static double doubleParam(Map<String, String> q, String key, double def) {
        String value = q.get(key);
        if (value == null) {
            return def;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static boolean flag(Map<String, String> q, String key) {
        String value = q.get(key);
        return value != null && (value.isEmpty() || "1".equals(value) || "true".equalsIgnoreCase(value));
    }
}
