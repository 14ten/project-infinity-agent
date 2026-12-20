package cc.onlymodels.piagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Pack knowledge shipped in the jar: mod guides, GUI semantics, quest book, tips. Everything is
 * also exposed as context so the agent starts with the pack's vocabulary instead of guessing.
 */
public final class KnowledgeBase {
    private final JsonArray mods = new JsonArray();
    private final JsonArray menus = new JsonArray();
    private final JsonArray tips = new JsonArray();
    private final JsonArray packRecipes = new JsonArray();
    private JsonObject pack = new JsonObject();
    private JsonObject questBook = new JsonObject();

    public void load() {
        clear(mods);
        clear(menus);
        clear(tips);
        clear(packRecipes);
        pack = new JsonObject();
        questBook = new JsonObject();
        readBuiltin("mods.json", json -> {
            if (json.isJsonArray()) {
                json.getAsJsonArray().forEach(mods::add);
            }
        });
        readBuiltin("menus.json", json -> {
            if (json.isJsonArray()) {
                json.getAsJsonArray().forEach(menus::add);
            }
        });
        readBuiltin("tips.json", json -> {
            if (json.isJsonArray()) {
                json.getAsJsonArray().forEach(tips::add);
            }
        });
        readBuiltin("pack.json", json -> {
            if (json.isJsonObject()) {
                pack = json.getAsJsonObject();
            }
        });
        readBuiltin("quests.json", json -> {
            if (json.isJsonObject()) {
                questBook = json.getAsJsonObject();
            }
        });
        readBuiltin("pack_recipes.json", json -> {
            if (json.isJsonObject() && json.getAsJsonObject().has("recipes")) {
                json.getAsJsonObject().getAsJsonArray("recipes").forEach(packRecipes::add);
            }
        });
        readOverrides();
    }

    private static void clear(JsonArray array) {
        while (array.size() > 0) {
            array.remove(0);
        }
    }

    private void readBuiltin(String name, java.util.function.Consumer<com.google.gson.JsonElement> consumer) {
        String path = "/assets/piagent/knowledge/" + name;
        try (InputStream stream = KnowledgeBase.class.getResourceAsStream(path)) {
            if (stream == null) {
                return;
            }
            String text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            consumer.accept(JsonParser.parseString(text));
        } catch (Throwable ignored) {
        }
    }

    private void readOverrides() {
        Path dir = FMLPaths.CONFIGDIR.get().resolve("piagent").resolve("knowledge");
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(p -> p.toString().endsWith(".json")).sorted().forEach(path -> {
                try {
                    JsonObject json = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8))
                            .getAsJsonObject();
                    if (json.has("mods")) {
                        json.getAsJsonArray("mods").forEach(mods::add);
                    }
                    if (json.has("menus")) {
                        json.getAsJsonArray("menus").forEach(menus::add);
                    }
                    if (json.has("tips")) {
                        json.getAsJsonArray("tips").forEach(tips::add);
                    }
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    public JsonObject pack() {
        return pack;
    }

    public JsonObject questBook() {
        return questBook;
    }

    public JsonArray mods() {
        return mods;
    }

    public JsonArray menus() {
        return menus;
    }

    public JsonArray tips() {
        return tips;
    }

    public JsonObject summary() {
        JsonObject o = new JsonObject();
        o.addProperty("mods", mods.size());
        o.addProperty("menus", menus.size());
        o.addProperty("tips", tips.size());
        o.addProperty("pack_recipes", packRecipes.size());
        o.add("pack", pack);
        JsonArray ids = new JsonArray();
        for (var mod : mods) {
            ids.add(String.valueOf(mod.getAsJsonObject().get("id").getAsString()));
        }
        o.add("mod_ids", ids);
        if (questBook.has("count")) {
            o.addProperty("quests", questBook.get("count").getAsInt());
        }
        return o;
    }

    public JsonArray search(String query, int limit) {
        String q = query == null ? "" : query.toLowerCase();
        JsonArray out = new JsonArray();
        for (var element : mods) {
            JsonObject mod = element.getAsJsonObject();
            String hay = mod.toString().toLowerCase();
            if (q.isBlank() || hay.contains(q)) {
                out.add(mod);
                if (out.size() >= limit) {
                    return out;
                }
            }
        }
        for (var element : menus) {
            JsonObject menu = element.getAsJsonObject();
            if (q.isBlank() || menu.toString().toLowerCase().contains(q)) {
                out.add(menu);
                if (out.size() >= limit) {
                    return out;
                }
            }
        }
        for (var element : tips) {
            JsonObject tip = element.getAsJsonObject();
            if (q.isBlank() || tip.toString().toLowerCase().contains(q)) {
                out.add(tip);
                if (out.size() >= limit) {
                    return out;
                }
            }
        }
        return out;
    }

    public JsonArray packRecipes(String query, int limit) {
        String q = query == null ? "" : query.toLowerCase();
        JsonArray out = new JsonArray();
        for (var element : packRecipes) {
            if (out.size() >= limit) {
                break;
            }
            JsonObject recipe = element.getAsJsonObject();
            if (q.isBlank() || recipe.toString().toLowerCase().contains(q)) {
                out.add(recipe);
            }
        }
        return out;
    }

    public JsonObject menuHints(String screenClass, String menuType) {
        String s = (screenClass + " " + menuType).toLowerCase();
        JsonArray matches = new JsonArray();
        for (var element : menus) {
            JsonObject menu = element.getAsJsonObject();
            String key = menu.has("match") ? menu.get("match").getAsString().toLowerCase() : "";
            if (!key.isBlank() && s.contains(key)) {
                matches.add(menu);
            }
        }
        JsonObject o = new JsonObject();
        o.add("matches", matches);
        return o;
    }
}
