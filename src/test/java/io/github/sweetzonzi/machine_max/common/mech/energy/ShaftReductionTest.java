package io.github.sweetzonzi.machine_max.common.mech.energy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ShaftReductionTest {
    @Test
    void openDifferentialRetainsRelativeWheelMotion() {
        var r = new ShaftReduction(3, 1, 1,
                new double[]{0, -2, -2, 1},
                new double[]{1, 0, 0, -1});
        assertEquals(0, r.rigidCount());
        assertEquals(1, r.rowCount());
        assertEquals(1, r.coefficient(0, 0));
        assertEquals(-2, r.coefficient(0, 1));
        assertEquals(-2, r.coefficient(0, 2));
        assertEquals(32, r.speed(0, new double[]{60, 20, -4}));
        assertEquals(0, r.speed(0, new double[]{60, 20, -20}));
        assertEquals(250, r.capacity(0, 250));
        assertEquals(-1.5, r.impulse(0, new double[]{-1.5}));
        assertEquals(-1.5, r.impulse(1, new double[]{-1.5}));
    }

    @Test
    void signedRatioScalesTheLimitAndRestoresPhysicalImpulse() {
        for (double ratio : new double[]{-4, 4}) {
            var r = new ShaftReduction(2, 1, 1,
                    new double[]{-ratio, 0, 1}, new double[]{0, 1, -1});
            assertEquals(1, r.coefficient(0, 0));
            assertEquals(-1 / ratio, r.coefficient(0, 1));
            assertEquals(400, r.capacity(0, 100));
            assertEquals(3 * ratio, r.speed(0, new double[]{3, 5}));
            assertEquals(-1 / ratio, r.impulse(0, new double[]{1}));
            assertEquals(-1 / ratio, r.impulse(1, new double[]{1}));
        }
    }

    @Test
    void independentClutchLimitsAndSummedLoadOnSharedShaft() {
        var r = new ShaftReduction(4, 1, 1,
                new double[]{0, 0, -.5, -.5, 1},
                new double[]{1, 0, 0, 0, -1},
                new double[]{0, 1, 0, 0, -1.5});
        assertEquals(2, r.rowCount());
        assertEquals(200, r.capacity(0, 200));
        assertEquals(60, r.capacity(1, 60));
        assertEquals(0, r.capacity(1, 0));
        assertEquals(-.75, r.coefficient(1, 2));
        double[] impulses = {-1.75, .5};
        assertEquals(-1, r.impulse(0, impulses));
        assertEquals(-1.75, r.impulse(1, impulses));
        assertEquals(.5, r.impulse(2, impulses));
    }

    @Test
    void pivotingPreservesRigidRowsAndOriginalOrder() {
        var r = new ShaftReduction(3, 2, 3,
                new double[]{0, 0, -1, 0, 1},
                new double[]{1, -1, 0, 0, 0},
                new double[]{0, 0, 0, 1, -3},
                new double[]{0, 1, 0, -1, 0});
        assertEquals(1, r.rigidCount());
        assertEquals(2, r.rowCount());
        assertEquals(15, r.speed(0, new double[]{1, 1, 5}));
        assertEquals(5, r.speed(1, new double[]{1, 1, 5}));
        double[] p = {2, -1};
        assertEquals(-3, r.impulse(0, p));
        assertEquals(2, r.impulse(1, p));
        assertEquals(-1, r.impulse(2, p));
        assertEquals(-1, r.impulse(3, p));
        assertThrows(IllegalArgumentException.class, () -> r.capacity(0, 50));
    }

    @Test
    void rejectsUnderdeterminedDuplicateAndInvalidRelations() {
        assertThrows(IllegalArgumentException.class, () ->
                new ShaftReduction(1, 1, 0, new double[]{1, -1}));
        assertThrows(IllegalArgumentException.class, () ->
                new ShaftReduction(1, 1, 1, new double[]{1, 0}));
        assertThrows(IllegalArgumentException.class, () ->
                new ShaftReduction(2, 0, 2, new double[]{1, -1}, new double[]{-2, 2}));
        assertThrows(IllegalArgumentException.class, () ->
                new ShaftReduction(1, 1, 1, new double[]{1, -1}, new double[]{1, -1}));
        assertThrows(IllegalArgumentException.class, () ->
                new ShaftReduction(1, 0, 0, new double[]{Double.NaN}));
        assertThrows(IllegalArgumentException.class, () ->
                new ShaftReduction(2, 0, 1, new double[]{1}));
        var r = new ShaftReduction(1, 0, 0, new double[]{1});
        assertThrows(IllegalArgumentException.class, () -> r.capacity(0, -1));
        assertThrows(IllegalArgumentException.class, () -> r.capacity(0, Double.POSITIVE_INFINITY));
    }
}
