package cc.onlymodels.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;

import java.util.ArrayDeque;
import java.util.Deque;

/** Bounded, thread-safe memory of everything interesting that happened to the client. */
public final class EventLog {
    private final Deque<JsonObject> events = new ArrayDeque<>();
    private long seq;
    private int max = 3000;

    public void setMax(int max) {
        this.max = Math.max(100, max);
        trim();
    }

    public synchronized JsonObject add(String type, JsonObject data) {
        JsonObject event = new JsonObject();
        event.addProperty("seq", ++seq);
        event.addProperty("time", System.currentTimeMillis());
        Minecraft mc = Minecraft.getInstance();
        event.addProperty("tick", mc.level == null ? 0 : mc.level.getGameTime());
        event.addProperty("type", type);
        if (data != null) {
            for (String key : data.keySet()) {
                event.add(key, data.get(key));
            }
        }
        events.addLast(event);
        trim();
        return event;
    }

    public synchronized JsonObject simple(String type, String message) {
        JsonObject data = new JsonObject();
        data.addProperty("message", message);
        return add(type, data);
    }

    public synchronized JsonArray since(long from, int limit) {
        JsonArray out = new JsonArray();
        for (JsonObject event : events) {
            if (event.get("seq").getAsLong() > from) {
                out.add(event);
                if (out.size() >= limit) {
                    break;
                }
            }
        }
        return out;
    }

    public synchronized long lastSeq() {
        return seq;
    }

    public synchronized void clear() {
        events.clear();
        seq = 0;
    }

    private void trim() {
        while (events.size() > max) {
            events.pollFirst();
        }
    }
}
