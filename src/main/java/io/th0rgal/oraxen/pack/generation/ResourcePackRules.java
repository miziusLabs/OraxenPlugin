package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.th0rgal.oraxen.utils.logs.Logs;

import java.util.*;

/** Resource format boundaries, independent of the Minecraft version running the server. */
final class ResourcePackRules {
    static final List<Integer> BOUNDARIES = List.of(22, 32, 42, 46, 55, 63, 69, 75, 84, 88, 97, 104);
    static final List<Rename> RENAMES = List.of(
            new Rename(22, "block/grass", "block/short_grass"),
            new Rename(22, "item/grass", "item/short_grass"),
            new Rename(32, "item/scute", "item/turtle_scute"),
            new Rename(46, "item/broken_elytra", "item/elytra_broken"),
            new Rename(55, "block/creaking_heart_active_horizontal", "block/creaking_heart_awake_horizontal"),
            new Rename(55, "block/creaking_heart_active", "block/creaking_heart_awake"),
            new Rename(55, "block/creaking_heart_top_active", "block/creaking_heart_top_awake"),
            new Rename(69, "block/chain", "block/iron_chain"),
            new Rename(69, "item/chain", "item/iron_chain"),
            new Rename(88, "block/purpur_pillar", "block/purpur_pillar_side", true),
            new Rename(88, "block/quartz_pillar", "block/quartz_pillar_side", true));

    record Rename(int boundary, String oldId, String newId, boolean textureOnly) {
        Rename(int boundary, String oldId, String newId) {
            this(boundary, oldId, newId, false);
        }

        void addAliases(Map<String, byte[]> files, int sourceFormat) {
            String from = sourceFormat >= boundary ? newId : oldId;
            String to = from.equals(oldId) ? newId : oldId;
            alias(files, "textures/" + from + ".png", "textures/" + to + ".png");
            if (textureOnly) return;
            alias(files, "models/" + from + ".json", "models/" + to + ".json");
            String folder = from.startsWith("block/") ? "blockstates/" : "items/";
            alias(files, folder + from.substring(from.indexOf('/') + 1) + ".json",
                    folder + to.substring(to.indexOf('/') + 1) + ".json");
        }

        private static void alias(Map<String, byte[]> files, String from, String to) {
            String source = "assets/minecraft/" + from;
            String target = "assets/minecraft/" + to;
            // Packs with a wide supported range may actually use the opposite spelling.
            if (!files.containsKey(source)) {
                source = "assets/minecraft/" + to;
                target = "assets/minecraft/" + from;
            }
            if (!files.containsKey(source) || files.containsKey(target)) return;
            files.put(target, files.get(source));
            if (files.containsKey(source + ".mcmeta")) files.putIfAbsent(target + ".mcmeta", files.get(source + ".mcmeta"));
        }
    }

    private final String path;
    private final String resource;
    private final byte[] original;
    private final JsonObject source;
    private final Map<Integer, byte[]> variants = new HashMap<>();
    private boolean warned;

    ResourcePackRules(String path, byte[] original) {
        this.path = path;
        this.resource = resourcePath(path);
        this.original = original;
        this.source = PackMerger.object(original);
    }

    // Only the directory directly below the namespace determines the resource type.
    // For example, models/items/sprig.json is a model, even on pre-1.21.4 clients.
    private static String resourcePath(String path) {
        return path.substring(path.indexOf('/', "assets/".length()) + 1);
    }

    static boolean supports(String path) {
        if (!path.endsWith(".json")) return false;
        String resource = resourcePath(path);
        return resource.startsWith("items/") || resource.startsWith("models/")
                || resource.startsWith("equipment/") || resource.startsWith("font/")
                || resource.startsWith("blockstates/") || resource.startsWith("atlases/")
                || resource.equals("sounds.json");
    }

    byte[] forFormat(int format) {
        if (source == null) return original;
        int target = 15;
        for (int boundary : BOUNDARIES) {
            if (boundary > format) break;
            target = boundary;
        }
        if (resource.startsWith("items/")) target = Math.max(target, 46);
        return variants.computeIfAbsent(target, this::translate);
    }

    private byte[] translate(int target) {
        try {
            JsonObject result = copyForTranslation();
            if (resource.startsWith("atlases/")) {
                TextureFormatRules.atlas(result, target);
            } else if (resource.equals("sounds.json")) {
                if (path.equals("assets/minecraft/sounds.json")) soundEvents(result, target);
            } else if (resource.startsWith("font/")) {
                if (result.has("providers")) {
                    for (JsonElement provider : result.getAsJsonArray("providers")) {
                        if (!(provider instanceof JsonObject glyphs)) continue;
                        if (target < 32) glyphs.remove("filter");
                        if (target < 63 && id(glyphs, "type").equals("unihex") && !glyphs.has("size_overrides"))
                            glyphs.add("size_overrides", new com.google.gson.JsonArray());
                    }
                }
            } else if (PackAssetMerger.isLegacyEquipment(result)) {
                equipment(result, target);
            } else {
                if (resource.startsWith("items/") && result.get("model") instanceof JsonObject model) {
                    if (target < 63) result.remove("oversized_in_gui");
                    if (target < 75) result.remove("swap_animation_scale");
                    ItemFormatRules.translate(model, target);
                    if (path.endsWith("_spawn_egg.json"))
                        VanillaItemFormats.spawnEggs(model, path.substring(path.lastIndexOf('/') + 1, path.length() - 5), target);
                }
                if (resource.startsWith("models/")) geometry(result, target);
                rewriteReferences(result, target);
            }
            return source.equals(result) ? original : PackTranslation.bytes(result);
        } catch (RuntimeException exception) {
            if (!warned) {
                Logs.logWarning("Could not translate <blue>" + path + "</blue> for resource pack format <blue>"
                        + target + "</blue>. The original resource will be used.");
                Logs.debug(exception);
                warned = true;
            }
            return original;
        }
    }

    private static void soundEvents(JsonObject sounds, int target) {
        Map<String, String> renamed = Map.of("block.sand.wind", "block.dry_grass.ambient",
                "entity.leash_knot.place", "item.lead.tied", "entity.leash_knot.break", "item.lead.untied");
        renamed.forEach((before, after) -> {
            String from = target < 63 ? after : before;
            String to = target < 63 ? before : after;
            if (!sounds.has(to) && sounds.has(from)) sounds.add(to, sounds.get(from));
        });
        if (target >= 63 && sounds.has("entity.leash_knot.break") && !sounds.has("item.lead.break"))
            sounds.add("item.lead.break", sounds.get("entity.leash_knot.break"));
    }

    private JsonObject copyForTranslation() {
        // Blockbench elements can dominate pack size. Their faces use local texture keys,
        // so all formats can share the original geometry while editing the texture table.
        if (!source.has("elements") || !resource.startsWith("models/")) return source.deepCopy();
        JsonObject copy = new JsonObject();
        source.entrySet().forEach(entry -> copy.add(entry.getKey(),
                entry.getKey().equals("elements") ? entry.getValue() : entry.getValue().deepCopy()));
        return copy;
    }

    private static void equipment(JsonObject result, int target) {
        if (target < 97) result.remove("trim_overrides");
        JsonObject layers = result.getAsJsonObject("layers");
        if (target < 84) layers.remove("humanoid_baby");
        if (target < 75) {
            layers.remove("nautilus_body");
            layers.remove("camel_husk_saddle");
            layers.remove("nautilus_saddle");
        }
        if (target < 63) layers.remove("happy_ghast_body");
        if (target < 55) layers.keySet().removeIf(key -> key.endsWith("_saddle"));
    }

    private void geometry(JsonObject result, int target) {
        BlockModelRules.translate(result, target);
        // New eggs have individual sprites. A legacy wrapper at the same path
        // shadows the client's model even after the item definition is upgraded.
        if (target >= 55 && path.startsWith("assets/minecraft/models/item/") && path.endsWith("_spawn_egg.json")
                && id(result, "parent").equals("item/template_spawn_egg")) {
            result.addProperty("parent", "minecraft:item/generated");
            if (!result.has("textures")) result.add("textures", new JsonObject());
            JsonObject textures = result.getAsJsonObject("textures");
            if (!textures.has("layer0"))
                textures.addProperty("layer0", "minecraft:" + resource.substring("models/".length(), resource.length() - 5));
        }
        if (target < 69 && result.get("display") instanceof JsonObject display) display.remove("on_shelf");
        if (target >= 46 && id(result, "parent").equals("builtin/entity")) result.remove("parent");
        if (!result.has("parent") && result.has("elements")
                && result.get("textures") instanceof JsonObject textures && !textures.has("particle")) {
            // Older standalone models often omit the particle slot. Use a concrete sprite
            // from this model without overriding inherited particles or following cycles.
            for (String key : textures.keySet()) {
                String sprite = id(textures, key);
                if (sprite.isEmpty() || sprite.startsWith("#")) continue;
                textures.addProperty("particle", "#" + key);
                break;
            }
        }
        // Modern clients bake the shield base as a standalone model and require a particle.
        if (path.equals("assets/minecraft/models/item/shield.json")
                || path.equals("assets/minecraft/models/item/shield_blocking.json")) {
            if (!result.has("parent") && !result.has("elements")) {
                if (target < 46) result.addProperty("parent", "builtin/entity");
                if (!result.has("textures")) result.add("textures", new JsonObject());
                JsonObject textures = result.getAsJsonObject("textures");
                if (!textures.has("particle")) textures.addProperty("particle", "minecraft:block/dark_oak_planks");
            }
        }
        if (path.equals("assets/minecraft/models/item/filled_map.json") && result.get("textures") instanceof JsonObject textures) {
            if (target >= 97 && id(textures, "layer1").equals("item/filled_map_markings")) textures.remove("layer1");
            if (target < 97 && !textures.has("layer1") && id(textures, "layer0").equals("item/filled_map"))
                textures.addProperty("layer1", "minecraft:item/filled_map_markings");
        }
    }

    static String id(JsonObject object, String key) {
        if (!(object.get(key) instanceof JsonPrimitive value) || !value.isString()) return "";
        String name = value.getAsString();
        return name.startsWith("minecraft:") ? name.substring(10) : name;
    }

    private static void rewriteReferences(JsonElement element, int target) {
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) rewriteReferences(child, target);
        } else if (element instanceof JsonObject object) {
            for (var entry : object.entrySet()) {
                String key = entry.getKey();
                if (key.equals("elements")) continue;
                if (key.equals("textures") && entry.getValue() instanceof JsonObject textures) {
                    for (String channel : textures.keySet()) rename(textures, channel, target, true);
                } else if (entry.getValue().isJsonPrimitive()) {
                    if (key.equals("model") || key.equals("base") || key.equals("parent"))
                        rename(object, key, target, false);
                } else rewriteReferences(entry.getValue(), target);
            }
        }
    }

    private static void rename(JsonObject object, String key, int target, boolean texture) {
        String id = id(object, key);
        for (Rename rename : RENAMES) {
            if (!texture && rename.textureOnly) continue;
            if (target >= rename.boundary && id.equals(rename.oldId)) object.addProperty(key, "minecraft:" + rename.newId);
            if (target < rename.boundary && id.equals(rename.newId)) object.addProperty(key, "minecraft:" + rename.oldId);
        }
        if (target >= 97 && id.equals("item/light")) object.addProperty(key, "minecraft:item/light_15");
        if (texture) return;
        if (target >= 42 && (id.equals("block/bee_nest") || id.equals("block/beehive")))
            object.addProperty(key, "minecraft:" + id + "_empty");
        if (target < 42 && (id.equals("block/bee_nest_empty") || id.equals("block/beehive_empty")))
            object.addProperty(key, "minecraft:" + id.substring(0, id.length() - 6));
        if (!id.startsWith("item/")) return;
        if (target < 46 && (id.equals("item/clock_00") || id.equals("item/compass_16") || id.equals("item/recovery_compass_16")))
            object.addProperty(key, "minecraft:" + id.substring(0, id.length() - 3));
        if (target >= 46 && id.endsWith("_darker_trim")) object.addProperty(key, "minecraft:" + id.replace("_darker_trim", "_trim"));
        if (target < 46 && id.endsWith("_trim") && !id.endsWith("_darker_trim")) {
            String material = id.substring(id.lastIndexOf('_', id.length() - 6) + 1, id.length() - 5);
            if (Set.of("iron", "gold", "netherite", "diamond").contains(material)
                    && id.startsWith("item/" + (material.equals("gold") ? "golden" : material) + "_"))
                object.addProperty(key, "minecraft:" + id.replace("_trim", "_darker_trim"));
        }
        if (target >= 42 && id.equals("item/bundle_filled")) object.addProperty(key, "minecraft:item/bundle");
    }
}
