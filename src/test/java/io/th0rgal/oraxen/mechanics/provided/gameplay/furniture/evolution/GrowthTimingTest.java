package io.th0rgal.oraxen.mechanics.provided.gameplay.furniture.evolution;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GrowthTimingTest {

    @Test
    void bothFormatsAcceptTicksAndDurations() throws Exception {
        var config = new YamlConfiguration();
        for (String delay : new String[]{"2400", "120s", "2m"}) {
            config.loadFromString("evolution: {delay: " + delay + ", probability: 0.75}");
            var evolution = config.getConfigurationSection("evolution");
            assertEquals(2400, new GrowthStage(config, null, "seed").getDelay());
            assertEquals(2400, new EvolvingFurniture("seed", evolution).getDelay());
            assertEquals(0.75, GrowthTiming.read(evolution, 0, "seed").probability());
        }
    }

    @Test
    void legacyGrowthAcceptsMissingAndIntegerChances() throws Exception {
        var config = new YamlConfiguration();
        config.loadFromString("delay: 51ms");
        var stage = new EvolvingFurniture("seed", config);
        assertEquals(2, stage.getDelay());
        assertTrue(stage.bernoulliTest());
        config.set("probability", 0);
        assertFalse(new EvolvingFurniture("seed", config).bernoulliTest());
        config.set("probability", 1);
        assertTrue(new EvolvingFurniture("seed", config).bernoulliTest());
    }
}
