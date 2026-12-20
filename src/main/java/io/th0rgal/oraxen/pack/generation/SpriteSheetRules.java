package io.th0rgal.oraxen.pack.generation;

import io.th0rgal.oraxen.utils.logs.Logs;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** GUI sprites (1.20.2), map decorations (1.20.5) and moon phases (1.21.11). */
final class SpriteSheetRules {
    private static final Map<String, List<Sprite>> SHEETS = readLayout();

    private record Sprite(String path, int x, int y, int width, int height) {}

    private SpriteSheetRules() {}

    private static Map<String, List<Sprite>> readLayout() {
        Map<String, List<Sprite>> sheets = new LinkedHashMap<>();
        try (var stream = SpriteSheetRules.class.getResourceAsStream("/pack-sprites.tsv");
             var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            for (String row : reader.lines().toList()) {
                if (row.startsWith("#")) continue;
                String[] fields = row.split("\t");
                Sprite sprite = new Sprite(fields[1] + ".png", Integer.parseInt(fields[2]), Integer.parseInt(fields[3]),
                        Integer.parseInt(fields[4]), Integer.parseInt(fields[5]));
                sheets.computeIfAbsent(fields[0] + ".png", ignored -> new ArrayList<>()).add(sprite);
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        return sheets;
    }

    static void translate(PackTranslation.Layer layer, int sourceFormat) {
        var files = layer.files();
        String root = "assets/minecraft/textures/";
        SHEETS.forEach((sheet, sprites) -> {
            String path = root + sheet;
            try {
                if (files.containsKey(path)) {
                    // Since 1.20.2 the GUI background can still be present, with
                    // blank space where the separate progress sprites used to be.
                    boolean gui = sheet.startsWith("gui/");
                    if (gui && sourceFormat >= 18) return;
                    if (sprites.stream().allMatch(sprite -> files.containsKey(root + sprite.path))) return;
                    BufferedImage image = ImageIO.read(new ByteArrayInputStream(files.get(path)));
                    int width = gui ? 256 : 128;
                    int height = sheet.startsWith("environment/") ? 64 : width;
                    if (image == null || image.getWidth() % width != 0) return;
                    int scale = image.getWidth() / width;
                    if (image.getHeight() != height * scale) return;
                    for (Sprite sprite : sprites) {
                        if (files.containsKey(root + sprite.path)) continue;
                        BufferedImage crop = image.getSubimage(sprite.x * scale, sprite.y * scale,
                                sprite.width * scale, sprite.height * scale);
                        if (gui && sourceFormat == 0 && transparent(crop)) continue;
                        files.put(root + sprite.path, png(crop));
                        layer.sources().put(root + sprite.path, List.of(path));
                    }
                } else if (!sheet.startsWith("gui/") && sprites.stream().allMatch(sprite -> files.containsKey(root + sprite.path))) {
                    // A partial GUI sheet would hide every unmodified vanilla sprite.
                    combine(files, root, sheet, sprites);
                    if (files.containsKey(path))
                        layer.sources().put(path, sprites.stream().map(sprite -> root + sprite.path).toList());
                }
            } catch (IOException | RuntimeException exception) {
                Logs.logWarning("Could not translate the sprite sheet <blue>" + path + "</blue>.");
                Logs.debug(exception);
            }
        });
    }

    private static boolean transparent(BufferedImage image) {
        for (int y = 0; y < image.getHeight(); y++)
            for (int x = 0; x < image.getWidth(); x++)
                if ((image.getRGB(x, y) >>> 24) != 0) return false;
        return true;
    }

    private static void combine(Map<String, byte[]> files, String root, String sheet, List<Sprite> sprites) throws IOException {
        BufferedImage image = null;
        for (Sprite sprite : sprites) {
            BufferedImage part = ImageIO.read(new ByteArrayInputStream(files.get(root + sprite.path)));
            if (part == null || part.getWidth() % sprite.width != 0) return;
            int scale = part.getWidth() / sprite.width;
            if (part.getHeight() != scale * sprite.height) return;
            if (image == null) image = new BufferedImage(128 * scale, (sheet.startsWith("environment/") ? 64 : 128) * scale,
                    BufferedImage.TYPE_INT_ARGB);
            if (image.getWidth() != 128 * scale) return;
            int[] pixels = part.getRGB(0, 0, part.getWidth(), part.getHeight(), null, 0, part.getWidth());
            image.setRGB(sprite.x * scale, sprite.y * scale, part.getWidth(), part.getHeight(), pixels, 0, part.getWidth());
        }
        if (image != null) files.put(root + sheet, png(image));
    }

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }
}
