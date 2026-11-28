package io.th0rgal.oraxen.utils.customarmor;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EquipmentSetsTest {

    @Test
    void keepsFirstConflictingLayerAndNamesBothItems() {
        Map<String, ItemEquipment> items = Map.of(
                "z_boots", new ItemEquipment("amethyst", Map.of(EquipmentLayer.HUMANOID, "textures/second")),
                "a_helmet", new ItemEquipment("amethyst", Map.of(EquipmentLayer.HUMANOID, "textures/first")),
                "m_chestplate", new ItemEquipment("amethyst", new EnumMap<>(EquipmentLayer.class)));
        List<String> warnings = new ArrayList<>();

        Map<String, EquipmentSet> sets = EquipmentSets.collect(items, warnings::add);

        EquipmentSet set = sets.get("amethyst");
        assertNotNull(set);
        assertEquals("textures/first", set.layers().get(EquipmentLayer.HUMANOID));
        assertTrue(set.itemIds().contains("m_chestplate"));
        assertTrue(warnings.stream().anyMatch(warning -> warning.contains("a_helmet") && warning.contains("z_boots")));
    }
}
