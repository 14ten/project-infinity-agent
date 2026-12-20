package cc.onlymodels.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.registries.ForgeRegistries;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The client already receives every recipe of the pack (that is how JEI works without server side
 * plugins). We index all of them, which gives the agent the full recipe book of the modpack.
 */
public final class RecipeBook {
    private final Minecraft mc;
    private final List<Entry> entries = new ArrayList<>();
    private final Map<String, Entry> byId = new HashMap<>();
    private final Map<String, List<Entry>> byOutput = new HashMap<>();
    private final Map<String, List<Entry>> byUse = new HashMap<>();
    private final Map<String, JsonObject> itemCache = new HashMap<>();
    private long builtAt;

    public RecipeBook(Minecraft mc) {
        this.mc = mc;
    }

    public boolean ready() {
        return builtAt > 0;
    }

    public long builtAt() {
        return builtAt;
    }

    public int size() {
        return entries.size();
    }

    public void rebuild() {
        entries.clear();
        byId.clear();
        byOutput.clear();
        byUse.clear();
        if (mc.level == null) {
            return;
        }
        RecipeManager manager = mc.level.getRecipeManager();
        Collection<Recipe<?>> all = manager.getRecipes();
        List<Recipe<?>> sorted = new ArrayList<>(all);
        sorted.sort(Comparator.comparing(r -> r.getId().toString()));
        for (Recipe<?> recipe : sorted) {
            try {
                Entry entry = build(recipe);
                entries.add(entry);
                byId.put(entry.id, entry);
                byOutput.computeIfAbsent(entry.outputId, k -> new ArrayList<>()).add(entry);
                Set<String> used = new LinkedHashSet<>();
                for (List<String> alternatives : entry.ingredients) {
                    used.addAll(alternatives);
                }
                for (String item : used) {
                    byUse.computeIfAbsent(item, k -> new ArrayList<>()).add(entry);
                }
            } catch (Throwable ignored) {
                // A broken modded recipe must never kill the index.
            }
        }
        builtAt = entries.isEmpty() ? 0 : System.currentTimeMillis();
        dumpAsync();
    }

    private Entry build(Recipe<?> recipe) {
        String id = JsonUtil.name(recipe.getId());
        String type = JsonUtil.name(ForgeRegistries.RECIPE_TYPES.getKey(recipe.getType()));
        String serializer = JsonUtil.name(ForgeRegistries.RECIPE_SERIALIZERS.getKey(recipe.getSerializer()));
        ItemStack output = recipe.getResultItem(mc.level.registryAccess());
        List<List<String>> ingredients = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();
        for (Ingredient ingredient : recipe.getIngredients()) {
            List<String> alternatives = new ArrayList<>();
            if (ingredient != null && !ingredient.isEmpty()) {
                for (ItemStack stack : ingredient.getItems()) {
                    if (!stack.isEmpty()) {
                        String item = JsonUtil.itemId(stack);
                        if (!alternatives.contains(item)) {
                            alternatives.add(item);
                        }
                    }
                }
            }
            ingredients.add(alternatives);
            counts.add(1);
        }
        int width = 0;
        int height = 0;
        if (recipe instanceof ShapedRecipe shaped) {
            width = shaped.getWidth();
            height = shaped.getHeight();
        }
        JsonObject json = new JsonObject();
        json.addProperty("id", id);
        json.addProperty("type", type);
        json.addProperty("serializer", serializer);
        json.addProperty("output", JsonUtil.itemId(output));
        json.addProperty("output_count", output.isEmpty() ? 0 : output.getCount());
        if (!output.isEmpty()) {
            json.addProperty("output_name", output.getHoverName().getString());
        }
        if (width > 0) {
            json.addProperty("width", width);
            json.addProperty("height", height);
        }
        if (!recipe.getGroup().isEmpty()) {
            json.addProperty("group", recipe.getGroup());
        }
        if (recipe.isSpecial()) {
            json.addProperty("special", true);
        }
        JsonArray ing = new JsonArray();
        for (List<String> alternatives : ingredients) {
            JsonArray a = new JsonArray();
            alternatives.forEach(a::add);
            ing.add(a);
        }
        json.add("ingredients", ing);
        if (width > 0 && height > 0) {
            JsonArray grid = new JsonArray();
            for (int row = 0; row < height; row++) {
                JsonArray r = new JsonArray();
                for (int col = 0; col < width; col++) {
                    int idx = row * width + col;
                    if (idx < ingredients.size() && !ingredients.get(idx).isEmpty()) {
                        r.add(ingredients.get(idx).get(0));
                    } else {
                        r.add("");
                    }
                }
                grid.add(r);
            }
            json.add("grid", grid);
        }
        return new Entry(id, type, ingredients, JsonUtil.itemId(output),
                output.isEmpty() ? 0 : output.getCount(), width, height, recipe, json);
    }

    public Entry entry(String id) {
        Entry entry = byId.get(normalize(id));
        return entry == null ? byId.get(id) : entry;
    }

    public JsonObject get(String id) {
        Entry entry = entry(id);
        return entry == null ? null : entry.json;
    }

    public JsonArray search(String query, int limit, String typeFilter, String outputFilter) {
        JsonArray out = new JsonArray();
        String q = query == null ? "" : query.toLowerCase();
        String[] tokens = q.isBlank() ? new String[0] : q.split("\\s+");
        for (Entry entry : entries) {
            if (out.size() >= limit) {
                break;
            }
            if (typeFilter != null && !typeFilter.isBlank() && !entry.type.equals(normalize(typeFilter))) {
                continue;
            }
            if (outputFilter != null && !outputFilter.isBlank() && !entry.outputId.equals(normalize(outputFilter))) {
                continue;
            }
            boolean match = true;
            for (String token : tokens) {
                if (!entry.haystack.contains(token)) {
                    match = false;
                    break;
                }
            }
            if (match) {
                out.add(entry.json);
            }
        }
        return out;
    }

    public JsonArray uses(String itemId) {
        JsonArray out = new JsonArray();
        List<Entry> list = byUse.get(normalize(itemId));
        if (list != null) {
            int i = 0;
            for (Entry entry : list) {
                if (i++ >= 50) {
                    break;
                }
                out.add(entry.json);
            }
        }
        return out;
    }

    public JsonArray producedBy(String itemId) {
        JsonArray out = new JsonArray();
        List<Entry> list = byOutput.get(normalize(itemId));
        if (list != null) {
            for (Entry entry : list) {
                out.add(entry.json);
            }
        }
        return out;
    }

    public JsonArray craftable(int limit) {
        Map<String, Integer> inventory = inventoryCounts();
        JsonArray out = new JsonArray();
        for (Entry entry : entries) {
            if (out.size() >= limit) {
                break;
            }
            int crafts = maxCrafts(entry, inventory);
            if (crafts > 0) {
                JsonObject o = new JsonObject();
                o.addProperty("id", entry.id);
                o.addProperty("output", entry.outputId);
                o.addProperty("output_count", entry.outputCount);
                o.addProperty("crafts", crafts);
                out.add(o);
            }
        }
        return out;
    }

    public Map<String, Integer> inventoryCounts() {
        Map<String, Integer> counts = new HashMap<>();
        if (mc.player == null) {
            return counts;
        }
        addCounts(counts, mc.player.getInventory().items);
        addCounts(counts, mc.player.getInventory().offhand);
        addCounts(counts, mc.player.getInventory().armor);
        return counts;
    }

    private void addCounts(Map<String, Integer> counts, List<ItemStack> stacks) {
        for (ItemStack stack : stacks) {
            if (!stack.isEmpty()) {
                counts.merge(JsonUtil.itemId(stack), stack.getCount(), Integer::sum);
            }
        }
    }

    public int maxCrafts(Entry entry, Map<String, Integer> inventory) {
        if (entry.outputCount <= 0) {
            return 0;
        }
        int crafts = Integer.MAX_VALUE;
        Map<String, Integer> needed = new HashMap<>();
        for (List<String> alternatives : entry.ingredients) {
            if (alternatives.isEmpty()) {
                continue;
            }
            String key = String.join("|", alternatives);
            needed.merge(key, 1, Integer::sum);
        }
        for (Map.Entry<String, Integer> need : needed.entrySet()) {
            int available = 0;
            for (String alternative : need.getKey().split("\\|")) {
                available += inventory.getOrDefault(alternative, 0);
            }
            crafts = Math.min(crafts, available / need.getValue());
        }
        return crafts == Integer.MAX_VALUE ? 0 : crafts;
    }

    /** Recursive crafting plan, best effort. Never recurses more than {@code depth} levels. */
    public JsonObject plan(String itemId, int count, int depth) {
        Map<String, Integer> inventory = inventoryCounts();
        return planNode(normalize(itemId), count, depth, inventory, new LinkedHashSet<>());
    }

    private JsonObject planNode(String item, int need, int depth, Map<String, Integer> inventory,
                                Set<String> visiting) {
        JsonObject node = new JsonObject();
        node.addProperty("item", item);
        node.addProperty("need", need);
        int have = inventory.getOrDefault(item, 0);
        node.addProperty("have", have);
        if (have >= need) {
            node.addProperty("status", "have");
            return node;
        }
        List<Entry> recipes = byOutput.get(item);
        if (recipes == null || recipes.isEmpty() || depth <= 0 || visiting.contains(item)) {
            node.addProperty("status", have > 0 ? "partial" : "missing");
            node.addProperty("missing", need - have);
            return node;
        }
        visiting.add(item);
        Entry best = null;
        int bestCrafts = 0;
        for (Entry entry : recipes) {
            if (entry.outputCount <= 0) {
                continue;
            }
            int crafts = maxCrafts(entry, inventory);
            if (crafts > bestCrafts) {
                best = entry;
                bestCrafts = crafts;
            }
        }
        if (best == null) {
            best = recipes.get(0);
        }
        int crafts = (int) Math.ceil((need - have) / (double) Math.max(1, best.outputCount));
        node.addProperty("status", "craft");
        node.addProperty("recipe", best.id);
        node.addProperty("crafts", crafts);
        JsonArray children = new JsonArray();
        Map<String, Integer> needed = new LinkedHashMap<>();
        for (List<String> alternatives : best.ingredients) {
            if (alternatives.isEmpty()) {
                continue;
            }
            String key = String.join("|", alternatives);
            needed.merge(key, 1, Integer::sum);
        }
        for (Map.Entry<String, Integer> req : needed.entrySet()) {
            String[] alternatives = req.getKey().split("\\|");
            String chosen = alternatives[0];
            int bestHave = -1;
            for (String alt : alternatives) {
                int h = inventory.getOrDefault(alt, 0);
                if (h > bestHave) {
                    bestHave = h;
                    chosen = alt;
                }
            }
            JsonObject child = planNode(chosen, req.getValue() * crafts, depth - 1, inventory, visiting);
            children.add(child);
        }
        visiting.remove(item);
        node.add("ingredients", children);
        return node;
    }

    public JsonArray items(String query, int limit) {
        JsonArray out = new JsonArray();
        String q = query == null ? "" : query.toLowerCase();
        for (Item item : ForgeRegistries.ITEMS.getValues()) {
            if (out.size() >= limit) {
                break;
            }
            String id = JsonUtil.name(BuiltInRegistries.ITEM.getKey(item));
            JsonObject cached = itemCache.get(id);
            if (cached == null) {
                ItemStack stack = new ItemStack(item);
                cached = new JsonObject();
                cached.addProperty("id", id);
                cached.addProperty("name", stack.getHoverName().getString());
                cached.addProperty("mod", JsonUtil.modOf(id));
                cached.addProperty("max_stack", stack.getMaxStackSize());
                if (stack.isDamageableItem()) {
                    cached.addProperty("max_damage", stack.getMaxDamage());
                }
                if (stack.getItem().isEdible()) {
                    cached.addProperty("food", true);
                }
                itemCache.put(id, cached);
            }
            if (q.isBlank() || cached.get("id").getAsString().toLowerCase().contains(q)
                    || cached.get("name").getAsString().toLowerCase().contains(q)) {
                out.add(cached);
            }
        }
        return out;
    }

    public JsonArray all() {
        JsonArray out = new JsonArray();
        entries.forEach(e -> out.add(e.json));
        return out;
    }

    public JsonArray categories() {
        Map<String, Integer> types = new HashMap<>();
        for (Entry entry : entries) {
            types.merge(entry.type, 1, Integer::sum);
        }
        JsonArray out = new JsonArray();
        types.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .forEach(e -> {
                    JsonObject o = new JsonObject();
                    o.addProperty("type", e.getKey());
                    o.addProperty("count", e.getValue());
                    out.add(o);
                });
        return out;
    }

    private void dumpAsync() {
        final JsonObject dump = new JsonObject();
        dump.addProperty("generated_at", System.currentTimeMillis());
        dump.addProperty("count", entries.size());
        dump.add("recipes", all());
        final String json = JsonUtil.GSON.toJson(dump);
        Thread thread = new Thread(() -> {
            try {
                Path dir = FMLPaths.CONFIGDIR.get().resolve("piagent");
                Files.createDirectories(dir);
                Files.writeString(dir.resolve("recipes.json"), json, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
            }
        }, "piagent-recipe-dump");
        thread.setDaemon(true);
        thread.start();
    }

    public JsonObject stats() {
        JsonObject o = new JsonObject();
        o.addProperty("recipes", entries.size());
        o.addProperty("built_at", builtAt);
        o.add("types", categories());
        return o;
    }

    private static String normalize(String id) {
        if (id == null) {
            return "minecraft:air";
        }
        return id.contains(":") ? id : "minecraft:" + id;
    }

    public static final class Entry {
        public final String id;
        public final String type;
        public final List<List<String>> ingredients;
        public final String outputId;
        public final int outputCount;
        public final int width;
        public final int height;
        public final Recipe<?> recipe;
        public final JsonObject json;
        public final String haystack;

        Entry(String id, String type, List<List<String>> ingredients, String outputId, int outputCount,
              int width, int height, Recipe<?> recipe, JsonObject json) {
            this.id = id;
            this.type = type;
            this.ingredients = ingredients;
            this.outputId = outputId;
            this.outputCount = outputCount;
            this.width = width;
            this.height = height;
            this.recipe = recipe;
            this.json = json;
            StringBuilder sb = new StringBuilder(id).append(' ').append(type).append(' ').append(outputId);
            if (json.has("output_name")) {
                sb.append(' ').append(json.get("output_name").getAsString());
            }
            for (List<String> alternatives : ingredients) {
                for (String item : alternatives) {
                    sb.append(' ').append(item);
                }
            }
            this.haystack = sb.toString().toLowerCase();
        }
    }
}
