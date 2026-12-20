package io.th0rgal.oraxen.pack.generation;

import com.google.gson.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import io.th0rgal.oraxen.utils.logs.Logs;

public final class ItemModelMerger {
    private ItemModelMerger() {}

    public static JsonObject convertLegacy(JsonObject legacy, String itemName) {
        return convertLegacy(legacy, itemName, null);
    }

    public static Map<String, byte[]> convertLegacyLayer(Map<String, byte[]> active, Map<String, byte[]> lower) {
        return convertLegacyLayer(active, lower, true);
    }

    public static Map<String, byte[]> convertLegacyLayer(Map<String, byte[]> active, Map<String, byte[]> lower,
            boolean mergeLowerModernDefinitions) {
        return convertLegacyLayer(active, lower, mergeLowerModernDefinitions, false);
    }

    static Map<String, byte[]> convertLegacyLayer(Map<String, byte[]> active, Map<String, byte[]> lower,
            boolean mergeLowerModernDefinitions, boolean translateFormats) {
        Map<String, byte[]> result = new LinkedHashMap<>(active);
        active.forEach((path, bytes) -> {
            if (!path.matches("assets/minecraft/models/item/[^/]+\\.json")) return;
            String name = path.substring(path.lastIndexOf('/') + 1, path.length() - 5);
            String modernPath = "assets/minecraft/items/" + name + ".json";
            try {
                JsonObject ownModern = object(active.get(modernPath));
                JsonObject lowerModern = ownModern == null ? object(lower.get(modernPath)) : null;
                JsonObject baselineDefinition = ownModern != null ? ownModern
                        : mergeLowerModernDefinitions ? lowerModern : null;
                JsonObject baseline = baselineDefinition != null
                        ? fallbackBaseline(baselineDefinition)
                        : !mergeLowerModernDefinitions ? lowerModern : null;
                JsonObject legacy = object(bytes);
                if (translateFormats && baseline == null && legacy != null) {
                    String modelPath = VanillaItemFormats.modelPath(name);
                    // Hundreds of block items lost their item/ wrapper in 1.21.4. A pack
                    // overriding that wrapper still needs an explicit item definition.
                    if (modelPath != null && !modelPath.equals("item/" + name)) {
                        baseline = new JsonObject();
                        JsonObject model = VanillaItemFormats.fallback(name);
                        // A vanilla wrapper may inherit another item wrapper that was
                        // also removed, e.g. waxed_copper_bulb -> item/copper_bulb.
                        String parent = AssetFormatTranslator.id(legacy, "parent");
                        boolean removedParent = parent.startsWith("item/")
                                && modelPath.equals(VanillaItemFormats.modelPath(parent.substring(5)))
                                && !active.containsKey("assets/minecraft/models/" + parent + ".json")
                                && !lower.containsKey("assets/minecraft/models/" + parent + ".json");
                        if (!removedParent || legacy.has("textures") || legacy.has("elements") || legacy.has("display"))
                            model.addProperty("model", "minecraft:item/" + name);
                        baseline.add("model", model);
                        if (!legacy.has("overrides")) result.put(modernPath, PackTranslation.bytes(baseline));
                    } else if (legacy.has("overrides")) {
                        JsonObject model = VanillaItemFormats.fallback(name);
                        if (model != null) {
                            baseline = new JsonObject();
                            baseline.add("model", model);
                        }
                    }
                }
                JsonObject converted = convertLegacy(legacy, name, baseline);
                if (converted != null) {
                    if (ownModern != null) converted = mergeDefinition(ownModern, converted, modernPath);
                    result.put(modernPath, converted.toString().getBytes(StandardCharsets.UTF_8));
                }
            } catch (RuntimeException exception) {
                Logs.logWarning("Cannot convert legacy item rules for <blue>" + path + "</blue>");
                Logs.debug(exception);
            }
        });
        return result;
    }

    private static JsonObject fallbackBaseline(JsonObject itemDefinition) {
        if (!itemDefinition.has("model") || !itemDefinition.get("model").isJsonObject()) return null;
        JsonElement fallback = withoutCustomModelDataSelectors(itemDefinition.get("model"));
        if (fallback == null || !fallback.isJsonObject()) {
            // A selector without a fallback resolves to the client's missing-item model.
            // Keep the full definition so conversion does not replace that behavior with vanilla.
            return itemDefinition.deepCopy();
        }
        JsonObject baseline = new JsonObject();
        baseline.add("model", fallback);
        return baseline;
    }

    private static JsonElement withoutCustomModelDataSelectors(JsonElement element) {
        if (element.isJsonObject()) {
            JsonObject model = element.getAsJsonObject();
            if (selector(model)) {
                JsonElement fallback = model.get("fallback");
                return fallback != null && fallback.isJsonObject()
                        ? withoutCustomModelDataSelectors(fallback)
                        : null;
            }
            JsonObject copy = model.deepCopy();
            for (Map.Entry<String, JsonElement> entry : model.entrySet()) {
                if (entry.getValue().isJsonObject() || entry.getValue().isJsonArray()) {
                    JsonElement nested = withoutCustomModelDataSelectors(entry.getValue());
                    if (nested == null) return null;
                    copy.add(entry.getKey(), nested);
                }
            }
            return copy;
        }
        if (element.isJsonArray()) {
            JsonArray copy = new JsonArray();
            for (JsonElement child : element.getAsJsonArray()) {
                JsonElement nested = child.isJsonObject() || child.isJsonArray()
                        ? withoutCustomModelDataSelectors(child)
                        : child.deepCopy();
                if (nested == null) return null;
                copy.add(nested);
            }
            return copy;
        }
        return element.deepCopy();
    }

    private static JsonObject object(byte[] bytes) {
        return bytes == null ? null : JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    public static JsonObject convertLegacy(JsonObject legacy, String itemName, JsonObject baseline) {
        if (legacy == null || !legacy.has("overrides")) return null;
        JsonObject fallback;
        if (baseline != null && baseline.has("model")) fallback = baseline.getAsJsonObject("model").deepCopy();
        else {
            org.bukkit.Material material = org.bukkit.Material.getMaterial(itemName.toUpperCase(Locale.ROOT));
            if (material == null) return null;
            fallback = VanillaItemDefinitionGenerator.createLegacyConversionFallback(material);
            if (fallback == null) {
                Logs.logWarning("Cannot convert legacy rules for <blue>" + itemName + "</blue> without an existing modern item definition. Its vanilla item rendering is not supported by the fallback generator");
                return null;
            }
        }
        List<LegacyRule> rules = new ArrayList<>();
        List<String> properties = new ArrayList<>();
        for (JsonElement element : legacy.getAsJsonArray("overrides")) {
            if (!element.isJsonObject()) continue;
            JsonObject override = element.getAsJsonObject();
            if (!override.has("predicate") || !override.has("model")) continue;
            JsonObject predicates = override.getAsJsonObject("predicate");
            Map<String, java.math.BigDecimal> thresholds = new LinkedHashMap<>();
            boolean supported = true;
            for (Map.Entry<String, JsonElement> predicate : predicates.entrySet()) {
                String property = switch (predicate.getKey()) {
                    case "custom_model_data" -> "minecraft:custom_model_data";
                    case "damage" -> "minecraft:damage";
                    case "pull" -> itemName.equals("crossbow") ? "minecraft:crossbow/pull" : "minecraft:use_duration";
                    case "pulling", "blocking", "throwing", "tooting" -> "minecraft:using_item";
                    case "cast" -> "minecraft:fishing_rod/cast";
                    case "broken", "damaged" -> "minecraft:" + predicate.getKey();
                    case "charged", "firework" -> "minecraft:charge_type";
                    case "brushing" -> "minecraft:use_cycle";
                    case "filled" -> "minecraft:bundle/fullness";
                    case "trim_type" -> "minecraft:trim_material";
                    case "time" -> "minecraft:time";
                    case "angle" -> "minecraft:compass";
                    default -> null;
                };
                if (property == null) {
                    supported = false;
                    break;
                }
                java.math.BigDecimal threshold = predicate.getValue().getAsBigDecimal();
                if (legacyCondition(property) || property.equals("minecraft:charge_type")) {
                    if (threshold.signum() <= 0) continue;
                    if (threshold.compareTo(java.math.BigDecimal.ONE) > 0) {
                        supported = false;
                        break;
                    }
                    threshold = predicate.getKey().equals("firework")
                            ? java.math.BigDecimal.TWO : java.math.BigDecimal.ONE;
                }
                thresholds.merge(property, threshold, java.math.BigDecimal::max);
            }
            if (supported) {
                JsonObject model = new JsonObject();
                model.addProperty("type", "minecraft:model");
                model.add("model", override.get("model").deepCopy());
                rules.add(new LegacyRule(thresholds, model));
                for (String property : thresholds.keySet()) if (!properties.contains(property)) properties.add(property);
            } else Logs.logWarning("Cannot convert legacy item rule for <blue>" + itemName + "</blue> with predicates <blue>" + predicates.keySet() + "</blue>");
        }
        if (rules.isEmpty()) return null;
        Collections.reverse(properties);
        if (rules.size() > 1 && properties.remove("minecraft:custom_model_data"))
            properties.addFirst("minecraft:custom_model_data");
        JsonObject result = baseline == null ? new JsonObject() : baseline.deepCopy();
        result.add("model", legacySelectors(rules, properties, 0, fallback));
        return result;
    }

    private record LegacyRule(Map<String, java.math.BigDecimal> thresholds, JsonObject model) {}

    private static boolean legacyCondition(String property) {
        return switch (property) {
            case "minecraft:using_item", "minecraft:fishing_rod/cast", "minecraft:broken", "minecraft:damaged" -> true;
            default -> false;
        };
    }

    private static JsonObject legacySelectors(List<LegacyRule> rules, List<String> properties, int index, JsonObject fallback) {
        // A matching rule replaces every earlier rule, including the original baseline.
        for (int i = rules.size() - 1; i >= 0; i--) {
            if (rules.get(i).thresholds().isEmpty()) {
                fallback = rules.get(i).model();
                rules = rules.subList(i + 1, rules.size());
                break;
            }
        }
        if (rules.isEmpty()) return fallback;
        String property = properties.get(index);
        SortedSet<java.math.BigDecimal> thresholds = new TreeSet<>();
        for (LegacyRule rule : rules) {
            java.math.BigDecimal threshold = rule.thresholds().get(property);
            if (threshold != null) thresholds.add(threshold);
        }
        if (thresholds.isEmpty()) return legacySelectors(rules, properties, index + 1, fallback);
        JsonObject unmatched = legacySelectors(legacyBranch(rules, property, null), properties, index + 1, fallback);
        JsonObject node = new JsonObject();
        node.addProperty("property", property);
        if (property.equals("minecraft:trim_material")) {
            JsonArray cases = new JsonArray();
            for (int i = 0; i < VanillaItemFormats.LEGACY_TRIMS.size(); i++) {
                var threshold = java.math.BigDecimal.valueOf(i + 1, 1);
                JsonObject matched = legacySelectors(legacyBranch(rules, property, threshold), properties, index + 1, fallback);
                if (matched.equals(unmatched)) continue;
                JsonObject entry = new JsonObject();
                entry.addProperty("when", "minecraft:" + VanillaItemFormats.LEGACY_TRIMS.get(i));
                entry.add("model", matched);
                cases.add(entry);
            }
            if (cases.isEmpty()) return unmatched;
            node.addProperty("type", "minecraft:select");
            node.add("cases", cases);
            node.add("fallback", unmatched);
        } else if (property.equals("minecraft:charge_type")) {
            JsonArray cases = new JsonArray();
            for (String charge : List.of("arrow", "rocket")) {
                var threshold = charge.equals("rocket") ? java.math.BigDecimal.TWO : java.math.BigDecimal.ONE;
                JsonObject matched = legacySelectors(legacyBranch(rules, property, threshold), properties, index + 1, fallback);
                if (matched.equals(unmatched)) continue;
                JsonObject entry = new JsonObject();
                entry.addProperty("when", charge);
                entry.add("model", matched);
                cases.add(entry);
            }
            if (cases.isEmpty()) return unmatched;
            node.addProperty("type", "minecraft:select");
            node.add("cases", cases);
            node.add("fallback", unmatched);
        } else if (legacyCondition(property)) {
            JsonObject matched = legacySelectors(legacyBranch(rules, property, java.math.BigDecimal.ONE), properties, index + 1, fallback);
            if (matched.equals(unmatched)) return unmatched;
            node.addProperty("type", "minecraft:condition");
            node.add("on_true", matched);
            node.add("on_false", unmatched);
        } else {
            JsonArray entries = new JsonArray();
            JsonObject previous = unmatched;
            for (java.math.BigDecimal threshold : thresholds) {
                JsonObject matched = legacySelectors(legacyBranch(rules, property, threshold), properties, index + 1, fallback);
                if (matched.equals(previous)) continue;
                JsonObject entry = new JsonObject();
                entry.addProperty("threshold", threshold);
                entry.add("model", matched);
                entries.add(entry);
                previous = matched;
            }
            if (entries.isEmpty()) return unmatched;
            node.addProperty("type", "minecraft:range_dispatch");
            if (property.equals("minecraft:custom_model_data")) node.addProperty("index", 0);
            if (property.equals("minecraft:use_duration")) node.addProperty("scale", 0.05);
            if (property.equals("minecraft:time")) node.addProperty("source", "daytime");
            if (property.equals("minecraft:compass")) node.addProperty("target", "spawn");
            if (property.equals("minecraft:use_cycle")) {
                node.addProperty("period", 10);
                node.addProperty("scale", 0.1);
            }
            node.add("entries", entries);
            node.add("fallback", unmatched);
        }
        return node;
    }

    private static List<LegacyRule> legacyBranch(List<LegacyRule> rules, String property, java.math.BigDecimal value) {
        List<LegacyRule> branch = new ArrayList<>();
        for (LegacyRule rule : rules) {
            java.math.BigDecimal threshold = rule.thresholds().get(property);
            if (threshold == null) branch.add(rule);
            else if (value != null && value.compareTo(threshold) >= 0) {
                Map<String, java.math.BigDecimal> remaining = new LinkedHashMap<>(rule.thresholds());
                remaining.remove(property);
                branch.add(new LegacyRule(remaining, rule.model()));
            }
        }
        return branch;
    }

    @Deprecated(forRemoval = false)
    public static JsonObject mergeDefinition(JsonObject higher, JsonObject lower) {
        return mergeDefinition(higher, lower, null);
    }

    public static JsonObject mergeDefinition(JsonObject higher, JsonObject lower, String resourcePath) {
        try {
            JsonObject result = lower.deepCopy();
            higher.entrySet().forEach(e -> result.add(e.getKey(), e.getValue().deepCopy()));
            if (higher.has("model") && lower.has("model")) {
                if (!higher.get("model").isJsonObject() || !lower.get("model").isJsonObject()) {
                    Logs.logWarning("Cannot merge malformed duplicate modern item definitions<blue>" + pathContext(resourcePath) + "</blue>. Keeping the higher priority definition.");
                    return higher.deepCopy();
                }
                result.add("model", mergeModel(higher.getAsJsonObject("model"), lower.getAsJsonObject("model"), resourcePath));
            }
            return result;
        } catch (RuntimeException exception) {
            Logs.logWarning("Cannot merge malformed duplicate modern item definitions<blue>" + pathContext(resourcePath) + "</blue>. Keeping the higher priority definition.");
            return higher.deepCopy();
        }
    }

    private static boolean selector(JsonObject model) {
        String type = model.has("type") ? model.get("type").getAsString().replace("minecraft:", "") : "";
        return (type.equals("select") || type.equals("range_dispatch")) && model.has("property")
                && model.get("property").getAsString().replace("minecraft:", "").equals("custom_model_data");
    }

    private static JsonObject settings(JsonObject model) {
        JsonObject result = model.deepCopy();
        result.remove("entries");
        result.remove("cases");
        result.remove("fallback");
        if (!result.has("index")) result.addProperty("index", 0);
        for (String key : List.of("property", "type"))
            result.addProperty(key, AssetFormatTranslator.id(model, key));
        if (model.has("entries") && scale(model).signum() > 0) result.remove("scale");
        return result;
    }

    private static java.math.BigDecimal scale(JsonObject selector) {
        return selector.has("scale") ? selector.get("scale").getAsBigDecimal() : java.math.BigDecimal.ONE;
    }

    public static JsonObject mergeModel(JsonObject higher, JsonObject lower) {
        return mergeModel(higher, lower, null);
    }

    private static JsonObject mergeModel(JsonObject higher, JsonObject lower, String resourcePath) {
        JsonObject result = higher.deepCopy();
        if (!selector(higher)) {
            if (higher.has("entries") || higher.has("cases")) {
                String key = higher.has("entries") ? "entries" : "cases";
                JsonArray branches = new JsonArray();
                for (JsonElement element : higher.getAsJsonArray(key)) {
                    JsonObject branch = element.getAsJsonObject().deepCopy();
                    if (branch.has("model")) branch.add("model", mergeModel(branch.getAsJsonObject("model"), lower, resourcePath));
                    branches.add(branch);
                }
                result.add(key, branches);
                if (higher.has("fallback")) result.add("fallback", mergeModel(higher.getAsJsonObject("fallback"), lower, resourcePath));
                return result;
            }
            if (higher.has("on_true") && higher.has("on_false")) {
                result.add("on_true", mergeModel(higher.getAsJsonObject("on_true"), lower, resourcePath));
                result.add("on_false", mergeModel(higher.getAsJsonObject("on_false"), lower, resourcePath));
                return result;
            }
            if (higher.has("models")) {
                if (lower.has("models") && higher.getAsJsonArray("models").size() == lower.getAsJsonArray("models").size()) {
                    JsonArray parts = new JsonArray();
                    for (int i = 0; i < higher.getAsJsonArray("models").size(); i++)
                        parts.add(mergeModel(higher.getAsJsonArray("models").get(i).getAsJsonObject(), lower.getAsJsonArray("models").get(i).getAsJsonObject(), resourcePath));
                    result.add("models", parts);
                } else if (selector(lower) && hasCompatibleSelector(higher, lower)) {
                    result = mergeNestedSelector(higher, lower, resourcePath);
                } else {
                    String location = resourcePath == null ? "" : " at <blue>" + resourcePath + "</blue>";
                    Logs.logWarning("The imported item rules for the composite model" + location + " cannot be combined. Keeping the higher priority composite model.");
                }
                return result;
            }
            return selector(lower) ? withFallback(lower, higher) : result;
        }
        if (selector(lower) && settings(higher).equals(settings(lower))) {
            boolean range = higher.has("entries");
            String key = range ? "entries" : "cases";
            List<JsonObject> entries = new ArrayList<>();
            Set<JsonElement> seen = new HashSet<>();
            for (JsonObject source : List.of(higher, lower)) {
                if (!source.has(key)) continue;
                for (JsonElement element : source.getAsJsonArray(key)) {
                    JsonObject entry = element.getAsJsonObject().deepCopy();
                    if (range) {
                        // Thresholds are compared against the scaled input. Express both packs
                        // in the higher priority selector's units before resolving collisions.
                        var threshold = entry.get("threshold").getAsBigDecimal();
                        if (source == lower && scale(lower).compareTo(scale(higher)) != 0) {
                            threshold = threshold.multiply(scale(higher)).divide(scale(lower), java.math.MathContext.DECIMAL64);
                            entry.addProperty("threshold", threshold);
                        }
                        if (seen.add(new JsonPrimitive(threshold.stripTrailingZeros()))) entries.add(entry);
                    } else {
                        JsonElement when = entry.get("when");
                        JsonArray values = new JsonArray();
                        if (when.isJsonArray()) values = when.getAsJsonArray();
                        else values.add(when);
                        JsonArray remaining = new JsonArray();
                        for (JsonElement value : values) if (seen.add(value)) remaining.add(value.deepCopy());
                        if (!remaining.isEmpty()) {
                            entry.add("when", remaining.size() == 1 ? remaining.get(0) : remaining);
                            entries.add(entry);
                        }
                    }
                }
            }
            if (range) entries.sort(Comparator.comparing(e -> e.get("threshold").getAsBigDecimal()));
            JsonArray merged = new JsonArray();
            entries.forEach(merged::add);
            result.add(key, merged);
            if (higher.has("fallback") && lower.has("fallback"))
                result.add("fallback", mergeModel(higher.getAsJsonObject("fallback"), lower.getAsJsonObject("fallback"), resourcePath));
            else if (lower.has("fallback")) result.add("fallback", lower.get("fallback").deepCopy());
        } else {
            JsonObject fallback = higher.has("fallback") ? higher.getAsJsonObject("fallback") : null;
            result.add("fallback", fallback != null ? mergeModel(fallback, lower, resourcePath) : lower.deepCopy());
        }
        return result;
    }

    private static boolean hasCompatibleSelector(JsonElement tree, JsonObject lower) {
        if (tree.isJsonObject()) {
            JsonObject object = tree.getAsJsonObject();
            if (selector(object) && settings(object).equals(settings(lower))) return true;
            for (Map.Entry<String, JsonElement> entry : object.entrySet())
                if (hasCompatibleSelector(entry.getValue(), lower)) return true;
        } else if (tree.isJsonArray()) {
            for (JsonElement element : tree.getAsJsonArray()) if (hasCompatibleSelector(element, lower)) return true;
        }
        return false;
    }

    private static JsonObject mergeNestedSelector(JsonObject tree, JsonObject lower, String resourcePath) {
        if (selector(tree) && settings(tree).equals(settings(lower))) return mergeModel(tree, lower, resourcePath);
        JsonObject result = tree.deepCopy();
        for (Map.Entry<String, JsonElement> entry : tree.entrySet()) {
            if (entry.getValue().isJsonObject()) result.add(entry.getKey(), mergeNestedSelector(entry.getValue().getAsJsonObject(), lower, resourcePath));
            else if (entry.getValue().isJsonArray()) {
                JsonArray array = new JsonArray();
                for (JsonElement value : entry.getValue().getAsJsonArray())
                    array.add(value.isJsonObject() ? mergeNestedSelector(value.getAsJsonObject(), lower, resourcePath) : value.deepCopy());
                result.add(entry.getKey(), array);
            }
        }
        return result;
    }

    private static JsonObject withFallback(JsonObject model, JsonObject fallback) {
        JsonObject result = model.deepCopy();
        if (selector(model)) {
            result.add("fallback", model.has("fallback") && selector(model.getAsJsonObject("fallback"))
                    ? withFallback(model.getAsJsonObject("fallback"), fallback) : fallback.deepCopy());
        }
        return result;
    }

    @Deprecated(forRemoval = false)
    public static JsonObject mergeLegacy(JsonObject higher, JsonObject lower) {
        return mergeLegacy(higher, lower, null);
    }

    public static JsonObject mergeLegacy(JsonObject higher, JsonObject lower, String resourcePath) {
        try {
            JsonObject result = lower.deepCopy();
            higher.entrySet().forEach(e -> result.add(e.getKey(), e.getValue().deepCopy()));
            if (lower.has("textures") && higher.has("textures")) {
                JsonObject textures = lower.getAsJsonObject("textures").deepCopy();
                higher.getAsJsonObject("textures").entrySet().forEach(e -> textures.add(e.getKey(), e.getValue().deepCopy()));
                result.add("textures", textures);
            }
            JsonArray overrides = mergeOverrides(higher.getAsJsonArray("overrides"), lower.getAsJsonArray("overrides"));
            if (!overrides.isEmpty()) result.add("overrides", overrides);
            return result;
        } catch (RuntimeException exception) {
            Logs.logWarning("Cannot merge malformed duplicate legacy item models<blue>" + pathContext(resourcePath) + "</blue>. Keeping the higher priority model.");
            return higher.deepCopy();
        }
    }

    static JsonArray mergeOverrides(JsonArray higher, JsonArray lower) {
        List<JsonObject> overrides = new ArrayList<>();
        for (JsonArray source : new JsonArray[]{lower, higher}) {
            if (source == null) continue;
            for (JsonElement entry : source) {
                if (!(entry instanceof JsonObject rule) || !rule.has("predicate")) continue;
                overrides.removeIf(existing -> existing.get("predicate").equals(rule.get("predicate")));
                overrides.add(rule.deepCopy());
            }
        }
        // Compound and unconditional predicates depend on source order. Only
        // sort when every rule is a Custom Model Data threshold.
        if (overrides.stream().allMatch(ItemModelMerger::hasOnlyCustomModelDataPredicate)) {
            overrides.sort(Comparator.comparing(e -> e.getAsJsonObject("predicate")
                    .get("custom_model_data").getAsBigDecimal()));
        }
        JsonArray result = new JsonArray();
        overrides.forEach(result::add);
        return result;
    }

    private static boolean hasOnlyCustomModelDataPredicate(JsonObject override) {
        JsonObject predicate = override.getAsJsonObject("predicate");
        return predicate.size() == 1 && predicate.has("custom_model_data");
    }

    private static String pathContext(String resourcePath) {
        return resourcePath == null ? " because the caller did not provide a resource path" : " at " + resourcePath;
    }
}
