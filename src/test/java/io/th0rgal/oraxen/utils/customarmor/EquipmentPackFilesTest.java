package io.th0rgal.oraxen.utils.customarmor;

import com.google.gson.JsonParser;
import io.th0rgal.oraxen.utils.SemanticServerVersion;
import io.th0rgal.oraxen.utils.VirtualFile;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class EquipmentPackFilesTest {

    @Test
    void partialMigrationOverridesOnlyTheConfiguredLayer() throws IOException {
        String source = "assets/minecraft/textures/default/armors/";
        String target = "assets/oraxen/textures/entity/equipment/";
        String metadata = "{\"texture\":{\"blur\":true}}";
        List<VirtualFile> files = new ArrayList<>(List.of(
                file(source + "amethyst_armor_layer_1.png", "legacy humanoid"),
                file(source + "amethyst_armor_layer_2.png", "legacy leggings"),
                file(source + "amethyst_top.png", "explicit humanoid"),
                file(source + "amethyst_top.png.mcmeta", metadata),
                file(target + "humanoid/amethyst.png.mcmeta", "{\"texture\":{\"blur\":false}}")));
        EquipmentSet set = new EquipmentSet("amethyst",
                Map.of(EquipmentLayer.HUMANOID, "default/armors/amethyst_top"),
                List.of("amethyst_helmet"), Map.of(EquipmentLayer.HUMANOID, "amethyst_helmet"));

        Map<String, String> generated = generate(files, Map.of("amethyst", set));

        assertEquals(JsonParser.parseString("""
                {"layers":{
                  "humanoid":[{"texture":"oraxen:amethyst"}],
                  "humanoid_leggings":[{"texture":"oraxen:amethyst"}]
                }}
                """), JsonParser.parseString(generated.get("assets/oraxen/equipment/amethyst.json")));
        assertEquals("explicit humanoid", generated.get(target + "humanoid/amethyst.png"));
        assertEquals(metadata, generated.get(target + "humanoid/amethyst.png.mcmeta"));
        assertEquals("legacy leggings", generated.get(target + "humanoid_leggings/amethyst.png"));
    }

    @Test
    void legacyConversionKeepsAnImportedEquipmentDefinitionAndItsTexture() throws IOException {
        String texture = "assets/demo/textures/entity/equipment/humanoid/knight_armor_layer_1.png";
        String definition = "assets/demo/equipment/knight.json";
        String json = "{\"layers\":{\"humanoid\":[{\"texture\":\"demo:knight_armor_layer_1\"}]}}";
        List<VirtualFile> files = new ArrayList<>(List.of(file(texture, "knight texture"), file(definition, json)));

        Map<String, String> generated = generate(files, Map.of());

        assertEquals(json, generated.get(definition));
        assertEquals("knight texture", generated.get(texture));
        assertEquals("knight texture", generated.get("assets/oraxen/textures/entity/equipment/humanoid/knight.png"));
    }

    private static Map<String, String> generate(List<VirtualFile> files, Map<String, EquipmentSet> sets)
            throws IOException {
        new ComponentArmorModels().generatePackFiles(files, sets, new HashSet<>(), new HashSet<>(),
                SemanticServerVersion.parse("1.21.4"));
        Map<String, String> output = new HashMap<>();
        for (VirtualFile file : files) {
            try (var stream = file.getInputStream()) {
                assertNull(output.put(file.getPath(), new String(stream.readAllBytes(), StandardCharsets.UTF_8)),
                        file.getPath());
            }
        }
        return output;
    }

    private static VirtualFile file(String path, String content) {
        int slash = path.lastIndexOf('/');
        return new VirtualFile(path.substring(0, slash), path.substring(slash + 1),
                new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
    }
}
