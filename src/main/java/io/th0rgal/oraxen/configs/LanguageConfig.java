package io.th0rgal.oraxen.configs;

import io.th0rgal.oraxen.utils.OraxenYaml;
import io.th0rgal.oraxen.utils.logs.Logs;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

final class LanguageConfig {
    private static final String ENGLISH = "english.yml";

    private LanguageConfig() {
    }

    static YamlConfiguration load(File folder, String language, YamlConfiguration english) {
        migrateExistingFiles(folder, english);
        String fileName = language + ".yml";
        if (language.contains("/") || language.contains("\\")) {
            Logs.logWarning("Invalid language name, using English instead.");
            fileName = ENGLISH;
        }

        File file = new File(folder, fileName);
        YamlConfiguration bundled = bundled(fileName, english);
        if (bundled == null && !file.isFile()) {
            Logs.logWarning("Language file languages/" + fileName + " does not exist, using English instead.");
            file = new File(folder, ENGLISH);
        }
        YamlConfiguration defaults = bundled != null ? bundled : english;
        if (!file.isFile()) return defaults;

        YamlConfiguration overrides = OraxenYaml.loadConfiguration(file);
        fillMissingMessages(overrides, defaults);
        // Keep the old introduction guide's invite working without rewriting custom text on disk.
        String guide = overrides.getString("general.introduction_guide");
        if (guide != null && guide.contains("discord.gg/9EehAG54aU"))
            overrides.set("general.introduction_guide", guide.replace("discord.gg/9EehAG54aU", "discord.gg/N7AJFJTgBS"));
        return overrides;
    }

    private static void migrateExistingFiles(File folder, YamlConfiguration english) {
        File[] files = folder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null) return;
        for (File file : files) {
            YamlConfiguration defaults = bundled(file.getName(), english);
            if (defaults == null) continue;
            try {
                LanguageMigration.migrate(file.toPath(), defaults);
            } catch (IOException | RuntimeException e) {
                Logs.logError("Failed to migrate languages/" + file.getName());
                Logs.debug(e);
            }
        }
    }

    @Nullable
    private static YamlConfiguration bundled(String fileName, YamlConfiguration english) {
        if (fileName.equals(ENGLISH)) return english;
        try (var input = LanguageConfig.class.getResourceAsStream("/languages/" + fileName)) {
            if (input == null) return null;
            YamlConfiguration messages = OraxenYaml.loadConfiguration(new InputStreamReader(input, StandardCharsets.UTF_8));
            fillMissingMessages(messages, english);
            return messages;
        } catch (IOException e) {
            Logs.logError("Failed to read bundled language " + fileName);
            Logs.debug(e);
            return null;
        }
    }

    private static void fillMissingMessages(YamlConfiguration messages, YamlConfiguration defaults) {
        defaults.getValues(true).forEach((path, value) -> {
            if (!(value instanceof ConfigurationSection) && !messages.contains(path))
                messages.set(path, value);
        });
    }
}
