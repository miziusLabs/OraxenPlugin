package io.th0rgal.oraxen.pack.generation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class PackTranslationTest {
    private static final String HEAD = "assets/minecraft/items/player_head.json";
    private static final String BLOCKS = "assets/minecraft/atlases/blocks.json";

    @Test
    void deletingSourcesRemovesGeneratedCopiesAndKeepsAuthoredAlternatives() {
        String textures = "assets/minecraft/textures/";
        String grass = textures + "block/grass.png";
        String sun = textures + "environment/sun.png";
        String modernSun = textures + "environment/celestial/sun.png";
        var translation = new PackTranslation();
        var files = translation.translateLayer(Map.of(grass, new byte[]{1}, grass + ".mcmeta", new byte[]{4}, sun, new byte[]{2},
                modernSun, new byte[]{3}), Map.of(), new JsonObject(), "plants", true).files();
        translation.rememberSnapshot("", files);
        assertTrue(files.containsKey(textures + "block/short_grass.png"));
        files.remove(grass);
        files.remove(sun);
        translation.translateOutput(files, new JsonObject());
        assertEquals(Set.of(modernSun, grass + ".mcmeta"), files.keySet());
    }

    @Test
    void replacingOneMoonSpriteRebuildsTheSheetWithTheOtherPhases() throws IOException {
        String root = "assets/minecraft/textures/environment/";
        String sheet = root + "moon_phases.png";
        var image = new BufferedImage(128, 64, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(32, 0, 0xff112233);
        var png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        var sprites = new LinkedHashMap<String, byte[]>();
        sprites.put(sheet, png.toByteArray());
        SpriteSheetRules.translate(new PackTranslation.Layer(sprites), 15);
        sprites.remove(sheet);

        var translation = new PackTranslation();
        var files = translation.translateLayer(sprites, Map.of(), new JsonObject(), "moon", true).files();
        translation.rememberSnapshot("", files);
        files.put(root + "celestial/moon/full_moon.png", sprites.get(root + "celestial/moon/waning_gibbous.png"));
        translation.translateOutput(files, new JsonObject());

        var rebuilt = ImageIO.read(new ByteArrayInputStream(files.get(sheet)));
        assertEquals(0xff112233, rebuilt.getRGB(0, 0));
        assertEquals(0xff112233, rebuilt.getRGB(32, 0));
    }

    @Test
    void translatesEachSourceBeforeCombiningNumericRules() {
        var translation = new PackTranslation();
        String model = "assets/minecraft/models/item/paper.json";
        String definition = "assets/minecraft/items/paper.json";
        var old = translation.translateLayer(Map.of(model, """
                {"parent":"item/generated","textures":{"layer0":"item/paper"},
                 "overrides":[{"predicate":{"custom_model_data":20},"model":"a:high"}]}
                """.getBytes(UTF_8)), Map.of(), new JsonObject(), "old.zip", true).files();
        var modern = translation.translateLayer(Map.of(definition, """
                {"model":{"type":"minecraft:range_dispatch","property":"minecraft:custom_model_data","scale":2,
                  "entries":[{"threshold":10,"model":{"type":"minecraft:model","model":"b:low"}}],
                  "fallback":{"type":"model","model":"item/gold_ingot"}}}
                """.getBytes(UTF_8)), old, new JsonObject(), "modern.zip", true).files();

        JsonObject legacy = PackMerger.object(modern.get(model));
        assertEquals(JsonParser.parseString("""
                [{"predicate":{},"model":"item/gold_ingot"},
                 {"predicate":{"custom_model_data":5},"model":"b:low"},
                 {"predicate":{"custom_model_data":20},"model":"a:high"}]
                """), legacy.get("overrides"));
        JsonObject merged = ItemModelMerger.mergeDefinition(PackMerger.object(modern.get(definition)),
                PackMerger.object(old.get(definition)), definition);
        var entries = merged.getAsJsonObject("model").getAsJsonArray("entries");
        assertEquals(2, entries.size());
        assertEquals(40, entries.get(1).getAsJsonObject().get("threshold").getAsInt());

        var top = translation.translateLayer(Map.of(definition, """
                {"model":{"type":"model","model":"item/paper"}}
                """.getBytes(UTF_8)), modern, new JsonObject(), "top.zip", true).files();
        var plain = PackMerger.object(top.get(model));
        assertEquals("item/paper", plain.getAsJsonObject("textures").get("layer0").getAsString());
        assertEquals(2, plain.getAsJsonArray("overrides").size());
    }

    @Test
    void eventReplacementUpdatesGeneratedOverridesAndKeepsAuthoredGeometry() {
        String definition = "assets/minecraft/items/torch.json";
        String model = "assets/minecraft/models/item/torch.json";
        String original = """
                {"model":{"type":"range_dispatch","property":"custom_model_data",
                  "entries":[{"threshold":7,"model":{"type":"model","model":"item/diamond"}}],
                  "fallback":{"type":"model","model":"item/torch"}}}
                """;
        var translation = new PackTranslation();
        var files = translation.translateLayer(Map.of(definition, original.getBytes(UTF_8)),
                Map.of(), new JsonObject(), "torches", true).files();
        translation.rememberSnapshot("", files);
        files.put(definition, original.replace("diamond", "emerald").getBytes(UTF_8));

        assertEquals(Set.of(model), translation.translateOutput(files, new JsonObject()));
        var legacy = PackMerger.object(files.get(model));
        assertEquals("minecraft:block/torch", legacy.getAsJsonObject("textures").get("layer0").getAsString());
        assertEquals("item/emerald", legacy.getAsJsonArray("overrides").get(0).getAsJsonObject().get("model").getAsString());

        var authoredModel = """
                {"parent":"custom:handheld_torch"}
                """.getBytes(UTF_8);
        files = translation.translateLayer(Map.of(model, authoredModel, definition, original.getBytes(UTF_8)),
                Map.of(), new JsonObject(), "torches", true).files();
        translation.rememberSnapshot("", files);
        files.put(definition, original.replace("diamond", "emerald").getBytes(UTF_8));
        assertTrue(translation.translateOutput(files, new JsonObject()).isEmpty());
        var authored = PackMerger.object(files.get(model));
        assertEquals("custom:handheld_torch", authored.get("parent").getAsString());
        assertEquals("item/emerald", authored.getAsJsonArray("overrides").get(0).getAsJsonObject().get("model").getAsString());
    }

    @Test
    void sparseTrimSelectionReturnsToTheFallbackAfterQuartz() {
        var definition = JsonParser.parseString("""
                {"model":{"type":"select","property":"trim_material",
                  "cases":[{"when":"minecraft:quartz","model":{"type":"model","model":"item/diamond"}}],
                  "fallback":{"type":"model","model":"item/iron_helmet"}}}
                """).getAsJsonObject();
        var helmet = new ModernToLegacyItemTranslator("iron_helmet").translate(definition, null, null);
        assertEquals(JsonParser.parseString("""
                [{"predicate":{"trim_type":0.1},"model":"item/diamond"},
                 {"predicate":{"trim_type":0.2},"model":"item/iron_helmet"}]
                """), helmet.get("overrides"));
    }

    @Test
    void pluralModelFolderUsesTheClientBlockNames() {
        var rules = new AssetFormatTranslator("assets/example/models/items/sprig.json", """
                {"parent":"minecraft:block/bee_nest_empty","textures":{"layer0":"minecraft:block/short_grass"}}
                """.getBytes(UTF_8));
        var old = PackMerger.object(rules.forFormat(15));
        assertEquals("minecraft:block/bee_nest", old.get("parent").getAsString());
        assertEquals("minecraft:block/grass", old.getAsJsonObject("textures").get("layer0").getAsString());
        assertEquals("minecraft:block/bee_nest_empty", PackMerger.object(rules.forFormat(42)).get("parent").getAsString());
    }

    @Test
    void furnaceBackgroundOnlyProvidesProgressSpritesForOlderSheets() throws IOException {
        var sheet = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
        sheet.setRGB(176, 0, 0xffffffff);
        var png = new ByteArrayOutputStream();
        ImageIO.write(sheet, "png", png);
        var files = new LinkedHashMap<String, byte[]>();
        files.put("assets/minecraft/textures/gui/container/furnace.png", png.toByteArray());
        SpriteSheetRules.translate(new PackTranslation.Layer(files), 46);
        assertEquals(1, files.size());
        SpriteSheetRules.translate(new PackTranslation.Layer(files), 0);
        String sprites = "assets/minecraft/textures/gui/sprites/container/";
        assertTrue(files.containsKey(sprites + "furnace/lit_progress.png"));
        assertTrue(files.containsKey(sprites + "blast_furnace/lit_progress.png"));
        assertFalse(files.containsKey(sprites + "furnace/burn_progress.png"));
        SpriteSheetRules.translate(new PackTranslation.Layer(files), 15);
        assertTrue(files.containsKey(sprites + "furnace/burn_progress.png"));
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
        var rules = new AssetFormatTranslator(HEAD, """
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
        var rules = new AssetFormatTranslator("assets/demo/models/block/custom.json", """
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
        TextureFormatRules.addAliases(new PackTranslation.Layer(files));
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
        var files = new PackTranslation().translateLayer(old, Map.of(), new JsonObject(), "pets", true).files();
        String path = "assets/minecraft/items/pig_spawn_egg.json";
        var metadata = new JsonObject();
        TranslationOverlays.apply(files, metadata);
        var early = resolve(files, metadata, path, 46, 0).getAsJsonObject("model").getAsJsonObject("fallback");
        assertEquals(2, early.getAsJsonArray("tints").size());
        var current = resolve(files, metadata, path, 104, 0).getAsJsonObject("model");
        assertEquals("minecraft:item/pig_spawn_egg", current.getAsJsonObject("fallback").get("model").getAsString());
        assertTrue(current.toString().contains("example:pet"));
        var wrapper = resolve(files, metadata, "assets/minecraft/models/item/pig_spawn_egg.json", 55, 0);
        assertEquals("minecraft:item/generated", wrapper.get("parent").getAsString());
        assertEquals("minecraft:item/pig_spawn_egg", wrapper.getAsJsonObject("textures").get("layer0").getAsString());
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
        long format = major * PackFormatRange.MINOR_SCALE + minor;
        byte[] result = files.get(path);
        for (JsonElement element : metadata.getAsJsonObject("overlays").getAsJsonArray("entries")) {
            JsonObject entry = element.getAsJsonObject();
            PackFormatRange range = PackFormatRange.parse(entry);
            if (range.contains(format))
                result = files.getOrDefault(entry.get("directory").getAsString() + "/" + path, result);
        }
        return PackMerger.object(result);
    }
}
