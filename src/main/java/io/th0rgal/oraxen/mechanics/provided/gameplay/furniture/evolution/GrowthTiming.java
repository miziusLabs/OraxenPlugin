package io.th0rgal.oraxen.mechanics.provided.gameplay.furniture.evolution;

import io.th0rgal.oraxen.utils.DurationUtils;
import io.th0rgal.oraxen.utils.logs.Logs;
import org.bukkit.configuration.ConfigurationSection;

import java.util.concurrent.ThreadLocalRandom;

record GrowthTiming(int delay, double probability) {

    static GrowthTiming read(ConfigurationSection section, int defaultDelay, String itemId) {
        Object value = section.get("delay");
        int delay = defaultDelay;
        if (value instanceof Number ticks && ticks.doubleValue() >= Integer.MIN_VALUE
                && ticks.doubleValue() <= Integer.MAX_VALUE) {
            delay = ticks.intValue();
        } else if (value != null) {
            long millis = DurationUtils.parseMillis(value.toString()).orElse(-1);
            if (millis >= 0 && millis <= Integer.MAX_VALUE * 50L) {
                delay = (int) ((millis + 49) / 50);
            } else {
                Logs.logWarning("Invalid evolution delay for '<blue>" + itemId
                        + "</blue>'. Using " + defaultDelay + " ticks.");
            }
        }
        return new GrowthTiming(delay, section.getDouble("probability", 1.0));
    }

    boolean succeeds() {
        return probability >= 1 || probability > 0 && ThreadLocalRandom.current().nextDouble() < probability;
    }
}
