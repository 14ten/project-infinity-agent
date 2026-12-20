package cc.onlymodels.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;

/** Structured snapshots used by both the HTTP bridge and the relay. */
public final class Snapshot {
    private final Minecraft mc;

    public Snapshot(Minecraft mc) {
        this.mc = mc;
    }

    public JsonObject player() {
        JsonObject o = new JsonObject();
        Player player = mc.player;
        if (player == null) {
            o.addProperty("in_world", false);
            return o;
        }
        o.addProperty("in_world", true);
        o.addProperty("name", player.getGameProfile().getName());
        o.addProperty("uuid", player.getUUID().toString());
        o.addProperty("dimension", player.level().dimension().location().toString());
        o.add("pos", JsonUtil.vec(player.position()));
        o.add("block", JsonUtil.pos(player.blockPosition()));
        o.addProperty("yaw", JsonUtil.round(player.getYRot()));
        o.addProperty("pitch", JsonUtil.round(player.getXRot()));
        o.addProperty("on_ground", player.onGround());
        o.addProperty("sneaking", player.isShiftKeyDown());
        o.addProperty("sprinting", player.isSprinting());
        o.addProperty("in_water", player.isInWater());
        o.addProperty("flying", player.getAbilities().flying);
        o.addProperty("health", JsonUtil.round(player.getHealth()));
        o.addProperty("max_health", JsonUtil.round(player.getMaxHealth()));
        o.addProperty("absorption", JsonUtil.round(player.getAbsorptionAmount()));
        o.addProperty("food", player.getFoodData().getFoodLevel());
        o.addProperty("saturation", JsonUtil.round(player.getFoodData().getSaturationLevel()));
        o.addProperty("xp_level", player.experienceLevel);
        o.addProperty("xp_progress", JsonUtil.round(player.experienceProgress));
        o.addProperty("game_mode", mc.gameMode == null ? "unknown" : mc.gameMode.getPlayerMode().getName());
        o.addProperty("selected_slot", player.getInventory().selected);
        o.add("main_hand", JsonUtil.stack(player.getMainHandItem()));
        o.add("off_hand", JsonUtil.stack(player.getOffhandItem()));
        JsonArray effects = new JsonArray();
        for (MobEffectInstance effect : player.getActiveEffects()) {
            JsonObject e = new JsonObject();
            e.addProperty("effect", JsonUtil.name(ForgeRegistries.MOB_EFFECTS.getKey(effect.getEffect())));
            e.addProperty("amplifier", effect.getAmplifier());
            e.addProperty("duration", effect.getDuration());
            effects.add(e);
        }
        o.add("effects", effects);
        o.addProperty("singleplayer", mc.hasSingleplayerServer());
        if (mc.getConnection() != null && mc.getConnection().getServerData() != null) {
            o.addProperty("server", mc.getConnection().getServerData().ip);
        }
        return o;
    }

    public JsonObject world() {
        JsonObject o = new JsonObject();
        if (mc.level == null || mc.player == null) {
            o.addProperty("in_world", false);
            return o;
        }
        o.addProperty("in_world", true);
        o.addProperty("dimension", mc.level.dimension().location().toString());
        o.addProperty("day_time", mc.level.getDayTime());
        o.addProperty("game_time", mc.level.getGameTime());
        o.addProperty("raining", mc.level.isRaining());
        o.addProperty("thundering", mc.level.isThundering());
        o.addProperty("difficulty", mc.level.getDifficulty().getKey());
        o.addProperty("min_y", mc.level.getMinBuildHeight());
        o.addProperty("max_y", mc.level.getMaxBuildHeight());
        var biome = mc.level.getBiome(mc.player.blockPosition()).unwrapKey();
        o.addProperty("biome", biome.map(k -> k.location().toString()).orElse("unknown"));
        return o;
    }

    public JsonObject inventory() {
        JsonObject o = new JsonObject();
        Player player = mc.player;
        if (player == null) {
            o.addProperty("in_world", false);
            return o;
        }
        o.addProperty("selected", player.getInventory().selected);
        JsonArray hotbar = new JsonArray();
        for (int i = 0; i < 9; i++) {
            JsonObject slot = new JsonObject();
            slot.addProperty("slot", i);
            slot.add("item", JsonUtil.stack(player.getInventory().getItem(i)));
            hotbar.add(slot);
        }
        JsonArray main = new JsonArray();
        for (int i = 9; i < 36; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty()) {
                JsonObject slot = new JsonObject();
                slot.addProperty("slot", i);
                slot.add("item", JsonUtil.stack(stack));
                main.add(slot);
            }
        }
        JsonArray armor = new JsonArray();
        for (int i = 0; i < player.getInventory().armor.size(); i++) {
            ItemStack stack = player.getInventory().armor.get(i);
            if (!stack.isEmpty()) {
                JsonObject slot = new JsonObject();
                slot.addProperty("slot", 36 + i);
                slot.add("item", JsonUtil.stack(stack));
                armor.add(slot);
            }
        }
        o.add("hotbar", hotbar);
        o.add("main", main);
        o.add("armor", armor);
        o.add("offhand", JsonUtil.stack(player.getOffhandItem()));
        o.add("counts", JsonUtil.GSON.toJsonTree(counts(player)));
        return o;
    }

    public JsonObject counts(Player player) {
        JsonObject o = new JsonObject();
        List<ItemStack> all = new ArrayList<>();
        all.addAll(player.getInventory().items);
        all.addAll(player.getInventory().armor);
        all.addAll(player.getInventory().offhand);
        for (ItemStack stack : all) {
            if (!stack.isEmpty()) {
                String id = JsonUtil.itemId(stack);
                o.addProperty(id, o.has(id) ? o.get(id).getAsInt() + stack.getCount() : stack.getCount());
            }
        }
        return o;
    }

    public JsonArray entities(double radius, boolean hostileOnly, String typeFilter, int limit) {
        JsonArray out = new JsonArray();
        if (mc.level == null || mc.player == null) {
            return out;
        }
        double radiusSq = radius * radius;
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity == mc.player || out.size() >= limit) {
                continue;
            }
            double dsq = mc.player.distanceToSqr(entity);
            if (dsq > radiusSq) {
                continue;
            }
            String type = JsonUtil.name(ForgeRegistries.ENTITY_TYPES.getKey(entity.getType()));
            if (hostileOnly && !(entity instanceof Enemy)) {
                continue;
            }
            if (typeFilter != null && !typeFilter.isBlank() && !type.equals(typeFilter)) {
                continue;
            }
            JsonObject o = new JsonObject();
            o.addProperty("id", entity.getId());
            o.addProperty("type", type);
            o.addProperty("name", entity.getDisplayName().getString());
            o.add("pos", JsonUtil.vec(entity.position()));
            o.addProperty("distance", JsonUtil.round(Math.sqrt(dsq)));
            if (entity instanceof LivingEntity living) {
                o.addProperty("health", JsonUtil.round(living.getHealth()));
                o.addProperty("max_health", JsonUtil.round(living.getMaxHealth()));
            }
            o.addProperty("hostile", entity instanceof Enemy);
            out.add(o);
        }
        return out;
    }

    public JsonObject mods() {
        JsonObject o = new JsonObject();
        JsonArray list = new JsonArray();
        ModList.get().getMods().forEach(info -> {
            JsonObject mod = new JsonObject();
            mod.addProperty("id", info.getModId());
            mod.addProperty("name", info.getDisplayName());
            mod.addProperty("version", info.getVersion().toString());
            list.add(mod);
        });
        o.addProperty("count", list.size());
        o.add("mods", list);
        return o;
    }

    public JsonObject screen(UiInspector ui, KnowledgeBase knowledge) {
        JsonObject screen = ui.snapshot();
        if (screen.get("open").getAsBoolean()) {
            String cls = screen.has("class") ? screen.get("class").getAsString() : "";
            String menu = screen.has("menu_type") ? screen.get("menu_type").getAsString() : "";
            screen.add("hints", knowledge.menuHints(cls, menu));
        }
        return screen;
    }

    public JsonObject blockAt(BlockPos pos) {
        JsonObject o = JsonUtil.pos(pos);
        o.addProperty("block", mc.level == null ? "unknown" : JsonUtil.blockId(mc.level.getBlockState(pos)));
        return o;
    }
}
