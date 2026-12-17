package io.th0rgal.oraxen.configs;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LanguageConfigTest {
    @TempDir
    Path dataFolder;

    @Test
    void loadsWithoutExtractingAndRemovesUnmodifiedCopiesOfAllLanguages() throws Exception {
        Path resources = Path.of(getClass().getResource("/languages").toURI());
        Path folder = dataFolder.resolve("languages");
        YamlConfiguration english = YamlConfiguration.loadConfiguration(resources.resolve("english.yml").toFile());

        YamlConfiguration messages = LanguageConfig.load(folder.toFile(), "pt-BR", english);
        assertTrue(messages.getString("general.reload").contains("Recarregado"));
        assertEquals(english.getString("general.recipe_reload_requires_restart"),
                messages.getString("general.recipe_reload_requires_restart"));
        assertFalse(Files.exists(folder));

        Files.createDirectory(folder);
        try (var files = Files.list(resources)) {
            for (Path file : files.toList()) Files.copy(file, folder.resolve(file.getFileName()));
        }
        LanguageConfig.load(folder.toFile(), "english", english);
        try (var files = Files.list(folder)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void keepsOnlyOverridesAndUnknownKeysAcrossLanguageChanges() throws Exception {
        Path resources = Path.of(getClass().getResource("/languages").toURI());
        Path folder = Files.createDirectory(dataFolder.resolve("languages"));
        YamlConfiguration english = YamlConfiguration.loadConfiguration(resources.resolve("english.yml").toFile());
        Path german = folder.resolve("german.yml");
        YamlConfiguration original = YamlConfiguration.loadConfiguration(resources.resolve("german.yml").toFile());
        original.set("general.reload", "Fertig!");
        original.set("general.prefix", "");
        original.set("general.extra", "Mein Text");
        original.save(german.toFile());
        String before = Files.readString(german);
        Path custom = Files.writeString(folder.resolve("custom.yml"), "general:\n  prefix: Custom\n");

        YamlConfiguration messages = LanguageConfig.load(folder.toFile(), "custom", english);
        assertEquals("Custom", messages.getString("general.prefix"));
        assertEquals(english.getString("general.reload"), messages.getString("general.reload"));
        assertEquals("general:\n  prefix: Custom\n", Files.readString(custom));
        assertEquals(before, Files.readString(dataFolder.resolve(".migrated/languages/german.yml")));
        String migrated = Files.readString(german);
        assertEquals(Set.of("general", "general.reload", "general.prefix", "general.extra"),
                YamlConfiguration.loadConfiguration(german.toFile()).getKeys(true));

        messages = LanguageConfig.load(folder.toFile(), "german", english);
        assertEquals("Fertig!", messages.getString("general.reload"));
        assertEquals("", messages.getString("general.prefix"));
        assertEquals("Mein Text", messages.getString("general.extra"));
        assertEquals(original.getString("general.cooldown"), messages.getString("general.cooldown"));
        assertEquals(migrated, Files.readString(german));
    }
}
