package io.github.sweetzonzi.machine_max.common.mech.part.damage;

import io.github.sweetzonzi.machine_max.common.mech.part.damage.ImpactFlash;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImpactFlashTest {
    @Test
    void measuredEnergyLossTakesPrecedenceEvenAtZero() {
        assertEquals(0f, ImpactFlash.strength(0.0, 200f));
        assertEquals(ImpactFlash.strength(1000.0, 0f), ImpactFlash.strength(1000.0, 200f));
        assertTrue(ImpactFlash.strength(1000.0, 0f) > 0f);
    }

    @Test
    void bothInputsGrowWithSeverityWithoutExceedingTheOutputRange() {
        assertTrue(ImpactFlash.strength(2000.0, 0f) > ImpactFlash.strength(200.0, 0f));
        assertTrue(ImpactFlash.strength(null, 8f) > ImpactFlash.strength(null, 2f));
        assertTrue(ImpactFlash.strength(Double.MAX_VALUE, 0f) <= 1f);
        assertTrue(ImpactFlash.strength(null, Float.MAX_VALUE) <= 1f);
        assertEquals(0f, ImpactFlash.strength(null, 0f));
        assertEquals(0f, ImpactFlash.strength(Double.NaN, 5f));
    }
}
