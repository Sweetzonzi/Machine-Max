package io.github.sweetzonzi.machine_max.common.mech.part.damage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link ArmorSpall} 的数量曲线、初速缩放与整数取整契约。
 */
class ArmorSpallTest {

    private static final float PER_10_MM = 4f;
    private static final float START = 0.85f;
    private static final float FULL = 2.0f;

    @Test
    void expectedFragmentsScalesWithThicknessInterpolatesBetweenRatiosAndRejectsDegenerateRanges() {
        assertEquals(0f, ArmorSpall.expectedFragments(PER_10_MM, 100f, START, START, FULL), 1e-4f);
        assertEquals(0f, ArmorSpall.expectedFragments(PER_10_MM, 100f, 0.5f, START, FULL), 1e-4f);
        assertEquals(20f, ArmorSpall.expectedFragments(PER_10_MM, 100f, 1.425f, START, FULL), 1e-3f);
        assertEquals(40f, ArmorSpall.expectedFragments(PER_10_MM, 100f, FULL, START, FULL), 1e-4f);
        assertEquals(40f, ArmorSpall.expectedFragments(PER_10_MM, 100f, 3.5f, START, FULL), 1e-4f);
        assertEquals(8f, ArmorSpall.expectedFragments(PER_10_MM, 20f, FULL, START, FULL), 1e-4f);

        assertEquals(0f, ArmorSpall.expectedFragments(0f, 100f, FULL, START, FULL), 1e-4f);
        assertEquals(0f, ArmorSpall.expectedFragments(PER_10_MM, 100f, Float.NaN, START, FULL), 1e-4f);
        assertEquals(0f, ArmorSpall.expectedFragments(PER_10_MM, 100f, FULL, 2.5f, 2.0f), 1e-4f);
    }

    @Test
    void fragmentSpeedScalesWithIncidentPenetrationAndCapsAtFull() {
        assertEquals(75f, ArmorSpall.fragmentSpeed(300f, 20f), 1e-3f);
        assertEquals(300f, ArmorSpall.fragmentSpeed(300f, 80f), 1e-3f);
        assertEquals(300f, ArmorSpall.fragmentSpeed(300f, 120f), 1e-3f);
        assertEquals(0f, ArmorSpall.fragmentSpeed(300f, 0f), 1e-4f);
    }

    @Test
    void rollFragmentsReturnsExactIntegersAndClampsNonPositive() {
        assertEquals(3, ArmorSpall.rollFragments(3f));
        assertEquals(0, ArmorSpall.rollFragments(0f));
        assertEquals(0, ArmorSpall.rollFragments(-1f));
    }
}
