package cc.onlymodels.piagent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Small JSON helpers shared by the bridge, the relay and the context builder. */
public final class JsonUtil {
    public static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    public static final Gson PRETTY = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private JsonUtil() {
    }

    public static JsonObject obj() {
        return new JsonObject();
    }

    public static JsonArray arr() {
        return new JsonArray();
    }

    public static JsonObject obj(String key, JsonElement value) {
        JsonObject o = new JsonObject();
        o.add(key, value);
        return o;
    }

    public static JsonObject obj(String key, String value) {
        JsonObject o = new JsonObject();
        o.addProperty(key, value);
        return o;
    }

    public static JsonObject obj(String key, Number value) {
        JsonObject o = new JsonObject();
        o.addProperty(key, value);
        return o;
    }

    public static JsonObject obj(String key, boolean value) {
        JsonObject o = new JsonObject();
        o.addProperty(key, value);
        return o;
    }

    public static JsonArray arr(String... values) {
        JsonArray a = new JsonArray();
        for (String value : values) {
            a.add(value);
        }
        return a;
    }

    public static String name(ResourceLocation id) {
        return id == null ? "minecraft:air" : id.toString();
    }

    public static String itemId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "minecraft:air";
        }
        return name(BuiltInRegistries.ITEM.getKey(stack.getItem()));
    }

    public static String blockId(BlockState state) {
        if (state == null || state.isAir()) {
            return "minecraft:air";
        }
        return name(BuiltInRegistries.BLOCK.getKey(state.getBlock()));
    }

    public static String modOf(String id) {
        int colon = id.indexOf(':');
        return colon <= 0 ? "minecraft" : id.substring(0, colon);
    }

    public static JsonObject pos(BlockPos pos) {
        JsonObject o = new JsonObject();
        o.addProperty("x", pos.getX());
        o.addProperty("y", pos.getY());
        o.addProperty("z", pos.getZ());
        return o;
    }

    public static JsonObject vec(double x, double y, double z) {
        JsonObject o = new JsonObject();
        o.addProperty("x", round(x));
        o.addProperty("y", round(y));
        o.addProperty("z", round(z));
        return o;
    }

    public static JsonObject vec(net.minecraft.world.phys.Vec3 v) {
        return vec(v.x, v.y, v.z);
    }

    public static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    public static JsonObject stack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return obj("id", "minecraft:air");
        }
        JsonObject o = new JsonObject();
        o.addProperty("id", itemId(stack));
        o.addProperty("count", stack.getCount());
        o.addProperty("name", stack.getHoverName().getString());
        if (stack.getMaxStackSize() > 1) {
            o.addProperty("max_stack", stack.getMaxStackSize());
        }
        if (stack.isDamageableItem()) {
            o.addProperty("damage", stack.getDamageValue());
            o.addProperty("max_damage", stack.getMaxDamage());
        }
        if (stack.hasTag() && stack.getTag() != null) {
            String nbt = stack.getTag().toString();
            o.addProperty("nbt", nbt.length() > 400 ? nbt.substring(0, 400) + "..." : nbt);
        }
        List<String> tags = stack.getTags().map(t -> t.location().toString()).limit(12).toList();
        if (!tags.isEmpty()) {
            o.add("tags", GSON.toJsonTree(tags));
        }
        return o;
    }

    public static JsonArray tooltip(ItemStack stack, net.minecraft.world.entity.player.Player player) {
        JsonArray lines = new JsonArray();
        if (stack == null || stack.isEmpty()) {
            return lines;
        }
        for (Component line : stack.getTooltipLines(player, TooltipFlag.Default.NORMAL)) {
            String text = line.getString();
            if (!text.isBlank()) {
                lines.add(text);
            }
            if (lines.size() >= 12) {
                break;
            }
        }
        return lines;
    }

    public static JsonObject block(BlockState state) {
        JsonObject o = obj("id", blockId(state));
        Map<Property<?>, Comparable<?>> values = state.getValues();
        if (!values.isEmpty()) {
            JsonObject props = new JsonObject();
            for (Map.Entry<Property<?>, Comparable<?>> e : values.entrySet()) {
                props.addProperty(e.getKey().getName(), String.valueOf(e.getValue()));
            }
            o.add("props", props);
        }
        return o;
    }

    public static String direction(Direction d) {
        return d == null ? "none" : d.getName();
    }

    public static JsonArray componentLines(List<Component> components, int max) {
        JsonArray out = new JsonArray();
        if (components == null) {
            return out;
        }
        for (Component c : components) {
            String s = c.getString();
            if (!s.isBlank() && !s.equals("\n")) {
                out.add(s);
            }
            if (out.size() >= max) {
                break;
            }
        }
        return out;
    }

    public static JsonArray strings(List<String> values, int max) {
        JsonArray out = new JsonArray();
        for (String s : values) {
            if (out.size() >= max) {
                break;
            }
            out.add(s);
        }
        return out;
    }

    public static List<String> itemIds(ItemStack[] stacks) {
        List<String> out = new ArrayList<>();
        for (ItemStack stack : stacks) {
            if (stack != null && !stack.isEmpty()) {
                String id = itemId(stack);
                if (!out.contains(id)) {
                    out.add(id);
                }
            }
        }
        return out;
    }

    public static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    public static JsonObject error(String message) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", message);
        return o;
    }

    public static JsonObject ok() {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        return o;
    }
}
