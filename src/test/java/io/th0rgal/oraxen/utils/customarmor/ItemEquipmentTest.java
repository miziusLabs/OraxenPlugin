package io.th0rgal.oraxen.utils.customarmor;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ItemEquipmentTest {

    @Test
    void parsesDefaultIdAndStripsTextureExtension() throws InvalidConfigurationException {
        ConfigurationSection section = load("""
                amethyst_helmet:
                  equipment:
                    humanoid: default/armors/amethyst_armor_layer_1.png
                    humanoid_leggings: default/armors/amethyst_armor_layer_2
                """);

        List<String> warnings = new ArrayList<>();
        ItemEquipment equipment = ItemEquipment.parse(section, warnings::add);

        assertNotNull(equipment);
        assertEquals("amethyst_helmet", equipment.id());
        assertEquals(Map.of(
                EquipmentLayer.HUMANOID, "default/armors/amethyst_armor_layer_1",
                EquipmentLayer.HUMANOID_LEGGINGS, "default/armors/amethyst_armor_layer_2"), equipment.layers());
        assertTrue(warnings.isEmpty());
    }

    @Test
    void rejectsNamespacedIdAndSkipsUnknownLayers() throws InvalidConfigurationException {
        ConfigurationSection section = load("""
                amethyst_helmet:
                  equipment:
                    id: oraxen:amethyst
                    unknown_layer: default/armors/amethyst
                """);
        List<String> warnings = new ArrayList<>();

        assertNull(ItemEquipment.parse(section, warnings::add));
        assertTrue(warnings.stream().anyMatch(warning -> warning.contains("oraxen:amethyst")));

        ConfigurationSection valid = load("""
                amethyst_helmet:
                  equipment:
                    id: amethyst
                    unknown_layer: default/armors/amethyst
                """);
        warnings.clear();
        ItemEquipment equipment = ItemEquipment.parse(valid, warnings::add);

        assertNotNull(equipment);
        assertTrue(equipment.layers().isEmpty());
        assertTrue(warnings.stream().anyMatch(warning -> warning.contains("unknown_layer")));
    }

    private static ConfigurationSection load(String yaml) throws InvalidConfigurationException {
        YamlConfiguration configuration = new YamlConfiguration();
        configuration.loadFromString(yaml);
        return configuration.getConfigurationSection("amethyst_helmet");
    }
}
