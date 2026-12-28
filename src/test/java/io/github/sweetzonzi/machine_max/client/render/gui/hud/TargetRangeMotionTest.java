package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TargetRangeMotionTest {
    private final TargetRangeMotion motion = new TargetRangeMotion();

    @Test
    void closesAndBrightensAcrossTheEffectiveBand() {
        motion.update(32, 32, 0);
        double spread = motion.spread();
        double alpha = motion.opacity();
        double weight = motion.strokeScale();
        motion.update(2, 32, 50_000_000L);
        assertTrue(motion.spread() < spread && motion.spread() > 0);
        assertTrue(motion.opacity() > alpha && motion.opacity() < 1);
        assertTrue(motion.strokeScale() > weight && motion.strokeScale() < 1);
        assertFalse(motion.flashing());
        motion.update(0, 32, 100_000_000L);
        assertEquals(1, motion.opacity());
        assertEquals(0, motion.spread(), 1e-6);
        motion.update(0, 32, 180_000_000L);
        assertTrue(motion.spread() < 0);
        motion.update(0, 32, 300_000_000L);
        assertEquals(0, motion.spread(), 1e-6);
    }

    @Test
    void rejectionFlashesOnceAndKeepsTheMessageBriefly() {
        motion.update(8, 16, 0);
        double spread = motion.spread();
        motion.reject(0);
        motion.update(8, 16, 100_000_000L);
        assertTrue(motion.spread() > spread && motion.flashing());
        assertEquals(1, motion.opacity());
        motion.update(8, 16, 350_000_000L);
        assertEquals(spread, motion.spread(), 1e-6);
        assertFalse(motion.flashing());
        assertTrue(motion.showShortfall());
        motion.update(8, 16, 1_200_000_000L);
        assertFalse(motion.showShortfall());
    }

    @Test
    void crossingTheGateOrChangingTargetCancelsRejection() {
        motion.reject(0);
        motion.update(1, 12, 1);
        motion.update(0, 12, 2);
        assertFalse(motion.flashing() || motion.showShortfall());
        motion.reject(3);
        motion.reset();
        motion.update(0, 0, 4);
        assertEquals(0, motion.spread(), 1e-6);
        assertFalse(motion.flashing() || motion.showShortfall());
        motion.update(1, 0, 5);
        assertTrue(Double.isFinite(motion.spread()));
    }

    @Test
    void sameRelativeGapGivesTheSameGeometryAcrossSensors() {
        motion.update(5, 20, 0);
        double spread = motion.spread();
        double alpha = motion.opacity();
        motion.reset();
        motion.update(25, 100, 100);
        assertEquals(spread, motion.spread(), 1e-6);
        assertEquals(alpha, motion.opacity(), 1e-6);
    }
}
