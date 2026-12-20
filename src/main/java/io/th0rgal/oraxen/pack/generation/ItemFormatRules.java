package io.th0rgal.oraxen.pack.generation;

import com.google.gson.*;

import java.util.List;

import static io.th0rgal.oraxen.pack.generation.AssetFormatTranslator.id;

/** Item nodes can come from different packs even inside one selector. Match the actual node schema. */
final class ItemFormatRules {
    private ItemFormatRules() {}

    static void translate(JsonObject model, int target) {
        translate(model, target, false);
    }

    private static void translate(JsonObject node, int target, boolean transformed) {
        if (target < 84) node.remove("transformation");
        String type = id(node, "type");
        String property = id(node, "property");
        if (type.equals("select") && property.equals("display_context") && target < 69) {
            removeShelfCases(node);
        }
        if (target < 55 && property.equals("component")) {
            if (type.equals("select")) replaceWithFallback(node, "fallback");
            if (type.equals("condition")) replaceWithFallback(node, "on_false");
        }
        if (target < 75 && property.equals("use_effects") && type.equals("condition"))
            replaceWithFallback(node, "on_false");
        // A fallback can itself be a selector that the target cannot decode.
        if (!type.equals(id(node, "type")) || !property.equals(id(node, "property"))) {
            translate(node, target, transformed);
            return;
        }

        String bed = bedColor(node);
        if (bed != null) convertBed(node, bed, target);
        type = id(node, "type");
        if (type.equals("special") && node.get("model") instanceof JsonObject renderer) {
            playerHead(renderer, target);
            if (replaceSpecial(node, renderer, target)) return;
            if (target < 84) {
                renderer.remove("attachment");
                renderer.remove("chest_type");
                renderer.remove("part");
            }
            if (target >= 84 && !transformed && !node.has("transformation")) {
                JsonObject transform = transformFor(id(renderer, "type"));
                if (transform != null) node.add("transformation", transform);
            }
            if (target >= 84 && id(renderer, "type").equals("shulker_box")) renderer.remove("orientation");
        }
        if (type.equals("model") && id(node, "model").equals("item/filled_map")) filledMap(node, target);
        if (target >= 97 && node.get("tints") instanceof JsonArray tints) {
            for (JsonElement tint : tints) {
                if (!(tint instanceof JsonObject color) || !id(color, "type").equals("map_color")) continue;
                color.addProperty("type", "minecraft:constant");
                color.add("value", color.remove("default"));
            }
        }

        boolean inherited = transformed || node.has("transformation");
        for (String key : List.of("fallback", "on_true", "on_false")) {
            if (node.get(key) instanceof JsonObject child) translate(child, target, inherited);
        }
        for (String key : List.of("cases", "entries", "models")) {
            if (!(node.get(key) instanceof JsonArray array)) continue;
            for (JsonElement element : array) {
                if (!(element instanceof JsonObject entry)) continue;
                if (key.equals("models")) translate(entry, target, inherited);
                else if (entry.get("model") instanceof JsonObject child) translate(child, target, inherited);
            }
        }
    }

    private static void playerHead(JsonObject renderer, int target) {
        if (target < 63 && id(renderer, "type").equals("player_head")) {
            renderer.addProperty("type", "minecraft:head");
            renderer.addProperty("kind", "player");
        } else if (target >= 63 && id(renderer, "type").equals("head")
                && id(renderer, "kind").equals("player") && !renderer.has("texture")) {
            renderer.addProperty("type", "minecraft:player_head");
            renderer.remove("kind");
        }
    }

    private static boolean replaceSpecial(JsonObject node, JsonObject renderer, int target) {
        String type = id(renderer, "type");
        String model = null;
        if (target >= 88 && (type.equals("standing_sign") || type.equals("hanging_sign"))) {
            String wood = id(renderer, "wood_type");
            String attachment = id(renderer, "attachment");
            boolean hanging = type.equals("hanging_sign");
            String sign = hanging ? "hanging_sign" : "sign";
            String suffix = hanging && !attachment.equals("ceiling") ? "_attached_rot_0" : "_rot_0";
            model = "block/" + wood + (attachment.equals("wall") ? "_wall_" + sign : "_" + sign + suffix);
        } else if (target >= 88 && type.equals("bed")) {
            String part = id(renderer, "part");
            String color = id(renderer, "texture");
            if (part.isEmpty() || color.contains(":")) model = id(node, "base");
            else model = "block/" + color + "_bed_" + part;
        } else if (target < 84 && (type.equals("book") || type.equals("bell") || type.equals("end_cube"))
                || target < 69 && type.equals("copper_golem_statue")) {
            model = id(node, "base");
        }
        if (model == null) return false;
        node.remove("base");
        node.addProperty("type", "minecraft:model");
        node.addProperty("model", model.contains(":") ? model : "minecraft:" + model);
        return true;
    }

    private static void removeShelfCases(JsonObject node) {
        JsonArray cases = node.getAsJsonArray("cases");
        for (int index = cases.size() - 1; index >= 0; index--) {
            JsonObject entry = cases.get(index).getAsJsonObject();
            if (entry.get("when") instanceof JsonArray contexts) {
                contexts.asList().removeIf(context -> context.getAsString().equals("on_shelf"));
                if (contexts.isEmpty()) cases.remove(index);
            } else if (id(entry, "when").equals("on_shelf")) cases.remove(index);
        }
        if (cases.isEmpty()) replaceWithFallback(node, "fallback");
    }

    private static void replaceWithFallback(JsonObject node, String key) {
        JsonElement fallback = node.get(key);
        node.entrySet().clear();
        if (fallback instanceof JsonObject model) model.entrySet().forEach(entry -> node.add(entry.getKey(), entry.getValue()));
        else node.addProperty("type", "minecraft:empty");
    }

    // 26.1 moved these transformations out of the built-in special renderers.
    private static JsonObject transformFor(String renderer) {
        return switch (renderer) {
            case "head", "player_head" -> transform(vector(0.5, 0, 0.5), vector(1, 1, 1), quaternion(1, 0, 0, 0));
            case "shield", "trident" -> transform(vector(0, 0, 0), vector(1, -1, -1), identity());
            case "banner" -> transform(vector(0.5, 0, 0.5), vector(2.0 / 3, -2.0 / 3, -2.0 / 3), identity());
            case "conduit" -> transform(vector(0.5, 0.5, 0.5), vector(1, 1, 1), identity());
            case "shulker_box" -> transform(vector(0.5, 1.4995, 0.5), vector(0.9995, 0.9995, 0.9995), quaternion(1, 0, 0, 0));
            case "copper_golem_statue" -> transform(vector(0.5, 1.5, 0.5), vector(1, -1, -1), identity());
            default -> null;
        };
    }

    private static JsonObject transform(JsonArray translation, JsonArray scale, JsonArray rotation) {
        JsonObject transform = new JsonObject();
        transform.add("translation", translation);
        transform.add("scale", scale);
        transform.add("left_rotation", rotation);
        transform.add("right_rotation", identity());
        return transform;
    }

    private static JsonArray vector(double x, double y, double z) {
        JsonArray vector = new JsonArray();
        vector.add(x);
        vector.add(y);
        vector.add(z);
        return vector;
    }

    private static JsonArray quaternion(double x, double y, double z, double w) {
        JsonArray rotation = vector(x, y, z);
        rotation.add(w);
        return rotation;
    }

    private static JsonArray identity() {
        return quaternion(0, 0, 0, 1);
    }

    private static void filledMap(JsonObject node, int target) {
        if (target < 97 && !node.has("tints")) {
            node.add("tints", JsonParser.parseString("""
                    [{"type":"minecraft:constant","value":-1},{"type":"minecraft:map_color","default":4603950}]
                    """));
        } else if (target >= 97 && node.get("tints") instanceof JsonArray tints && tints.size() == 2
                && id(tints.get(1).getAsJsonObject(), "type").equals("map_color")) node.remove("tints");
    }

    private static String bedColor(JsonObject node) {
        if (id(node, "type").equals("special") && node.get("model") instanceof JsonObject renderer
                && id(renderer, "type").equals("bed") && !renderer.has("part")) {
            String color = id(renderer, "texture");
            if (id(node, "base").equals("item/" + color + "_bed")) return color;
        }
        if (!id(node, "type").equals("composite") || !(node.get("models") instanceof JsonArray parts)
                || parts.size() != 2) return null;
        JsonObject first = parts.get(0).getAsJsonObject();
        JsonObject second = parts.get(1).getAsJsonObject();
        String head = id(first, "model");
        if (head.startsWith("block/") && head.endsWith("_bed_head")
                && id(second, "model").equals(head.replace("_head", "_foot")))
            return head.substring(6, head.length() - "_bed_head".length());
        if (first.get("model") instanceof JsonObject a && second.get("model") instanceof JsonObject b
                && id(a, "type").equals("bed") && id(b, "type").equals("bed")
                && id(a, "part").equals("head") && id(b, "part").equals("foot")
                && id(a, "texture").equals(id(b, "texture"))
                && id(first, "base").equals("item/" + id(a, "texture") + "_bed")) return id(a, "texture");
        return null;
    }

    private static void convertBed(JsonObject node, String color, int target) {
        if (color.contains(":") || color.isEmpty()) return;
        boolean single = id(node, "type").equals("special");
        boolean blocks = !single && node.getAsJsonArray("models").get(0).getAsJsonObject().get("model").isJsonPrimitive();
        if (single && target < 84) return;
        if (blocks && target >= 88) return;
        if (!single && !blocks && target >= 84 && target < 88) return;
        node.remove("base");
        node.remove("model");
        node.remove("models");
        if (target < 84) {
            node.addProperty("type", "minecraft:special");
            node.addProperty("base", "minecraft:item/" + color + "_bed");
            node.add("model", bedRenderer(color));
            return;
        }
        node.addProperty("type", "minecraft:composite");
        JsonArray parts = new JsonArray();
        for (String part : List.of("head", "foot")) {
            JsonObject model = new JsonObject();
            if (target >= 88) {
                model.addProperty("type", "minecraft:model");
                model.addProperty("model", "minecraft:block/" + color + "_bed_" + part);
                if (part.equals("foot")) model.add("transformation", transform(vector(0, 0, 1), vector(1, 1, 1), identity()));
            } else {
                model.addProperty("type", "minecraft:special");
                model.addProperty("base", "minecraft:item/" + color + "_bed");
                JsonObject renderer = bedRenderer(color);
                renderer.addProperty("part", part);
                model.add("model", renderer);
                model.add("transformation", transform(vector(1, 0.5625, part.equals("head") ? 1 : 0),
                        vector(1, 1, 1), quaternion(0, -0.70710677, 0.70710677, 0)));
            }
            parts.add(model);
        }
        node.add("models", parts);
    }

    private static JsonObject bedRenderer(String color) {
        JsonObject renderer = new JsonObject();
        renderer.addProperty("type", "minecraft:bed");
        renderer.addProperty("texture", "minecraft:" + color);
        return renderer;
    }
}
