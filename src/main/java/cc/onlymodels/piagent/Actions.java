package cc.onlymodels.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;

/** Low level, single-shot client actions. Every call must run on the client thread. */
public final class Actions {
    private final Minecraft mc;
    private final EventLog events;

    public Actions(Minecraft mc, EventLog events) {
        this.mc = mc;
        this.events = events;
    }

    public JsonObject lookAt(Vec3 target) {
        if (mc.player == null) {
            throw new BridgeException("no player");
        }
        Vec3 eye = mc.player.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) (-Math.toDegrees(Math.atan2(dy, horizontal)));
        setRotation(yaw, pitch);
        JsonObject o = JsonUtil.ok();
        o.addProperty("yaw", JsonUtil.round(yaw));
        o.addProperty("pitch", JsonUtil.round(pitch));
        return o;
    }

    public JsonObject look(float yaw, float pitch) {
        if (mc.player == null) {
            throw new BridgeException("no player");
        }
        setRotation(yaw, Math.max(-90f, Math.min(90f, pitch)));
        JsonObject o = JsonUtil.ok();
        o.addProperty("yaw", yaw);
        o.addProperty("pitch", pitch);
        return o;
    }

    public void setRotation(float yaw, float pitch) {
        if (mc.player == null) {
            return;
        }
        mc.player.setYRot(yaw);
        mc.player.setXRot(pitch);
        mc.player.setYHeadRot(yaw);
        mc.player.yBodyRot = yaw;
    }

    public JsonObject lookAt(BlockPos pos, Direction face) {
        Vec3 center = Vec3.atCenterOf(pos);
        if (face != null) {
            center = center.add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
        }
        return lookAt(center);
    }

    public JsonObject chat(String message) {
        if (mc.player == null || mc.player.connection == null) {
            throw new BridgeException("not connected to a world");
        }
        mc.player.connection.sendChat(message);
        JsonObject o = JsonUtil.ok();
        o.addProperty("sent", message);
        return o;
    }

    public JsonObject selectSlot(int slot) {
        if (mc.player == null) {
            throw new BridgeException("no player");
        }
        if (slot < 0 || slot > 8) {
            throw new BridgeException("hotbar slot must be 0..8");
        }
        mc.player.getInventory().selected = slot;
        if (mc.player.connection != null) {
            mc.player.connection.send(new net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket(slot));
        }
        JsonObject o = JsonUtil.ok();
        o.addProperty("selected", slot);
        return o;
    }

    public JsonObject useItem() {
        if (mc.player == null || mc.gameMode == null) {
            throw new BridgeException("no player");
        }
        mc.gameMode.useItem(mc.player, InteractionHand.MAIN_HAND);
        mc.player.swing(InteractionHand.MAIN_HAND);
        return JsonUtil.ok();
    }

    public JsonObject useItemOffhand() {
        if (mc.player == null || mc.gameMode == null) {
            throw new BridgeException("no player");
        }
        mc.gameMode.useItem(mc.player, InteractionHand.OFF_HAND);
        mc.player.swing(InteractionHand.OFF_HAND);
        return JsonUtil.ok();
    }

    public JsonObject useOn(BlockPos pos, Direction face) {
        if (mc.player == null || mc.gameMode == null || mc.level == null) {
            throw new BridgeException("no player");
        }
        if (face == null) {
            face = Direction.UP;
        }
        Vec3 hit = Vec3.atCenterOf(pos).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
        BlockHitResult bhr = new BlockHitResult(hit, face, pos, false);
        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, bhr);
        mc.player.swing(InteractionHand.MAIN_HAND);
        JsonObject o = JsonUtil.ok();
        o.addProperty("used_on", JsonUtil.blockId(mc.level.getBlockState(pos)));
        return o;
    }

    public JsonObject attack(int entityId) {
        if (mc.player == null || mc.gameMode == null || mc.level == null) {
            throw new BridgeException("no player");
        }
        Entity entity = mc.level.getEntity(entityId);
        if (entity == null) {
            throw new BridgeException("entity " + entityId + " not loaded");
        }
        mc.gameMode.attack(mc.player, entity);
        mc.player.swing(InteractionHand.MAIN_HAND);
        JsonObject o = JsonUtil.ok();
        o.addProperty("entity", entityId);
        o.addProperty("type", JsonUtil.name(net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(entity.getType())));
        o.add("position", JsonUtil.vec(entity.position()));
        o.add("distance", JsonUtil.vec(mc.player.position().subtract(entity.position())));
        return o;
    }

    public JsonObject interactEntity(int entityId) {
        if (mc.player == null || mc.gameMode == null || mc.level == null) {
            throw new BridgeException("no player");
        }
        Entity entity = mc.level.getEntity(entityId);
        if (entity == null) {
            throw new BridgeException("entity " + entityId + " not loaded");
        }
        mc.gameMode.interact(mc.player, entity, InteractionHand.MAIN_HAND);
        JsonObject o = JsonUtil.ok();
        o.addProperty("entity", entityId);
        return o;
    }

    public JsonObject drop(boolean all) {
        if (mc.player == null || mc.gameMode == null) {
            throw new BridgeException("no player");
        }
        int slot = mc.player.getInventory().selected;
        mc.gameMode.handleInventoryMouseClick(mc.player.containerMenu.containerId, 36 + slot, 0,
                all ? net.minecraft.world.inventory.ClickType.PICKUP_ALL : net.minecraft.world.inventory.ClickType.THROW,
                mc.player);
        return JsonUtil.ok();
    }

    public JsonObject swapOffhand() {
        if (mc.player == null) {
            throw new BridgeException("no player");
        }
        press(mc.options.keySwapOffhand, true);
        press(mc.options.keySwapOffhand, false);
        return JsonUtil.ok();
    }

    public JsonObject pressKey(String name, boolean down) {
        KeyMapping key = key(name);
        press(key, down);
        JsonObject o = JsonUtil.ok();
        o.addProperty("key", name);
        o.addProperty("down", down);
        return o;
    }

    private void press(KeyMapping key, boolean down) {
        KeyMapping.set(key.getKey(), down);
        KeyMapping.setAll();
    }

    private KeyMapping key(String name) {
        return switch (name) {
            case "forward", "up" -> mc.options.keyUp;
            case "back", "down" -> mc.options.keyDown;
            case "left" -> mc.options.keyLeft;
            case "right" -> mc.options.keyRight;
            case "jump" -> mc.options.keyJump;
            case "sneak", "shift" -> mc.options.keyShift;
            case "sprint" -> mc.options.keySprint;
            case "attack" -> mc.options.keyAttack;
            case "use" -> mc.options.keyUse;
            case "inventory" -> mc.options.keyInventory;
            case "pick" -> mc.options.keyPickItem;
            case "drop" -> mc.options.keyDrop;
            default -> throw new BridgeException("unknown key " + name);
        };
    }

    public void releaseAll() {
        for (KeyMapping key : new KeyMapping[]{mc.options.keyUp, mc.options.keyDown, mc.options.keyLeft,
                mc.options.keyRight, mc.options.keyJump, mc.options.keyShift, mc.options.keySprint}) {
            KeyMapping.set(key.getKey(), false);
        }
        KeyMapping.setAll();
    }

    public JsonObject screenshot(String name) {
        JsonObject o = JsonUtil.ok();
        try {
            int width = mc.getWindow().getWidth();
            int height = mc.getWindow().getHeight();
            NativeImage image = new NativeImage(width, height, false);
            GlStateManager._bindTexture(mc.getMainRenderTarget().getColorTextureId());
            image.downloadTexture(0, false);
            image.flipY();
            Path dir = mc.gameDirectory.toPath().resolve("screenshots");
            Files.createDirectories(dir);
            String file = (name == null || name.isBlank() ? "piagent-" + System.currentTimeMillis() : name) + ".png";
            Path path = dir.resolve(file);
            image.writeToFile(path);
            image.close();
            o.addProperty("file", path.toString());
        } catch (Throwable t) {
            try {
                String file = (name == null || name.isBlank() ? "piagent-" + System.currentTimeMillis() : name);
                Screenshot.grab(mc.gameDirectory, file, mc.getMainRenderTarget(), c -> {
                });
                o.addProperty("file", mc.gameDirectory.toPath().resolve("screenshots").resolve(file + ".png").toString());
                o.addProperty("fallback", true);
            } catch (Throwable t2) {
                throw new BridgeException("screenshot failed: " + t2.getMessage(), t2);
            }
        }
        events.add("screenshot", o.deepCopy());
        return o;
    }

    public JsonArray keys() {
        JsonArray a = new JsonArray();
        for (String name : new String[]{"forward", "back", "left", "right", "jump", "sneak", "sprint", "attack", "use"}) {
            JsonObject o = new JsonObject();
            o.addProperty("name", name);
            o.addProperty("down", key(name).isDown());
            a.add(o);
        }
        return a;
    }
}
