package cc.onlymodels.piagent;

import net.minecraftforge.common.ForgeConfigSpec;

/**
 * Client-side configuration. Everything lives in {@code config/piagent-client.toml}.
 *
 * <p>Nothing here needs a server restart: the HTTP bridge and the relay can be toggled at runtime
 * with the {@code /pi} client command.</p>
 */
public final class AgentConfig {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.BooleanValue ENABLED;
    public static final ForgeConfigSpec.IntValue PORT;
    public static final ForgeConfigSpec.ConfigValue<String> BIND;
    public static final ForgeConfigSpec.ConfigValue<String> TOKEN;

    public static final ForgeConfigSpec.IntValue RADIUS;
    public static final ForgeConfigSpec.IntValue SECTIONS_PER_TICK;
    public static final ForgeConfigSpec.IntValue MAX_EVENTS;
    public static final ForgeConfigSpec.BooleanValue HUD;
    public static final ForgeConfigSpec.BooleanValue CHAT_NOTIFY;
    public static final ForgeConfigSpec.BooleanValue AUTO_RESPAWN;
    public static final ForgeConfigSpec.BooleanValue BLOCK_FILTER_STRICT;

    public static final ForgeConfigSpec.BooleanValue RELAY_ENABLED;
    public static final ForgeConfigSpec.ConfigValue<String> RELAY_URL;
    public static final ForgeConfigSpec.ConfigValue<String> RELAY_TOKEN;
    public static final ForgeConfigSpec.IntValue RELAY_INTERVAL_MS;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();

        b.push("http");
        ENABLED = b.comment("Start the local HTTP bridge when the game starts.")
                .define("enabled", true);
        PORT = b.comment("TCP port. 8765 by default, nothing else in the pack uses it.")
                .defineInRange("port", 8765, 1024, 65535);
        BIND = b.comment("Bind address. 127.0.0.1 keeps it local; 0.0.0.0 exposes it on the LAN,",
                        "in which case set a token.")
                .define("bind", "127.0.0.1");
        TOKEN = b.comment("Optional shared secret. When set, every request must send header",
                        "X-Agent-Token or ?token=...")
                .define("token", "");
        b.pop();

        b.push("world");
        RADIUS = b.comment("Block tracking radius in blocks (chunks within radius/16).")
                .defineInRange("radius", 48, 16, 128);
        SECTIONS_PER_TICK = b.comment("16^3 sections scanned per client tick. Higher = faster",
                        "change detection, slightly more CPU.")
                .defineInRange("sections_per_tick", 12, 1, 128);
        MAX_EVENTS = b.comment("How many events (blocks, chat, tasks...) are kept in memory.")
                .defineInRange("max_events", 3000, 100, 50000);
        BLOCK_FILTER_STRICT = b.comment("Only report block entities and known machines in",
                        "'interesting' lists (less noise, recommended).")
                .define("strict_interesting_filter", true);
        b.pop();

        b.push("ui");
        HUD = b.comment("Show a small status line when the agent is connected/acting.")
                .define("hud", true);
        CHAT_NOTIFY = b.comment("Print a chat line when a task finishes.")
                .define("chat_notify", false);
        AUTO_RESPAWN = b.comment("Automatically respawn when the death screen blocks a task.")
                .define("auto_respawn", true);
        b.pop();

        b.push("relay");
        RELAY_ENABLED = b.comment("Connect out to a relay so a remote agent can reach the game",
                        "without port forwarding. Works behind NAT.")
                .define("enabled", false);
        RELAY_URL = b.comment("Relay base URL, e.g. https://piagent.example.com")
                .define("url", "");
        RELAY_TOKEN = b.comment("Relay session token (also used by the agent).")
                .define("token", "");
        RELAY_INTERVAL_MS = b.comment("Push interval when no command is pending.")
                .defineInRange("interval_ms", 1500, 250, 30000);
        b.pop();

        SPEC = b.build();
    }

    private AgentConfig() {
    }

    /** Bind address for the embedded server. */
    public static String bind() {
        String value = BIND.get().trim();
        return value.isEmpty() ? "127.0.0.1" : value;
    }

    public static String token() {
        return TOKEN.get().trim();
    }

    public static boolean relayReady() {
        return RELAY_ENABLED.get() && !RELAY_URL.get().trim().isEmpty() && !RELAY_TOKEN.get().trim().isEmpty();
    }

    public static String relayUrl() {
        String url = RELAY_URL.get().trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    public static String relayToken() {
        return RELAY_TOKEN.get().trim();
    }
}
