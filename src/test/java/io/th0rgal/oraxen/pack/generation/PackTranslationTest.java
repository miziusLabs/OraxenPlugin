package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class PackTranslationTest {
    private static final String HEAD = "assets/minecraft/items/player_head.json";
    private static final String BLOCKS = "assets/minecraft/atlases/blocks.json";

    @Test
    void translatesEachSourceBeforeCombiningNumericRules() {
        var translation = new PackTranslation();
        String model = "assets/minecraft/models/item/paper.json";
        String definition = "assets/minecraft/items/paper.json";
        var old = translation.translateLayer(Map.of(model, """
                {"parent":"item/generated","textures":{"layer0":"item/paper"},
                 "overrides":[{"predicate":{"custom_model_data":20},"model":"a:high"}]}
                """.getBytes(UTF_8)), Map.of(), new JsonObject(), "old.zip", true);
        var modern = translation.translateLayer(Map.of(definition, """
                {"model":{"type":"minecraft:range_dispatch","property":"minecraft:custom_model_data","scale":2,
                  "entries":[{"threshold":10,"model":{"type":"minecraft:model","model":"b:low"}}],
                  "fallback":{"type":"model","model":"item/paper"}}}
                """.getBytes(UTF_8)), old, new JsonObject(), "modern.zip", true);

        JsonObject legacy = ItemModelMerger.mergeLegacy(PackMerger.object(modern.get(model)), PackMerger.object(old.get(model)), model);
        assertEquals(JsonParser.parseString("""
                [{"predicate":{"custom_model_data":5},"model":"b:low"},
                 {"predicate":{"custom_model_data":20},"model":"a:high"}]
                """), legacy.get("overrides"));
        JsonObject merged = ItemModelMerger.mergeDefinition(PackMerger.object(modern.get(definition)),
                PackMerger.object(old.get(definition)), definition);
        var entries = merged.getAsJsonObject("model").getAsJsonArray("entries");
        assertEquals(2, entries.size());
        assertEquals(40, entries.get(1).getAsJsonObject().get("threshold").getAsInt());
    }

    @Test
    void translatesNestedHeadsAndAtlasesWithoutOverridingAnExplicitOverlay() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put(HEAD, """
                {"model":{"type":"composite","models":[{"type":"special","base":"item/template_skull",
                 "model":{"type":"minecraft:head","kind":"player"}}]}}
                """.getBytes(UTF_8));
        files.put("custom/" + HEAD, """
                {"model":{"type":"model","model":"example:custom"}}
                """.getBytes(UTF_8));
        files.put("assets/minecraft/atlases/items.json", """
                {"sources":[{"type":"single","resource":"example:icon"}]}
                """.getBytes(UTF_8));
        JsonObject metadata = JsonParser.parseString("""
                {"overlays":{"entries":[{"directory":"custom","min_format":75,"max_format":[84,0]}]}}
                """).getAsJsonObject();
        TranslationOverlays.apply(files, metadata);
        assertTrue(resolve(files, metadata, BLOCKS, 15, 0).toString().contains("example:icon"));
        assertTrue(resolve(files, metadata, BLOCKS, 75, 0).getAsJsonArray("sources").isEmpty());
        assertTrue(resolve(files, metadata, HEAD, 55, 0).toString().contains("\"kind\":\"player\""));
        assertTrue(resolve(files, metadata, HEAD, 63, 0).toString().contains("minecraft:player_head"));
        assertTrue(resolve(files, metadata, HEAD, 84, 0).toString().contains("example:custom"));
        assertTrue(resolve(files, metadata, HEAD, 84, 1).toString().contains("transformation"));
        assertTrue(resolve(files, metadata, HEAD, 104, 0).toString().contains("minecraft:player_head"));
    }

    @Test
    void preservesExplicitHeadTexturesAndConvertsRemovedSignRenderers() {
        var rules = new ResourcePackRules(HEAD, """
                {"model":{"type":"composite","models":[
                  {"type":"special","base":"item/template_skull","model":{"type":"head","kind":"player","texture":"qa:skin"}},
                  {"type":"special","base":"item/oak_sign","model":{"type":"standing_sign","wood_type":"oak","attachment":"wall"}}
                ]}}
                """.getBytes(UTF_8));
        var models = PackMerger.object(rules.forFormat(104)).getAsJsonObject("model").getAsJsonArray("models");
        assertEquals("qa:skin", models.get(0).getAsJsonObject().getAsJsonObject("model").get("texture").getAsString());
        assertEquals("minecraft:block/oak_wall_sign", models.get(1).getAsJsonObject().get("model").getAsString());
        assertTrue(PackMerger.object(rules.forFormat(46)).toString().contains("standing_sign"));
    }

    @Test
    void restoresTheOriginalGeometryAfterAnOlderClientNeedsAnApproximation() {
        var rules = new ResourcePackRules("assets/demo/models/block/custom.json", """
                {"parent":"block/cube_top","elements":[{"shade":false,"light_emission":3,
                  "rotation":{"origin":[8,8,8],"x":15,"y":30}}]}
                """.getBytes(UTF_8));
        var old = PackMerger.object(rules.forFormat(15)).getAsJsonArray("elements").get(0).getAsJsonObject();
        assertFalse(old.has("light_emission"));
        assertEquals(JsonParser.parseString("""
                {"origin":[8,8,8],"angle":22.5,"axis":"y"}
                """), old.get("rotation"));
        var modern = PackMerger.object(rules.forFormat(104));
        assertEquals("minecraft:block/cube_bottom_top", modern.get("parent").getAsString());
        assertEquals(JsonParser.parseString("""
                [{"light_emission":3,"rotation":{"origin":[8,8,8],"x":15,"y":30},"shade_direction_override":"up"}]
                """), modern.get("elements"));
    }

    @Test
    void retainsArmorTexturesAndTrimPalettesAcrossDirectoryChanges() {
        var files = new LinkedHashMap<String, byte[]>();
        byte[] texture = {1};
        files.put("assets/custom/textures/models/armor/fire_layer_2_overlay.png", texture);
        files.put("assets/custom/textures/trims/color_palettes/blue.png", texture);
        files.put(BLOCKS, """
                {"sources":[{"type":"paletted_permutations","textures":["item/armor"],
                  "palette_key":"minecraft:trims/color_palettes/trim_palette",
                  "permutations":{"blue":"custom:trims/color_palettes/blue"}}]}
                """.getBytes(UTF_8));
        TextureFormatRules.addAliases(files);
        assertArrayEquals(texture, files.get("assets/custom/textures/entity/equipment/humanoid_leggings/fire_overlay.png"));
        assertArrayEquals(texture, files.get("assets/custom/textures/palettes/trim/blue.png"));
        var metadata = new JsonObject();
        TranslationOverlays.apply(files, metadata);
        assertTrue(resolve(files, metadata, BLOCKS, 97, 1).toString().contains("custom:trim/blue"));
        assertTrue(resolve(files, metadata, BLOCKS, 88, 0).toString().contains("custom:trims/color_palettes/blue"));
    }

    @Test
    void legacyEggOverridesKeepTheTintedFallbackUntilIndividualEggSpritesExist() {
        var old = Map.of("assets/minecraft/models/item/pig_spawn_egg.json", """
                {"parent":"minecraft:item/template_spawn_egg",
                 "overrides":[{"predicate":{"custom_model_data":4},"model":"example:pet"}]}
                """.getBytes(UTF_8));
        var files = new PackTranslation().translateLayer(old, Map.of(), new JsonObject(), "pets", true);
        String path = "assets/minecraft/items/pig_spawn_egg.json";
        var metadata = new JsonObject();
        TranslationOverlays.apply(files, metadata);
        var early = resolve(files, metadata, path, 46, 0).getAsJsonObject("model").getAsJsonObject("fallback");
        assertEquals(2, early.getAsJsonArray("tints").size());
        var current = resolve(files, metadata, path, 104, 0).getAsJsonObject("model");
        assertEquals("minecraft:item/pig_spawn_egg", current.getAsJsonObject("fallback").get("model").getAsString());
        assertTrue(current.toString().contains("example:pet"));
    }

    @Test
    void limitsEachDownloadToItsOwnOverlays() {
        var original = JsonParser.parseString("""
                {"overlays":{"entries":[
                  {"directory":"legacy","formats":[18,32]},
                  {"directory":"shared","formats":[42,55]},
                  {"directory":"modern","min_format":63,"max_format":[84,1]},
                  {"directory":"shared","min_format":97,"max_format":104}
                ]}}
                """).getAsJsonObject();
        var legacy = original.deepCopy();
        assertEquals(Set.of("modern"), TranslationOverlays.restrictTo(legacy, 15, 45));
        var entries = legacy.getAsJsonObject("overlays").getAsJsonArray("entries");
        assertEquals(2, entries.size());
        assertEquals(45, entries.get(1).getAsJsonObject().get("max_format").getAsInt());

        assertEquals(Set.of("legacy"), TranslationOverlays.restrictTo(original, 46, 999));
        entries = original.getAsJsonObject("overlays").getAsJsonArray("entries");
        assertEquals(3, entries.size());
        assertEquals(46, entries.get(0).getAsJsonObject().get("min_format").getAsInt());
        assertEquals(JsonParser.parseString("[84,1]"), entries.get(1).getAsJsonObject().get("max_format"));
    }

    private static JsonObject resolve(Map<String, byte[]> files, JsonObject metadata, String path, int major, int minor) {
        long format = major * PackMerger.MINOR_SCALE + minor;
        byte[] result = files.get(path);
        for (JsonElement element : metadata.getAsJsonObject("overlays").getAsJsonArray("entries")) {
            JsonObject entry = element.getAsJsonObject();
            long[] range = PackMerger.range(entry);
            if (range[0] <= format && format <= range[1])
                result = files.getOrDefault(entry.get("directory").getAsString() + "/" + path, result);
        }
        return PackMerger.object(result);
    }
}
