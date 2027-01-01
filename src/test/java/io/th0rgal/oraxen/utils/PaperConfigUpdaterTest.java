package io.th0rgal.oraxen.utils;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PaperConfigUpdaterTest {

    private static final String SETTING = "disable-noteblock-updates";

    @Test
    void restoresVanillaUpdatesWithCapitalOrTrailingComment() {
        List<String> updated = new ArrayList<>();
        assertEquals("    disable-noteblock-updates: false",
                PaperConfigUpdater.tryUpdateSetting("    disable-noteblock-updates: True", SETTING, updated));
        assertEquals("    disable-noteblock-updates: false # set by admin",
                PaperConfigUpdater.tryUpdateSetting("    disable-noteblock-updates: true # set by admin", SETTING, updated));
        assertEquals(List.of(SETTING, SETTING), updated);
    }

    @Test
    void leavesVanillaOrUnrelatedSettingsAlone() {
        List<String> updated = new ArrayList<>();
        assertNull(PaperConfigUpdater.tryUpdateSetting("    disable-noteblock-updates: false", SETTING, updated));
        assertNull(PaperConfigUpdater.tryUpdateSetting("    disable-tripwire-updates: true", SETTING, updated));
        assertEquals(List.of(), updated);
    }
}
