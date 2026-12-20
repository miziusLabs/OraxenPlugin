package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static io.th0rgal.oraxen.pack.generation.AssetFormatTranslator.id;

/** Lowers a 1.21.4 item tree to last-matching legacy overrides, fallback branches first. */
final class ModernToLegacyItemTranslator {
    private final String item;
    private final JsonArray overrides = new JsonArray();
    private String baseModel;
    private boolean unsupported;

    ModernToLegacyItemTranslator(String item) {
        this.item = item;
    }

    boolean hasUnsupportedBranches() {
        return unsupported;
    }

    JsonObject translate(JsonObject definition, JsonObject existing, JsonArray lowerRules) {
        visit(definition.getAsJsonObject("model"), new JsonObject());
        boolean redirected = baseModel != null && !isSelf(baseModel);
        if (overrides.isEmpty() && !redirected && (baseModel == null || lowerRules == null)) return null;

        JsonArray rules = overrides;
        if (lowerRules != null) {
            // A leading unconditional rule is the previous fallback. Keep the
            // threshold rules, but let the higher definition set its own default.
            if (baseModel != null && !lowerRules.isEmpty()
                    && lowerRules.get(0) instanceof JsonObject first
                    && first.get("predicate") instanceof JsonObject predicate
                    && predicate.size() == 0) lowerRules.remove(0);
            rules = ItemModelMerger.mergeOverrides(overrides, lowerRules);
        }
        // Any surviving self-reference, including one inherited from a lower
        // pack, resolves to the geometry of this file on legacy clients.
        boolean separateFallback = redirected && (existing != null || rules.asList().stream()
                .anyMatch(rule -> isSelf(id(rule.getAsJsonObject(), "model"))));
        JsonObject model;
        if (existing != null) model = existing.deepCopy();
        else if (redirected && !separateFallback) {
            model = new JsonObject();
            model.addProperty("parent", baseModel);
        } else model = defaultModel();
        if (separateFallback) {
            JsonObject fallback = new JsonObject();
            fallback.add("predicate", new JsonObject());
            fallback.addProperty("model", baseModel);
            rules.asList().addFirst(fallback);
        }
        if (!rules.isEmpty()) model.add("overrides", rules);
        return model;
    }

    private void visit(JsonObject node, JsonObject predicates) {
        if (node == null) return;
        switch (id(node, "type")) {
            case "model" -> emit(node.get("model").getAsString(), predicates);
            case "special" -> {
                // Legacy skulls and shields use the built-in renderer of the base item.
                if (predicates.size() > 0) emit(node.get("base").getAsString(), predicates);
            }
            case "range_dispatch" -> range(node, predicates);
            case "condition" -> condition(node, predicates);
            case "select" -> select(node, predicates);
            default -> unsupported = true;
        }
    }

    private void emit(String model, JsonObject predicates) {
        if (predicates.size() == 0) {
            baseModel = model;
            return;
        }
        JsonObject entry = new JsonObject();
        entry.add("predicate", predicates);
        entry.addProperty("model", model);
        overrides.add(entry);
    }

    private void range(JsonObject node, JsonObject predicates) {
        visit(node.getAsJsonObject("fallback"), predicates);
        String property = id(node, "property");
        String key = switch (property) {
            case "custom_model_data" -> "custom_model_data";
            case "damage" -> "damage";
            case "use_duration", "crossbow/pull" -> "pull";
            case "bundle/fullness" -> "filled";
            case "time" -> "time";
            case "compass" -> "angle";
            case "use_cycle" -> item.equals("brush") && node.has("period") && node.get("period").getAsDouble() == 10
                    ? "brushing" : null;
            default -> null;
        };
        BigDecimal scale = node.has("scale") ? node.get("scale").getAsBigDecimal() : BigDecimal.ONE;
        if (property.equals("use_duration")) scale = scale.multiply(BigDecimal.valueOf(20));
        if (property.equals("use_cycle")) scale = scale.multiply(BigDecimal.TEN);
        if (key == null || scale.signum() <= 0 || predicates.has(key)
                || node.has("index") && node.get("index").getAsInt() != 0
                || node.has("normalize") && !node.get("normalize").getAsBoolean()
                || node.has("remaining") && node.get("remaining").getAsBoolean()) {
            unsupported = true;
            return;
        }
        List<JsonObject> entries = new ArrayList<>();
        for (JsonElement entry : node.getAsJsonArray("entries")) entries.add(entry.getAsJsonObject());
        entries.sort(Comparator.comparing(entry -> entry.get("threshold").getAsBigDecimal()));
        for (JsonObject entry : entries) {
            BigDecimal threshold = entry.get("threshold").getAsBigDecimal().divide(scale, MathContext.DECIMAL64);
            JsonObject branch = predicates.deepCopy();
            branch.addProperty(key, threshold);
            visit(entry.getAsJsonObject("model"), branch);
        }
    }

    private void condition(JsonObject node, JsonObject predicates) {
        visit(node.getAsJsonObject("on_false"), predicates);
        String key = switch (id(node, "property")) {
            case "using_item" -> switch (item) {
                case "shield" -> "blocking";
                case "bow", "crossbow" -> "pulling";
                case "trident" -> "throwing";
                case "goat_horn" -> "tooting";
                default -> null;
            };
            case "fishing_rod/cast" -> "cast";
            case "broken", "damaged" -> id(node, "property");
            default -> null;
        };
        if (key == null) {
            unsupported = true;
            return;
        }
        JsonObject branch = predicates.deepCopy();
        branch.addProperty(key, 1);
        visit(node.getAsJsonObject("on_true"), branch);
    }

    private void select(JsonObject node, JsonObject predicates) {
        String property = id(node, "property");
        if (property.equals("trim_material")) {
            JsonObject previous = node.getAsJsonObject("fallback");
            visit(previous, predicates);
            for (int i = 0; i < VanillaItemFormats.LEGACY_TRIMS.size(); i++) {
                String material = VanillaItemFormats.LEGACY_TRIMS.get(i);
                JsonObject model = selected(node, material);
                if (Objects.equals(model, previous)) continue;
                JsonObject branch = predicates.deepCopy();
                branch.addProperty("trim_type", BigDecimal.valueOf(i + 1, 1));
                visit(model, branch);
                previous = model;
            }
            return;
        }
        if (property.equals("block_state")) {
            String state = id(node, "block_state_property");
            if (state.equals("level") || state.equals("honey_level")) {
                JsonObject previous = node.getAsJsonObject("fallback");
                visit(previous, predicates);
                int scale = state.equals("level") ? 16 : 5;
                int maximum = state.equals("level") ? 15 : 5;
                for (int level = 0; level <= maximum; level++) {
                    JsonObject model = selected(node, String.valueOf(level));
                    if (Objects.equals(model, previous)) continue;
                    JsonObject branch = predicates.deepCopy();
                    branch.addProperty(state, (double) level / scale);
                    visit(model, branch);
                    previous = model;
                }
                return;
            }
        }
        if (property.equals("display_context")) {
            for (JsonElement value : node.getAsJsonArray("cases")) {
                JsonObject entry = value.getAsJsonObject();
                if (matches(entry.get("when"), "gui")) {
                    visit(entry.getAsJsonObject("model"), predicates);
                    return;
                }
            }
        }
        JsonObject previous = node.getAsJsonObject("fallback");
        visit(previous, predicates);
        if (!property.equals("charge_type")) {
            unsupported = true;
            return;
        }
        // A rocket is also charged, so the rocket override must come last.
        for (String charge : List.of("arrow", "rocket")) {
            JsonObject model = selected(node, charge);
            if (Objects.equals(model, previous)) continue;
            JsonObject branch = predicates.deepCopy();
            branch.addProperty("charged", 1);
            if (charge.equals("rocket")) branch.addProperty("firework", 1);
            visit(model, branch);
            previous = model;
        }
    }

    // Legacy predicates are thresholds. An omitted case after an explicit one
    // needs its own threshold to switch back to the selector's fallback.
    private static JsonObject selected(JsonObject node, String value) {
        for (JsonElement element : node.getAsJsonArray("cases")) {
            JsonObject entry = element.getAsJsonObject();
            if (matches(entry.get("when"), value) || matches(entry.get("when"), "minecraft:" + value))
                return entry.getAsJsonObject("model");
        }
        return node.getAsJsonObject("fallback");
    }

    private static boolean matches(JsonElement when, String expected) {
        if (when.isJsonArray()) return when.getAsJsonArray().contains(new com.google.gson.JsonPrimitive(expected));
        return expected.equals(when.getAsString());
    }

    private boolean isSelf(String model) {
        return model.equals("item/" + item) || model.equals("minecraft:item/" + item);
    }

    private JsonObject defaultModel() {
        JsonObject model = new JsonObject();
        if (item.equals("air")) return model;
        String parent = switch (item) {
            case "shield", "conduit", "chest", "ender_chest", "trapped_chest", "decorated_pot" -> "builtin/entity";
            case "player_head", "creeper_head", "dragon_head", "piglin_head", "zombie_head",
                    "skeleton_skull", "wither_skeleton_skull" -> "item/template_skull";
            case "fishing_rod", "carrot_on_a_stick", "warped_fungus_on_a_stick" -> "item/handheld_rod";
            case "shulker_box" -> "item/template_shulker_box";
            case "big_dripleaf" -> "block/big_dripleaf";
            case "small_dripleaf" -> "block/small_dripleaf_top";
            case "beehive", "bee_nest" -> "block/" + item + "_empty";
            default -> {
                if (item.endsWith("_bed")) yield "item/template_bed";
                if (item.endsWith("_banner")) yield "item/template_banner";
                if (item.endsWith("_shulker_box")) yield "item/template_shulker_box";
                if (item.endsWith("_spawn_egg")) yield "item/template_spawn_egg";
                yield item.matches(".+_(sword|shovel|pickaxe|axe|hoe)") ? "item/handheld" : "item/generated";
            }
        };
        model.addProperty("parent", "minecraft:" + parent);
        if (parent.startsWith("item/template_") || parent.equals("builtin/entity") || parent.startsWith("block/")) return model;
        JsonObject textures = new JsonObject();
        textures.addProperty("layer0", "minecraft:" + VanillaItemFormats.texturePath(item));
        if (item.equals("tipped_arrow")) {
            textures.addProperty("layer1", "minecraft:item/tipped_arrow_base");
        } else if (Set.of("potion", "splash_potion", "lingering_potion").contains(item)) {
            textures.addProperty("layer0", "minecraft:item/potion_overlay");
            textures.addProperty("layer1", "minecraft:item/" + item);
        } else if (item.matches("leather_(helmet|chestplate|leggings|boots)") || item.equals("firework_star")) {
            textures.addProperty("layer1", "minecraft:item/" + item + "_overlay");
        }
        model.add("textures", textures);
        return model;
    }
}
