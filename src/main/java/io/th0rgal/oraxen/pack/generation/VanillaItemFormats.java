package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static io.th0rgal.oraxen.pack.generation.AssetFormatTranslator.id;

/**
 * Vanilla routing at the 1.21.4 item-definition boundary. The lookup contains item IDs,
 * their model paths, sprite paths and tint values from format 46. It must work even on servers whose
 * Material enum predates those items. Keep animated and special renderers out of the
 * simple item/block lists, since their fallbacks need more than a single model.
 */
final class VanillaItemFormats {
    private static final Map<String, String> MODELS = new HashMap<>();
    private static final Map<String, String> TEXTURES = new HashMap<>();
    private static final JsonObject EGGS;
    private static final JsonObject COLORS;
    private static final Set<String> GRASS = Set.of("grass_block", "short_grass", "tall_grass", "fern", "large_fern");
    static {
        try (var stream = VanillaItemFormats.class.getResourceAsStream("/item-format-46.json")) {
            JsonObject data = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            for (JsonElement item : data.getAsJsonArray("items")) MODELS.put(item.getAsString(), "item/" + item.getAsString());
            for (JsonElement item : data.getAsJsonArray("blocks")) MODELS.put(item.getAsString(), "block/" + item.getAsString());
            data.getAsJsonObject("redirects").entrySet().forEach(entry -> MODELS.put(entry.getKey(), entry.getValue().getAsString()));
            for (JsonElement item : data.getAsJsonArray("block_textures")) TEXTURES.put(item.getAsString(), "block/" + item.getAsString());
            data.getAsJsonObject("texture_redirects").entrySet().forEach(entry -> TEXTURES.put(entry.getKey(), entry.getValue().getAsString()));
            EGGS = data.getAsJsonObject("eggs");
            COLORS = data.getAsJsonObject("colors");
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private VanillaItemFormats() {}

    static String modelPath(String name) {
        return MODELS.get(name);
    }

    static String texturePath(String name) {
        return TEXTURES.getOrDefault(name, "item/" + name);
    }

    static JsonObject fallback(String name) {
        if (name.equals("clock") || name.equals("compass") || name.equals("recovery_compass")) return dial(name);
        if (name.equals("light") || name.equals("bee_nest") || name.equals("beehive")) return blockState(name);
        if (name.equals("brush")) {
            JsonObject brush = model("item/brush");
            JsonObject dispatch = range("use_cycle", 0.1);
            dispatch.addProperty("period", 10);
            dispatch.add("fallback", brush);
            for (int i = 0; i < 3; i++) addThreshold(dispatch, (i + 1) * 0.25, "item/brush_brushing_" + i);
            return dispatch;
        }
        if (name.equals("bundle") || name.endsWith("_bundle")) return bundle(name);
        if (name.equals("spyglass")) {
            JsonObject contexts = select("display_context", model("item/spyglass_in_hand"));
            addCase(contexts, JsonParser.parseString("[\"gui\",\"ground\",\"fixed\"]"), model("item/spyglass"));
            return contexts;
        }
        if (name.equals("wolf_armor")) {
            JsonObject dyed = model("item/wolf_armor_dyed");
            dyed.add("tints", JsonParser.parseString("""
                    [{"type":"minecraft:constant","value":-1},{"type":"minecraft:dye","default":0}]
                    """));
            JsonObject condition = condition("has_component", dyed, model("item/wolf_armor"));
            condition.addProperty("component", "minecraft:dyed_color");
            return condition;
        }
        if (EGGS.has(name)) return egg(name);
        if (name.endsWith("_banner")) return special("template_banner", "banner", "color", name.substring(0, name.length() - 7));
        if (name.endsWith("_bed")) return special(name, "bed", "texture", name.substring(0, name.length() - 4));
        if (name.equals("shulker_box") || name.endsWith("_shulker_box")) {
            String suffix = name.equals("shulker_box") ? "" : "_" + name.substring(0, name.length() - 12);
            return special(name, "shulker_box", "texture", "shulker" + suffix);
        }
        if (name.equals("ender_chest")) return special(name, "chest", "texture", "ender");
        if (name.equals("chest") || name.equals("trapped_chest")) {
            JsonObject seasonal = select("local_time", special(name, "chest", "texture", name.equals("chest") ? "normal" : "trapped"));
            seasonal.addProperty("pattern", "MM-dd");
            addCase(seasonal, JsonParser.parseString("[\"12-24\",\"12-25\",\"12-26\"]"), special(name, "chest", "texture", "christmas"));
            return seasonal;
        }
        if (name.equals("elytra") || name.equals("goat_horn")) {
            boolean elytra = name.equals("elytra");
            return condition(elytra ? "broken" : "using_item",
                    model(elytra ? "item/elytra_broken" : "item/tooting_goat_horn"), model("item/" + name));
        }
        if (name.matches("(leather|iron|chainmail|golden|diamond|netherite)_(helmet|chestplate|leggings|boots)|turtle_helmet")) {
            JsonObject trim = select("trim_material", armor(name, ""));
            for (String material : TRIMS)
                addCase(trim, new JsonPrimitive("minecraft:" + material), armor(name, "_" + material + "_trim"));
            return trim;
        }
        if (!MODELS.containsKey(name)) return null;
        JsonObject result = model(MODELS.get(name));
        if (name.equals("filled_map")) ItemFormatRules.translate(result, 46);
        if (COLORS.has(name)) addConstant(result, COLORS.get(name));
        if (GRASS.contains(name)) result.add("tints", JsonParser.parseString("""
                [{"type":"minecraft:grass","temperature":0.5,"downfall":1.0}]
                """));
        if (name.equals("tipped_arrow")) result.add("tints", JsonParser.parseString("""
                [{"type":"minecraft:potion","default":-13083194}]
                """));
        if (name.equals("firework_star")) result.add("tints", JsonParser.parseString("""
                [{"type":"minecraft:constant","value":-1},{"type":"minecraft:firework","default":-7697782}]
                """));
        return result;
    }

    static final List<String> TRIMS = List.of("quartz", "iron", "netherite", "redstone",
            "copper", "gold", "emerald", "diamond", "lapis", "amethyst", "resin");
    static final List<String> LEGACY_TRIMS = TRIMS.subList(0, TRIMS.indexOf("resin"));

    private static JsonObject blockState(String name) {
        boolean light = name.equals("light");
        JsonObject selector = select("block_state", model(light ? "item/light" : "block/" + name + "_empty"));
        selector.addProperty("block_state_property", light ? "level" : "honey_level");
        if (light) {
            for (int i = 0; i < 16; i++)
                addCase(selector, new JsonPrimitive(String.valueOf(i)), model("item/light_" + (i < 10 ? "0" : "") + i));
        } else addCase(selector, new JsonPrimitive("5"), model("block/" + name + "_honey"));
        return selector;
    }

    private static JsonObject condition(String property, JsonObject yes, JsonObject no) {
        JsonObject result = new JsonObject();
        result.addProperty("type", "minecraft:condition");
        result.addProperty("property", "minecraft:" + property);
        result.add("on_true", yes);
        result.add("on_false", no);
        return result;
    }

    private static JsonObject bundle(String name) {
        JsonObject open = new JsonObject();
        open.addProperty("type", "minecraft:composite");
        JsonArray layers = new JsonArray();
        layers.add(model("item/" + name + "_open_back"));
        layers.add(JsonParser.parseString("{\"type\":\"minecraft:bundle/selected_item\"}"));
        layers.add(model("item/" + name + "_open_front"));
        open.add("models", layers);
        JsonObject contexts = select("display_context", model("item/" + name));
        addCase(contexts, new JsonPrimitive("gui"), condition("bundle/has_selected_item", open, model("item/" + name)));
        return contexts;
    }

    private static JsonObject dial(String name) {
        boolean clock = name.equals("clock");
        if (name.equals("recovery_compass")) return frames(name, "recovery");
        JsonObject dimension = select("context_dimension", frames(name, clock ? "random" : "none"));
        addCase(dimension, new JsonPrimitive("minecraft:overworld"), frames(name, clock ? "daytime" : "spawn"));
        if (clock) return dimension;
        JsonObject compass = condition("has_component", frames(name, "lodestone"), dimension);
        compass.addProperty("component", "minecraft:lodestone_tracker");
        return compass;
    }

    private static JsonObject frames(String name, String source) {
        boolean clock = name.equals("clock");
        int count = clock ? 64 : 32;
        JsonObject result = range(clock ? "time" : "compass", count);
        result.addProperty(clock ? "source" : "target", source);
        for (int index = 0; index <= count; index++) {
            int frame = (index + (clock ? 0 : 16)) % count;
            addThreshold(result, Math.max(0, index - 0.5), String.format(Locale.ROOT, "item/%s_%02d", name, frame));
        }
        return result;
    }

    private static JsonObject range(String property, double scale) {
        JsonObject result = new JsonObject();
        result.addProperty("type", "minecraft:range_dispatch");
        result.addProperty("property", "minecraft:" + property);
        result.addProperty("scale", scale);
        result.add("entries", new JsonArray());
        return result;
    }

    private static void addThreshold(JsonObject selector, double threshold, String path) {
        JsonObject entry = new JsonObject();
        entry.addProperty("threshold", threshold);
        entry.add("model", model(path));
        selector.getAsJsonArray("entries").add(entry);
    }

    private static JsonObject armor(String item, String suffix) {
        JsonObject result = model("item/" + item + suffix);
        if (item.startsWith("leather_"))
            result.add("tints", JsonParser.parseString("[{\"type\":\"minecraft:dye\",\"default\":-6265536}]"));
        return result;
    }

    private static JsonObject model(String path) {
        JsonObject result = new JsonObject();
        result.addProperty("type", "minecraft:model");
        result.addProperty("model", "minecraft:" + path);
        return result;
    }

    private static JsonObject special(String base, String type, String key, String value) {
        JsonObject renderer = new JsonObject();
        renderer.addProperty("type", "minecraft:" + type);
        renderer.addProperty(key, key.equals("texture") ? "minecraft:" + value : value);
        JsonObject result = new JsonObject();
        result.addProperty("type", "minecraft:special");
        result.addProperty("base", "minecraft:item/" + base);
        result.add("model", renderer);
        return result;
    }

    private static JsonObject select(String property, JsonObject fallback) {
        JsonObject result = new JsonObject();
        result.addProperty("type", "minecraft:select");
        result.addProperty("property", "minecraft:" + property);
        result.add("cases", new JsonArray());
        result.add("fallback", fallback);
        return result;
    }

    private static void addCase(JsonObject selector, JsonElement when, JsonObject model) {
        JsonObject entry = new JsonObject();
        entry.add("when", when);
        entry.add("model", model);
        selector.getAsJsonArray("cases").add(entry);
    }

    private static void addConstant(JsonObject model, JsonElement color) {
        if (!model.has("tints")) model.add("tints", new JsonArray());
        JsonObject constant = new JsonObject();
        constant.addProperty("type", "minecraft:constant");
        constant.add("value", color);
        model.getAsJsonArray("tints").add(constant);
    }

    private static JsonObject egg(String name) {
        JsonObject result = model("item/template_spawn_egg");
        for (JsonElement color : EGGS.getAsJsonArray(name)) addConstant(result, color);
        return result;
    }

    static void spawnEggs(JsonElement value, String name, int target) {
        if (value instanceof JsonArray array) {
            for (JsonElement child : array) spawnEggs(child, name, target);
        } else if (value instanceof JsonObject node) {
            if (id(node, "type").equals("model") && EGGS.has(name)) {
                String path = id(node, "model");
                if (target < 55 && path.equals("item/" + name) && !node.has("tints")) {
                    node.addProperty("model", "minecraft:item/template_spawn_egg");
                    node.add("tints", egg(name).get("tints"));
                } else if (target >= 55 && path.equals("item/template_spawn_egg")) {
                    node.addProperty("model", "minecraft:item/" + name);
                    node.remove("tints");
                }
            }
            for (var entry : node.entrySet()) spawnEggs(entry.getValue(), name, target);
        }
    }
}
