package io.github.sweetzonzi.machine_max.probe;

import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.Config;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.StepCommand;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.StepSample;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.WheelId;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.WheelSample;
import io.github.sweetzonzi.machine_max.probe.PowertrainSolver1D.ActuatorMode;
import io.github.sweetzonzi.machine_max.probe.PowertrainSolver1D.DobMode;
import io.github.sweetzonzi.machine_max.probe.PowertrainSolver1D.FrictionObservationMode;
import io.github.sweetzonzi.machine_max.probe.PowertrainSolver1D.HubMotor4WdAllocator;
import io.github.sweetzonzi.machine_max.probe.PowertrainSolver1D.IceRwdPowertrain;
import io.github.sweetzonzi.machine_max.probe.PowertrainSolver1D.LoadMode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1D 隐式动力链 + 崎岖方块地形/抬升垫/冰面/飞坡/持续外力/轮边分配综合压力探针。
 *
 * <p>运行命令：{@code .\gradlew.bat --offline probeTest --tests "*PowertrainRigProbe" --info}</p>
 */
class PowertrainRigProbe {

    @BeforeAll
    static void loadNative() {
        NativeLibraryLoader.load();
    }

    /**
     * 试验 1：高减速比 1 档内燃机（I_e=0.30, G=12.95）突遇低摩擦冰面（μ=0.06），随后在冰面上猛松油门（发动机制动回拽）。
     * 验证理论推导：当 1D 高估地面抓地时，纯 applyTorqueImpulse 在冰面打滑与回拽阶段出现剧烈震荡，
     * 而 New6Dof 空载转速封顶马达彻底锁死失稳。
     */
    @Test
    void test1_blindIceFrictionOverestimate_directImpulseVsMotorCap() {
        System.out.println("\n=== 试验 1：1 档突遇低摩擦冰面（μ=0.06）+ 冰面松油回拽，对比直施脉冲 vs 空载封顶马达 ===");
        IceRunMetrics directBlind = runIceCase("DIRECT + BLIND_MU(压力)", ActuatorMode.DIRECT_IMPULSE, FrictionObservationMode.BLIND_DRY_MU);
        IceRunMetrics capBlind = runIceCase("MOTOR_CAP + BLIND_MU(压力)", ActuatorMode.NO_LOAD_MOTOR_CAP, FrictionObservationMode.BLIND_DRY_MU);
        IceRunMetrics capActual = runIceCase("MOTOR_CAP + ACTUAL_MU(常规)", ActuatorMode.NO_LOAD_MOTOR_CAP, FrictionObservationMode.ACTUAL_CONTACT_MU);

        assertTrue(directBlind.maxWheelStepJump > capBlind.maxWheelStepJump * 3f,
                "对照组纯直施脉冲在抓地高估下应出现明显更大的单步轮速冲击: direct=" + directBlind.maxWheelStepJump + " vs cap=" + capBlind.maxWheelStepJump);
        assertTrue(capBlind.maxWheelStepJump < 4f && capBlind.signFlips <= 2,
                "空载封顶马达即使在盲猜 μ=1 的极端高估下也不应高频震爆: jump=" + capBlind.maxWheelStepJump + ", flips=" + capBlind.signFlips);
        assertTrue(capActual.maxWheelStepJump < 4f && capActual.signFlips <= 2,
                "常规空载封顶马达在冰面打滑与松油回拽都应平滑无震荡: jump=" + capActual.maxWheelStepJump + ", flips=" + capActual.signFlips);
    }

    private record IceRunMetrics(float maxWheelStepJump, float maxAbsWheelSpin, float maxRpmJump,
                                 float finalSpeed, float finalRpm, int signFlips) {
    }

    private IceRunMetrics runIceCase(String label, ActuatorMode actuatorMode, FrictionObservationMode muMode) {
        Config cfg = Config.defaultCar();
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            // 干地加速至 z=-3 m 后进入 μ=0.06 冰面；step 145 起在冰面上猛松油门触发发动机制动回拽
            rig.setIceZone(-3f, -80f, 0.06f, false);
            StepSample sample = rig.settle(100);
            IceRwdPowertrain pt = new IceRwdPowertrain(
                    cfg, 0.30f, 380f, 0f,
                    actuatorMode, LoadMode.FILTERED_PAD_SAFE, muMode, DobMode.OFF, true
            ).setGear(1).setEngineRpm(2500f);

            float prevRlW = 0f;
            float prevDeltaW = 0f;
            float prevRpm = pt.engineRpm();
            float maxWheelJump = 0f;
            float maxAbsW = 0f;
            float maxRpmJump = 0f;
            int signFlips = 0;

            for (int step = 0; step < 220; step++) {
                float throttle = step < 145 ? 1.0f : 0.0f;
                var res = pt.solveStep(sample, throttle, 0f, Float.NaN, 1.0f, false);
                sample = rig.step(res.command());
                WheelSample rl = sample.wheel(WheelId.RL);
                float w = rl.rollingSpeedRadPerSec();
                float dw = w - prevRlW;
                if (sample.position().z < -2.5f) {
                    maxWheelJump = Math.max(maxWheelJump, Math.abs(dw));
                    maxAbsW = Math.max(maxAbsW, Math.abs(w));
                    maxRpmJump = Math.max(maxRpmJump, Math.abs(res.telemetry().engineRpm() - prevRpm));
                    if (step > 5 && dw * prevDeltaW < -1.0f) signFlips++;
                }
                if (step == 110 || step == 145 || step == 146 || step == 147 || step == 148 || step == 160) {
                    System.out.printf(Locale.ROOT,
                            "  [%s] step=%3d thr=%.0f z=%6.2f v=%5.2f rpm=%6.0f rlW=%+7.2f dW=%+7.2f tauRL=%+7.0f cap=%6.2f mu=%.2f%n",
                            label, step, throttle, sample.position().z, sample.forwardSpeedMps(),
                            res.telemetry().engineRpm(), w, dw, res.telemetry().rlShaftTorqueNm(),
                            res.telemetry().rlSpeedCapRadPerSec(), rl.effectiveFriction());
                }
                prevDeltaW = dw;
                prevRlW = w;
                prevRpm = res.telemetry().engineRpm();
            }
            System.out.printf(Locale.ROOT,
                    "[ice-summary] %-28s | max|Δω|=%6.2f rad/s max|ω|=%6.1f signFlips=%2d maxΔrpm=%4.0f vEnd=%.2f m/s rpmEnd=%.0f%n",
                    label, maxWheelJump, maxAbsW, signFlips, maxRpmJump, sample.forwardSpeedMps(), pt.engineRpm());
            return new IceRunMetrics(maxWheelJump, maxAbsW, maxRpmJump, sample.forwardSpeedMps(), pt.engineRpm(), signFlips);
        }
    }

    /**
     * 试验 2：2 档锁定全油门冲跳台，完整经历腾空超转 + 砸地硬冲击 + 落地后稳定加速。
     */
    @Test
    void test2_jumpRampAirborneAndHardLanding_directImpulseVsMotorCap() {
        System.out.println("\n=== 试验 2：2 档全油门冲跳台 -> 腾空超转 -> 砸地硬冲击，对比直施脉冲 vs 空载封顶马达 ===");
        JumpMetrics direct = runJumpCase("DIRECT_IMPULSE", ActuatorMode.DIRECT_IMPULSE);
        JumpMetrics motorCap = runJumpCase("NO_LOAD_MOTOR_CAP", ActuatorMode.NO_LOAD_MOTOR_CAP);

        assertTrue(motorCap.airborneSteps >= 15 && motorCap.landedStep > 0,
                "应完整经历腾空并落地: airSteps=" + motorCap.airborneSteps + ", landedStep=" + motorCap.landedStep);
        assertTrue(motorCap.postLandSignFlips <= 2,
                "空载封顶马达落地后不应出现持续震荡: flips=" + motorCap.postLandSignFlips);
        assertTrue(motorCap.finalSpeed > 10f, "落地后应继续稳定加速，实测=" + motorCap.finalSpeed);
    }

    private record JumpMetrics(int airborneSteps, int landedStep, float peakAirPitchDeg, float peakAirWheelSpin,
                               float landingStepDrop, int postLandSignFlips, float finalSpeed) {
    }

    private JumpMetrics runJumpCase(String label, ActuatorMode mode) {
        Config cfg = Config.defaultCar();
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            // z = -18 m 处放一段 13° 上坡跳台，固定 2 档冲坡腾空后硬砸平地
            rig.addStaticBox(new Vector3f(0f, 0.25f, -19f), new Vector3f(6f, 0.45f, 3.0f), +13f, 1.0f, false);
            StepSample sample = rig.settle(100);
            IceRwdPowertrain pt = IceRwdPowertrain.standard(cfg, mode).setGear(2).setEngineRpm(2800f);

            int airborneSteps = 0;
            int landedStep = -1;
            float peakAirPitch = -999f;
            float peakAirWheelSpin = 0f;
            float landingStepDrop = 0f;
            int postLandSignFlips = 0;
            float prevRlW = 0f;
            float prevDw = 0f;
            boolean everAirborne = false;

            for (int step = 0; step < 480; step++) {
                var res = pt.solveStep(sample, 1.0f, 0f, Float.NaN, -1f, false);
                sample = rig.step(res.command());
                WheelSample rl = sample.wheel(WheelId.RL);
                WheelSample rr = sample.wheel(WheelId.RR);
                boolean rearAir = !rl.groundSupported() && !rr.groundSupported()
                        && rl.normalForceN() < 1f && rr.normalForceN() < 1f;
                float dw = rl.rollingSpeedRadPerSec() - prevRlW;

                if (rearAir && sample.position().y > 0.85f) {
                    airborneSteps++;
                    peakAirPitch = Math.max(peakAirPitch, sample.pitchDeg());
                    peakAirWheelSpin = Math.max(peakAirWheelSpin, Math.abs(rl.rollingSpeedRadPerSec()));
                    everAirborne = true;
                } else if (everAirborne && !rearAir && sample.position().y < 0.70f) {
                    if (landedStep < 0) {
                        landedStep = step;
                        landingStepDrop = Math.abs(dw);
                    } else if (step <= landedStep + 30) {
                        landingStepDrop = Math.max(landingStepDrop, Math.abs(dw));
                        if (dw * prevDw < -1.0f) postLandSignFlips++;
                    }
                }
                prevDw = dw;
                prevRlW = rl.rollingSpeedRadPerSec();
            }
            System.out.printf(Locale.ROOT,
                    "[jump-summary] %-18s | airSteps=%2d landed@%3d peakAirPitch=%+6.2f° peakAirSpin=%5.1f land|Δω|=%5.2f flips=%d vEnd=%.2fm/s rpmEnd=%.0f%n",
                    label, airborneSteps, landedStep, peakAirPitch, peakAirWheelSpin, landingStepDrop,
                    postLandSignFlips, sample.forwardSpeedMps(), pt.engineRpm());
            return new JumpMetrics(airborneSteps, landedStep, peakAirPitch, peakAirWheelSpin,
                    landingStepDrop, postLandSignFlips, sample.forwardSpeedMps());
        }
    }

    /**
     * 试验 3：Minecraft 典型崎岖地形 —— 越野车构型（车轮探出车身前后，具备真实接近角与离去角）
     * 连续攀爬两级 0.5 m 半砖台阶 + 0.85 m 大台阶（全部开启复刻 CollisionHandler 的抬升垫 PAD 改写）
     * + 四条 0.22 m 搓板方块坎。四组配置严格 A/B 对照。
     */
    @Test
    void test3_minecraftSteppedTerrainWithClimbLiftPadAndWashboard() {
        System.out.println("\n=== 试验 3：Minecraft 崎岖台阶（抬升垫 PAD 0.3 点混合 + -0.049 m）+ 搓板坎，四组 A/B 对照 ===");
        TerrainMetrics naive = runMinecraftTerrainCase(
                "A: DIRECT + RAW_N + RAW_DOB",
                ActuatorMode.DIRECT_IMPULSE, LoadMode.RAW_NORMAL, DobMode.RAW_DOB);
        TerrainMetrics directFiltered = runMinecraftTerrainCase(
                "B: DIRECT + FILT_N + DOB_OFF",
                ActuatorMode.DIRECT_IMPULSE, LoadMode.FILTERED_PAD_SAFE, DobMode.OFF);
        TerrainMetrics capOff = runMinecraftTerrainCase(
                "C: MOTOR_CAP + FILT_N + DOB_OFF",
                ActuatorMode.NO_LOAD_MOTOR_CAP, LoadMode.FILTERED_PAD_SAFE, DobMode.OFF);
        TerrainMetrics capHuber = runMinecraftTerrainCase(
                "D: MOTOR_CAP + FILT_N + HUBER_DOB",
                ActuatorMode.NO_LOAD_MOTOR_CAP, LoadMode.FILTERED_PAD_SAFE, DobMode.HUBER_SLOW_DOB);

        assertTrue(capOff.padTriggerCount >= 20, "应多次真实触发抬升垫 PAD 改写，实测=" + capOff.padTriggerCount);
        assertTrue(capOff.finalZ < -26f && capOff.finalY > 1.4f,
                "推荐配置 C 应顺利爬过全部方块台阶与搓板路: z=" + capOff.finalZ + ", y=" + capOff.finalY);
        assertTrue(capOff.peakEstNormalN < capOff.peakRawNormalN * 0.75f,
                "防 PAD 滤波应有效削平抬升垫法向尖峰: raw=" + capOff.peakRawNormalN + ", est=" + capOff.peakEstNormalN);
        assertTrue(capHuber.maxAbsDobN < naive.maxAbsDobN * 0.25f,
                "Huber 截断慢 DOB 在崎岖台阶上的外力尖峰应大幅低于原始 DOB: huber=" + capHuber.maxAbsDobN + ", raw=" + naive.maxAbsDobN);
    }

    private record TerrainMetrics(float finalZ, float finalY, float finalSpeed, int padTriggerCount,
                                  float peakRawNormalN, float peakEstNormalN, float maxWheelJump,
                                  float maxRpmJump, int wheelSignFlips, float maxAbsDobN) {
    }

    /** 越野车配置：轮径 0.42 m、车身短前后悬（半长 1.05 m < 轴距半长 1.30 m + 轮径 0.42 m），避免低底盘保险杠直接撞墙。 */
    private static Config offroadCarConfig() {
        Config base = Config.defaultCar();
        return new Config(
                base.dt(), base.gravity(), 0f,
                base.chassisMass(), new Vector3f(0.60f, 0.22f, 1.05f),
                24f, 0.42f, 0.85f, 1.30f, -0.34f,
                -0.18f, 0.28f, -0.10f,
                26000f, 2000f,
                base.maxSteerRad(), base.steerMaxTorque(), base.steerMaxSpeedRadPerSec(),
                1.0f, 1.0f, 0f, Float.NaN, Float.NaN, true
        );
    }

    private TerrainMetrics runMinecraftTerrainCase(String label, ActuatorMode actMode, LoadMode loadMode, DobMode dobMode) {
        Config cfg = offroadCarConfig();
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            rig.setClimbLiftPadEnabled(true);
            // 台阶 1：z=-6 起升到 y=0.45 m（半砖级）
            rig.addStaticBox(new Vector3f(0f, 0.225f, -8.5f), new Vector3f(8f, 0.225f, 2.5f), 0f, 1.0f, true);
            // 台阶 2：z=-11 起升到 y=1.00 m（再升 0.55 m，全平台延至 z=-60）
            rig.addStaticBox(new Vector3f(0f, 0.50f, -36f), new Vector3f(8f, 0.50f, 25f), 0f, 1.0f, true);
            // 搓板坎：y=1.00 平台上铺 4 道 0.24 m 高的方块坎
            for (int b = 0; b < 4; b++) {
                float zBump = -17.0f - b * 3.0f;
                rig.addStaticBox(new Vector3f(0f, 1.12f, zBump), new Vector3f(8f, 0.12f, 0.45f), 0f, 1.0f, true);
            }

            StepSample sample = rig.settle(100);
            IceRwdPowertrain pt = new IceRwdPowertrain(
                    cfg, 0.30f, 380f, 300f,
                    actMode, loadMode, FrictionObservationMode.ACTUAL_CONTACT_MU, dobMode, true
            ).setGear(1).setEngineRpm(2000f);

            int padCount = 0;
            float peakRawN = 0f;
            float peakEstN = 0f;
            float maxWheelJump = 0f;
            float maxRpmJump = 0f;
            int wheelSignFlips = 0;
            float maxAbsDob = 0f;
            float prevRlW = 0f;
            float prevDw = 0f;
            float prevRpm = pt.engineRpm();

            for (int step = 0; step < 520; step++) {
                var res = pt.solveStep(sample, 0.70f, 0f, Float.NaN, -1f, true);
                sample = rig.step(res.command());
                WheelSample rl = sample.wheel(WheelId.RL);
                for (WheelId id : WheelId.values()) {
                    WheelSample ws = sample.wheel(id);
                    if (ws.padActive()) padCount++;
                    peakRawN = Math.max(peakRawN, ws.normalForceN());
                }
                peakEstN = Math.max(peakEstN, Math.max(res.telemetry().rlEstNormalN(), res.telemetry().rrEstNormalN()));
                float dw = rl.rollingSpeedRadPerSec() - prevRlW;
                if (step > 15) {
                    maxWheelJump = Math.max(maxWheelJump, Math.abs(dw));
                    maxRpmJump = Math.max(maxRpmJump, Math.abs(res.telemetry().engineRpm() - prevRpm));
                    if (dw * prevDw < -1.5f) wheelSignFlips++;
                }
                maxAbsDob = Math.max(maxAbsDob, Math.abs(res.telemetry().dobForceN()));
                prevDw = dw;
                prevRlW = rl.rollingSpeedRadPerSec();
                prevRpm = res.telemetry().engineRpm();
            }
            System.out.printf(Locale.ROOT,
                    "[terrain] %-34s | z=%6.2f y=%4.2f v=%5.2f | pad=%3d rawNmax=%6.0f estNmax=%5.0f | max|Δω|=%5.2f flips=%2d maxΔrpm=%4.0f max|DOB|=%7.0fN%n",
                    label, sample.position().z, sample.position().y, sample.forwardSpeedMps(),
                    padCount, peakRawN, peakEstN, maxWheelJump, wheelSignFlips, maxRpmJump, maxAbsDob);
            return new TerrainMetrics(sample.position().z, sample.position().y, sample.forwardSpeedMps(),
                    padCount, peakRawN, peakEstN, maxWheelJump, maxRpmJump, wheelSignFlips, maxAbsDob);
        }
    }

    /**
     * 试验 4：持续外力族（顶死墙、20° 盲陡坡、5 档强风阻 K=3 + 未知 4500 N 向后推力）。
     * 验证理论推导：即使完全关闭 DOB，隐式 1D 耦合依然零稳态扭矩误差、微小 RPM 偏差地稳定工作。
     */
    @Test
    void test4_externalForces_wallStallSlopeAeroAndUnknownPush_dobComparison() {
        System.out.println("\n=== 试验 4：持续外力（顶死墙 / 20°盲陡坡 / 强风阻+未知4500N推力），对比 DOB=OFF vs HUBER_SLOW ===");

        // 4A. 1 档顶死墙（完全无 DOB）
        {
            Config cfg = Config.defaultCar().withWallAhead(2.2f);
            try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
                StepSample s = rig.settle(80);
                IceRwdPowertrain pt = IceRwdPowertrain.standard(cfg, ActuatorMode.NO_LOAD_MOTOR_CAP)
                        .setGear(1).setEngineRpm(1800f);
                PowertrainSolver1D.IceStepTelemetry lastTel = null;
                for (int step = 0; step < 220; step++) {
                    var res = pt.solveStep(s, 0.8f, 0f, Float.NaN, 1.0f, false);
                    lastTel = res.telemetry();
                    s = rig.step(res.command());
                }
                float totalRearForce = s.wheel(WheelId.RL).longitudinalForceN() + s.wheel(WheelId.RR).longitudinalForceN();
                float expectedStallTorque = lastTel.engineTorqueNm() * lastTel.gearRatio();
                float cmdSumTorque = lastTel.rlShaftTorqueNm() + lastTel.rrShaftTorqueNm();
                System.out.printf(Locale.ROOT,
                        "[ext-wall] DOB=OFF | v=%.4f m/s rpm=%.1f engTau=%.1f G*engTau=%.1f cmdSum=%.1f rearFx=%.0fN%n",
                        s.forwardSpeedMps(), lastTel.engineRpm(), lastTel.engineTorqueNm(),
                        expectedStallTorque, cmdSumTorque, totalRearForce);
                assertTrue(Math.abs(s.forwardSpeedMps()) < 0.05f, "顶墙车速应被墙拦住接近 0");
                assertTrue(Math.abs(cmdSumTorque - expectedStallTorque) < 5f,
                        "稳态轮轴总扭矩应精确等于 G*engTau: cmd=" + cmdSumTorque + ", expect=" + expectedStallTorque);
                assertTrue(totalRearForce > 5500f, "即使不开 DOB，1 档顶墙仍应满额传递驱动力到地面，实测=" + totalRearForce);
            }
        }

        // 4B. 20° 盲陡坡（不喂重力分量，测试纯靠 1D 耦合抗未知坡度）
        for (DobMode dob : new DobMode[]{DobMode.OFF, DobMode.HUBER_SLOW_DOB}) {
            Config cfg = Config.defaultCar().withSlope(20f);
            try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
                StepSample s = rig.settle(60);
                IceRwdPowertrain pt = new IceRwdPowertrain(
                        cfg, 0.30f, 380f, 0f,
                        ActuatorMode.NO_LOAD_MOTOR_CAP, LoadMode.FILTERED_PAD_SAFE,
                        FrictionObservationMode.ACTUAL_CONTACT_MU, dob, false
                ).setGear(1).setEngineRpm(2500f);
                for (int step = 0; step < 250; step++) {
                    var res = pt.solveStep(s, 1.0f, 0f, Float.NaN, -1f, false);
                    s = rig.step(res.command());
                }
                float axleRpm = 0.5f * (s.wheel(WheelId.RL).rollingSpeedRadPerSec()
                        + s.wheel(WheelId.RR).rollingSpeedRadPerSec()) * pt.totalRatio() * IceRwdPowertrain.RAD_PER_SEC_TO_RPM;
                float rpmSlip = pt.engineRpm() - axleRpm;
                System.out.printf(Locale.ROOT,
                        "[ext-slope20°(blind)] %-14s | v=%.2f m/s rpm=%.0f (engine-axle diff=%+.1f RPM) dob=%+.0fN%n",
                        dob, s.forwardSpeedMps(), pt.engineRpm(), rpmSlip, pt.dobForceN());
                // 后驱 20° 陡坡受后轮附着极限 ~5975 N - 坡道重力 3623 N = 2352 N 限制，2.5s 理论极速约 4.5 m/s
                assertTrue(s.forwardSpeedMps() > 4.0f, "20°盲坡 1 档应稳定爬升至附着极限速度: " + s.forwardSpeedMps());
                assertTrue(Math.abs(rpmSlip) < 60f, "即使不喂坡度重力，发动机-轮轴稳态转速滞后应极小: " + rpmSlip);
            }
        }

        // 4C. 高速强风阻（K_aero = 3.0）+ 中途突加未知 4500 N 向后持续推力（模拟重拖车/敌车顶推）
        for (DobMode dob : new DobMode[]{DobMode.OFF, DobMode.HUBER_SLOW_DOB}) {
            Config cfg = Config.defaultCar();
            try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
                rig.setAeroDragCoeff(3.0f);
                StepSample s = rig.settle(60);
                IceRwdPowertrain pt = new IceRwdPowertrain(
                        cfg, 0.30f, 380f, 0f,
                        ActuatorMode.NO_LOAD_MOTOR_CAP, LoadMode.FILTERED_PAD_SAFE,
                        FrictionObservationMode.ACTUAL_CONTACT_MU, dob, true
                ).setGear(2).setEngineRpm(3500f);
                for (int step = 0; step < 300; step++) {
                    if (step == 150) {
                        rig.setExternalChassisForceWorld(0f, 0f, +4500f); // +Z 向后推力（不告知求解器）
                    }
                    var res = pt.solveStep(s, 1.0f, 0f, Float.NaN, -1f, true);
                    s = rig.step(res.command());
                }
                float axleRpm = 0.5f * (s.wheel(WheelId.RL).rollingSpeedRadPerSec()
                        + s.wheel(WheelId.RR).rollingSpeedRadPerSec()) * pt.totalRatio() * IceRwdPowertrain.RAD_PER_SEC_TO_RPM;
                float rpmSlip = pt.engineRpm() - axleRpm;
                System.out.printf(Locale.ROOT,
                        "[ext-aero+push4500N] %-14s | gear=%d v=%.2f m/s aero=%+.0fN dob=%+.0fN (rpmDiff=%+.1f)%n",
                        dob, pt.gear(), s.forwardSpeedMps(), s.aeroForwardForceN(), pt.dobForceN(), rpmSlip);
                assertTrue(Math.abs(rpmSlip) < 60f, "强风阻 + 未知 4500 N 外力下动力链应严密耦合，rpmDiff=" + rpmSlip);
            }
        }
    }

    /**
     * 试验 5：写实低惯量 ICE 0→100 km/h 满油门 1→5 档连续加速 + 对开冰面开放差速 vs LSD 对照。
     */
    @Test
    void test5_realisticIceLaunchShiftAndSplitMuDiff() {
        System.out.println("\n=== 试验 5：低惯量 ICE（I_e=0.30）连续 1->5 档加速 + 对开冰面 Open Diff vs LSD ===");
        Config cfg = Config.defaultCar();
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            rig.setAeroDragCoeff(0.45f);
            StepSample s = rig.settle(80);
            IceRwdPowertrain pt = IceRwdPowertrain.standard(cfg, ActuatorMode.NO_LOAD_MOTOR_CAP)
                    .setGear(1).setEngineRpm(1000f);
            float t100 = Float.NaN;
            int prevGear = 1;
            for (int step = 0; step < 900; step++) {
                var res = pt.solveStep(s, 1.0f, 0f, Float.NaN, -1f, true);
                s = rig.step(res.command());
                if (pt.gear() != prevGear) {
                    System.out.printf(Locale.ROOT,
                            "  [upshift] t=%.2fs %d->%d gear | v=%.2f m/s (%.1f km/h) rpm=%.0f%n",
                            step * cfg.dt(), prevGear, pt.gear(),
                            s.forwardSpeedMps(), s.forwardSpeedMps() * 3.6f, res.telemetry().engineRpm());
                    prevGear = pt.gear();
                }
                if (Float.isNaN(t100) && s.forwardSpeedMps() >= 27.78f) {
                    t100 = step * cfg.dt();
                }
            }
            System.out.printf(Locale.ROOT,
                    "[ice-pull] 0-100km/h=%.2fs | v@9s=%.2f m/s (%.1f km/h) gear=%d rpm=%.0f%n",
                    t100, s.forwardSpeedMps(), s.forwardSpeedMps() * 3.6f, pt.gear(), pt.engineRpm());
            assertTrue(Float.isFinite(t100) && t100 < 9.0f, "245 N·m / 1080 kg 跑车 0-100 应利落破 9 秒，实测=" + t100);
        }

        float vOpen = runSplitMuCase("OPEN_DIFF(lsd=0)", 0f);
        float vLsd = runSplitMuCase("LSD(lock=320N·m)", 320f);
        assertTrue(vLsd > vOpen + 2.0f,
                "对开冰面 LSD 应明显快于开放差速器: lsd=" + vLsd + " m/s vs open=" + vOpen + " m/s");
    }

    private float runSplitMuCase(String label, float lsdTorque) {
        Config cfg = Config.defaultCar();
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            rig.setIceZone(5f, -80f, 0.08f, true);
            StepSample s = rig.settle(80);
            IceRwdPowertrain pt = new IceRwdPowertrain(
                    cfg, 0.30f, 380f, lsdTorque,
                    ActuatorMode.NO_LOAD_MOTOR_CAP, LoadMode.FILTERED_PAD_SAFE,
                    FrictionObservationMode.ACTUAL_CONTACT_MU, DobMode.OFF, true
            ).setGear(1).setEngineRpm(2000f);
            for (int step = 0; step < 250; step++) {
                var res = pt.solveStep(s, 1.0f, 0f, Float.NaN, -1f, true);
                s = rig.step(res.command());
            }
            System.out.printf(Locale.ROOT,
                    "[split-mu] %-18s | v=%.2f m/s RL_w=%.1f RR_w=%.1f (ice/asphalt diff=%.1f rad/s) yaw=%.1f°%n",
                    label, s.forwardSpeedMps(),
                    s.wheel(WheelId.RL).rollingSpeedRadPerSec(),
                    s.wheel(WheelId.RR).rollingSpeedRadPerSec(),
                    s.wheel(WheelId.RL).rollingSpeedRadPerSec() - s.wheel(WheelId.RR).rollingSpeedRadPerSec(),
                    Math.toDegrees(s.yawRad()));
            return s.forwardSpeedMps();
        }
    }

    /**
     * 试验 6：四轮独立轮边电机 + 2-DOF 控制分配器：
     * 6A. 低附着雪地（μ=0.25）全油门中途左后轮损毁（RL 失效），对比无分配（失控甩尾）vs 2-DOF 分配器（精准保直线）；
     * 6B. 湿滑弯道主动扭矩矢量转向（M_z = +1500 N·m 助转向 vs M_z = 0）。
     */
    @Test
    void test6_fourWheelHubMotors2DofAllocatorAndMidRunFault() {
        System.out.println("\n=== 试验 6：四轮轮边电机中途 RL 损毁（雪地 μ=0.25）+ 主动扭矩矢量过弯 ===");
        FaultMetrics naive = runHubFaultCase("NAIVE_EQUAL_TORQUE", false);
        FaultMetrics allocated = runHubFaultCase("2DOF_ALLOCATOR", true);

        assertTrue(Math.abs(allocated.finalYawDeg) < 2.0f,
                "2-DOF 分配器在雪地 RL 损毁后应自动配平偏航力矩保直线，实测=" + allocated.finalYawDeg + "°");
        assertTrue(Math.abs(allocated.netYawTorqueImbalanceNm) < 20f,
                "2-DOF 分配器左右侧驱动扭矩之和应精确平衡，实测失衡=" + allocated.netYawTorqueImbalanceNm);
        assertTrue(Math.abs(naive.finalYawDeg) > Math.abs(allocated.finalYawDeg) + 3.0f,
                "无分配对照组在雪地 RL 损毁后应明显向左跑偏: naive=" + naive.finalYawDeg + "° vs alloc=" + allocated.finalYawDeg + "°");

        float yawNoTv = runTorqueVectoringCorner("CORNER Mz=0", 0f);
        float yawWithTv = runTorqueVectoringCorner("CORNER Mz=+1500N·m", +1500f);
        assertTrue(yawWithTv > yawNoTv + 5f,
                "主动偏航扭矩矢量应在低附着弯道显著增强入弯偏航: tv=" + yawWithTv + "° vs base=" + yawNoTv + "°");
    }

    private record FaultMetrics(float finalSpeed, float finalYawDeg, float lateralDriftX, float netYawTorqueImbalanceNm) {
    }

    private FaultMetrics runHubFaultCase(String label, boolean useAllocator) {
        // 雪地 μ=0.25：单轮失效产生的不对称驱动力足以突破侧向附着上限，暴露无分配的甩尾失控
        Config cfg = Config.defaultCar().withGroundFriction(0.25f);
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            StepSample s = rig.settle(80);
            HubMotor4WdAllocator alloc = new HubMotor4WdAllocator(cfg, 700f, 90_000f);
            float[] lastTorques = new float[4];

            for (int step = 0; step < 260; step++) {
                if (step == 60) {
                    alloc.setWheelHealthy(WheelId.RL, false);
                }
                StepCommand cmd;
                if (useAllocator) {
                    float yawTrim = -1200f * s.yawRateRadPerSec();
                    var res = alloc.allocate(s, 4500f, yawTrim, 0f, Float.NaN);
                    cmd = res.command();
                    lastTorques = res.wheelTorquesNm();
                } else {
                    float tEach = 4500f * cfg.wheelRadius() / 4f;
                    // 无分配且无抓地限幅：按请求平均发给剩余三轮（RL=0）
                    lastTorques = new float[]{tEach, tEach, alloc.healthy[2] ? tEach : 0f, tEach};
                    cmd = new StepCommand(lastTorques, null, new float[4], new float[4]);
                }
                s = rig.step(cmd);
            }
            float yawDeg = (float) Math.toDegrees(s.yawRad());
            float imbalance = (lastTorques[1] + lastTorques[3]) - (lastTorques[0] + lastTorques[2]);
            System.out.printf(Locale.ROOT,
                    "[hub-fault] %-20s | v=%.2f m/s yaw=%+6.2f° driftX=%+6.2fm | tau=[FL=%.0f FR=%.0f RL=%.0f RR=%.0f] ΔLR=%+.1fN·m%n",
                    label, s.forwardSpeedMps(), yawDeg, s.position().x,
                    lastTorques[0], lastTorques[1], lastTorques[2], lastTorques[3], imbalance);
            return new FaultMetrics(s.forwardSpeedMps(), yawDeg, s.position().x, imbalance);
        }
    }

    private float runTorqueVectoringCorner(String label, float reqYawMomentZ) {
        Config cfg = Config.defaultCar().withGroundFriction(0.30f);
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            StepSample s = rig.settle(80);
            HubMotor4WdAllocator alloc = new HubMotor4WdAllocator(cfg, 700f, 90_000f);
            // 先直行加速到 ~9 m/s（进入半径 10 m 弯道时 v²/R ≈ 8.1 m/s² > μg=2.94 m/s²，处于真实推头极限）
            for (int step = 0; step < 240; step++) {
                s = rig.step(alloc.allocate(s, 3600f, 0f, 0f, Float.NaN).command());
            }
            // 左转 2 s，叠加主动扭矩矢量 M_z 打破推头
            float[] lastTorques = new float[4];
            for (int step = 0; step < 200; step++) {
                var res = alloc.allocate(s, 1200f, reqYawMomentZ, 0f, 10f);
                lastTorques = res.wheelTorquesNm();
                s = rig.step(res.command());
            }
            float yawDeg = (float) Math.toDegrees(s.yawRad());
        System.out.printf(Locale.ROOT,
                "[hub-tv] %-20s | v=%.2f m/s yaw=%+6.2f° yawRate=%+.3frad/s | tau=[FL=%.0f FR=%.0f RL=%.0f RR=%.0f]%n",
                label, s.forwardSpeedMps(), yawDeg, s.yawRateRadPerSec(),
                lastTorques[0], lastTorques[1], lastTorques[2], lastTorques[3]);
        return yawDeg;
        }
    }

    /**
     * 试验 7：跨尺度无关性验证（零魔法数字）—— 微型短轴越野卡丁车（240 kg, 轮径 0.25 m, 剧烈俯仰）
     * 与重型矿卡（4400 kg, 轮径 0.65 m, 慢俯仰）同时跑台阶抬升垫 + 突遇冰面，验证单边限速执行器
     * 与精确俯仰运动学在任意尺寸构型下无需调任何阈值常数均平稳工作。
     */
    @Test
    void test7_scaleInvariance_tinyBuggyAndHeavyTruckOnStepsAndIce() {
        System.out.println("\n=== 试验 7：跨尺度无关性（240 kg 短轴微车 vs 4400 kg 重卡），零魔法数字爬台阶 + 冰面 ===");
        Config base = Config.defaultCar();
        // 1) 微型短轴越野车：总重 240 kg，轴距仅 1.1 m，轮径 0.25 m（过坎俯仰角速度可达普通车的 3 倍）
        Config tinyBuggy = new Config(
                base.dt(), base.gravity(), 0f,
                200f, new Vector3f(0.42f, 0.14f, 0.48f),
                10f, 0.25f, 0.55f, 0.55f, -0.18f,
                -0.12f, 0.18f, -0.06f,
                8500f, 550f,
                base.maxSteerRad(), 800f, base.steerMaxSpeedRadPerSec(),
                1.0f, 1.0f, 0f, Float.NaN, Float.NaN, true
        );
        // 2) 重型矿卡：总重 4400 kg，轴距 4.6 m，轮径 0.65 m
        Config heavyTruck = new Config(
                base.dt(), base.gravity(), 0f,
                4000f, new Vector3f(1.10f, 0.45f, 1.80f),
                100f, 0.65f, 1.35f, 2.30f, -0.52f,
                -0.25f, 0.35f, -0.12f,
                95000f, 7500f,
                base.maxSteerRad(), 12000f, base.steerMaxSpeedRadPerSec(),
                1.0f, 1.0f, 0f, Float.NaN, Float.NaN, true
        );

        // 微车用 0.25x 发动机（~60 N·m），重卡用 4.0x 柴油机（~980 N·m），贴近各自真实推重比
        ScaleMetrics tiny = runScaleCase("TINY_BUGGY(240kg,r=0.25)", tinyBuggy, 0.08f, 0.25f, 120f, 0.28f);
        ScaleMetrics truck = runScaleCase("HEAVY_TRUCK(4400kg,r=0.65)", heavyTruck, 1.20f, 4.00f, 1500f, 0.55f);

        assertTrue(tiny.finalZ < -16f && tiny.padCount > 0 && tiny.peakPitchRateRadPerSec > 3.5f
                        && tiny.maxIceJump < 2.5f && tiny.iceFlips == 0,
                "微型短轴车（俯仰角速度 >3.5 rad/s）应顺利过坎且平冰面零震荡: " + tiny);
        assertTrue(truck.finalZ < -16f && truck.padCount > 0
                        && truck.maxIceJump < 2.5f && truck.iceFlips == 0,
                "重型矿卡应顺利过坎且平冰面零震荡: " + truck);
    }

    private record ScaleMetrics(float finalZ, float finalY, float peakPitchRateRadPerSec,
                                int padCount, float maxIceJump, int iceFlips) {
    }

    private ScaleMetrics runScaleCase(String label, Config cfg, float ie, float torqueScale,
                                      float clutchMax, float stepHeight) {
        try (FourWheelTorqueRig rig = new FourWheelTorqueRig(cfg)) {
            rig.setClimbLiftPadEnabled(true);
            rig.addStaticBox(new Vector3f(0f, stepHeight * 0.5f, -26f),
                    new Vector3f(8f, stepHeight * 0.5f, 20f), 0f, 1.0f, true);
            rig.setIceZone(-15f, -45f, 0.06f, false); // 爬上 z=-6 台阶落稳后，于 z=-15 进入冰面
            StepSample s = rig.settle(100);
            IceRwdPowertrain pt = new IceRwdPowertrain(
                    cfg, ie, clutchMax, clutchMax * 0.8f,
                    ActuatorMode.NO_LOAD_MOTOR_CAP, LoadMode.FILTERED_PAD_SAFE,
                    FrictionObservationMode.ACTUAL_CONTACT_MU, DobMode.OFF, true
            ).setTorqueScale(torqueScale).setGear(1).setEngineRpm(2000f);

            int padCount = 0;
            float peakPitchRate = 0f;
            float maxIceJump = 0f;
            int iceFlips = 0;
            float prevW = 0f;
            float prevDw = 0f;
            for (int step = 0; step < 440; step++) {
                // 固定 1 档爬坎进冰面，隔离换挡瞬态以纯粹度量冰面失抓稳定性
                var res = pt.solveStep(s, 0.75f, 0f, Float.NaN, -1f, false);
                s = rig.step(res.command());
                WheelSample rl = s.wheel(WheelId.RL);
                for (WheelId id : WheelId.values()) {
                    if (s.wheel(id).padActive()) padCount++;
                }
                peakPitchRate = Math.max(peakPitchRate, Math.abs(rl.chassisSpinAlongAxisRadPerSec()));
                float dw = rl.rollingSpeedRadPerSec() - prevW;
                if (s.position().z < -15.5f) {
                    maxIceJump = Math.max(maxIceJump, Math.abs(dw));
                    if (dw * prevDw < -1.0f) iceFlips++;
                }
                prevDw = dw;
                prevW = rl.rollingSpeedRadPerSec();
            }
            System.out.printf(Locale.ROOT,
                    "[scale] %-28s | z=%6.2f y=%4.2f pad=%3d peak|ω_pitch|=%.2frad/s | iceMax|Δω|=%.2f flips=%d%n",
                    label, s.position().z, s.position().y, padCount, peakPitchRate, maxIceJump, iceFlips);
            return new ScaleMetrics(s.position().z, s.position().y, peakPitchRate, padCount, maxIceJump, iceFlips);
        }
    }
}
