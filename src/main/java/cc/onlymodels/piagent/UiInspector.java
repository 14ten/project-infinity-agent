package cc.onlymodels.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Reads any GUI of any mod generically: slots, items, tooltips, buttons, text fields, positions.
 * That is how the agent can understand the interface of a machine it has never seen.
 */
public final class UiInspector {
    private final Minecraft mc;
    private final EventLog events;
    private Screen last;

    public UiInspector(Minecraft mc, EventLog events) {
        this.mc = mc;
        this.events = events;
    }

    public void tick() {
        Screen screen = mc.screen;
        if (screen != last) {
            if (screen == null) {
                if (last != null) {
                    events.simple("screen_closed", last.getClass().getSimpleName());
                }
            } else {
                JsonObject data = new JsonObject();
                data.addProperty("class", screen.getClass().getName());
                data.addProperty("title", screen.getTitle().getString());
                if (screen instanceof AbstractContainerScreen<?> acs) {
                    data.addProperty("menu", menuType(acs.getMenu()));
                }
                events.add("screen_open", data);
            }
            last = screen;
        }
    }

    public Screen screen() {
        return mc.screen;
    }

    public JsonObject snapshot() {
        JsonObject o = new JsonObject();
        Screen screen = mc.screen;
        o.addProperty("open", screen != null);
        if (screen == null) {
            return o;
        }
        o.addProperty("class", screen.getClass().getName());
        o.addProperty("title", screen.getTitle().getString());
        if (screen instanceof AbstractContainerScreen<?> acs) {
            AbstractContainerMenu menu = acs.getMenu();
            o.addProperty("menu_class", menu.getClass().getName());
            o.addProperty("menu_type", menuType(menu));
            o.addProperty("container_id", menu.containerId);
            o.addProperty("gui_left", acs.getGuiLeft());
            o.addProperty("gui_top", acs.getGuiTop());
            JsonArray slots = new JsonArray();
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot slot = menu.slots.get(i);
                JsonObject s = new JsonObject();
                s.addProperty("slot", i);
                s.addProperty("x", acs.getGuiLeft() + slot.x);
                s.addProperty("y", acs.getGuiTop() + slot.y);
                s.addProperty("container", slot.container.getClass().getSimpleName());
                s.addProperty("active", slot.isActive());
                s.add("item", JsonUtil.stack(slot.getItem()));
                if (!slot.getItem().isEmpty()) {
                    s.add("tooltip", JsonUtil.tooltip(slot.getItem(), mc.player));
                }
                slots.add(s);
            }
            o.add("slots", slots);
            o.addProperty("slot_count", menu.slots.size());
            o.add("carried", JsonUtil.stack(menu.getCarried()));
        }
        JsonArray widgets = new JsonArray();
        int index = 0;
        try {
            for (net.minecraft.client.gui.components.events.GuiEventListener child : screen.children()) {
                if (!(child instanceof AbstractWidget widget)) {
                    continue;
                }
                if (!widget.visible) {
                    continue;
                }
                JsonObject w = new JsonObject();
                w.addProperty("index", index++);
                w.addProperty("class", widget.getClass().getName());
                w.addProperty("x", widget.getX());
                w.addProperty("y", widget.getY());
                w.addProperty("width", widget.getWidth());
                w.addProperty("height", widget.getHeight());
                w.addProperty("text", widget.getMessage().getString());
                w.addProperty("active", widget.isActive());
                if (widget instanceof AbstractButton) {
                    w.addProperty("type", "button");
                } else if (widget instanceof EditBox box) {
                    w.addProperty("type", "text_field");
                    w.addProperty("value", box.getValue());
                } else {
                    w.addProperty("type", "widget");
                }
                widgets.add(w);
                if (index >= 150) {
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        o.add("widgets", widgets);
        return o;
    }

    private static String menuType(AbstractContainerMenu menu) {
        try {
            return JsonUtil.name(ForgeRegistries.MENU_TYPES.getKey(menu.getType()));
        } catch (Throwable t) {
            return menu.getClass().getName();
        }
    }

    public JsonObject clickSlot(int slot, int button, String mode) {
        Screen screen = mc.screen;
        if (!(screen instanceof AbstractContainerScreen<?> acs)) {
            throw new BridgeException("no container screen is open (see /v1/screen)");
        }
        AbstractContainerMenu menu = acs.getMenu();
        if (slot < 0 || slot >= menu.slots.size()) {
            throw new BridgeException("slot " + slot + " out of range 0.." + (menu.slots.size() - 1));
        }
        if (mc.gameMode == null || mc.player == null) {
            throw new BridgeException("no player");
        }
        ClickType type = switch (mode == null ? "left" : mode) {
            case "right" -> ClickType.PICKUP;
            case "shift_left", "shift" -> ClickType.QUICK_MOVE;
            case "shift_right" -> ClickType.QUICK_MOVE;
            case "swap" -> ClickType.SWAP;
            case "drop" -> ClickType.THROW;
            case "all" -> ClickType.PICKUP_ALL;
            default -> ClickType.PICKUP;
        };
        int mouse = switch (mode == null ? "left" : mode) {
            case "right", "shift_right" -> 1;
            default -> button;
        };
        JsonObject before = JsonUtil.stack(menu.slots.get(slot).getItem());
        mc.gameMode.handleInventoryMouseClick(menu.containerId, slot, mouse, type, mc.player);
        JsonObject result = JsonUtil.ok();
        result.addProperty("slot", slot);
        result.addProperty("mode", mode == null ? "left" : mode);
        result.add("before", before);
        result.add("after", JsonUtil.stack(menu.slots.get(slot).getItem()));
        result.add("carried", JsonUtil.stack(menu.getCarried()));
        return result;
    }

    public JsonObject clickAt(double x, double y, int button) {
        Screen screen = mc.screen;
        if (screen == null) {
            throw new BridgeException("no screen is open");
        }
        boolean handled = screen.mouseClicked(x, y, button);
        screen.mouseReleased(x, y, button);
        JsonObject o = JsonUtil.ok();
        o.addProperty("handled", handled);
        return o;
    }

    public JsonObject clickWidget(int index) {
        Screen screen = mc.screen;
        if (screen == null) {
            throw new BridgeException("no screen is open");
        }
        int i = 0;
        for (net.minecraft.client.gui.components.events.GuiEventListener child : screen.children()) {
            if (!(child instanceof AbstractWidget widget) || !widget.visible) {
                continue;
            }
            if (i == index) {
                if (widget instanceof AbstractButton button) {
                    button.onPress();
                } else {
                    double cx = widget.getX() + widget.getWidth() / 2.0;
                    double cy = widget.getY() + widget.getHeight() / 2.0;
                    screen.mouseClicked(cx, cy, 0);
                    screen.mouseReleased(cx, cy, 0);
                }
                JsonObject o = JsonUtil.ok();
                o.addProperty("widget", index);
                o.addProperty("class", widget.getClass().getName());
                return o;
            }
            i++;
        }
        throw new BridgeException("widget " + index + " not found (see /v1/screen)");
    }

    public JsonObject key(int keyCode, int scanCode, int modifiers) {
        Screen screen = mc.screen;
        if (screen == null) {
            throw new BridgeException("no screen is open");
        }
        boolean handled = screen.keyPressed(keyCode, scanCode, modifiers);
        JsonObject o = JsonUtil.ok();
        o.addProperty("handled", handled);
        return o;
    }

    public JsonObject type(String text) {
        Screen screen = mc.screen;
        if (screen == null) {
            throw new BridgeException("no screen is open");
        }
        for (net.minecraft.client.gui.components.events.GuiEventListener child : screen.children()) {
            if (child instanceof EditBox box && box.isFocused()) {
                box.setValue(text);
                JsonObject o = JsonUtil.ok();
                o.addProperty("value", box.getValue());
                return o;
            }
        }
        throw new BridgeException("no focused text field; click its widget index first");
    }

    public JsonObject close() {
        if (mc.player == null) {
            throw new BridgeException("no player");
        }
        mc.player.closeContainer();
        JsonObject o = JsonUtil.ok();
        o.addProperty("closed", true);
        return o;
    }
}
