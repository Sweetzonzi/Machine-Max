package io.github.sweetzonzi.machine_max.util.mechanic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DynamicUtilLateralSlipTest {

    private static final float PEAK_ANGLE_DEG = 7f;
    private static final float KINETIC_ANGLE_DEG = 90f;
    private static final float BASE_SCALE = 1f;
    private static final float PEAK_SCALE = 1.3f;
    private static final float KINETIC_SCALE = .1f;

    @Test
    void evaluatesCurveUsingDegreeValuesAndKeepsKineticScaleAfterEndpoint() {
        assertEquals(BASE_SCALE, scaleAt(0), 1e-6f);
        assertEquals(PEAK_SCALE, scaleAt(PEAK_ANGLE_DEG), 1e-6f);
        assertEquals(KINETIC_SCALE, scaleAt(KINETIC_ANGLE_DEG), 1e-6f);
        assertEquals(KINETIC_SCALE, scaleAt(120), 1e-6f);
    }

    @Test
    void usesAbsoluteSlipAngle() {
        assertEquals(scaleAt(PEAK_ANGLE_DEG), scaleAt(-PEAK_ANGLE_DEG), 1e-6f);
    }

    private static float scaleAt(float slipAngleDeg) {
        return DynamicUtil.calculateLateralSlipScale(
                slipAngleDeg,
                PEAK_ANGLE_DEG,
                KINETIC_ANGLE_DEG,
                BASE_SCALE,
                PEAK_SCALE,
                KINETIC_SCALE
        );
    }
}
