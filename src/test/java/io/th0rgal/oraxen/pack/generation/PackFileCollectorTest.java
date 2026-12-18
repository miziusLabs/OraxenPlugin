package io.th0rgal.oraxen.pack.generation;

import io.th0rgal.oraxen.utils.VirtualFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackFileCollectorTest {
    @org.junit.jupiter.api.io.TempDir
    Path tempDir;

    private final PackValidator.Report report = new PackValidator.Report();

    private Map<String, Set<String>> verifySnapshots(List<VirtualFile> files) {
        Map<String, Set<String>> malformed = new LinkedHashMap<>();
        PackPipeline.processSnapshots(files, (prefix, snapshot) -> {
            for (var issue : report.check(prefix, snapshot).issues())
                malformed.computeIfAbsent(prefix, ignored -> new HashSet<>()).add(issue.source());
        });
        return malformed;
    }

    @Test
    void validatesBaseAndImportedAssetsTogether() throws IOException {
        List<VirtualFile> files = new ArrayList<>(List.of(
                file("assets/example/models/item/base.json", "{\"textures\":{\"layer0\":\"example:item/shared\"}}"),
                file("assets/example/textures/item/shared.png", png()),
                file("oraxen_import_0/assets/example/models/item/base.json", "{\"textures\":{\"layer0\":\"example:item/shared\"}}"),
                file("oraxen_import_0/assets/example/textures/item/shared.png", png())));

        Map<String, Set<String>> malformedFiles = verifySnapshots(files);

        assertTrue(malformedFiles.isEmpty());
        assertTrue(report.warnings().isEmpty());
    }

    @Test
    void textureInAnotherVersionLayerDoesNotHideMissingTexture() throws IOException {
        String model = "assets/example/models/item/base.json";
        List<VirtualFile> files = new ArrayList<>(List.of(
                file(model, "{\"textures\":{\"layer0\":\"example:item/overlay_only\"}}"),
                file("oraxen_import_0/" + model, "{\"textures\":{\"layer0\":\"example:item/overlay_only\"}}"),
                file("oraxen_import_0/assets/example/textures/item/overlay_only.png", png()),
                file("oraxen_import_1/" + model, "{\"textures\":{\"layer0\":\"example:item/overlay_only\"}}")));

        Map<String, Set<String>> malformedFiles = verifySnapshots(files);

        assertEquals(Map.of("", Set.of(model), "oraxen_import_1/", Set.of(model)), malformedFiles);
    }

    @Test
    void reportsMissingTextureOnceWhenOverlaySnapshotsRepeatTheModel() throws IOException {
        String shared = "assets/example/models/item/shared.json";
        String layerSpecific = "assets/example/models/item/layer_specific.json";
        List<VirtualFile> files = new ArrayList<>(List.of(
                file(shared, "{\"textures\":{\"layer0\":\"example:item/missing\"}}"),
                file(layerSpecific, "{\"textures\":{\"layer0\":\"example:item/base_only\"}}"),
                file("assets/example/textures/item/base_only.png", png()),
                file("oraxen_import_0/" + shared, "{\"textures\":{\"layer0\":\"example:item/missing\"}}"),
                file("oraxen_import_0/" + layerSpecific, "{\"textures\":{\"layer0\":\"example:item/base_only\"}}"),
                file("oraxen_import_1/" + shared, "{\"textures\":{\"layer0\":\"example:item/missing\"}}")));

        Map<String, Set<String>> malformedFiles = verifySnapshots(files);

        assertEquals(Map.of("", Set.of(shared), "oraxen_import_0/", Set.of(shared, layerSpecific),
                "oraxen_import_1/", Set.of(shared)), malformedFiles);
        assertEquals(List.of(
                "<blue>" + shared + "</blue> - Missing textures.layer0 'example:item/missing'. Expected assets/example/textures/item/missing.png",
                "<blue>oraxen_import_0/" + layerSpecific + "</blue> - Missing textures.layer0 'example:item/base_only'. Expected assets/example/textures/item/base_only.png"),
                report.warnings());
    }

    @Test
    void keepsMalformedTexturePathsScopedToTheirAssetLayer() throws IOException {
        String malformedTexture = "assets/example/textures/item/broken.png";
        List<VirtualFile> files = new ArrayList<>(List.of(
                file("assets/example/models/item/base.json", "{\"textures\":{\"layer0\":\"block/stone\"}}"),
                file(malformedTexture, "not a png"),
                file("oraxen_import_0/" + malformedTexture, "also not a png")));

        Map<String, Set<String>> malformedFiles = verifySnapshots(files);

        assertEquals(Set.of(malformedTexture), malformedFiles.get(""));
        assertEquals(Set.of(malformedTexture), malformedFiles.get("oraxen_import_0/"));
    }

    private static VirtualFile file(String path, String content) {
        return file(path, content.getBytes(StandardCharsets.UTF_8));
    }

    private static VirtualFile file(String path, byte[] content) {
        int slash = path.lastIndexOf('/');
        return new VirtualFile(path.substring(0, slash), path.substring(slash + 1),
                new ByteArrayInputStream(content));
    }

    private static byte[] png() throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), "png", output);
        return output.toByteArray();
    }

    @ParameterizedTest
    @ValueSource(strings = {"modelengine:oog_pet", "modelengine:entity/oog_pet"})
    void missingNamespacedTextureIsReportedWithoutThrowing(String reference) {
        VirtualFile model = model("{\"textures\":{\"pet\":\"" + reference + "\"}}");

        assertEquals(1, report.check("", List.of(model)).issues().size());
        assertTrue(report.warnings().getFirst().contains(reference));
    }

    @Test
    void existingNamespacedPngIsAcceptedAndBothStreamsRemainReadable() throws IOException {
        byte[] png = png();
        String modelJson = "{\"textures\":{\"pet\":\"modelengine:entity/oog_pet\"}}";
        VirtualFile model = model(modelJson);
        VirtualFile texture = new VirtualFile("assets/modelengine/textures/entity", "oog_pet.png",
                new ByteArrayInputStream(png));

        assertTrue(report.check("", List.of(model, texture)).issues().isEmpty());
        assertArrayEquals(modelJson.getBytes(StandardCharsets.UTF_8), read(model));
        assertArrayEquals(png, read(texture));
    }

    @ParameterizedTest
    @ValueSource(strings = {"oraxen:item/stone", "oraxen:stone"})
    void customNamespaceDoesNotInheritVanillaMaterialExemptions(String reference) {
        VirtualFile model = model("{\"textures\":{\"item\":\"" + reference + "\"}}");

        assertEquals(1, report.check("", List.of(model)).issues().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"modelengine:entity:oog_pet", "modelengine:", ":entity/oog_pet", "modelengine:entity/oog_pet:"})
    void malformedNamespacedReferencesAreReportedWithoutAborting(String reference) {
        VirtualFile model = model("{\"textures\":{\"pet\":\"" + reference + "\"}}");

        assertEquals(1, report.check("", List.of(model)).issues().size());
    }

    @Test
    void textureVariablesAndVanillaTextureExemptionsRemainAccepted() {
        VirtualFile model = model("{\"textures\":{"
                + "\"variable\":\"#layer0\","
                + "\"item\":\"item/stone\","
                + "\"block\":\"minecraft:block/stone\","
                + "\"entity\":\"entity/iron_golem\","
                + "\"material\":\"minecraft:stone\""
                + "}}");

        assertTrue(report.check("", List.of(model)).issues().isEmpty());
    }

    @Test
    void followsNestedItemModelsAndLegacyOverridesWithoutMistakingOtherValuesForPaths() {
        VirtualFile item = file("assets/oraxen/items/hat.json", """
                {"model":{"type":"minecraft:select","cases":[{"when":"demo:state","model":{
                  "type":"minecraft:composite","models":[{"type":"minecraft:model","model":"demo:hat"},
                  {"type":"minecraft:special","base":"demo:missing","model":{"type":"minecraft:shield"}}]}}],
                  "fallback":{"type":"minecraft:model","model":"item/paper"}}}
                """);
        VirtualFile hat = file("assets/demo/models/hat.json", """
                {"parent":"demo:template","textures":{"base":{"sprite":"item/typo","force_translucent":true}},
                 "overrides":[{"predicate":{"custom_model_data":1},"model":"demo:old"}]}
                """);
        VirtualFile template = file("assets/demo/models/template.json",
                """
                {"parent":"minecraft:item/generated","textures":{"layer0":"#base"}}
                """);

        var snapshot = report.check("", List.of(item, hat, template));

        assertEquals("item/typo", snapshot.models().get("demo:hat").rawTextures().get("base"));
        assertEquals(3, report.warnings().size());
        assertTrue(report.warnings().get(0).contains("assets/demo/models/missing.json"));
        assertTrue(report.warnings().get(1).contains("assets/demo/models/old.json"));
        assertTrue(report.warnings().get(2).contains("assets/minecraft/textures/item/typo.png"));
    }

    @Test
    void continuesAfterInvalidJsonShapesAndChecksTheParentInTheSameLayer() {
        VirtualFile broken = file("assets/example/items/a.json", "[]");
        VirtualFile model = model("{\"textures\":false,\"parent\":\"example:absent\"}");

        var snapshot = report.check("", List.of(broken, model));

        assertEquals(3, snapshot.issues().size());
        assertTrue(report.warnings().stream().anyMatch(line -> line.contains("assets/example/models/absent.json")));
        assertTrue(snapshot.malformedTextures().isEmpty());
    }

    @Test
    void filtersLocalFilesByPackRelativePathBeforeAddingThem() throws IOException {
        Path pack = tempDir.resolve("pack");
        write(pack, "assets/minecraft/models/item/README.md", "ignored documentation");
        write(pack, "assets/minecraft/shaders/core/custom.vsh", "ignored core shader");
        write(pack, "assets/minecraft/shaders/include/custom.glsl", "included shader");
        write(pack, "assets/example/font/base.json", "{} ");
        PackExclusions exclusions = PackExclusions.compile(List.of(
                "**/*.md", "assets/minecraft/shaders/core/**"), ignored -> fail("Valid rules should not warn"));
        PackFileCollector collector = new PackFileCollector(pack.toFile(), exclusions);
        List<VirtualFile> files = new ArrayList<>();

        try {
            collector.getAllFiles(pack.resolve("assets").toFile(), files, "");

            List<String> paths = files.stream().map(VirtualFile::getPath).toList();
            assertFalse(paths.contains("assets/minecraft/models/item/README.md"));
            assertFalse(paths.contains("assets/minecraft/shaders/core/custom.vsh"));
            assertTrue(paths.contains("assets/minecraft/shaders/include/custom.glsl"));
            assertTrue(paths.contains("assets/example/font/base.json"));
        } finally {
            for (VirtualFile file : files) {
                try (var input = file.getInputStream()) {
                    // Close filesystem streams before the temporary directory is removed on Windows.
                }
            }
        }
    }

    private static VirtualFile model(String content) {
        return new VirtualFile("assets/modelengine/models/entity", "oog_pet.json",
                new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
    }

    private static void write(Path root, String relativePath, String content) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static byte[] read(VirtualFile file) throws IOException {
        try (var input = file.getInputStream()) {
            return input.readAllBytes();
        }
    }
}
