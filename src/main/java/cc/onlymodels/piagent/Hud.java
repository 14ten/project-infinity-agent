package cc.onlymodels.piagent;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/** Tiny status line so the player sees when the agent is connected or acting. */
public final class Hud {
    private final AgentRuntime rt;
    private long lastRender;

    public Hud(AgentRuntime rt) {
        this.rt = rt;
    }

    public void render(GuiGraphics graphics) {
        Minecraft mc = rt.mc;
        if (!AgentConfig.HUD.get() || mc.player == null || mc.screen != null || mc.options.hideGui) {
            return;
        }
        JsonObject task = rt.tasks.snapshot();
        boolean acting = !task.get("active").getAsString().isBlank();
        long now = System.currentTimeMillis();
        if (acting || now - lastRender < 4000) {
            lastRender = now;
            StringBuilder text = new StringBuilder("AGENT ");
            text.append(rt.http.running() ? "●" : "×");
            JsonObject relay = rt.relay.status();
            if (relay.get("enabled").getAsBoolean()) {
                text.append(" relay ").append(relay.get("connected").getAsBoolean() ? "●" : "○");
            }
            if (acting) {
                text.append(" · ").append(task.get("active").getAsString());
            }
            graphics.drawString(mc.font, text.toString(), 6, 6, 0xFF9FE0, true);
        }
    }
}
