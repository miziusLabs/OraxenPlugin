package io.th0rgal.oraxen.configs;

import org.bukkit.configuration.ConfigurationSection;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;

final class LanguageMigration {
    private LanguageMigration() {
    }

    static void migrate(Path file, ConfigurationSection defaults) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return;

        // Work on YAML nodes so unknown keys, nulls and comments survive pruning.
        LoaderOptions loader = new LoaderOptions();
        loader.setProcessComments(true);
        DumperOptions dumper = new DumperOptions();
        dumper.setProcessComments(true);
        Yaml yaml = new Yaml(new SafeConstructor(loader), new Representer(dumper), dumper, loader);
        if (!(yaml.compose(new StringReader(Files.readString(file))) instanceof MappingNode root)) return;
        if (!removeDefaults(root, defaults)) return;

        Path folder = file.getParent();
        Path backup = MigrationBackups.prepareMigratedPath(folder.getParent(), file);
        if (root.getValue().isEmpty()) {
            Files.move(file, backup);
            return;
        }

        StringWriter writer = new StringWriter();
        yaml.serialize(root, writer);
        Path temporary = Files.createTempFile(folder, ".language-", ".tmp");
        try {
            Files.copy(file, temporary, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            Files.writeString(temporary, writer.toString());
            Files.copy(file, backup);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static boolean removeDefaults(MappingNode section, ConfigurationSection defaults) throws IOException {
        boolean changed = false;
        var keys = new HashSet<String>();
        var entries = section.getValue().iterator();
        while (entries.hasNext()) {
            NodeTuple entry = entries.next();
            if (!(entry.getKeyNode() instanceof ScalarNode key)) continue;
            if (!keys.add(key.getValue())) throw new IOException("Duplicate language key " + key.getValue());
            Object bundled = defaults.get(key.getValue());
            if (entry.getValueNode() instanceof ScalarNode value && Tag.STR.equals(value.getTag())
                    && value.getValue().equals(bundled)) {
                entries.remove();
                changed = true;
            } else if (entry.getValueNode() instanceof MappingNode child && bundled instanceof ConfigurationSection nested) {
                // An alias may also use this mapping under a different key.
                if (child.getAnchor() != null || !removeDefaults(child, nested)) continue;
                changed = true;
                if (child.getValue().isEmpty()) entries.remove();
            }
        }
        return changed;
    }
}
