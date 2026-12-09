package io.github.sweetzonzi.machine_max.control.drive;

import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0 台架判据 T4：转向包络的反解表、可行性与插值精度。
 *
 * <p>包络与内容包标定同口径：常值侧向加速度 8 m/s²、满舵半径 5 m。
 * 常值加速度下 {@code v_max(κ) = sqrt(a/κ)} 有闭式解，可以直接核对表的精度。</p>
 */
class SpeedEnvelopeTest {

    private static final double MIN_RADIUS = 5.0;
    private static final double LATERAL_ACCELERATION = 8.0;
    private static final SpeedEnvelope ENVELOPE = SpeedEnvelope.constant(MIN_RADIUS, LATERAL_ACCELERATION);

    @Test
    @DisplayName("T4 限速表随曲率单调不增")
    void speedLimitIsMonotone() {
        int samples = 2000;
        double previous = Double.MAX_VALUE;
        for (int i = 0; i <= samples; i++) {
            double curvature = ENVELOPE.maxCurvature() * i / samples;
            double limit = ENVELOPE.vMax(curvature);
            assertTrue(limit <= previous + 1.0e-9,
                    "曲率 " + curvature + " 的限速 " + limit + " 高于更小曲率处的 " + previous);
            previous = limit;
        }
        assertEquals(ENVELOPE.vMax(0.0), ENVELOPE.vMax(1.0e-6), 1.0e-9,
                "准直线段的限速应取表顶档");
    }

    @Test
    @DisplayName("T4 超过满舵能力的曲率判不可行")
    void curvatureBeyondGeometricLimitIsInfeasible() {
        double geometricLimit = ENVELOPE.maxCurvature();
        assertTrue(ENVELOPE.isFeasible(geometricLimit));
        assertEquals(SpeedEnvelope.INFEASIBLE, ENVELOPE.vMax(geometricLimit * 1.001), 1.0e-12);
        assertFalse(ENVELOPE.isFeasible(geometricLimit * 1.001));
        assertEquals(SpeedEnvelope.INFEASIBLE, ENVELOPE.speedLimitWithin(geometricLimit * 1.001, 0.7), 1.0e-12);
    }

    @Test
    @DisplayName("T4 插值相对误差小于 2%")
    void interpolationMatchesClosedForm() {
        // κ 从 1/400 扫到 1/5：常值加速度下有闭式解 v = sqrt(a/κ)
        double minCurvature = 1.0 / 400.0;
        double maxCurvature = ENVELOPE.maxCurvature();
        int samples = 400;
        double worst = 0.0;
        for (int i = 0; i <= samples; i++) {
            double curvature = minCurvature + (maxCurvature - minCurvature) * i / samples;
            double exact = Math.sqrt(LATERAL_ACCELERATION / curvature);
            double table = ENVELOPE.vMax(curvature);
            double relative = Math.abs(table - exact) / exact;
            worst = Math.max(worst, relative);
            assertTrue(relative < 0.02,
                    "曲率 " + curvature + " 处插值 " + table + " 与闭式解 " + exact + " 相差 " + relative);
        }
        assertTrue(worst < 0.02, "最差相对误差 " + worst);
    }

    @Test
    @DisplayName("T4 受附着限制的区间内，余量即侧向加速度的使用比例")
    void marginShowsUpAsLateralAccelerationUsage() {
        double margin = 0.7;
        // κ ≤ margin / minR 时由附着限制；更紧的弯压到几何下限，κ·R_base 会超过余量
        double attachmentLimit = margin / MIN_RADIUS;
        for (int i = 0; i <= 100; i++) {
            double curvature = 0.01 + (attachmentLimit - 0.01) * i / 100.0;
            double limit = ENVELOPE.speedLimitWithin(curvature, margin);
            double usage = curvature * ENVELOPE.radiusAtSpeed(limit);
            assertTrue(usage <= margin + 1.0e-6,
                    "曲率 " + curvature + " 处的侧向加速度使用 " + usage + " 超过余量 " + margin);
            assertTrue(usage > margin - 0.05,
                    "曲率 " + curvature + " 处的侧向加速度使用 " + usage + " 过低于余量 " + margin);
        }
    }

    @Test
    @DisplayName("满舵半径与曲率互为倒数，归一化转向往返一致")
    void steeringConversionsRoundTrip() {
        assertEquals(MIN_RADIUS, ENVELOPE.radiusAtSpeed(0.0), 1.0e-9);
        assertEquals(1.0 / MIN_RADIUS, ENVELOPE.maxCurvature(), 1.0e-12);
        double speed = 10.0;
        double curvature = 1.0 / 30.0;
        double steering = ENVELOPE.normalizedSteering(curvature, speed);
        assertEquals(curvature, ENVELOPE.curvatureOfSteering(steering, speed), 1.0e-12);
        // 半径 30 m、车速 10 m/s 时受附着限制，R_base = v²/a = 12.5 m
        assertEquals(12.5, ENVELOPE.radiusAtSpeed(speed), 1.0e-9);
    }
}
