package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static io.th0rgal.oraxen.pack.generation.ResourcePackRules.id;

/** Moves that change the file location but retain the same texture coordinates. */
final class TextureFormatRules {
    private static final Map<String, String> MOVES = Map.ofEntries(
            Map.entry("entity/elytra", "entity/equipment/wings/elytra"),
            Map.entry("models/armor/turtle_layer_1", "entity/equipment/humanoid/turtle_scute"),
            Map.entry("entity/wolf/wolf_armor", "entity/equipment/wolf_body/armadillo_scute"),
            Map.entry("entity/wolf/wolf_armor_overlay", "entity/equipment/wolf_body/armadillo_scute_overlay"),
            Map.entry("entity/strider/strider_saddle", "entity/equipment/strider_saddle/saddle"),
            Map.entry("entity/chicken", "entity/chicken/temperate_chicken"),
            Map.entry("entity/sheep/sheep_fur", "entity/sheep/sheep_wool"),
            Map.entry("environment/sun", "environment/celestial/sun"),
            Map.entry("environment/end_flash", "environment/celestial/end_flash"),
            Map.entry("gui/sprites/friends/button", "gui/sprites/friends/tab"),
            Map.entry("gui/sprites/friends/button_highlighted", "gui/sprites/friends/tab_highlighted"),
            Map.entry("gui/sprites/friends/loading", "gui/sprites/widget/loading"),
            Map.entry("gui/sprites/pause_menu/social_interactions", "gui/sprites/pause_menu/feedback"));
    private static final Pattern ARMOR = Pattern.compile("models/armor/(.+)_layer_([12])(_overlay)?");
    private static final Pattern EQUIPMENT = Pattern.compile("entity/equipment/humanoid(_leggings)?/(.+?)(_overlay)?");
    private static final String OLD_PALETTE = "trims/color_palettes/";

    private TextureFormatRules() {}

    static void addAliases(Map<String, byte[]> files) {
        for (String path : List.copyOf(files.keySet())) {
            int start = path.indexOf("/textures/");
            if (start >= 0 && path.endsWith(".png")) {
                String prefix = path.substring(0, start + "/textures/".length());
                String name = path.substring(prefix.length(), path.length() - 4);
                String other = counterpart(name);
                if (other != null) copy(files, path, prefix + other + ".png");
            } else if (path.contains("/atlases/") && path.endsWith(".json")) {
                JsonObject atlas = PackMerger.object(files.get(path));
                if (atlas != null) palettes(atlas, (object, key) -> {
                    String value = id(object, key);
                    if (value.isEmpty() || !value.matches("[a-z0-9_./:-]+")) return;
                    int separator = value.indexOf(':');
                    String namespace = separator == -1 ? "minecraft" : value.substring(0, separator);
                    String texture = value.substring(separator + 1);
                    if (!paletteId(texture, true).equals(texture) || !paletteId(texture, false).equals(texture)) return;
                    String base = path.substring(0, path.indexOf("assets/")) + "assets/" + namespace + "/textures/";
                    String old = base + texture + ".png";
                    String modern = base + "palettes/" + texture + ".png";
                    if (files.containsKey(old)) copy(files, old, modern);
                    else if (files.containsKey(modern)) copy(files, modern, old);
                });
            }
        }
    }

    private static void copy(Map<String, byte[]> files, String path, String other) {
        if (files.putIfAbsent(other, files.get(path)) != null) return;
        if (files.containsKey(path + ".mcmeta")) files.putIfAbsent(other + ".mcmeta", files.get(path + ".mcmeta"));
    }

    private static String counterpart(String name) {
        if (MOVES.containsKey(name)) return MOVES.get(name);
        for (var move : MOVES.entrySet()) if (move.getValue().equals(name)) return move.getKey();
        if (name.startsWith("models/armor/")) {
            var armor = ARMOR.matcher(name);
            if (armor.matches()) return "entity/equipment/humanoid" + (armor.group(2).equals("2") ? "_leggings/" : "/")
                    + armor.group(1) + (armor.group(3) == null ? "" : "_overlay");
        }
        if (name.startsWith("entity/equipment/humanoid")) {
            var equipment = EQUIPMENT.matcher(name);
            if (equipment.matches()) return "models/armor/" + equipment.group(2)
                    + (equipment.group(1) == null ? "_layer_1" : "_layer_2") + (equipment.group(3) == null ? "" : "_overlay");
        }
        if (name.startsWith("entity/llama/decor/")) return name.replace("llama/decor/", "equipment/llama_body/");
        if (name.startsWith("entity/equipment/llama_body/")) return name.replace("equipment/llama_body/", "llama/decor/");
        if (name.startsWith("entity/horse/armor/horse_armor_")) return name.replace("horse/armor/horse_armor_", "equipment/horse_body/");
        if (name.startsWith("entity/equipment/horse_body/")) return name.replace("equipment/horse_body/", "horse/armor/horse_armor_");
        if (name.startsWith("trims/models/armor/")) {
            String trim = name.substring("trims/models/armor/".length());
            if (trim.endsWith("_leggings")) return "trims/entity/humanoid_leggings/" + trim.substring(0, trim.length() - 9);
            return "trims/entity/humanoid/" + trim;
        }
        if (name.startsWith("trims/entity/humanoid_leggings/")) return name.replace("entity/humanoid_leggings/", "models/armor/") + "_leggings";
        if (name.startsWith("trims/entity/humanoid/")) return name.replace("entity/humanoid/", "models/armor/");
        if (name.startsWith(OLD_PALETTE)) return "palettes/" + paletteId(name, true);
        if (name.startsWith("palettes/trim/") || name.equals("palettes/trim_base")) return paletteId(name.substring(9), false);
        return null;
    }

    static void atlas(JsonObject atlas, int target) {
        palettes(atlas, (object, key) -> {
            String value = id(object, key);
            int start = value.indexOf(':') + 1;
            String name = value.substring(start);
            String translated = paletteId(name, target >= 97);
            if (!translated.equals(name)) object.addProperty(key, value.substring(0, start) + translated);
        });
    }

    private static String paletteId(String name, boolean modern) {
        if (modern && name.equals(OLD_PALETTE + "trim_palette")) return "trim_base";
        if (modern && name.startsWith(OLD_PALETTE)) return "trim/" + name.substring(OLD_PALETTE.length());
        if (!modern && name.equals("trim_base")) return OLD_PALETTE + "trim_palette";
        if (!modern && name.startsWith("trim/")) return OLD_PALETTE + name.substring(5);
        return name;
    }

    private static void palettes(JsonObject atlas, java.util.function.BiConsumer<JsonObject, String> visitor) {
        if (!(atlas.get("sources") instanceof JsonArray sources)) return;
        for (JsonElement value : sources) {
            if (!(value instanceof JsonObject source) || !id(source, "type").equals("paletted_permutations")) continue;
            visitor.accept(source, "palette_key");
            if (source.get("permutations") instanceof JsonObject permutations)
                for (String key : permutations.keySet()) visitor.accept(permutations, key);
        }
    }
}
