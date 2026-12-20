package cc.onlymodels.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Client-side world model: keeps a snapshot of every loaded 16^3 section around the player,
 * diffs it a few sections per tick and turns the differences into "block placed / broken" events.
 *
 * <p>Only loaded chunks are visible to a client, which is exactly what the player sees.</p>
 */
public final class WorldView {
    private static final String AIR = "minecraft:air";

    private final Minecraft mc;
    private final EventLog events;
    private final Map<Long, SectionSnap> sections = new HashMap<>();
    private final List<Long> order = new ArrayList<>();
    private final Set<Long> wanted = new HashSet<>();

    private Object dimension;
    private ChunkPos lastChunk;
    private int cursor;
    private int refreshTicks;
    private int changes;
    private long lastSweepMs;

    private JsonObject counts = new JsonObject();
    private JsonArray interesting = new JsonArray();
    private int interestingTotal;
    private int trackedSections;

    public WorldView(Minecraft mc, EventLog events) {
        this.mc = mc;
        this.events = events;
    }

    public void tick() {
        if (mc.level == null || mc.player == null) {
            return;
        }
        if (dimension != mc.level.dimension()) {
            dimension = mc.level.dimension();
            sections.clear();
            order.clear();
            wanted.clear();
            counts = new JsonObject();
            interesting = new JsonArray();
            cursor = 0;
            lastChunk = null;
        }
        if (lastChunk == null || !lastChunk.equals(mc.player.chunkPosition()) || refreshTicks++ > 40) {
            rebuildOrder();
        }
        int budget = Math.max(1, AgentConfig.SECTIONS_PER_TICK.get());
        for (int i = 0; i < budget && !order.isEmpty(); i++) {
            if (cursor >= order.size()) {
                cursor = 0;
                recomputeIndexes();
            }
            Long key = order.get(cursor++);
            scan(key);
        }
        trackedSections = sections.size();
    }

    private void rebuildOrder() {
        if (mc.level == null || mc.player == null) {
            return;
        }
        refreshTicks = 0;
        lastChunk = mc.player.chunkPosition();
        int radius = AgentConfig.RADIUS.get();
        int chunkRadius = Math.max(1, (radius + 15) / 16);
        int cx = lastChunk.x;
        int cz = lastChunk.z;
        int min = mc.level.getMinSection();
        int max = mc.level.getMaxSection();
        BlockPos center = mc.player.blockPosition();
        List<Long> next = new ArrayList<>();
        wanted.clear();
        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                if (!mc.level.hasChunk(cx + dx, cz + dz)) {
                    continue;
                }
                for (int sy = min; sy < max; sy++) {
                    long key = SectionPos.asLong(cx + dx, sy, cz + dz);
                    next.add(key);
                    wanted.add(key);
                }
            }
        }
        next.sort(Comparator.comparingLong(k -> {
            SectionPos p = SectionPos.of(k);
            double px = p.minBlockX() + 8.0 - center.getX();
            double py = p.minBlockY() + 8.0 - center.getY();
            double pz = p.minBlockZ() + 8.0 - center.getZ();
            return (long) ((px * px + py * py * 2 + pz * pz) * 100);
        }));
        order.clear();
        order.addAll(next);
        cursor = 0;
        sections.keySet().removeIf(k -> !wanted.contains(k));
    }

    private void scan(long key) {
        if (mc.level == null) {
            return;
        }
        SectionPos pos = SectionPos.of(key);
        LevelChunk chunk = mc.level.getChunk(pos.x(), pos.z());
        int index = pos.y() - mc.level.getMinSection();
        if (index < 0 || index >= chunk.getSectionsCount()) {
            return;
        }
        LevelChunkSection section = chunk.getSection(index);
        SectionSnap snap = sections.computeIfAbsent(key, k -> new SectionSnap());
        boolean first = !snap.initial;
        BlockPos.MutableBlockPos mut = new BlockPos.MutableBlockPos();
        int nonAir = 0;
        int ox = pos.minBlockX();
        int oy = pos.minBlockY();
        int oz = pos.minBlockZ();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int i = (y << 8) | (z << 4) | x;
                    BlockState state = section.getBlockState(x, y, z);
                    BlockState old = snap.states[i];
                    if (state != old) {
                        snap.states[i] = state;
                        if (!first) {
                            mutated(events, mut.set(ox + x, oy + y, oz + z), old, state);
                        }
                    }
                    if (!state.isAir()) {
                        nonAir++;
                    }
                }
            }
        }
        snap.nonAir = nonAir;
        snap.initial = true;
        long now = System.currentTimeMillis();
        if (now - lastSweepMs > 2500 && cursor >= order.size() - 1) {
            lastSweepMs = now;
            recomputeIndexes();
        }
    }

    private void mutated(EventLog log, BlockPos pos, BlockState old, BlockState now) {
        String oldId = JsonUtil.blockId(old);
        String nowId = JsonUtil.blockId(now);
        if (oldId.equals(nowId)) {
            return;
        }
        String kind;
        if (oldId.equals(AIR)) {
            kind = "placed";
        } else if (nowId.equals(AIR)) {
            kind = "broken";
        } else {
            kind = "replaced";
        }
        JsonObject data = new JsonObject();
        data.add("pos", JsonUtil.pos(pos));
        data.addProperty("old", oldId);
        data.addProperty("new", nowId);
        data.addProperty("kind", kind);
        data.addProperty("actor", actor(pos));
        log.add("block", data);
        changes++;
    }

    private String actor(BlockPos pos) {
        if (mc.player == null) {
            return "unknown";
        }
        double d = Math.sqrt(mc.player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
        return d < 6.0 ? "self" : "unknown";
    }

    private void recomputeIndexes() {
        List<Count> list = new ArrayList<>();
        Map<String, Integer> map = new HashMap<>();
        List<Interesting> near = new ArrayList<>();
        int radius = AgentConfig.RADIUS.get();
        int radiusSq = radius * radius;
        BlockPos center = mc.player == null ? BlockPos.ZERO : mc.player.blockPosition();
        for (Map.Entry<Long, SectionSnap> entry : sections.entrySet()) {
            SectionSnap snap = entry.getValue();
            if (snap.nonAir == 0) {
                continue;
            }
            SectionPos sp = SectionPos.of(entry.getKey());
            int ox = sp.minBlockX();
            int oy = sp.minBlockY();
            int oz = sp.minBlockZ();
            for (int i = 0; i < 4096; i++) {
                BlockState state = snap.states[i];
                if (state == null || state.isAir()) {
                    continue;
                }
                String id = JsonUtil.blockId(state);
                map.merge(id, 1, Integer::sum);
                if (!interestingFilter(state, id)) {
                    continue;
                }
                int x = ox + (i & 15);
                int y = oy + (i >> 8);
                int z = oz + ((i >> 4) & 15);
                double dsq = (x - center.getX()) * (x - center.getX())
                        + (y - center.getY()) * (y - center.getY())
                        + (z - center.getZ()) * (z - center.getZ());
                if (dsq <= radiusSq) {
                    near.add(new Interesting(x, y, z, id, dsq, classify(id)));
                }
            }
        }
        list.sort(Comparator.comparingInt(Count::count).reversed());
        JsonObject counts = new JsonObject();
        int shown = 0;
        for (Count c : list) {
            if (shown++ >= 60) {
                break;
            }
            counts.addProperty(c.id(), c.count());
        }
        near.sort(Comparator.comparingDouble(Interesting::distSq));
        JsonArray interesting = new JsonArray();
        int limit = 200;
        for (int i = 0; i < near.size() && i < limit; i++) {
            Interesting it = near.get(i);
            JsonObject o = new JsonObject();
            o.add("pos", JsonUtil.pos(new BlockPos(it.x(), it.y(), it.z())));
            o.addProperty("block", it.id());
            o.addProperty("kind", it.kind());
            o.addProperty("distance", JsonUtil.round(Math.sqrt(it.distSq())));
            BlockEntity be = mc.level == null ? null : mc.level.getBlockEntity(new BlockPos(it.x(), it.y(), it.z()));
            if (be != null) {
                o.addProperty("block_entity", JsonUtil.name(ForgeRegistries.BLOCK_ENTITY_TYPES.getKey(be.getType())));
            }
            interesting.add(o);
        }
        this.counts = counts;
        this.interesting = interesting;
        this.interestingTotal = near.size();
    }

    private boolean interestingFilter(BlockState state, String id) {
        if (state.hasBlockEntity()) {
            return true;
        }
        if (!AgentConfig.BLOCK_FILTER_STRICT.get()) {
            return false;
        }
        return false;
    }

    private static String classify(String id) {
        String s = id.toLowerCase();
        if (s.contains("chest") || s.contains("barrel") || s.contains("crate") || s.contains("cabinet")
                || s.contains("storage") || s.contains("terminal") || s.contains("grid") || s.contains("drive")
                || s.contains("interface") || s.contains("pattern") || s.contains("backpack") || s.contains("drawer")
                || s.contains("shulker") || s.contains("assembler") || s.contains("furnace") || s.contains("tank")
                || s.contains("hopper") || s.contains("silo") || s.contains("network")) {
            return "container_or_storage";
        }
        if (s.contains("machine") || s.contains("generator") || s.contains("crusher") || s.contains("smelter")
                || s.contains("pulverizer") || s.contains("compactor") || s.contains("infuser")
                || s.contains("enrich") || s.contains("centrifuge") || s.contains("press") || s.contains("mixer")
                || s.contains("reactor") || s.contains("mill") || s.contains("saw") || s.contains("fabricator")
                || s.contains("controller") || s.contains("port") || s.contains("energy") || s.contains("battery")
                || s.contains("capacitor") || s.contains("solar") || s.contains("wind") || s.contains("heat")) {
            return "machine_or_energy";
        }
        return "block_entity";
    }

    public JsonObject counts() {
        return counts;
    }

    public int interestingTotal() {
        return interestingTotal;
    }

    public JsonArray interesting() {
        return interesting;
    }

    public int trackedSections() {
        return trackedSections;
    }

    public int changes() {
        return changes;
    }

    public JsonObject raycast() {
        JsonObject o = new JsonObject();
        if (mc.hitResult == null) {
            o.addProperty("hit", "none");
            return o;
        }
        o.addProperty("hit", mc.hitResult.getType().name().toLowerCase());
        if (mc.hitResult instanceof net.minecraft.world.phys.BlockHitResult b) {
            o.add("pos", JsonUtil.pos(b.getBlockPos()));
            o.addProperty("block", JsonUtil.blockId(mc.level.getBlockState(b.getBlockPos())));
            o.addProperty("face", JsonUtil.direction(b.getDirection()));
        } else if (mc.hitResult instanceof net.minecraft.world.phys.EntityHitResult e) {
            o.addProperty("entity", e.getEntity().getId());
            o.addProperty("entity_type", JsonUtil.name(ForgeRegistries.ENTITY_TYPES.getKey(e.getEntity().getType())));
        }
        return o;
    }

    public JsonArray grid(BlockPos from, BlockPos to, int limit) {
        JsonArray out = new JsonArray();
        BlockPos min = new BlockPos(Math.min(from.getX(), to.getX()), Math.min(from.getY(), to.getY()),
                Math.min(from.getZ(), to.getZ()));
        BlockPos max = new BlockPos(Math.max(from.getX(), to.getX()), Math.max(from.getY(), to.getY()),
                Math.max(from.getZ(), to.getZ()));
        long volume = (long) (max.getX() - min.getX() + 1) * (max.getY() - min.getY() + 1)
                * (max.getZ() - min.getZ() + 1);
        if (volume > 32768) {
            throw new BridgeException("volume too large: " + volume + " blocks (max 32768)");
        }
        BlockPos.MutableBlockPos mut = new BlockPos.MutableBlockPos();
        BlockPos.betweenClosed(min, max).forEach(p -> {
            if (out.size() >= limit) {
                return;
            }
            BlockState state = mc.level.getBlockState(p);
            if (state.isAir()) {
                return;
            }
            JsonObject o = new JsonObject();
            o.add("pos", JsonUtil.pos(mut.set(p)));
            o.addProperty("id", JsonUtil.blockId(state));
            out.add(o);
        });
        return out;
    }

    public JsonArray find(String blockId, int radius, int limit) {
        JsonArray out = new JsonArray();
        BlockPos center = mc.player.blockPosition();
        int radiusSq = radius * radius;
        for (Map.Entry<Long, SectionSnap> entry : sections.entrySet()) {
            SectionSnap snap = entry.getValue();
            if (snap.nonAir == 0) {
                continue;
            }
            SectionPos sp = SectionPos.of(entry.getKey());
            for (int i = 0; i < 4096; i++) {
                BlockState st = snap.states[i];
                if (st == null || st.isAir() || !JsonUtil.blockId(st).equals(blockId)) {
                    continue;
                }
                int x = sp.minBlockX() + (i & 15);
                int y = sp.minBlockY() + (i >> 8);
                int z = sp.minBlockZ() + ((i >> 4) & 15);
                if (center.distSqr(new BlockPos(x, y, z)) > radiusSq) {
                    continue;
                }
                JsonObject o = new JsonObject();
                o.add("pos", JsonUtil.pos(new BlockPos(x, y, z)));
                o.addProperty("distance", JsonUtil.round(Math.sqrt(center.distSqr(new BlockPos(x, y, z)))));
                out.add(o);
                if (out.size() >= limit) {
                    return out;
                }
            }
        }
        return out;
    }

    public void reset() {
        dimension = null;
        sections.clear();
        order.clear();
        wanted.clear();
        cursor = 0;
        lastChunk = null;
        changes = 0;
    }

    private record Count(String id, int count) {
    }

    private record Interesting(int x, int y, int z, String id, double distSq, String kind) {
    }

    private static final class SectionSnap {
        final BlockState[] states = new BlockState[4096];
        boolean initial;
        int nonAir;
    }
}
