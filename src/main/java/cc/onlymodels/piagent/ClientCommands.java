package cc.onlymodels.piagent;

import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;

/** {@code /pi ...} client command. */
public final class ClientCommands {
    private static AgentRuntime rt() {
        return PiAgent.runtime;
    }

    public static void register(RegisterClientCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal("pi")
                .then(Commands.literal("status").executes(ctx -> {
                    feedback(status());
                    return 1;
                }))
                .then(Commands.literal("start").executes(ctx -> {
                    rt().http.start();
                    rt().relay.start();
                    feedback("bridge: " + rt().http.status());
                    return 1;
                }))
                .then(Commands.literal("stop").executes(ctx -> {
                    rt().http.stop();
                    rt().relay.stop();
                    feedback("bridge stopped");
                    return 1;
                }))
                .then(Commands.literal("restart").executes(ctx -> {
                    rt().restartHttp();
                    rt().restartRelay();
                    feedback("bridge: " + rt().http.status());
                    return 1;
                }))
                .then(Commands.literal("port")
                        .then(Commands.argument("port", IntegerArgumentType.integer(1024, 65535)).executes(ctx -> {
                            AgentConfig.PORT.set(IntegerArgumentType.getInteger(ctx, "port"));
                            rt().restartHttp();
                            feedback("port -> " + AgentConfig.PORT.get() + " · " + rt().http.status());
                            return 1;
                        })))
                .then(Commands.literal("token")
                        .then(Commands.argument("token", StringArgumentType.string()).executes(ctx -> {
                            AgentConfig.TOKEN.set(StringArgumentType.getString(ctx, "token"));
                            rt().restartHttp();
                            feedback("token set · " + rt().http.status());
                            return 1;
                        })))
                .then(Commands.literal("bind")
                        .then(Commands.argument("bind", StringArgumentType.string()).executes(ctx -> {
                            AgentConfig.BIND.set(StringArgumentType.getString(ctx, "bind"));
                            rt().restartHttp();
                            feedback("bind -> " + AgentConfig.bind() + " · " + rt().http.status());
                            return 1;
                        })))
                .then(Commands.literal("radius")
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 128)).executes(ctx -> {
                            AgentConfig.RADIUS.set(IntegerArgumentType.getInteger(ctx, "radius"));
                            feedback("radius -> " + AgentConfig.RADIUS.get());
                            return 1;
                        })))
                .then(Commands.literal("relay")
                        .then(Commands.argument("url", StringArgumentType.string())
                                .then(Commands.argument("token", StringArgumentType.string()).executes(ctx -> {
                                    AgentConfig.RELAY_URL.set(StringArgumentType.getString(ctx, "url"));
                                    AgentConfig.RELAY_TOKEN.set(StringArgumentType.getString(ctx, "token"));
                                    AgentConfig.RELAY_ENABLED.set(true);
                                    rt().restartRelay();
                                    feedback("relay -> " + AgentConfig.relayUrl());
                                    return 1;
                                }))))
                .then(Commands.literal("relayoff").executes(ctx -> {
                    AgentConfig.RELAY_ENABLED.set(false);
                    rt().relay.stop();
                    feedback("relay stopped");
                    return 1;
                }))
                .then(Commands.literal("dump").executes(ctx -> {
                    Minecraft mc = Minecraft.getInstance();
                    JsonObject context = rt().gameThread.call(() -> rt().context.build(8000), 5000);
                    mc.keyboardHandler.setClipboard(context.get("markdown").getAsString());
                    feedback("contexte copié dans le presse-papiers (" + context.get("markdown").getAsString().length() + " chars)");
                    return 1;
                }))
                .then(Commands.literal("ui").executes(ctx -> {
                    Minecraft mc = Minecraft.getInstance();
                    JsonObject screen = rt().gameThread.call(rt().ui::snapshot, 5000);
                    mc.keyboardHandler.setClipboard(JsonUtil.PRETTY.toJson(screen));
                    feedback("GUI copiée dans le presse-papiers");
                    return 1;
                }))
                .then(Commands.literal("cancel").executes(ctx -> {
                    rt().tasks.clear();
                    feedback("tâches annulées");
                    return 1;
                }))
                .then(Commands.literal("reload").executes(ctx -> {
                    rt().knowledge.load();
                    rt().gameThread.call(() -> {
                        rt().recipes.rebuild();
                        rt().quests.reset();
                        return null;
                    }, 10000);
                    feedback("recettes + quêtes + knowledge rechargées");
                    return 1;
                })));
    }

    private static String status() {
        JsonObject o = new JsonObject();
        o.addProperty("http", rt().http.running());
        o.addProperty("url", rt().http.url());
        o.addProperty("token", !AgentConfig.token().isEmpty());
        o.add("relay", rt().relay.status());
        o.addProperty("recipes", rt().recipes.size());
        o.addProperty("events", rt().events.lastSeq());
        return JsonUtil.GSON.toJson(o);
    }

    private static void feedback(String message) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal("[PI] " + message), false);
        }
    }
}
