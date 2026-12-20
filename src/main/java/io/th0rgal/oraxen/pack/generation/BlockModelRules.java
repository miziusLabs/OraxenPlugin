package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;

import static io.th0rgal.oraxen.pack.generation.AssetFormatTranslator.id;

/** Translate element fields without copying the (usually much larger) face and UV tables. */
final class BlockModelRules {
    private BlockModelRules() {}

    static void translate(JsonObject model, int target) {
        parent(model, target);
        if (!(model.get("elements") instanceof JsonArray elements)) return;
        JsonArray translated = new JsonArray(elements.size());
        for (JsonElement value : elements) {
            if (value instanceof JsonObject element) translated.add(element(element, target));
            else translated.add(value);
        }
        model.add("elements", translated);
    }

    private static JsonObject element(JsonObject source, int target) {
        boolean rotate = target < 75 && source.has("rotation");
        boolean light = target < 42 && source.has("light_emission");
        boolean shade = target < 97 ? source.has("shade_direction_override") : source.has("shade");
        if (!rotate && !light && !shade) return source;
        JsonObject result = new JsonObject();
        source.entrySet().forEach(entry -> result.add(entry.getKey(), entry.getValue()));
        if (light) result.remove("light_emission");
        if (rotate) rotation(result, target);
        if (shade && target < 97) {
            if (id(result, "shade_direction_override").equals("up")) result.addProperty("shade", false);
            result.remove("shade_direction_override");
        } else if (shade && !result.remove("shade").getAsBoolean() && !result.has("shade_direction_override")) {
            result.addProperty("shade_direction_override", "up");
        }
        return result;
    }

    // Old clients can express one axis only. Keep the largest turn, then snap to a
    // supported angle so a single rotated element cannot invalidate the entire model.
    private static void rotation(JsonObject element, int target) {
        JsonObject rotation = element.getAsJsonObject("rotation").deepCopy();
        double angle = 0;
        if (rotation.has("angle")) angle = rotation.get("angle").getAsDouble();
        else {
            for (String axis : List.of("x", "y", "z")) {
                if (!rotation.has(axis)) continue;
                double candidate = rotation.remove(axis).getAsDouble() % 360;
                if (candidate > 180) candidate -= 360;
                if (candidate < -180) candidate += 360;
                if (Math.abs(candidate) <= Math.abs(angle)) continue;
                angle = candidate;
                rotation.addProperty("axis", axis);
            }
        }
        angle = Math.clamp(angle, -45, 45);
        if (target < 63) angle = Math.round(angle / 22.5) * 22.5;
        if (angle == 0) element.remove("rotation");
        else {
            rotation.addProperty("angle", angle);
            element.add("rotation", rotation);
        }
    }

    private static void parent(JsonObject model, int target) {
        String parent = id(model, "parent");
        if (target >= 104 && parent.equals("block/cube_top")) {
            model.addProperty("parent", "minecraft:block/cube_bottom_top");
            JsonObject textures = textures(model);
            if (!textures.has("bottom")) textures.addProperty("bottom", "#side");
        } else if (target >= 97 && parent.equals("block/template_farmland")) {
            model.addProperty("parent", "minecraft:block/template_cube_bottom_top_indented");
            JsonObject textures = textures(model);
            if (!textures.has("bottom")) textures.addProperty("bottom", "#dirt");
            if (!textures.has("side")) textures.addProperty("side", "#dirt");
        } else if (target < 97 && parent.equals("block/template_cube_bottom_top_indented")) {
            model.addProperty("parent", "minecraft:block/template_farmland");
            JsonObject textures = textures(model);
            if (!textures.has("dirt")) textures.addProperty("dirt", "#side");
        }
    }

    private static JsonObject textures(JsonObject model) {
        if (!model.has("textures")) model.add("textures", new JsonObject());
        return model.getAsJsonObject("textures");
    }
}
