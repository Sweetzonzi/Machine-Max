package io.github.sweetzonzi.machine_max.control.drive;

import io.github.sweetzonzi.machine_max.common.control.drive.BrakingEstimator;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0 台架判据 T5：制动减速度估计器的门控、分位聚合与尖峰抑制。
 */
class BrakingEstimatorTest {

    private static final double MIN_RADIUS = 5.0;
    private static final double LATERAL_ACCELERATION = 8.0;
    private static final SpeedEnvelope ENVELOPE = SpeedEnvelope.constant(MIN_RADIUS, LATERAL_ACCELERATION);

    private static final double PERIOD = 0.05;
    private static final double START_SPEED = 30.0;

    @Test
    @DisplayName("T5 名义减速度取 0.8 · a_lat(0)")
    void nominalDecelerationFollowsLateralAcceleration() {
        BrakingEstimator estimator = new BrakingEstimator(ENVELOPE);
        assertEquals(0.8 * LATERAL_ACCELERATION, estimator.nominal(), 1.0e-9);
        assertEquals(estimator.nominal(), estimator.estimate(), 1.0e-9, "样本不足时退回名义值");
    }

    @Test
    @DisplayName("T5 样本不足 10 个时退回名义值")
    void insufficientSamplesFallBackToNominal() {
        BrakingEstimator estimator = new BrakingEstimator(ENVELOPE);
        double speed = START_SPEED;
        speed = feed(estimator, speed, 6.0, 1.0, 9);
        assertEquals(estimator.nominal(), estimator.estimate(), 1.0e-9,
                "9 个样本不足以形成估计，实测车速末值 " + speed);
    }

    @Test
    @DisplayName("T5 正常制动收敛到真值 ±20%")
    void convergedEstimateIsWithinTwentyPercent() {
        BrakingEstimator estimator = new BrakingEstimator(ENVELOPE);
        double truth = 6.0;
        double speed = feed(estimator, START_SPEED, truth, 1.0, 40);
        double estimate = estimator.estimate();
        assertEquals(truth, estimate, truth * 0.2, "估计值应落在真值 " + truth + " 的 ±20% 内");
        assertEquals(estimate * 0.7, estimator.planDeceleration(0.7), 1.0e-9, "规划值即估计值乘余量");
        assertTrue(speed < START_SPEED, "喂样本时车速确实在下降");
    }

    @Test
    @DisplayName("T5 碰撞尖峰不进入估计，估计值变化小于 20%")
    void spikeSampleIsRejected() {
        BrakingEstimator estimator = new BrakingEstimator(ENVELOPE);
        double speed = feed(estimator, START_SPEED, 6.0, 1.0, 40);
        double before = estimator.estimate();
        // 一拍掉 10 m/s，相当于 200 m/s²，属碰撞、爆炸或落地
        speed -= 10.0;
        estimator.observe(speed, PERIOD, 1.0, 0.0);
        double after = estimator.estimate();
        assertTrue(Math.abs(after - before) < before * 0.2,
                "尖峰样本后估计值从 " + before + " 变到 " + after + "，变化超过 20%");
    }

    @Test
    @DisplayName("T5 不满足门控的样本被丢弃")
    void gatedSamplesAreIgnored() {
        BrakingEstimator estimator = new BrakingEstimator(ENVELOPE);
        // 制动量不足：减速度本身合格，但没踩到底
        feed(estimator, START_SPEED, 6.0, 0.2, 40);
        assertEquals(estimator.nominal(), estimator.estimate(), 1.0e-9, "制动量不足的样本不应进入窗口");

        // 车速过低：15 个样本都落在 3 m/s 以下
        BrakingEstimator slow = new BrakingEstimator(ENVELOPE);
        double slowSpeed = 2.9;
        for (int i = 0; i < 15; i++) {
            slowSpeed -= 0.1;
            slow.observe(slowSpeed, PERIOD, 1.0, 0.0);
        }
        assertEquals(slow.nominal(), slow.estimate(), 1.0e-9, "车速低于 3 m/s 时不应采样");

        // 横向加速度过大：在弯里纵向减速度不再单由制动决定
        BrakingEstimator lateral = new BrakingEstimator(ENVELOPE);
        double lateralSpeed = START_SPEED;
        for (int i = 0; i < 40; i++) {
            lateralSpeed -= 6.0 * PERIOD;
            lateral.observe(lateralSpeed, PERIOD, 1.0, 9.0);
        }
        assertEquals(lateral.nominal(), lateral.estimate(), 1.0e-9, "横向加速度过大时不应采样");
    }

    @Test
    @DisplayName("估计值钳位在 3~9 m/s²")
    void estimateIsClamped() {
        BrakingEstimator gentle = new BrakingEstimator(ENVELOPE);
        feed(gentle, START_SPEED, 1.2, 1.0, 40);
        assertEquals(BrakingEstimator.MIN_DECELERATION, gentle.estimate(), 1.0e-9);

        BrakingEstimator hard = new BrakingEstimator(ENVELOPE);
        feed(hard, START_SPEED, 8.5, 1.0, 40);
        assertTrue(hard.estimate() >= BrakingEstimator.MIN_DECELERATION);
        assertTrue(hard.estimate() <= BrakingEstimator.MAX_DECELERATION);
    }

    private static double feed(BrakingEstimator estimator, double startSpeed, double deceleration,
                               double brake, int samples) {
        double speed = startSpeed;
        for (int i = 0; i < samples; i++) {
            speed = Math.max(0.0, speed - deceleration * PERIOD);
            estimator.observe(speed, PERIOD, brake, 0.0);
        }
        return speed;
    }
}
