package io.github.sweetzonzi.machine_max.probe;

import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.Config;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.StepCommand;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.StepSample;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.WheelId;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.WheelSample;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FourWheelTorqueRig} 基础物理台架探针（不进 {@code ./gradlew test}，用 {@code ./gradlew probeTest} 运行）。
 *
 * <p>在接入 1D 隐式动力图与控制分配之前，先把“裸车体 + 减震 + 前轮转向 + 仅刹车开启 New6Dof 电机 +
 * 刚体直施纯扭矩”的底层物理行为逐项标定清楚：</p>
 * <ol>
 *     <li>四轮静置、悬架静挠度与四轮载荷对称性；</li>
 *     <li>纯扭矩后驱加速、车头抬头反作用力矩，以及刚体角动量收支与 Bullet 接触反扭矩的闭合精度；</li>
 *     <li>仅在刹车时启用 New6Dof 零速电机刹停，撤刹后零残留阻力；</li>
 *     <li>前轮阿克曼伺服转向过弯；</li>
 *     <li>四轮独立纯扭矩（左负右正）原地坦克掉头。</li>
 * </ol>
 */
class FourWheelTorqueRigProbe {

    @BeforeAll
    static void loadNative() {
        NativeLibraryLoader.load();
    }

    @Test
    void settlesCleanlyWithSymmetricSuspensionAndZeroCreep() {
        Config cfg = Config.defaultCar();
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            StepSample s = rig.settle(200);
            float expectedTotalWeight = cfg.totalMass() * cfg.gravity();
            float measuredNormalSum = 0f;
            for (WheelId id : WheelId.values()) {
                measuredNormalSum += s.wheel(id).normalForceN();
            }

            System.out.printf(Locale.ROOT,
                    "[rig-settle] t=%.2fs y=%.4fm v=%.5fm/s pitch=%.3fdeg roll=%.3fdeg sumN=%.1fN (expect=%.1fN)%n",
                    s.timeSec(), s.position().y, s.forwardSpeedMps(), s.pitchDeg(), s.rollDeg(),
                    measuredNormalSum, expectedTotalWeight);
            for (WheelId id : WheelId.values()) {
                WheelSample ws = s.wheel(id);
                System.out.printf(Locale.ROOT,
                        "  %s: suspY=%.4fm N=%.1fN pts=%d spin=%.4frad/s%n",
                        id, ws.suspensionOffsetY(), ws.normalForceN(), ws.contactPoints(), ws.rollingSpeedRadPerSec());
            }

            assertEquals(0f, s.forwardSpeedMps(), 0.02f, "静置不应爬行");
            assertEquals(0f, s.pitchDeg(), 0.5f, "对称配重静置俯仰应接近 0");
            assertEquals(0f, s.rollDeg(), 0.5f, "对称配重静置侧倾应接近 0");
            assertEquals(expectedTotalWeight, measuredNormalSum, 0.03f * expectedTotalWeight,
                    "四轮法向支撑之和应等于整车重力");
            for (WheelId id : WheelId.values()) {
                WheelSample ws = s.wheel(id);
                assertTrue(ws.suspensionOffsetY() > cfg.suspensionLower() + 0.02f
                                && ws.suspensionOffsetY() < cfg.suspensionUpper() - 0.02f,
                        id + " 悬架静平衡应落在行程内部，不坐限位: " + ws.suspensionOffsetY());
            }
        }
    }

    @Test
    void directTorqueAcceleratesRearWheelDriveAndClosesTorqueBudget() {
        Config cfg = Config.defaultCar();
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            rig.settle(150);

            // 每只后轮直接施加 600 N·m 纯扭矩（总驱动力 ~ 1200 / 0.35 ≈ 3428 N，理论加速度 ~ 3.17 m/s²，未超过后轴附着上限）
            float rearTorque = 600f;
            StepCommand drive = StepCommand.rwd(rearTorque, 0f, Float.NaN, cfg);
            StepSample s0 = null;
            StepSample s1 = null;
            float maxAbsResidual = 0f;
            float peakPitchDeg = -999f;

            System.out.println("[rig-rwd] step   t_s   v_mps  pitch_deg  RL_w   RL_v/r   RL_N     RL_Fx    RL_tauG   RL_res");
            for (int i = 0; i < 150; i++) {
                StepSample s = rig.step(drive);
                if (i == 20) s0 = s;
                if (i == 120) s1 = s;
                WheelSample rl = s.wheel(WheelId.RL);
                if (i >= 10) {
                    maxAbsResidual = Math.max(maxAbsResidual, Math.abs(rl.wheelTorqueResidualNm()));
                }
                peakPitchDeg = Math.max(peakPitchDeg, s.pitchDeg());
                if (i % 25 == 0 || i == 149) {
                    System.out.printf(Locale.ROOT,
                            "[rig-rwd] %4d  %4.2f  %6.3f   %7.3f  %6.2f  %6.2f  %7.1f  %7.1f  %7.1f  %8.1f  %7.2f  pts=%d%n",
                            s.step(), s.timeSec(), s.forwardSpeedMps(), s.pitchDeg(),
                            rl.rollingSpeedRadPerSec(), s.forwardSpeedMps() / cfg.wheelRadius(),
                            rl.normalForceN(), rl.longitudinalForceN(), rl.lateralForceN(),
                            rl.groundReactionTorqueNm(), rl.wheelTorqueResidualNm(), rl.contactPoints());
                }
            }

            float measuredAccel = (s1.forwardSpeedMps() - s0.forwardSpeedMps()) / (s1.timeSec() - s0.timeSec());
            // 理论加速度：2 * τ / (r * M_eff)，含 4 轮自转惯量折算 4 * I_w / r²
            float iWheel = s1.wheel(WheelId.RL).freeWheelInertia();
            float effectiveMass = cfg.totalMass() + 4f * iWheel / (cfg.wheelRadius() * cfg.wheelRadius());
            float expectedAccel = (2f * rearTorque / cfg.wheelRadius()) / effectiveMass;

            System.out.printf(Locale.ROOT,
                    "[rig-rwd-summary] accel=%.3f m/s² (expect=%.3f) peakPitch=+%.3f° maxTorqueResidual=%.2f N·m finalSlip=%.4f rad/s%n",
                    measuredAccel, expectedAccel, peakPitchDeg, maxAbsResidual,
                    s1.wheel(WheelId.RL).rollingSpeedRadPerSec() - s1.forwardSpeedMps() / cfg.wheelRadius());

            assertEquals(expectedAccel, measuredAccel, 0.06f * expectedAccel,
                    "后驱纯扭矩实测加速度应与含轮惯量的牛顿理论值一致");
            assertTrue(peakPitchDeg > 0.3f,
                    "后驱加速时成对反作用力矩与载荷后移应使车头抬头（pitch > 0），实测 " + peakPitchDeg);
            assertTrue(maxAbsResidual < 15f,
                    "轮刚体角动量变化应与 (driveTorque + Bullet地面反扭矩) 闭合，实测最大残差 " + maxAbsResidual + " N·m");
            assertEquals(s1.forwardSpeedMps() / cfg.wheelRadius(), s1.wheel(WheelId.RL).rollingSpeedRadPerSec(), 0.25f,
                    "未超附着极限时车轮应保持纯滚动（无 1 步外力滞后假滑移）");
        }
    }

    /** 对照探针：验证 Bullet applyTorque（外力矩累加器）与 applyTorqueImpulse（求解前角冲量）在同一步接触响应上的差异。 */
    @Test
    void compareApplyTorqueVsApplyTorqueImpulseSlipLag() {
        for (boolean impulseMode : new boolean[]{false, true}) {
            Config cfg = Config.defaultCar().withUseTorqueImpulse(impulseMode);
            try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
                rig.settle(150);
                StepCommand drive = StepCommand.rwd(600f, 0f, Float.NaN, cfg);
                StepSample first = rig.step(drive);
                StepSample later = null;
                for (int i = 1; i < 60; i++) later = rig.step(drive);
                WheelSample rlFirst = first.wheel(WheelId.RL);
                WheelSample rlLater = later.wheel(WheelId.RL);
                System.out.printf(Locale.ROOT,
                        "[rig-torque-mode] impulse=%-5s | step1: RL_w=%6.3f RL_Fx=%7.1fN | step60: RL_w=%6.3f v/r=%6.3f slip=%+.4f rad/s%n",
                        impulseMode,
                        rlFirst.rollingSpeedRadPerSec(), rlFirst.longitudinalForceN(),
                        rlLater.rollingSpeedRadPerSec(), later.forwardSpeedMps() / cfg.wheelRadius(),
                        rlLater.rollingSpeedRadPerSec() - later.forwardSpeedMps() / cfg.wheelRadius());
            }
        }
    }

    @Test
    void brakeMotorStopsCarWithoutReversingAndReleasesCleanly() {
        Config cfg = Config.defaultCar();
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            rig.settle(120);

            // 先用纯扭矩加速到 ~9 m/s
            StepCommand drive = StepCommand.rwd(800f, 0f, Float.NaN, cfg);
            StepSample afterAccel = null;
            for (int i = 0; i < 200; i++) afterAccel = rig.step(drive);
            float launchSpeed = afterAccel.forwardSpeedMps();
            assertTrue(launchSpeed > 6f, "加速段应建立足够初速，实测 " + launchSpeed);

            // 撤掉驱动扭矩，仅开启四轮 New6Dof 零速刹车电机（每轮 1000 N·m）
            StepCommand brake = StepCommand.rwd(0f, 1000f, Float.NaN, cfg);
            float minSpeed = Float.POSITIVE_INFINITY;
            float peakNoseDive = 999f;
            StepSample afterBrake = null;
            for (int i = 0; i < 250; i++) {
                afterBrake = rig.step(brake);
                minSpeed = Math.min(minSpeed, afterBrake.forwardSpeedMps());
                peakNoseDive = Math.min(peakNoseDive, afterBrake.pitchDeg());
            }

            // 松刹车，再次给纯扭矩：验证刹车电机彻底释放无残留阻力
            StepSample afterRelaunch = null;
            for (int i = 0; i < 80; i++) afterRelaunch = rig.step(drive);

            System.out.printf(Locale.ROOT,
                    "[rig-brake] v0=%.2fm/s -> stopped=%.4fm/s (min=%.4fm/s, noseDive=%.2f°) -> relaunch=%.2fm/s%n",
                    launchSpeed, afterBrake.forwardSpeedMps(), minSpeed, peakNoseDive, afterRelaunch.forwardSpeedMps());

            assertEquals(0f, afterBrake.forwardSpeedMps(), 0.05f, "零速刹车电机应将车平稳刹停");
            assertTrue(minSpeed > -0.15f, "刹停过程不得反向倒冲，最小速度 " + minSpeed);
            assertTrue(peakNoseDive < -0.5f, "制动时车头应点头（pitch < 0），实测 " + peakNoseDive);
            assertTrue(afterRelaunch.forwardSpeedMps() > 2.0f,
                    "撤刹后重新给纯扭矩应立即起步，实测 " + afterRelaunch.forwardSpeedMps());
        }
    }

    @Test
    void frontSteeringExecutesAckermannTurnCleanly() {
        Config cfg = Config.defaultCar();
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            rig.settle(120);

            // 先直线加速到 ~6 m/s
            StepCommand straight = StepCommand.rwd(600f, 0f, Float.NaN, cfg);
            for (int i = 0; i < 180; i++) rig.step(straight);

            // 左转（signedRadius = +10 m），温和维持车速
            StepCommand leftTurn = StepCommand.rwd(120f, 0f, 10f, cfg);
            StepSample last = null;
            float maxAbsRoll = 0f;
            for (int i = 0; i < 200; i++) {
                last = rig.step(leftTurn);
                maxAbsRoll = Math.max(maxAbsRoll, Math.abs(last.rollDeg()));
            }

            float yawDeg = (float) Math.toDegrees(last.yawRad());
            float flDeg = (float) Math.toDegrees(last.wheel(WheelId.FL).steerAngleRad());
            float frDeg = (float) Math.toDegrees(last.wheel(WheelId.FR).steerAngleRad());

            System.out.printf(Locale.ROOT,
                    "[rig-steer] v=%.2fm/s yaw=%.2f° yawRate=%.3frad/s FL=%.2f° FR=%.2f° maxRoll=%.2f° pos=(%.2f, %.2f)%n",
                    last.forwardSpeedMps(), yawDeg, last.yawRateRadPerSec(), flDeg, frDeg, maxAbsRoll,
                    last.position().x, last.position().z);

            assertTrue(Math.abs(flDeg) > Math.abs(frDeg) + 1.0f,
                    "左转阿克曼内轮转角幅度应大于外轮: FL=" + flDeg + "°, FR=" + frDeg + "°");
            assertTrue(yawDeg > 35f, "左转 2 秒应产生明显正向左偏航，实测 " + yawDeg + "°");
            assertTrue(maxAbsRoll < 15f, "正常过弯不应侧翻，最大侧倾 " + maxAbsRoll + "°");
        }
    }

    @Test
    void differentialHubTorquesExecuteZeroRadiusPivotTurn() {
        // 滑移转向需要几何上轮距大于轴距（halfTrack=0.85 > halfWheelbase=0.55），否则等向静摩擦下纵向驱动力矩
        // 4·μN·0.85 小于横向搓地阻力矩 4·μN·1.30，物理上本来就拧不动——顺便检验短轴距滑移车原地掉头。
        Config cfg = Config.defaultCar().withHalfWheelbase(0.55f);
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            rig.settle(120);

            // 四轮轮边电机雏形：左侧两轮反转（-1200 N·m），右侧两轮正转（+1200 N·m），转向角为 0
            StepCommand pivotLeft = StepCommand.allWheel(-1200f, +1200f, -1200f, +1200f, 0f, Float.NaN, cfg);
            StepSample last = null;
            for (int i = 0; i < 150; i++) {
                last = rig.step(pivotLeft);
            }
            float yawDeg = (float) Math.toDegrees(last.yawRad());
            float driftDist = (float) Math.hypot(last.position().x, last.position().z);

            System.out.printf(Locale.ROOT,
                    "[rig-pivot] halfWB=%.2f halfTrack=%.2f yaw=%.2f° yawRate=%.3frad/s centerDrift=%.3fm vFwd=%.3fm/s%n",
                    cfg.halfWheelbase(), cfg.halfTrack(), yawDeg, last.yawRateRadPerSec(), driftDist, last.forwardSpeedMps());

            assertTrue(yawDeg > 30f, "短轴距滑移构型下左负右正轮边扭矩应使车辆原地左转，实测 " + yawDeg + "°");
            assertTrue(driftDist < 0.5f, "原地差速掉头质心漂移应很小，实测 " + driftDist + "m");
        }
    }
}
