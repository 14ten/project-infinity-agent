package cc.onlymodels.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Outbound relay: the game connects to a small relay server, so an agent on another machine can
 * reach it even when the player is behind NAT. No port forwarding, no server install.
 */
public final class RelayClient {
    private final AgentRuntime rt;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final Deque<JsonObject> results = new ArrayDeque<>();

    private volatile boolean running;
    private Thread thread;
    private volatile String lastError = "";
    private volatile long lastPush;
    private volatile long pushes;
    private volatile long commands;
    private long eventCursor;
    private int failures;

    public RelayClient(AgentRuntime rt) {
        this.rt = rt;
    }

    public synchronized void start() {
        stop();
        if (!AgentConfig.relayReady()) {
            return;
        }
        running = true;
        thread = new Thread(this::loop, "piagent-relay");
        thread.setDaemon(true);
        thread.start();
    }

    public synchronized void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
    }

    public JsonObject status() {
        JsonObject o = new JsonObject();
        o.addProperty("enabled", AgentConfig.relayReady());
        o.addProperty("running", running);
        o.addProperty("url", AgentConfig.relayReady() ? AgentConfig.relayUrl() : "");
        o.addProperty("connected", running && lastPush > 0 && System.currentTimeMillis() - lastPush < 15000);
        o.addProperty("last_push", lastPush);
        o.addProperty("pushes", pushes);
        o.addProperty("commands", commands);
        if (!lastError.isEmpty()) {
            o.addProperty("last_error", lastError);
        }
        return o;
    }

    private void loop() {
        while (running) {
            try {
                cycle();
                failures = 0;
                Thread.sleep(Math.max(200, AgentConfig.RELAY_INTERVAL_MS.get()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable t) {
                failures++;
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                if (failures == 1) {
                    rt.events.simple("relay_error", lastError);
                }
                try {
                    Thread.sleep(Math.min(30000, 1500L * failures));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private void cycle() throws Exception {
        JsonObject payload = rt.gameThread.call(this::payload, 6000);
        HttpRequest request = HttpRequest.newBuilder(URI.create(AgentConfig.relayUrl() + "/push"))
                .header("Content-Type", "application/json")
                .header("X-Agent-Token", AgentConfig.relayToken())
                .timeout(Duration.ofSeconds(45))
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtil.GSON.toJson(payload)))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("relay HTTP " + response.statusCode() + " " + response.body());
        }
        lastPush = System.currentTimeMillis();
        pushes++;
        lastError = "";
        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        JsonArray commands = json.has("commands") ? json.getAsJsonArray("commands") : new JsonArray();
        for (JsonElement element : commands) {
            JsonObject command = element.getAsJsonObject();
            execute(command);
        }
    }

    private JsonObject payload() {
        JsonObject context = rt.context.build(6000);
        JsonArray events = rt.events.since(eventCursor, 100);
        if (!events.isEmpty()) {
            eventCursor = events.get(events.size() - 1).getAsJsonObject().get("seq").getAsLong();
        }
        JsonObject state = new JsonObject();
        state.add("player", context.get("player"));
        state.add("world", context.get("world"));
        state.add("screen", context.get("screen"));
        state.add("quests", context.get("quests"));
        state.add("task", context.get("task"));
        state.add("nearby", context.get("nearby"));
        state.add("counts", context.get("inventory_counts"));
        state.addProperty("context", context.get("markdown").getAsString());
        state.addProperty("last_event", context.get("last_event").getAsLong());

        JsonArray resultsJson = new JsonArray();
        synchronized (results) {
            while (!results.isEmpty()) {
                resultsJson.add(results.pollFirst());
            }
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("protocol", 1);
        payload.addProperty("mod", PiAgent.MODID);
        payload.addProperty("version", PiAgent.version());
        payload.addProperty("mc", "1.20.1");
        payload.addProperty("player", rt.mc.player == null ? "" : rt.mc.player.getGameProfile().getName());
        payload.add("state", state);
        payload.add("events", events);
        payload.add("results", resultsJson);
        return payload;
    }

    private void execute(JsonObject command) {
        JsonObject result = new JsonObject();
        String id = command.has("id") ? command.get("id").getAsString() : "";
        result.addProperty("id", id);
        try {
            JsonObject action = command.getAsJsonObject("action");
            JsonObject submitted = rt.gameThread.call(() -> rt.tasks.submit(action), 5000);
            long taskId = submitted.get("task").getAsLong();
            result.addProperty("task", taskId);
            JsonObject status = await(taskId, 8000);
            result.addProperty("status", status.get("status").getAsString());
            if (status.has("result")) {
                result.add("result", status.get("result"));
            }
            if (status.has("reason")) {
                result.addProperty("reason", status.get("reason").getAsString());
            }
            commands++;
        } catch (Throwable t) {
            result.addProperty("status", "failed");
            result.addProperty("reason", t.getMessage());
        }
        synchronized (results) {
            results.add(result);
            while (results.size() > 50) {
                results.pollFirst();
            }
        }
    }

    private JsonObject await(long id, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        JsonObject last = new JsonObject();
        while (System.currentTimeMillis() < deadline) {
            last = rt.gameThread.call(() -> rt.tasks.status(id), 3000);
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
        return last;
    }
}
