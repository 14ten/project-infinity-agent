package cc.onlymodels.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * A tiny task engine: one action at a time, ticked on the client thread. Actions are deliberately
 * vanilla: keys, right/left clicks and container slot clicks.
 */
public final class Tasks {
    private final Minecraft mc;
    private final Actions actions;
    private final UiInspector ui;
    private final RecipeBook recipes;
    private final WorldView world;
    private final EventLog events;
    private final java.util.function.Function<JsonObject, JsonObject> query;
    private static final java.util.Set<String> SCREEN_TASKS = java.util.Set.of(
            "ui_click", "ui_key", "ui_type", "close", "respawn", "query", "screenshot", "wait", "chat");
    private static final java.util.Set<String> PRIORITY_TASKS = java.util.Set.of(
            "ui_click", "ui_key", "ui_type", "close", "respawn", "query", "screenshot", "chat", "cancel", "unstuck");

    private final Deque<Task> queue = new ArrayDeque<>();
    private final java.util.Map<Long, JsonObject> finished = new java.util.LinkedHashMap<>();
    private Task active;
    private long nextId = 1;
    private int timeoutTicks = 1200;

    public Tasks(Minecraft mc, Actions actions, UiInspector ui, RecipeBook recipes, WorldView world, EventLog events,
                 java.util.function.Function<JsonObject, JsonObject> query) {
        this.mc = mc;
        this.actions = actions;
        this.ui = ui;
        this.recipes = recipes;
        this.world = world;
        this.events = events;
        this.query = query;
    }

    public JsonObject submit(JsonObject action) {
        String type = action.has("type") ? action.get("type").getAsString() : "";
        Task task = create(type, action);
        if (task == null) {
            throw new BridgeException("unknown action type '" + type + "'");
        }
        task.id = nextId++;
        task.startedAt = System.currentTimeMillis();
        task.timeoutTicks = action.has("timeout_ticks") ? action.get("timeout_ticks").getAsInt() : timeoutTicks;
        task.notify = action.has("notify") && action.get("notify").getAsBoolean();
        if (PRIORITY_TASKS.contains(type) || action.has("priority") && action.get("priority").getAsBoolean()) {
            queue.addFirst(task);
        } else {
            queue.addLast(task);
        }
        JsonObject o = new JsonObject();
        o.addProperty("task", task.id);
        o.addProperty("type", task.type);
        o.addProperty("queued", active != null);
        return o;
    }

    public JsonObject cancel(long id) {
        if (active != null && active.id == id) {
            active.finish("cancelled", "cancelled by agent");
            active = null;
        }
        queue.removeIf(t -> t.id == id);
        return JsonUtil.ok();
    }

    public void clear() {
        if (active != null) {
            active.finish("cancelled", "world left");
        }
        active = null;
        queue.clear();
        actions.releaseAll();
    }

    public void tick() {
        if (mc.player == null) {
            // Queries still work at the main menu; player tasks will fail with a reason.
            tickOne();
            return;
        }
        tickOne();
    }

    private void tickOne() {
        if (active == null && !queue.isEmpty()) {
            active = queue.poll();
            active.startedTick = mc.level == null ? 0 : mc.level.getGameTime();
            try {
                active.start();
                events.add("task_started", active.brief());
            } catch (Throwable t) {
                Task failed = active;
                failed.finish("failed", t.getMessage());
                report(failed);
                if (active == failed) {
                    active = null;
                }
            }
        }
        Task task = active;
        if (task == null) {
            return;
        }
        if (mc.screen instanceof net.minecraft.client.gui.screens.DeathScreen && AgentConfig.AUTO_RESPAWN.get()
                && !"respawn".equals(task.type)) {
            if (mc.player != null) {
                mc.player.respawn();
            }
            task.finish("failed", "died; auto-respawned, retry the action");
            report(task);
            if (active == task) {
                active = null;
            }
            return;
        }
        if (mc.screen != null && !SCREEN_TASKS.contains(task.type)) {
            task.finish("failed", "screen open: " + mc.screen.getTitle().getString()
                    + " (use ui_click/close/respawn first)");
            report(task);
            if (active == task) {
                active = null;
            }
            return;
        }
        if (mc.level != null && mc.level.getGameTime() - task.startedTick > task.timeoutTicks) {
            task.finish("failed", "timeout after " + task.timeoutTicks + " ticks");
            report(task);
            if (active == task) {
                active = null;
            }
            return;
        }
        try {
            Task.Status status = task.tick();
            if (status == Task.Status.DONE) {
                task.finish("done", null);
                report(task);
                if (active == task) {
                    active = null;
                }
            } else if (status == Task.Status.FAILED) {
                task.finish("failed", task.reason);
                report(task);
                if (active == task) {
                    active = null;
                }
            }
        } catch (Throwable t) {
            task.finish("failed", t.getMessage());
            report(task);
            if (active == task) {
                active = null;
            }
        }
    }

    private void report(Task task) {
        JsonObject data = task.brief();
        data.addProperty("status", task.status);
        if (task.reason != null) {
            data.addProperty("reason", task.reason);
        }
        if (task.result != null) {
            data.add("result", task.result);
        }
        events.add("task_finished", data);
        finished.put(task.id, data);
        while (finished.size() > 200) {
            finished.remove(finished.keySet().iterator().next());
        }
        if (AgentConfig.CHAT_NOTIFY.get() && mc.player != null && "failed".equals(task.status)) {
            mc.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                    "[agent] " + task.type + " failed: " + task.reason), false);
        }
    }

    public JsonObject snapshot() {
        JsonObject o = new JsonObject();
        o.addProperty("active", active == null ? "" : active.type);
        if (active != null) {
            o.add("current", active.brief());
        }
        o.addProperty("queued", queue.size());
        JsonArray q = new JsonArray();
        for (Task t : queue) {
            q.add(t.brief());
        }
        o.add("queue", q);
        return o;
    }

    public JsonObject status(long id) {
        if (active != null && active.id == id) {
            JsonObject o = active.brief();
            o.addProperty("status", "running");
            return o;
        }
        for (Task queued : queue) {
            if (queued.id == id) {
                JsonObject o = queued.brief();
                o.addProperty("status", "queued");
                return o;
            }
        }
        JsonObject done = finished.get(id);
        if (done != null) {
            return done.deepCopy();
        }
        throw new BridgeException("task " + id + " not found");
    }

    public Task activeTask() {
        return active;
    }

    private Task create(String type, JsonObject a) {
        BlockPos pos = readPos(a);
        return switch (type) {
            case "move_to", "moveTo", "goto" -> new MoveTask(pos, a.has("range") ? a.get("range").getAsDouble() : 1.5,
                    !a.has("sprint") || a.get("sprint").getAsBoolean());
            case "look" -> new LookTask(a);
            case "mine" -> new MineTask(pos);
            case "place" -> new PlaceTask(pos, a.has("face") ? Direction.byName(a.get("face").getAsString()) : null,
                    a.has("item") ? a.get("item").getAsString() : null);
            case "place_many", "build" -> new PlaceManyTask(a);
            case "use" -> new SimpleTask("use", actions::useItem);
            case "use_on" -> new SimpleTask("use_on", () -> actions.useOn(pos, face(a)));
            case "attack" -> new AttackTask(a);
            case "open" -> new OpenTask(pos);
            case "chat" -> new SimpleTask("chat", () -> actions.chat(a.get("message").getAsString()));
            case "select" -> new SimpleTask("select", () -> actions.selectSlot(a.get("slot").getAsInt()));
            case "drop" -> new SimpleTask("drop", () -> actions.drop(a.has("all") && a.get("all").getAsBoolean()));
            case "wait" -> new WaitTask(a.has("ticks") ? a.get("ticks").getAsInt() : 20);
            case "craft" -> new CraftTask(a);
            case "click_slot" -> new SimpleTask("click_slot", () -> ui.clickSlot(a.get("slot").getAsInt(),
                    a.has("button") ? a.get("button").getAsInt() : 0,
                    a.has("mode") ? a.get("mode").getAsString() : "left"));
            case "ui_click" -> new SimpleTask("ui_click", () -> a.has("widget")
                    ? ui.clickWidget(a.get("widget").getAsInt())
                    : ui.clickAt(a.get("x").getAsDouble(), a.get("y").getAsDouble(),
                    a.has("button") ? a.get("button").getAsInt() : 0));
            case "ui_key" -> new SimpleTask("ui_key", () -> ui.key(a.get("key").getAsInt(),
                    a.has("scan") ? a.get("scan").getAsInt() : 0,
                    a.has("mods") ? a.get("mods").getAsInt() : 0));
            case "ui_type" -> new SimpleTask("ui_type", () -> ui.type(a.get("text").getAsString()));
            case "close" -> new SimpleTask("close", ui::close);
            case "screenshot" -> new SimpleTask("screenshot", () -> actions.screenshot(
                    a.has("name") ? a.get("name").getAsString() : null));
            case "press" -> new SimpleTask("press", () -> actions.pressKey(a.get("key").getAsString(),
                    !a.has("down") || a.get("down").getAsBoolean()));
            case "release" -> new SimpleTask("release", () -> {
                actions.releaseAll();
                return JsonUtil.ok();
            });
            case "query" -> new QueryTask(a);
            case "build_platform" -> new PlaceManyTask(platform(a));
            case "dig" -> new DigTask(a);
            case "collect" -> new CollectTask(a);
            case "unstuck" -> new UnstuckTask(a.has("ticks") ? a.get("ticks").getAsInt() : 20);
            case "respawn" -> new SimpleTask("respawn", () -> {
                if (mc.player == null) {
                    throw new BridgeException("no player");
                }
                mc.player.respawn();
                JsonObject o = JsonUtil.ok();
                o.addProperty("respawned", true);
                return o;
            });
            default -> null;
        };
    }

    private static Direction face(JsonObject a) {
        return a.has("face") ? Direction.byName(a.get("face").getAsString()) : Direction.UP;
    }

    private static BlockPos readPos(JsonObject a) {
        if (!a.has("x") || !a.has("y") || !a.has("z")) {
            return null;
        }
        return new BlockPos(a.get("x").getAsInt(), a.get("y").getAsInt(), a.get("z").getAsInt());
    }

    /** Expands build_platform {x,y,z,width,depth,hollow} into a blocks array for PlaceManyTask. */
    private static JsonObject platform(JsonObject a) {
        int x = a.has("x") ? a.get("x").getAsInt() : 0;
        int y = a.has("y") ? a.get("y").getAsInt() : 64;
        int z = a.has("z") ? a.get("z").getAsInt() : 0;
        int width = a.has("width") ? a.get("width").getAsInt() : 9;
        int depth = a.has("depth") ? a.get("depth").getAsInt() : 9;
        boolean hollow = a.has("hollow") && a.get("hollow").getAsBoolean();
        if (width < 1 || depth < 1 || (long) width * depth > 1024) {
            throw new BridgeException("platform size must be 1..1024 blocks (width*depth)");
        }
        JsonObject out = new JsonObject();
        com.google.gson.JsonArray blocks = new com.google.gson.JsonArray();
        for (int dx = 0; dx < width; dx++) {
            for (int dz = 0; dz < depth; dz++) {
                boolean border = dx == 0 || dz == 0 || dx == width - 1 || dz == depth - 1;
                if (hollow && !border) {
                    continue;
                }
                JsonObject pos = new JsonObject();
                pos.addProperty("x", x + dx);
                pos.addProperty("y", y);
                pos.addProperty("z", z + dz);
                blocks.add(pos);
            }
        }
        out.add("blocks", blocks);
        if (a.has("item")) {
            out.addProperty("item", a.get("item").getAsString());
        }
        return out;
    }

    // ------------------------------------------------------------------ tasks

    abstract static class Task {
        enum Status { RUNNING, DONE, FAILED }

        long id;
        long startedAt;
        long startedTick;
        int timeoutTicks;
        boolean notify;
        String status = "running";
        String reason;
        JsonObject result;
        final String type;

        Task(String type) {
            this.type = type;
        }

        void start() {
        }

        abstract Status tick();

        JsonObject brief() {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("type", type);
            o.addProperty("age", (System.currentTimeMillis() - startedAt) / 1000.0);
            return o;
        }

        void finish(String status, String reason) {
            this.status = status;
            this.reason = reason;
        }

        JsonObject done(JsonObject result) {
            this.result = result;
            return result;
        }
    }

    /** Immediately completed action. */
    final class SimpleTask extends Task {
        interface Call {
            JsonObject run();
        }

        private final Call call;

        SimpleTask(String type, Call call) {
            super(type);
            this.call = call;
        }

        @Override
        Status tick() {
            done(call.run());
            return Status.DONE;
        }
    }

    /** Read-only query executed like an action, so the relay can expose the full API. */
    final class QueryTask extends Task {
        private final JsonObject a;

        QueryTask(JsonObject a) {
            super("query");
            this.a = a;
        }

        @Override
        Status tick() {
            done(query.apply(a));
            return Status.DONE;
        }
    }

    final class LookTask extends Task {
        private final JsonObject a;

        LookTask(JsonObject a) {
            super("look");
            this.a = a;
        }

        @Override
        Status tick() {
            if (a.has("x")) {
                done(actions.lookAt(new Vec3(a.get("x").getAsDouble(), a.get("y").getAsDouble(),
                        a.get("z").getAsDouble())));
            } else {
                done(actions.look(a.get("yaw").getAsFloat(), a.get("pitch").getAsFloat()));
            }
            return Status.DONE;
        }
    }

    final class MoveTask extends Task {
        private final BlockPos goal;
        private final double range;
        private final boolean sprint;
        private final PathFollower follower;

        MoveTask(BlockPos goal, double range, boolean sprint) {
            super("move_to");
            if (goal == null) {
                throw new BridgeException("move_to needs x, y, z");
            }
            this.goal = goal;
            this.range = range;
            this.sprint = sprint;
            this.follower = new PathFollower(actions);
        }

        @Override
        void start() {
            follower.start(goal, range, sprint);
        }

        @Override
        Status tick() {
            if (mc.player == null) {
                return Status.FAILED;
            }
            if (follower.tick(mc)) {
                JsonObject o = new JsonObject();
                o.add("pos", JsonUtil.vec(mc.player.position()));
                done(o);
                return Status.DONE;
            }
            if (mc.player.blockPosition().distSqr(goal) > 40 * 40) {
                reason = "goal is too far away (" + JsonUtil.round(Math.sqrt(mc.player.blockPosition().distSqr(goal))) + " blocks)";
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    final class MineTask extends Task {
        private final BlockPos pos;
        private final PathFollower follower = new PathFollower(actions);
        private boolean started;
        private boolean approaching;
        private int noProgress;
        private BlockState original;

        MineTask(BlockPos pos) {
            super("mine");
            if (pos == null) {
                throw new BridgeException("mine needs x, y, z");
            }
            this.pos = pos;
        }

        @Override
        void start() {
            if (mc.level == null || mc.player == null) {
                throw new BridgeException("no world");
            }
            original = mc.level.getBlockState(pos);
            if (original.isAir()) {
                done(JsonUtil.obj("already_air", true));
                return;
            }
            // Pick the best hotbar tool for this block.
            int best = mc.player.getInventory().selected;
            float bestSpeed = mc.player.getInventory().getItem(best).getDestroySpeed(original);
            for (int i = 0; i < 9; i++) {
                ItemStack candidate = mc.player.getInventory().getItem(i);
                if (candidate.isEmpty()) {
                    continue;
                }
                float speed = candidate.getDestroySpeed(original);
                if (candidate.isCorrectToolForDrops(original) && speed > bestSpeed) {
                    best = i;
                    bestSpeed = speed;
                }
            }
            if (best != mc.player.getInventory().selected) {
                actions.selectSlot(best);
            }
        }

        @Override
        Status tick() {
            if (mc.player == null || mc.level == null || mc.gameMode == null) {
                return Status.FAILED;
            }
            BlockState now = mc.level.getBlockState(pos);
            if (now.isAir() || !JsonUtil.blockId(now).equals(JsonUtil.blockId(original))) {
                JsonObject o = new JsonObject();
                o.addProperty("broke", JsonUtil.blockId(original));
                o.addProperty("now", JsonUtil.blockId(now));
                o.add("pos", JsonUtil.pos(pos));
                done(o);
                return Status.DONE;
            }
            double dist = Math.sqrt(mc.player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
            if (dist > 4.2) {
                approaching = true;
                if (follower.goal() == null) {
                    follower.start(pos, 2.6, true);
                }
                follower.tick(mc);
                return Status.RUNNING;
            }
            if (approaching) {
                actions.releaseAll();
                approaching = false;
            }
            Direction side = Direction.getNearest(mc.player.getX() - pos.getX(),
                    mc.player.getEyeY() - pos.getY() - 0.5, mc.player.getZ() - pos.getZ()).getOpposite();
            actions.lookAt(pos, side);
            if (!started) {
                mc.gameMode.startDestroyBlock(pos, side);
                started = true;
            } else {
                mc.gameMode.continueDestroyBlock(pos, side);
            }
            mc.player.swing(InteractionHand.MAIN_HAND);
            if (++noProgress > 400) {
                reason = "block did not break in 400 ticks (wrong tool, protected block, or out of reach)";
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    final class PlaceTask extends Task {
        private final BlockPos pos;
        private final Direction face;
        private final String item;
        private int ticks;
        private int beforeCount;

        PlaceTask(BlockPos pos, Direction face, String item) {
            super("place");
            if (pos == null) {
                throw new BridgeException("place needs x, y, z");
            }
            this.pos = pos;
            this.face = face;
            this.item = item;
        }

        @Override
        void start() {
            if (mc.player == null) {
                throw new BridgeException("no player");
            }
            if (item != null) {
                int slot = findHotbar(item);
                if (slot < 0) {
                    throw new BridgeException("no '" + item + "' in the hotbar; select a slot first");
                }
                actions.selectSlot(slot);
            }
            beforeCount = heldCount();
        }

        @Override
        Status tick() {
            if (mc.player == null || mc.level == null || mc.gameMode == null) {
                return Status.FAILED;
            }
            double dist = Math.sqrt(mc.player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
            if (dist > 4.4) {
                reason = "block is out of reach (" + JsonUtil.round(dist) + " blocks)";
                return Status.FAILED;
            }
            Direction useFace = face == null ? Direction.getNearest(mc.player.getX() - pos.getX(),
                    mc.player.getEyeY() - pos.getY(), mc.player.getZ() - pos.getZ()) : face;
            actions.lookAt(pos, useFace);
            Vec3 hit = Vec3.atCenterOf(pos).add(useFace.getStepX() * 0.5, useFace.getStepY() * 0.5,
                    useFace.getStepZ() * 0.5);
            mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, useFace, pos, false));
            mc.player.swing(InteractionHand.MAIN_HAND);
            if (++ticks > 1) {
                JsonObject o = new JsonObject();
                o.add("pos", JsonUtil.pos(pos));
                o.addProperty("block", JsonUtil.blockId(mc.level.getBlockState(pos)));
                done(o);
                return Status.DONE;
            }
            return Status.RUNNING;
        }

        private int findHotbar(String id) {
            String norm = id.contains(":") ? id : "minecraft:" + id;
            for (int i = 0; i < 9; i++) {
                ItemStack stack = mc.player.getInventory().getItem(i);
                if (JsonUtil.itemId(stack).equals(norm)) {
                    return i;
                }
            }
            return -1;
        }

        private int heldCount() {
            return mc.player.getMainHandItem().getCount();
        }
    }

    /** Places a list of blocks, walking to each one. Used to build platforms / walls. */
    final class PlaceManyTask extends Task {
        private final JsonArray blocks;
        private final String item;
        private final PathFollower follower = new PathFollower(actions);
        private int index;
        private int ticks;
        private BlockPos current;

        PlaceManyTask(JsonObject a) {
            super("place_many");
            this.blocks = a.has("blocks") ? a.getAsJsonArray("blocks") : new JsonArray();
            this.item = a.has("item") ? a.get("item").getAsString() : null;
            if (blocks.isEmpty()) {
                throw new BridgeException("place_many needs blocks:[{x,y,z}, ...]");
            }
        }

        @Override
        void start() {
            if (item != null) {
                int slot = findHotbar(item);
                if (slot < 0) {
                    throw new BridgeException("no '" + item + "' in the hotbar");
                }
                actions.selectSlot(slot);
            }
        }

        @Override
        Status tick() {
            if (mc.player == null || mc.level == null || mc.gameMode == null) {
                return Status.FAILED;
            }
            if (index >= blocks.size()) {
                JsonObject o = new JsonObject();
                o.addProperty("placed", index);
                done(o);
                return Status.DONE;
            }
            JsonObject entry = blocks.get(index).getAsJsonObject();
            BlockPos pos = new BlockPos(entry.get("x").getAsInt(), entry.get("y").getAsInt(),
                    entry.get("z").getAsInt());
            if (!mc.level.getBlockState(pos).isAir()) {
                index++;
                return Status.RUNNING;
            }
            double dist = Math.sqrt(mc.player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
            if (dist > 4.0) {
                if (follower.goal() == null) {
                    follower.start(pos, 3.0, true);
                }
                follower.tick(mc);
                return Status.RUNNING;
            }
            if (current != pos) {
                actions.releaseAll();
                current = pos;
                ticks = 0;
            }
            if (item != null) {
                int slot = findHotbar(item);
                if (slot < 0) {
                    reason = "out of " + item + " (placed " + index + ")";
                    return Status.FAILED;
                }
                if (slot != mc.player.getInventory().selected) {
                    actions.selectSlot(slot);
                }
            }
            Direction face = null;
            BlockPos against = null;
            for (Direction d : new Direction[]{Direction.DOWN, Direction.NORTH, Direction.SOUTH,
                    Direction.WEST, Direction.EAST, Direction.UP}) {
                BlockPos neighbor = pos.relative(d);
                if (!mc.level.getBlockState(neighbor).isAir()) {
                    face = d.getOpposite();
                    against = neighbor;
                    break;
                }
            }
            if (face == null) {
                reason = "no solid neighbor to place against at " + pos.toShortString();
                return Status.FAILED;
            }
            actions.lookAt(against, face);
            Vec3 hit = Vec3.atCenterOf(against).add(face.getStepX() * 0.5, face.getStepY() * 0.5,
                    face.getStepZ() * 0.5);
            mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND,
                    new net.minecraft.world.phys.BlockHitResult(hit, face, against, false));
            mc.player.swing(InteractionHand.MAIN_HAND);
            if (++ticks > 2) {
                if (!mc.level.getBlockState(pos).isAir()) {
                    index++;
                    ticks = 0;
                } else if (ticks > 10) {
                    reason = "could not place at " + pos.toShortString() + " (placed " + index + ")";
                    return Status.FAILED;
                }
            }
            return Status.RUNNING;
        }

        private int findHotbar(String id) {
            String norm = id.contains(":") ? id : "minecraft:" + id;
            for (int i = 0; i < 9; i++) {
                if (JsonUtil.itemId(mc.player.getInventory().getItem(i)).equals(norm)) {
                    return i;
                }
            }
            return -1;
        }
    }

    /** Digs a whole box, one block at a time, skipping air. */
    final class DigTask extends Task {
        private final JsonArray targets = new JsonArray();
        private int index;
        private int mined;
        private int skipped;
        private int failures;
        private MineTask current;

        DigTask(JsonObject a) {
            super("dig");
            if (!a.has("from") || !a.has("to")) {
                throw new BridgeException("dig needs from and to (\"x,y,z\" each)");
            }
            int limit = a.has("max_blocks") ? a.get("max_blocks").getAsInt() : 256;
            if (mc.level == null || mc.player == null) {
                return;
            }
            String[] f = a.get("from").getAsString().split(",");
            String[] t = a.get("to").getAsString().split(",");
            BlockPos from = new BlockPos(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]));
            BlockPos to = new BlockPos(Integer.parseInt(t[0]), Integer.parseInt(t[1]), Integer.parseInt(t[2]));
            BlockPos min = new BlockPos(Math.min(from.getX(), to.getX()), Math.min(from.getY(), to.getY()),
                    Math.min(from.getZ(), to.getZ()));
            BlockPos max = new BlockPos(Math.max(from.getX(), to.getX()), Math.max(from.getY(), to.getY()),
                    Math.max(from.getZ(), to.getZ()));
            if ((long) (max.getX() - min.getX() + 1) * (max.getY() - min.getY() + 1)
                    * (max.getZ() - min.getZ() + 1) > 20000) {
                throw new BridgeException("dig volume too large (max 20000 blocks)");
            }
            BlockPos center = mc.player.blockPosition();
            java.util.List<BlockPos> list = new java.util.ArrayList<>();
            BlockPos.betweenClosed(min, max).forEach(p -> {
                if (!mc.level.getBlockState(p).isAir() && list.size() < limit) {
                    list.add(p.immutable());
                }
            });
            list.sort(java.util.Comparator.comparingDouble(center::distSqr));
            list.forEach(p -> {
                JsonObject o = new JsonObject();
                o.add("pos", JsonUtil.pos(p));
                targets.add(o);
            });
        }

        @Override
        Status tick() {
            if (mc.player == null || mc.level == null || mc.gameMode == null) {
                return Status.FAILED;
            }
            if (current == null) {
                while (index < targets.size()) {
                    JsonObject p = targets.get(index).getAsJsonObject().getAsJsonObject("pos");
                    BlockPos pos = new BlockPos(p.get("x").getAsInt(), p.get("y").getAsInt(), p.get("z").getAsInt());
                    index++;
                    if (mc.level.getBlockState(pos).isAir()) {
                        skipped++;
                        continue;
                    }
                    current = new MineTask(pos);
                    current.start();
                    return Status.RUNNING;
                }
                JsonObject o = new JsonObject();
                o.addProperty("mined", mined);
                o.addProperty("skipped", skipped);
                o.addProperty("failed", failures);
                done(o);
                return Status.DONE;
            }
            Task.Status status = current.tick();
            if (status == Status.DONE) {
                mined++;
                current = null;
            } else if (status == Status.FAILED) {
                failures++;
                current = null;
                if (failures > 8) {
                    reason = "too many blocks could not be broken";
                    return Status.FAILED;
                }
            }
            return Status.RUNNING;
        }
    }

    /** Jump + strafe for a few ticks: gets out of a hole or off a block. */
    final class UnstuckTask extends Task {
        private final int ticks;
        private int elapsed;
        private boolean left;

        UnstuckTask(int ticks) {
            super("unstuck");
            this.ticks = Math.max(4, Math.min(80, ticks));
        }

        @Override
        Status tick() {
            if (mc.player == null) {
                return Status.FAILED;
            }
            if (elapsed % 8 == 0) {
                left = !left;
            }
            actions.pressKey("jump", true);
            actions.pressKey(left ? "left" : "right", true);
            actions.pressKey("forward", true);
            if (++elapsed >= ticks) {
                actions.releaseAll();
                return Status.DONE;
            }
            return Status.RUNNING;
        }
    }

    /** Walks over dropped items so they get picked up. */
    final class CollectTask extends Task {
        private final java.util.List<net.minecraft.world.entity.item.ItemEntity> items = new java.util.ArrayList<>();
        private final PathFollower follower = new PathFollower(actions);
        private int index;
        private int skipped;

        CollectTask(JsonObject a) {
            super("collect");
            if (mc.level == null || mc.player == null) {
                return;
            }
            double radius = a.has("radius") ? a.get("radius").getAsDouble() : 12.0;
            int limit = a.has("limit") ? a.get("limit").getAsInt() : 64;
            net.minecraft.world.phys.AABB box = mc.player.getBoundingBox().inflate(radius, 8, radius);
            java.util.List<net.minecraft.world.entity.item.ItemEntity> found =
                    mc.level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box);
            found.sort(java.util.Comparator.comparingDouble(mc.player::distanceToSqr));
            for (var item : found) {
                if (items.size() >= limit) {
                    break;
                }
                items.add(item);
            }
        }

        @Override
        Status tick() {
            if (mc.player == null || mc.level == null) {
                return Status.FAILED;
            }
            while (index < items.size()) {
                net.minecraft.world.entity.item.ItemEntity item = items.get(index);
                if (!item.isAlive()) {
                    index++;
                    continue;
                }
                if (mc.player.distanceToSqr(item) < 2.25) {
                    index++;
                    continue;
                }
                if (follower.goal() == null || follower.goal().distSqr(item.blockPosition()) > 1) {
                    follower.start(item.blockPosition(), 1.0, true);
                }
                if (follower.tick(mc)) {
                    index++;
                    follower.stop(mc);
                }
                return Status.RUNNING;
            }
            JsonObject o = new JsonObject();
            o.addProperty("picked", index - skipped);
            o.addProperty("skipped", skipped);
            o.add("inventory", JsonUtil.GSON.toJsonTree(rtCounts()));
            done(o);
            return Status.DONE;
        }

        private JsonObject rtCounts() {
            JsonObject o = new JsonObject();
            if (mc.player == null) {
                return o;
            }
            for (var stack : mc.player.getInventory().items) {
                if (!stack.isEmpty()) {
                    String id = JsonUtil.itemId(stack);
                    o.addProperty(id, o.has(id) ? o.get(id).getAsInt() + stack.getCount() : stack.getCount());
                }
            }
            return o;
        }
    }

    final class AttackTask extends Task {
        private final JsonObject a;
        private int ticks;

        AttackTask(JsonObject a) {
            super("attack");
            this.a = a;
        }

        @Override
        Status tick() {
            if (mc.player == null || mc.level == null || mc.gameMode == null) {
                return Status.FAILED;
            }
            int id = a.has("entity") ? a.get("entity").getAsInt() : -1;
            net.minecraft.world.entity.Entity entity = id >= 0 ? mc.level.getEntity(id) : null;
            if (entity == null) {
                entity = nearestEntity(a.has("type") ? a.get("type").getAsString() : null);
            }
            if (entity == null) {
                reason = "no matching entity nearby";
                return Status.FAILED;
            }
            double dist = mc.player.distanceTo(entity);
            if (dist > 3.2) {
                actions.lookAt(entity.getEyePosition());
            } else {
                mc.gameMode.attack(mc.player, entity);
                mc.player.swing(InteractionHand.MAIN_HAND);
                JsonObject o = new JsonObject();
                o.addProperty("entity", entity.getId());
                o.addProperty("type", JsonUtil.name(net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES
                        .getKey(entity.getType())));
                done(o);
                return Status.DONE;
            }
            if (++ticks > 60) {
                reason = "target moved out of reach";
                return Status.FAILED;
            }
            return Status.RUNNING;
        }

        private net.minecraft.world.entity.Entity nearestEntity(String type) {
            net.minecraft.world.entity.Entity best = null;
            double bestDist = 6.0 * 6.0;
            for (net.minecraft.world.entity.Entity entity : mc.level.entitiesForRendering()) {
                if (entity == mc.player) {
                    continue;
                }
                if (type != null) {
                    String id = JsonUtil.name(net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES
                            .getKey(entity.getType()));
                    if (!id.equals(type) && !id.endsWith(":" + type)) {
                        continue;
                    }
                }
                double d = mc.player.distanceToSqr(entity);
                if (d < bestDist) {
                    bestDist = d;
                    best = entity;
                }
            }
            return best;
        }
    }

    final class OpenTask extends Task {
        private final BlockPos pos;
        private final PathFollower follower = new PathFollower(actions);
        private int ticks;
        private boolean used;

        OpenTask(BlockPos pos) {
            super("open");
            if (pos == null) {
                throw new BridgeException("open needs x, y, z");
            }
            this.pos = pos;
        }

        @Override
        Status tick() {
            if (mc.player == null || mc.level == null || mc.gameMode == null) {
                return Status.FAILED;
            }
            double dist = Math.sqrt(mc.player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
            if (dist > 3.6 && !used) {
                if (follower.goal() == null) {
                    follower.start(pos, 2.6, true);
                }
                if (follower.tick(mc)) {
                    follower.stop(mc);
                }
                return Status.RUNNING;
            }
            if (!used) {
                actions.releaseAll();
                BlockState state = mc.level.getBlockState(pos);
                Direction face = Direction.getNearest(mc.player.getX() - pos.getX(),
                        mc.player.getEyeY() - pos.getY() - 0.5, mc.player.getZ() - pos.getZ()).getOpposite();
                actions.lookAt(pos, face);
                Vec3 hit = Vec3.atCenterOf(pos).add(face.getStepX() * 0.5, face.getStepY() * 0.5,
                        face.getStepZ() * 0.5);
                mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND,
                        new BlockHitResult(hit, face, pos, false));
                used = true;
                ticks = 0;
                return Status.RUNNING;
            }
            if (mc.screen instanceof AbstractContainerScreen<?>) {
                JsonObject o = new JsonObject();
                o.add("screen", ui.snapshot());
                done(o);
                return Status.DONE;
            }
            if (++ticks > 60) {
                reason = "screen did not open (is this block interactive?)";
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
    }

    final class WaitTask extends Task {
        private final int ticks;
        private int elapsed;

        WaitTask(int ticks) {
            super("wait");
            this.ticks = Math.max(1, Math.min(ticks, 2400));
        }

        @Override
        Status tick() {
            if (++elapsed >= ticks) {
                return Status.DONE;
            }
            return Status.RUNNING;
        }
    }

    /** Crafts one recipe using the vanilla 2x2 grid or a nearby crafting table. */
    final class CraftTask extends Task {
        enum Phase {APPROACH, OPEN, WAIT_SCREEN, GRID, PLACE, VERIFY, TAKE, CLEANUP, FINISHED}

        private final JsonObject a;
        private Phase phase = Phase.GRID;
        private RecipeBook.Entry entry;
        private int times;
        private int timesLeft;
        private BlockPos table;
        private PathFollower follower = new PathFollower(actions);
        private AbstractContainerScreen<?> screen;
        private int gridStart;
        private int gridCols;
        private int resultSlot;
        private List<String> cells = new ArrayList<>();
        private int cell;
        private int sourceSlot = -1;
        private String sourceItem;
        private int wait;
        private int crafted;
        private int attempts;
        private boolean openedTable;

        CraftTask(JsonObject a) {
            super("craft");
            this.a = a;
        }

        @Override
        void start() {
            if (!a.has("recipe")) {
                throw new BridgeException("craft needs a recipe id (see /v1/recipes?q=...)");
            }
            String recipeId = a.get("recipe").getAsString();
            entry = recipes.entry(recipeId);
            if (entry == null) {
                throw new BridgeException("unknown recipe '" + recipeId + "'");
            }
            times = Math.max(1, Math.min(a.has("times") ? a.get("times").getAsInt() : 1, 256));
            timesLeft = times;
            if (a.has("table")) {
                table = readPos(a);
            }
            if (table == null && (entry.width > 2 || entry.height > 2 || a.has("use_table") && a.get("use_table").getAsBoolean())) {
                JsonArray found = world.find("minecraft:crafting_table", 8, 1);
                if (!found.isEmpty()) {
                    JsonObject p = found.get(0).getAsJsonObject().getAsJsonObject("pos");
                    table = new BlockPos(p.get("x").getAsInt(), p.get("y").getAsInt(), p.get("z").getAsInt());
                } else {
                    throw new BridgeException("this is a 3x3 recipe and no crafting table is within 8 blocks");
                }
            }
            if (table != null && !(mc.screen instanceof AbstractContainerScreen<?>)) {
                phase = Phase.APPROACH;
            } else if (table == null && !(mc.screen instanceof AbstractContainerScreen<?>)) {
                mc.setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(mc.player));
                phase = Phase.WAIT_SCREEN;
            } else {
                adoptScreen();
            }
            if (cells.isEmpty() && phase != Phase.APPROACH && phase != Phase.OPEN) {
                buildCells();
            }
        }

        private void adoptScreen() {
            if (mc.screen instanceof AbstractContainerScreen<?> acs) {
                screen = acs;
                AbstractContainerMenu menu = acs.getMenu();
                if (menu instanceof InventoryMenu) {
                    gridStart = 1;
                    gridCols = 2;
                    resultSlot = 0;
                } else if (menu instanceof CraftingMenu) {
                    gridStart = 1;
                    gridCols = 3;
                    resultSlot = 0;
                } else {
                    String name = menu.getClass().getName().toLowerCase();
                    if (name.contains("craft") && menu.slots.size() >= 10) {
                        gridStart = 1;
                        gridCols = 3;
                        resultSlot = 0;
                    } else {
                        throw new BridgeException("the open menu does not look like a crafting grid ("
                                + menu.getClass().getName() + ")");
                    }
                }
                phase = Phase.GRID;
            }
        }

        private void buildCells() {
            cells.clear();
            java.util.Map<String, Integer> counts = recipes.inventoryCounts();
            int width = entry.width > 0 ? entry.width : 2;
            int height = entry.height > 0 ? entry.height : Math.min(3, Math.max(1, entry.ingredients.size()));
            if (entry.width <= 0) {
                for (List<String> ing : entry.ingredients) {
                    if (!ing.isEmpty()) {
                        cells.add(pick(ing, counts));
                    }
                }
                if (cells.size() > gridCols * gridCols) {
                    throw new BridgeException("recipe has too many ingredients for the grid");
                }
                return;
            }
            for (int row = 0; row < height; row++) {
                for (int col = 0; col < width; col++) {
                    int idx = row * width + col;
                    if (idx < entry.ingredients.size() && !entry.ingredients.get(idx).isEmpty()) {
                        cells.add(pick(entry.ingredients.get(idx), counts));
                    } else {
                        cells.add("");
                    }
                }
            }
        }

        private String pick(List<String> alternatives, java.util.Map<String, Integer> counts) {
            String chosen = alternatives.get(0);
            int best = -1;
            for (String alternative : alternatives) {
                int have = counts.getOrDefault(alternative, 0);
                if (have > best) {
                    best = have;
                    chosen = alternative;
                }
            }
            return chosen;
        }

        private int gridSlotForCell(int c) {
            int row = c / gridCols;
            int col = c % gridCols;
            return gridStart + row * gridCols + col;
        }

        @Override
        Status tick() {
            if (mc.player == null || mc.level == null || mc.gameMode == null) {
                return Status.FAILED;
            }
            return switch (phase) {
                case APPROACH -> tickApproach();
                case OPEN -> tickOpen();
                case WAIT_SCREEN -> tickWaitScreen();
                case GRID -> tickGrid();
                case PLACE -> tickPlace();
                case VERIFY -> tickVerify();
                case TAKE -> tickTake();
                case CLEANUP -> tickCleanup();
                case FINISHED -> Status.DONE;
            };
        }

        private Status tickApproach() {            if (follower.goal() == null) {
                follower.start(table, 2.6, true);
            }
            if (follower.tick(mc)) {
                follower.stop(mc);
                phase = Phase.OPEN;
            }
            return Status.RUNNING;
        }

        private Status tickWaitScreen() {
            if (mc.screen instanceof AbstractContainerScreen<?>) {
                adoptScreen();
                buildCells();
                return Status.RUNNING;
            }
            if (++wait > 20) {
                reason = "could not open the player inventory";
                return Status.FAILED;
            }
            return Status.RUNNING;
        }

        private Status tickOpen() {
            if (mc.screen instanceof AbstractContainerScreen<?>) {
                adoptScreen();
                buildCells();
                return Status.RUNNING;
            }
            if (!openedTable) {
                actions.lookAt(table, Direction.UP);
                actions.useOn(table, Direction.UP);
                openedTable = true;
                wait = 0;
                return Status.RUNNING;
            }
            if (++wait > 60) {
                reason = "could not open the crafting table";
                return Status.FAILED;
            }
            return Status.RUNNING;
        }

        private Status tickGrid() {
            if (!(mc.screen instanceof AbstractContainerScreen<?>)) {
                reason = "crafting screen closed unexpectedly";
                return Status.FAILED;
            }
            AbstractContainerMenu menu = screen.getMenu();
            if (menu.slots.size() <= gridStart + gridCols * gridCols) {
                reason = "unexpected crafting menu layout";
                return Status.FAILED;
            }
            // Make sure each cell matches, one click per tick.
            for (int c = 0; c < cells.size(); c++) {
                String needed = cells.get(c);
                int slot = gridSlotForCell(c);
                ItemStack current = menu.slots.get(slot).getItem();
                if (needed.isEmpty()) {
                    if (!current.isEmpty()) {
                        ui.clickSlot(slot, 0, "shift_left");
                        return Status.RUNNING;
                    }
                    continue;
                }
                if (!JsonUtil.itemId(current).equals(needed)) {
                    cell = c;
                    phase = Phase.PLACE;
                    return tickPlace();
                }
            }
            phase = Phase.VERIFY;
            wait = 0;
            return Status.RUNNING;
        }

        private Status tickPlace() {
            if (!(mc.screen instanceof AbstractContainerScreen<?>)) {
                reason = "crafting screen closed";
                return Status.FAILED;
            }
            AbstractContainerMenu menu = screen.getMenu();
            String needed = cells.get(cell);
            int target = gridSlotForCell(cell);
            ItemStack carried = menu.getCarried();
            if (carried.isEmpty()) {
                if (sourceSlot < 0) {
                    sourceSlot = findSource(menu, needed);
                    if (sourceSlot < 0) {
                        reason = "missing ingredient '" + needed + "' in the inventory";
                        return Status.FAILED;
                    }
                    sourceItem = needed;
                    ui.clickSlot(sourceSlot, 0, "left");
                    return Status.RUNNING;
                }
                // Cursor should be full now; place one.
                if (!JsonUtil.itemId(carried).equals(needed) && !sourceItem.equals(needed)) {
                    sourceSlot = -1;
                    return Status.RUNNING;
                }
            }
            if (carried.isEmpty()) {
                sourceSlot = findSource(menu, needed);
                if (sourceSlot < 0) {
                    reason = "missing ingredient '" + needed + "'";
                    return Status.FAILED;
                }
                sourceItem = needed;
                ui.clickSlot(sourceSlot, 0, "left");
                return Status.RUNNING;
            }
            if (!JsonUtil.itemId(carried).equals(needed)) {
                // Put the wrong stack back where it came from.
                if (sourceSlot >= 0) {
                    ui.clickSlot(sourceSlot, 0, "left");
                    sourceSlot = -1;
                }
                return Status.RUNNING;
            }
            ui.clickSlot(target, 1, "right");
            if (!menu.getCarried().isEmpty()) {
                ui.clickSlot(sourceSlot, 0, "left");
            }
            sourceSlot = -1;
            phase = Phase.GRID;
            return Status.RUNNING;
        }

        private int findSource(AbstractContainerMenu menu, String item) {
            for (int i = 0; i < menu.slots.size(); i++) {
                if (i >= gridStart && i < gridStart + gridCols * gridCols) {
                    continue;
                }
                if (i == resultSlot) {
                    continue;
                }
                Slot slot = menu.slots.get(i);
                if (slot.isActive() && JsonUtil.itemId(slot.getItem()).equals(item)) {
                    return i;
                }
            }
            return -1;
        }

        private Status tickVerify() {
            if (!(mc.screen instanceof AbstractContainerScreen<?>)) {
                reason = "crafting screen closed";
                return Status.FAILED;
            }
            AbstractContainerMenu menu = screen.getMenu();
            ItemStack result = menu.slots.get(resultSlot).getItem();
            if (!result.isEmpty()) {
                phase = Phase.TAKE;
                return Status.RUNNING;
            }
            if (++attempts > 1 && attempts < 3) {
                // Try mirroring the pattern (shaped recipes are directional).
                mirrorCells();
                attempts++;
                phase = Phase.GRID;
                wait = 0;
                return Status.RUNNING;
            }
            if (++wait > 40) {
                reason = "the grid does not match the recipe (ingredients placed: " + cells + ")";
                return Status.FAILED;
            }
            return Status.RUNNING;
        }

        private void mirrorCells() {
            if (entry.width <= 1) {
                return;
            }
            List<String> mirrored = new ArrayList<>();
            int height = entry.height > 0 ? entry.height : Math.min(3, Math.max(1, entry.ingredients.size()));
            for (int row = 0; row < height; row++) {
                for (int col = entry.width - 1; col >= 0; col--) {
                    int idx = row * entry.width + col;
                    mirrored.add(idx < cells.size() ? cells.get(idx) : "");
                }
            }
            cells = mirrored;
        }

        private Status tickTake() {
            AbstractContainerMenu menu = screen.getMenu();
            if (menu.slots.get(resultSlot).getItem().isEmpty()) {
                phase = Phase.GRID;
                return Status.RUNNING;
            }
            ui.clickSlot(resultSlot, 0, "shift_left");
            crafted++;
            timesLeft--;
            wait = 0;
            if (timesLeft <= 0) {
                phase = Phase.CLEANUP;
            } else {
                phase = Phase.GRID;
            }
            return Status.RUNNING;
        }

        private Status tickCleanup() {
            if (!(mc.screen instanceof AbstractContainerScreen<?>)) {
                JsonObject o = new JsonObject();
                o.addProperty("recipe", entry.id);
                o.addProperty("crafted", crafted);
                done(o);
                return Status.DONE;
            }
            AbstractContainerMenu menu = screen.getMenu();
            for (int i = gridStart; i < gridStart + gridCols * gridCols; i++) {
                if (!menu.slots.get(i).getItem().isEmpty()) {
                    ui.clickSlot(i, 0, "shift_left");
                    return Status.RUNNING;
                }
            }
            JsonObject o = new JsonObject();
            o.addProperty("recipe", entry.id);
            o.addProperty("crafted", crafted);
            o.addProperty("times", times);
            done(o);
            phase = Phase.FINISHED;
            return Status.DONE;
        }
    }
}
