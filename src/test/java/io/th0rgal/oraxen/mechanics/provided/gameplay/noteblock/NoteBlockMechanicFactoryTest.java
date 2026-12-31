package io.th0rgal.oraxen.mechanics.provided.gameplay.noteblock;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NoteBlockMechanicFactoryTest {

    @Test
    void headInstrumentsFollowTheExistingPoweredBank() {
        assertEquals("instrument=pling,note=24,powered=true", NoteBlockMechanicFactory.getBlockstateVariantName(773));
        assertEquals("instrument=zombie,note=0,powered=false", NoteBlockMechanicFactory.getBlockstateVariantName(774));
        assertEquals("instrument=custom_head,note=24,powered=true", NoteBlockMechanicFactory.getBlockstateVariantName(1123));
    }

    @Test
    void everyAcceptedVariationUsesItsOwnNonVanillaState() {
        Set<String> states = new HashSet<>();
        for (int variation = 0; variation <= NoteBlockMechanicFactory.MAX_BLOCK_VARIATION; variation++) {
            String state = NoteBlockMechanicFactory.getBlockstateVariantName(variation);
            assertTrue(states.add(state), "Variation " + variation + " reuses " + state);
            assertFalse(state.startsWith("instrument=harp,") && state.endsWith(",powered=false"),
                    "Variation " + variation + " uses the vanilla note block state " + state);
        }
    }
}
