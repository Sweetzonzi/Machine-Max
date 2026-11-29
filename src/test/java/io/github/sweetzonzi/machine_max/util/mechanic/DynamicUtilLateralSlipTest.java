package io.github.sweetzonzi.machine_max.util.mechanic;

import com.jme3.math.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void nearRollingContactDoesNotDriveLateralCurveToKineticScale() {
        // 复现 AE86 回正滑行：轮心前进 13.10 m/s，触地点的纵向残余却是倒向 0.11 m/s。
        Vector3f center = new Vector3f(-0.050f, 0, -13.10f);
        Vector3f spin = new Vector3f(-0.048f, 0, 13.21f);
        Vector3f contact = center.add(spin);
        assertTrue(Math.abs(Math.toDegrees(Math.atan2(contact.x, -contact.z))) > 90);

        float angle = angleAt(contact, spin);
        assertEquals(-0.219f, angle, 0.001f);
        assertTrue(scaleAt(angle) >= BASE_SCALE);
        assertEquals(angle, angleAt(center, Vector3f.ZERO), 1e-5f);
    }

    @Test
    void reversingAlongTheTirePlaneIsNotSidewaysSlip() {
        assertEquals(0f, angleAt(new Vector3f(0, 0, 6), Vector3f.ZERO));
        assertEquals(45f, angleAt(new Vector3f(2, 0, 2), Vector3f.ZERO), 1e-5f);
        assertEquals(-45f, angleAt(new Vector3f(-2, 0, -2), Vector3f.ZERO), 1e-5f);
    }

    @Test
    void projectsRoadRelativeVelocityIntoTheActualContactPlane() {
        Vector3f normal = new Vector3f(0, 0.8f, 0.6f);
        Vector3f forward = new Vector3f(0, 0.6f, -0.8f);
        Vector3f axle = Vector3f.UNIT_X.mult(0.8f).addLocal(normal.mult(0.6f));
        Vector3f roadPointVelocity = new Vector3f(-8, 0, 1);
        Vector3f wheelCenterVelocity = roadPointVelocity.add(forward.mult(4)).addLocal(2, 0, 0)
                .addLocal(normal.mult(10));
        Vector3f spin = forward.mult(-3.5f);
        Vector3f contact = wheelCenterVelocity.add(spin).subtractLocal(roadPointVelocity);

        var motion = DynamicUtil.projectWheelContactMotion(contact.subtract(spin), spin, normal, axle);
        assertEquals(26.565f, motion.slipAngleDegrees(), 0.001f);
        assertEquals(4f, motion.centerForwardMps(), 1e-5f);
        assertEquals(3.5f, motion.rollingForwardMps(), 1e-5f);
        assertEquals(.125f, motion.longitudinalSlipRatio(), 1e-5f);
        assertNull(DynamicUtil.projectWheelContactMotion(contact, spin, normal, normal));
    }

    @Test
    void smoothlyFadesTheAngleAtNearZeroSpeedEvenWhenTheWheelIsSpinning() {
        Vector3f spin = new Vector3f(0, 0, 10);
        assertEquals(0f, angleAt(spin, spin));
        assertEquals(45f, angleAt(new Vector3f(0.25f, 0, 10), spin), 1e-5f);
        assertEquals(90f, angleAt(new Vector3f(0.5f, 0, 10), spin), 1e-5f);
    }

    @Test
    void longitudinalSlipIgnoresLateralVelocityAndKeepsDirection() {
        assertEquals(0f, new DynamicUtil.WheelContactMotion(10f, 8f, 10f).longitudinalSlipRatio());
        assertEquals(0f, new DynamicUtil.WheelContactMotion(-10f, 8f, -10f).longitudinalSlipRatio());
        assertEquals(1f, new DynamicUtil.WheelContactMotion(10f, 0f, -10f).longitudinalSlipRatio());
        assertEquals(1f / 6f, new DynamicUtil.WheelContactMotion(10f, 0f, 12f).longitudinalSlipRatio(), 1e-6f);
        assertEquals(.1f, new DynamicUtil.WheelContactMotion(0f, 0f, .01f).longitudinalSlipRatio(), 1e-6f);
    }

    @Test
    void absMeasuresUnderspeedInBothDirectionsButNotWheelSpin() {
        assertEquals(.2f, new DynamicUtil.WheelContactMotion(10f, 0f, 8f).brakingSlipRatio(), 1e-6f);
        assertEquals(.2f, new DynamicUtil.WheelContactMotion(-10f, 0f, -8f).brakingSlipRatio(), 1e-6f);
        assertEquals(0f, new DynamicUtil.WheelContactMotion(-10f, 0f, -12f).brakingSlipRatio());
        assertEquals(0f, new DynamicUtil.WheelContactMotion(10f, 0f, 12f).brakingSlipRatio());
        assertEquals(1f, new DynamicUtil.WheelContactMotion(10f, 0f, 0f).brakingSlipRatio());
        assertEquals(1f, new DynamicUtil.WheelContactMotion(-10f, 0f, 12f).brakingSlipRatio());
        assertTrue(Float.isNaN(new DynamicUtil.WheelContactMotion(1.99f, 5f, 0f).brakingSlipRatio()));
    }

    @Test
    void absOnlyReducesBrakeWhenMeasuredSlipExceedsTarget() {
        assertEquals(.8f, DynamicUtil.brakeAfterAbs(.8f, Float.NaN, .15f));
        assertEquals(.8f, DynamicUtil.brakeAfterAbs(.8f, .15f, .15f));
        assertEquals(.4f, DynamicUtil.brakeAfterAbs(.8f, .225f, .15f), 1e-6f);
        assertEquals(.08f, DynamicUtil.brakeAfterAbs(.8f, 1f, .15f), 1e-6f);
        assertEquals(0f, DynamicUtil.brakeAfterAbs(0f, 1f, .15f));
    }

    private static float angleAt(Vector3f contact, Vector3f spin) {
        return DynamicUtil.projectWheelContactMotion(contact.subtract(spin), spin, Vector3f.UNIT_Y, Vector3f.UNIT_X)
                .slipAngleDegrees();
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
