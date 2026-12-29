package io.github.sweetzonzi.machine_max.probe;

import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.Config;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.StepCommand;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.StepSample;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.WheelId;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.WheelSample;

import java.util.Arrays;

/**
 * 1D 隐式动力链求解器 + 2-DOF 轮边控制分配器试验原型（仅在 {@code probe/} 下使用）。
 *
 * <p>核心特点：</p>
 * <ul>
 *     <li>将发动机飞轮（真实小惯量 {@code I_e = 0.30 kg·m²}）、离合器限扭约束、变速箱、开放/LSD 差速器、
 *         四轮刚体惯量与虚拟 2-DOF 车身 {@code (v_x, ψ_dot)} + 轮胎摩擦上限联立为一个小规模
 *         6×6 有界凸二次规划（Active-Set 精确求解至 {@code 1e-12}，彻底消除轻轮夹在重发动机与重车身之间的
 *         PGS 慢收敛问题）；</li>
 *     <li>可切换执行器交付模式（纯 {@code applyTorqueImpulse} vs {@code New6Dof} 空载转速封顶马达）、
 *         载荷滤波模式（原始单步 {@code N} vs 防 {@code PAD} 尖峰滤波）、摩擦观测模式（实测 {@code μ} vs 盲猜干地 {@code μ=1}）、
 *         以及外力观测模式（无 DOB / 原始 DOB / Huber 截断慢 DOB），便于在同一物理台架上做严格 A/B 对照；</li>
 *     <li>内置 4 轮独立轮边电机 + 2-DOF 力/偏航力矩控制分配器，可验证扭矩矢量转向与单轮故障自动重分配。</li>
 * </ul>
 */
public final class PowertrainSolver1D {

    private PowertrainSolver1D() {
    }

    public enum ActuatorMode {
        /** 直接向轮毂与车身成对施加 {@code applyTorqueImpulse(±τ·dt)}，无 Bullet 端转速封顶。 */
        DIRECT_IMPULSE,
        /** 用 {@code New6Dof RotationMotor(0)} 作为空载同步转速封顶执行器（{@code TargetVelocity = -ω_cap, MaxMotorForce = |τ|}）。 */
        NO_LOAD_MOTOR_CAP
    }

    public enum LoadMode {
        /** 直接拿上一物理步原始 {@code normalForceN}（在台阶抬升垫 {@code PAD} 下会出现 3~5 倍尖峰）。 */
        RAW_NORMAL,
        /** 结合滞回接地判据 + 平滑载荷 + 过滤 {@code PAD} 抬升脉冲尖峰。 */
        FILTERED_PAD_SAFE
    }

    public enum FrictionObservationMode {
        /** 读取本步实际接触摩擦（等同于生产环境里 {@code CollisionHandler} 写入的真实 {@code CombinedFriction}）。 */
        ACTUAL_CONTACT_MU,
        /** 故意盲猜干地 {@code μ = 1.0}（极端压力测试：用于验证抓地严重高估时两种执行器模式的稳定性差异）。 */
        BLIND_DRY_MU
    }

    public enum DobMode {
        /** 彻底关闭未知外力观测器（验证隐式 1D 耦合本身的零稳态扭矩误差特性）。 */
        OFF,
        /** 原始一阶新息 DOB（{@code α = 0.25}，无单步截断——用于观察崎岖台阶撞击时追噪声的现象）。 */
        RAW_DOB,
        /** Huber 单步截断（±5000 N）+ 慢低通（{@code α = 0.04}，约 0.25 s 时间常数）的抗冲击 DOB。 */
        HUBER_SLOW_DOB
    }

    /** 1D 动力链单步求解诊断输出。 */
    public record IceStepTelemetry(
            float engineRpm,
            float engineTorqueNm,
            int gear,
            float gearRatio,
            float clutchTorqueNm,
            float rlShaftTorqueNm,
            float rrShaftTorqueNm,
            float rlSpeedCapRadPerSec,
            float rrSpeedCapRadPerSec,
            float predictedVxMps,
            float knownExternalForceN,
            float dobForceN,
            float rlEstNormalN,
            float rrEstNormalN,
            int qpIterations
    ) {
    }

    /**
     * 写实小惯量内燃机 + 离合器 + 5 档变速箱 + 后桥差速器（开放 / LSD / 锁止）的 1D 隐式求解器。
     */
    public static final class IceRwdPowertrain {
        public static final float[] GEAR_RATIOS = {0f, 3.50f, 2.20f, 1.50f, 1.10f, 0.85f};
        public static final float FINAL_DRIVE = 3.70f;
        public static final float RAD_PER_SEC_TO_RPM = (float) (60.0 / (2.0 * Math.PI));
        public static final float IDLE_RAD_PER_SEC = 900f / RAD_PER_SEC_TO_RPM;
        public static final float REDLINE_RAD_PER_SEC = 7000f / RAD_PER_SEC_TO_RPM;

        public final Config carConfig;
        public final float engineInertia;
        public final float maxClutchTorque;
        public final float lsdLockTorque;
        public final ActuatorMode actuatorMode;
        public final LoadMode loadMode;
        public final FrictionObservationMode frictionMode;
        public final DobMode dobMode;
        public final boolean feedKnownForces;
        private float torqueScale = 1.0f;

        private float engineOmega = IDLE_RAD_PER_SEC;
        private int gear = 1;
        private float dobForceN = 0f;
        private float lastPredictedVx = Float.NaN;
        private float lastEngineFreeOmega = Float.NaN;
        private float lastEngineSolvedOmega = Float.NaN;
        private float lastClutchTorqueNm = 0f;
        private float lastTotalRatio = 0f;
        private final float[] emaNormalN = new float[4];
        private boolean emaInitialized;

        public IceRwdPowertrain(
                Config carConfig,
                float engineInertia,
                float maxClutchTorque,
                float lsdLockTorque,
                ActuatorMode actuatorMode,
                LoadMode loadMode,
                FrictionObservationMode frictionMode,
                DobMode dobMode,
                boolean feedKnownForces
        ) {
            this.carConfig = carConfig;
            this.engineInertia = engineInertia;
            this.maxClutchTorque = maxClutchTorque;
            this.lsdLockTorque = lsdLockTorque;
            this.actuatorMode = actuatorMode;
            this.loadMode = loadMode;
            this.frictionMode = frictionMode;
            this.dobMode = dobMode;
            this.feedKnownForces = feedKnownForces;
            float staticPerWheel = carConfig.totalMass() * carConfig.gravity() * 0.25f;
            Arrays.fill(emaNormalN, staticPerWheel);
        }

        public static IceRwdPowertrain standard(Config cfg, ActuatorMode actuatorMode) {
            return new IceRwdPowertrain(
                    cfg, 0.30f, 380f, 0f,
                    actuatorMode, LoadMode.FILTERED_PAD_SAFE,
                    FrictionObservationMode.ACTUAL_CONTACT_MU, DobMode.OFF, true
            );
        }

        public IceRwdPowertrain setGear(int gear) {
            this.gear = Math.clamp(gear, 0, GEAR_RATIOS.length - 1);
            return this;
        }

        public IceRwdPowertrain setEngineRpm(float rpm) {
            this.engineOmega = Math.max(0f, rpm / RAD_PER_SEC_TO_RPM);
            return this;
        }

        /** 由外部结算器提交本步飞轮状态。消耗预测快照，防止下次 solveStep 再按轴速修正。 */
        void commitMeasuredOmega(double omega) {
            if (!Double.isFinite(omega) || omega < 0 || !Float.isFinite(lastEngineSolvedOmega))
                throw new IllegalStateException("invalid or duplicate post-step settlement");
            engineOmega = (float) omega;
            lastEngineSolvedOmega = Float.NaN;
        }

        public IceRwdPowertrain setTorqueScale(float scale) {
            this.torqueScale = Math.max(0.05f, scale);
            return this;
        }

        public float engineRpm() {
            return engineOmega * RAD_PER_SEC_TO_RPM;
        }

        /** 供联合求解对照在共同预热后复制一次初态，避免以 rpm 往返转换。 */
        float engineRadPerSec() {
            return engineOmega;
        }

        public int gear() {
            return gear;
        }

        public float totalRatio() {
            return gear > 0 ? GEAR_RATIOS[gear] * FINAL_DRIVE : 0f;
        }

        public float dobForceN() {
            return dobForceN;
        }

        /** 简化拟真自然吸气发动机外特性（峰扭 240 N·m @ 4500 RPM，含怠速稳速器、发动机制动与断油红线）。 */
        public static float computeEngineTorque(float omegaRadPerSec, float throttle) {
            float rpm = omegaRadPerSec * RAD_PER_SEC_TO_RPM;
            float t = Math.clamp(throttle, 0f, 1f);
            // 发动机制动/内耗阻矩（松油门时真实产生反拖减速）
            float frictionDrag = -(10f + 0.045f * Math.max(0f, omegaRadPerSec));
            if (omegaRadPerSec < 1f) frictionDrag = -10f * omegaRadPerSec;

            // 外特性满负荷扭矩曲线（低扭 145 -> 4500 RPM 峰扭 245 -> 6800 RPM 195）
            float peakCurve;
            if (rpm <= 4500f) {
                float u = Math.clamp((rpm - 800f) / 3700f, 0f, 1f);
                peakCurve = 145f + 100f * (2f * u - u * u);
            } else {
                float u = Math.clamp((rpm - 4500f) / 2500f, 0f, 1f);
                peakCurve = 245f - 55f * u * u;
            }

            // 断油红线软限幅（6900 -> 7150 RPM 线性降到 0）
            float revCut = rpm <= 6900f ? 1f : Math.clamp((7150f - rpm) / 250f, 0f, 1f);
            float combustion = t * peakCurve * revCut;

            // 怠速稳速器：转速低于 900 RPM 时自动补油防熄火
            float idleAssist = 0f;
            if (omegaRadPerSec < IDLE_RAD_PER_SEC && rpm > 100f) {
                idleAssist = Math.clamp((IDLE_RAD_PER_SEC - omegaRadPerSec) * 2.2f, 0f, 95f);
            }
            return combustion + idleAssist + frictionDrag;
        }

        /** 根据上一物理步实测样本求解本步 1D 隐式动力链，生成 {@link StepCommand} 与诊断遥测。 */
        public Result solveStep(StepSample prevSample, float throttle, float brake,
                                float signedTurnRadius, float clutchEngage, boolean autoShift) {
            float dt = carConfig.dt();
            float totalMass = carConfig.totalMass();

            // 0. 单边封顶马达步后飞轮能量对账（自动消费上一步 Bullet 实测轴速）
            reconcileAfterStep(prevSample);

            // 1. 可选自动换挡（按车速/发动机转速滞回换挡）
            if (autoShift && gear > 0) {
                float rpm = engineRpm();
                if (rpm > 6300f && gear < GEAR_RATIOS.length - 1) {
                    gear++;
                } else if (rpm < 2400f && gear > 1) {
                    gear--;
                }
            }

            // 2. 更新未知外力观测器（DOB）：比较上一步虚拟车身预测速度与 Bullet 实测速度
            if (Float.isFinite(lastPredictedVx) && dobMode != DobMode.OFF) {
                float residualForce = totalMass * (prevSample.forwardSpeedMps() - lastPredictedVx) / dt;
                if (dobMode == DobMode.RAW_DOB) {
                    float alpha = 0.25f;
                    dobForceN = (1f - alpha) * dobForceN + alpha * residualForce;
                } else if (dobMode == DobMode.HUBER_SLOW_DOB) {
                    float clampedResidual = Math.clamp(residualForce, -5000f, 5000f);
                    float alpha = 0.04f;
                    dobForceN = (1f - alpha) * dobForceN + alpha * clampedResidual;
                    dobForceN = Math.clamp(dobForceN, -12000f, 12000f);
                }
            } else if (dobMode == DobMode.OFF) {
                dobForceN = 0f;
            }

            // 3. 整理四轮载荷估计 N_est 与有效摩擦 mu_est，以及已知平滑外力
            float[] estNormal = new float[4];
            float[] estMu = new float[4];
            float[] wheelOmega = new float[4];
            float[] wheelInertia = new float[4];
            float sumNormalForwardN = 0f;
            float staticWheelLoad = totalMass * carConfig.gravity() * 0.25f;

            for (WheelId id : WheelId.values()) {
                int i = id.ordinal();
                WheelSample ws = prevSample.wheel(id);
                wheelOmega[i] = ws.rollingSpeedRadPerSec();
                wheelInertia[i] = ws.freeWheelInertia();
                sumNormalForwardN += ws.normalForwardForceN();

                float rawN = ws.normalForceN();
                if (!emaInitialized && rawN > 10f) {
                    emaNormalN[i] = rawN;
                }
                if (loadMode == LoadMode.RAW_NORMAL) {
                    estNormal[i] = Math.max(0f, rawN);
                } else {
                    if (!ws.groundSupported() && rawN <= 1f) {
                        estNormal[i] = 0f;
                    } else if (ws.padActive()) {
                        // 抬升垫触发时禁止将 3~5 倍竖直弹射冲量当成轮胎抓地增益
                        estNormal[i] = Math.min(Math.max(rawN, emaNormalN[i] * 0.6f), emaNormalN[i] * 1.15f);
                    } else if (rawN > 1f) {
                        float clamped = Math.min(rawN, staticWheelLoad * 2.2f);
                        emaNormalN[i] = 0.70f * emaNormalN[i] + 0.30f * clamped;
                        estNormal[i] = Math.min(rawN, Math.max(emaNormalN[i] * 1.35f, staticWheelLoad * 1.5f));
                    } else {
                        // 几何仍支撑但本步冲量因清零偶发为 0：沿用平滑载荷避免误判悬空
                        estNormal[i] = emaNormalN[i] * 0.8f;
                    }
                }

                if (frictionMode == FrictionObservationMode.BLIND_DRY_MU) {
                    estMu[i] = 1.0f;
                } else {
                    estMu[i] = Math.max(0.005f, ws.effectiveFriction());
                }
            }
            emaInitialized = true;

            // 已知外力：气动阻力 + 倾斜重力 + 单轮法向水平分力（爬斜坡/台阶时即时可见）
            float knownExtForceN = feedKnownForces
                    ? (prevSample.aeroForwardForceN() + prevSample.gravityForwardForceN() + sumNormalForwardN)
                    : 0f;

            // 4. 自动起步半联动离合器（如果调用方给 clutchEngage < 0 则自动控制）
            float effClutch = clutchEngage;
            float G = totalRatio();
            if (effClutch < 0f) {
                if (gear == 0 || brake > 0.1f) {
                    effClutch = 0f;
                } else {
                    float axleAvg = 0.5f * (wheelOmega[2] + wheelOmega[3]);
                    float targetEngage = Math.clamp((axleAvg * G) / (IDLE_RAD_PER_SEC * 1.15f), 0f, 1f);
                    if (throttle > 0.05f) {
                        // 给油门时随转速抬升迅速咬合（1200->2200 RPM 线性咬死）
                        float launchSlip = Math.clamp((engineRpm() - 950f) / 1100f, 0.25f, 1f);
                        effClutch = Math.max(targetEngage, launchSlip);
                    } else {
                        effClutch = axleAvg * G > IDLE_RAD_PER_SEC * 0.85f ? 1f : 0f;
                    }
                }
            }

            // 5. 构造 7-DOF 自由速度向量：[wE, wW0, wW1, wW2, wW3, vX, psiDot]
            float engineTorque = computeEngineTorque(engineOmega, throttle) * torqueScale;
            double[] invM = new double[7];
            invM[0] = 1.0 / engineInertia;
            for (int i = 0; i < 4; i++) invM[1 + i] = 1.0 / wheelInertia[i];
            invM[5] = 1.0 / totalMass;
            // 车体 + 四轮总偏航惯量近似（Box 1/12 m (4a²+4c²) + 4*m_w*(x²+z²)）
            double a = carConfig.chassisHalfExtents().x;
            double c = carConfig.chassisHalfExtents().z;
            double izChassis = carConfig.chassisMass() * (a * a + c * c) / 3.0;
            double rSq = carConfig.halfTrack() * carConfig.halfTrack() + carConfig.halfWheelbase() * carConfig.halfWheelbase();
            double izTotal = izChassis + 4.0 * carConfig.wheelMass() * rSq;
            invM[6] = 1.0 / izTotal;

            double[] vFree = new double[7];
            vFree[0] = engineOmega + (engineTorque / engineInertia) * dt;
            for (int i = 0; i < 4; i++) vFree[1 + i] = wheelOmega[i];
            vFree[5] = prevSample.forwardSpeedMps() + ((knownExtForceN + dobForceN) / totalMass) * dt;
            vFree[6] = prevSample.yawRateRadPerSec();

            // 6. 构造 6 条约束的稀疏雅可比、精确运动学偏置 rhs 与盒式冲量限幅：
            //    0: clutch+gear+openDiff (wE - 0.5*G*wW2_rel - 0.5*G*wW3_rel = 0) —— 发动机装在车架上，看相对转速
            //    1: LSD (wW2_rel - wW3_rel = 0)
            //    2..5: tire 0..3 (r*(wWi_rel + wChassisAxis_i) - vX - x_i*psiDot = 0) —— 路面固定于世界，看绝对转速！
            int nc = 6;
            double[][] J = new double[nc][7];
            double[] bias = new double[nc];
            double[] lo = new double[nc];
            double[] hi = new double[nc];

            if (G > 0f && effClutch > 1e-4f) {
                J[0][0] = 1.0;
                J[0][3] = -0.5 * G; // RL
                J[0][4] = -0.5 * G; // RR
                double jClutchLim = maxClutchTorque * effClutch * dt;
                lo[0] = -jClutchLim;
                hi[0] = +jClutchLim;
            }
            if (lsdLockTorque > 0f) {
                J[1][3] = +1.0;
                J[1][4] = -1.0;
                double jLsdLim = lsdLockTorque * dt;
                lo[1] = -jLsdLim;
                hi[1] = +jLsdLim;
            }
            double radius = carConfig.wheelRadius();
            for (WheelId id : WheelId.values()) {
                int i = id.ordinal();
                int row = 2 + i;
                WheelSample ws = prevSample.wheel(id);
                double xPos = id.xSign * carConfig.halfTrack();
                J[row][1 + i] = radius;
                J[row][5] = -1.0;
                J[row][6] = -xPos;
                // 车身绕轮轴俯仰角速度贡献到接触点绝对滚动速度，消除爬坎仰头时的虚假滑移判定
                bias[row] = radius * ws.chassisSpinAlongAxisRadPerSec();
                // 扣除侧向已用摩擦后得到近似剩余纵向附着上限（摩擦圆近似）
                double maxTotalF = estMu[i] * estNormal[i];
                double latF = Math.abs(ws.lateralForceN());
                double remLongF = maxTotalF > latF
                        ? Math.sqrt(Math.max(0.0, maxTotalF * maxTotalF - 0.7 * latF * latF))
                        : 0.25 * maxTotalF;
                double jTireLim = remLongF * dt;
                lo[row] = -jTireLim;
                hi[row] = +jTireLim;
            }

            // 7. 精确求解 6×6 有界凸二次规划（Active-Set）
            QpSolution qp = solveBoxQp(J, bias, invM, vFree, lo, hi);
            double[] vSolved = new double[7];
            System.arraycopy(vFree, 0, vSolved, 0, 7);
            for (int cIdx = 0; cIdx < nc; cIdx++) {
                double jc = qp.j[cIdx];
                if (jc == 0.0) continue;
                for (int vIdx = 0; vIdx < 7; vIdx++) {
                    if (J[cIdx][vIdx] != 0.0) {
                        vSolved[vIdx] += invM[vIdx] * J[cIdx][vIdx] * jc;
                    }
                }
            }

            // 8. 提取发动机更新后转速、后轮精确轴扭矩与空载同步封顶转速
            float solvedEngineOmega = (float) Math.max(0.0, vSolved[0]);
            float clutchTorqueNm = (float) (-qp.j[0] / dt); // 正值表示发动机向前驱动传动轴
            float rlTorqueNm = (float) ((-0.5 * G * qp.j[0] + qp.j[1]) / dt);
            float rrTorqueNm = (float) ((-0.5 * G * qp.j[0] - qp.j[1]) / dt);

            float[] driveTorques = new float[]{0f, 0f, rlTorqueNm, rrTorqueNm};
            float[] speedCaps = null;
            float rlCap = Float.NaN;
            float rrCap = Float.NaN;

            if (actuatorMode == ActuatorMode.NO_LOAD_MOTOR_CAP && G > 0f && effClutch > 1e-4f) {
                // 传动轴空载同步转速 = 发动机自由加速后转速 / 总传动比
                float wDNoLoad = (float) (vFree[0] / G);
                float rlSolved = (float) vSolved[3];
                float rrSolved = (float) vSolved[4];
                // 开放差速器运动学关系：wRL + wRR = 2 * wD；锁止差速器时趋向 wDNoLoad
                float lockBlend = lsdLockTorque > 1000f ? 1f : Math.clamp(lsdLockTorque / 1000f, 0f, 1f);
                float rlSync = (1f - lockBlend) * (2f * wDNoLoad - rrSolved) + lockBlend * wDNoLoad;
                float rrSync = (1f - lockBlend) * (2f * wDNoLoad - rlSolved) + lockBlend * wDNoLoad;

                rlCap = signedNoLoadCap(rlTorqueNm, wheelOmega[2], rlSolved, rlSync);
                rrCap = signedNoLoadCap(rrTorqueNm, wheelOmega[3], rrSolved, rrSync);
                speedCaps = new float[]{Float.NaN, Float.NaN, rlCap, rrCap};
            }

            float brakeEach = Math.clamp(brake, 0f, 1f) * 1400f;
            float[] brakeTorques = new float[]{brakeEach, brakeEach, brakeEach, brakeEach};
            float[] steerTargets = StepCommand.ackermannTargets(signedTurnRadius, carConfig);

            // 更新内部状态供下一步使用（记录 free/solved 边界，供单边马达步后能量对账）
            this.engineOmega = solvedEngineOmega;
            this.lastPredictedVx = (float) vSolved[5];
            this.lastEngineFreeOmega = (float) Math.max(0.0, vFree[0]);
            this.lastEngineSolvedOmega = solvedEngineOmega;
            this.lastClutchTorqueNm = clutchTorqueNm;
            this.lastTotalRatio = G;

            StepCommand command = new StepCommand(driveTorques, speedCaps, brakeTorques, steerTargets);
            IceStepTelemetry telemetry = new IceStepTelemetry(
                    solvedEngineOmega * RAD_PER_SEC_TO_RPM,
                    engineTorque,
                    gear,
                    G,
                    clutchTorqueNm,
                    rlTorqueNm,
                    rrTorqueNm,
                    rlCap,
                    rrCap,
                    (float) vSolved[5],
                    knownExtForceN,
                    dobForceN,
                    estNormal[2],
                    estNormal[3],
                    qp.iterations
            );
            return new Result(command, telemetry);
        }

        /**
         * 计算精确的空载同步转速封顶（零魔法数字）：
         * 配合单边执行器 {@code [0, +τ] = +τ/2 + [-τ/2, +τ/2]}，正向驱动时目标封顶直接取发动机/差速器
         * 真实空载同步转速 {@code max(wSolved, wSync)}，反向拖拽时取 {@code min(wSolved, wSync)}。
         * 即使车身在任意尺寸载具上剧烈俯仰导致 {@code ω_rel} 瞬间越过封顶，合力矩也只会平滑卸载至 0，
         * 绝不会误翻号成反向刹车。
         */
        private static float signedNoLoadCap(float shaftTorqueNm, float wPre, float wSolved, float wSync) {
            if (Math.abs(shaftTorqueNm) < 1e-3f) return Float.NaN;
            if (shaftTorqueNm > 0f) {
                return Math.max(wSolved, wSync);
            } else {
                return Math.min(wSolved, wSync);
            }
        }

        /**
         * 步后飞轮能量对账（零魔法数字）：
         * 当单边封顶马达因突遇冰面、腾空或车身仰头而自动卸荷（实际取走的扭矩小于 1D 预测扭矩）时，
         * 实测折算轴速 {@code G·ω_axle} 会高于 {@code ω_e_solved}（驱动时）或低于它（反拖时）；
         * 将发动机转速对账回 {@code [ω_e_solved, ω_e_free]} 区间，杜绝飞轮凭空掉转失能，
         * 同时在顶墙/陡坡等实际负荷不小于预测的工况下严格保持 {@code ω_e_solved} 不变。
         */
        public void reconcileAfterStep(StepSample postSample) {
            if (actuatorMode != ActuatorMode.NO_LOAD_MOTOR_CAP) return;
            if (!(lastTotalRatio > 0f) || !Float.isFinite(lastEngineFreeOmega) || !Float.isFinite(lastEngineSolvedOmega)) {
                return;
            }
            float axlePost = 0.5f * (postSample.wheel(WheelId.RL).rollingSpeedRadPerSec()
                    + postSample.wheel(WheelId.RR).rollingSpeedRadPerSec());
            float reflectedRpmRad = Math.max(0f, axlePost * lastTotalRatio);
            if (lastClutchTorqueNm > 1e-3f && lastEngineFreeOmega > lastEngineSolvedOmega) {
                this.engineOmega = Math.clamp(reflectedRpmRad, lastEngineSolvedOmega, lastEngineFreeOmega);
            } else if (lastClutchTorqueNm < -1e-3f && lastEngineFreeOmega < lastEngineSolvedOmega) {
                this.engineOmega = Math.clamp(reflectedRpmRad, lastEngineFreeOmega, lastEngineSolvedOmega);
            }
        }

        public record Result(StepCommand command, IceStepTelemetry telemetry) {
        }
    }

    /**
     * 四轮独立轮边电机 + 2-DOF 控制分配器（纵向总推力 {@code F_x} + 偏航力矩 {@code M_z}）。
     *
     * <p>支持单轮故障屏蔽、按各轮实时抓地力与电机外特性（恒扭/恒功）加权分配，
     * 单轮失效时自动重分配剩余三轮扭矩维持目标偏航与牵引力。</p>
     */
    public static final class HubMotor4WdAllocator {
        public final Config carConfig;
        public final float maxTorqueNm;
        public final float maxPowerW;
        public final boolean[] healthy = {true, true, true, true};
        public float gridPowerScale = 1.0f;

        public HubMotor4WdAllocator(Config carConfig, float maxTorqueNm, float maxPowerW) {
            this.carConfig = carConfig;
            this.maxTorqueNm = maxTorqueNm;
            this.maxPowerW = maxPowerW;
        }

        public HubMotor4WdAllocator setWheelHealthy(WheelId id, boolean ok) {
            healthy[id.ordinal()] = ok;
            return this;
        }

        public AllocationResult allocate(StepSample prevSample, float reqForceX, float reqYawMomentZ,
                                         float brakeEachNm, float signedTurnRadius) {
            float r = carConfig.wheelRadius();
            float halfTrack = carConfig.halfTrack();
            double[] x = new double[4];
            double[] fMin = new double[4];
            double[] fMax = new double[4];
            double[] fCap = new double[4];

            for (WheelId id : WheelId.values()) {
                int i = id.ordinal();
                WheelSample ws = prevSample.wheel(id);
                x[i] = id.xSign * halfTrack;
                if (!healthy[i]) {
                    fMin[i] = 0.0;
                    fMax[i] = 0.0;
                    fCap[i] = 1.0;
                    continue;
                }
                // 轮边电机恒扭-恒功包络，电网状态通过 gridPowerScale 实时缩放功率上限
                double absW = Math.max(1.0, Math.abs(ws.rollingSpeedRadPerSec()));
                double tauAvail = Math.min(maxTorqueNm, (maxPowerW * gridPowerScale) / absW);
                double motorForceMax = tauAvail / r;
                // 轮胎剩余抓地上限（无接地时回落到极小值，防止空转轮抢占分配额度）
                double gripForceMax = ws.groundSupported() || ws.normalForceN() > 10f
                        ? Math.max(50.0, ws.effectiveFriction() * ws.normalForceN())
                        : 50.0;
                double limit = Math.min(motorForceMax, gripForceMax);
                fMin[i] = -limit;
                fMax[i] = +limit;
                fCap[i] = Math.max(100.0, limit);
            }

            // 求解加权最小二乘有界分配：
            // min wF*(sum f_i - reqF)^2 + wM*(sum x_i*f_i - reqM)^2 + sum (wReg / fCap_i^2) * f_i^2
            // 偏航稳定权重显著高于纯纵向推力，确保单轮故障时优先保直线/保转向稳定
            double wF = 1.0;
            double wM = 60.0 / (halfTrack * halfTrack);
            double wReg = 1e-2;

            double[] f = new double[4];
            for (int iter = 0; iter < 40; iter++) {
                double sumF = f[0] + f[1] + f[2] + f[3];
                double sumM = x[0] * f[0] + x[1] * f[1] + x[2] * f[2] + x[3] * f[3];
                for (int i = 0; i < 4; i++) {
                    if (fMin[i] >= fMax[i]) {
                        f[i] = 0.0;
                        continue;
                    }
                    double oldFi = f[i];
                    double remF = (sumF - oldFi) - reqForceX;
                    double remM = (sumM - x[i] * oldFi) - reqYawMomentZ;
                    double reg = wReg / (fCap[i] * fCap[i]);
                    double aii = wF + wM * x[i] * x[i] + reg;
                    double rhs = -(wF * remF + wM * x[i] * remM);
                    double newFi = Math.clamp(rhs / aii, fMin[i], fMax[i]);
                    double df = newFi - oldFi;
                    f[i] = newFi;
                    sumF += df;
                    sumM += x[i] * df;
                }
            }

            float[] driveTorques = new float[4];
            float[] brakeTorques = new float[]{brakeEachNm, brakeEachNm, brakeEachNm, brakeEachNm};
            for (int i = 0; i < 4; i++) {
                driveTorques[i] = (float) (f[i] * r);
            }
            float achievedF = (float) (f[0] + f[1] + f[2] + f[3]);
            float achievedM = (float) (x[0] * f[0] + x[1] * f[1] + x[2] * f[2] + x[3] * f[3]);
            StepCommand cmd = new StepCommand(driveTorques, null, brakeTorques,
                    StepCommand.ackermannTargets(signedTurnRadius, carConfig));
            return new AllocationResult(cmd, driveTorques, achievedF, achievedM);
        }

        public record AllocationResult(StepCommand command, float[] wheelTorquesNm,
                                       float achievedForceX, float achievedYawMomentZ) {
        }
    }

    // ==================== 精确 6×6 有界凸二次规划（Active-Set） ====================

    private record QpSolution(double[] j, int iterations) {
    }

    /**
     * 求解 {@code min 0.5 j^T A j + b^T j  s.t. lo <= j <= hi}，其中 {@code A = J M^-1 J^T + 1e-10 I}，
     * {@code b = J vFree}。采用带精确步长截断的 Primal-Dual Active-Set，单调下降、绝不循环，
     * 在 6 维动力链系统上通常 1~3 次消元即可达到 {@code 1e-12} 精度。
     */
    private static QpSolution solveBoxQp(double[][] J, double[] bias, double[] invM, double[] vFree, double[] lo, double[] hi) {
        int n = J.length;
        int nv = invM.length;
        double[][] A = new double[n][n];
        double[] b = new double[n];
        for (int i = 0; i < n; i++) {
            double bi = bias[i];
            for (int v = 0; v < nv; v++) {
                bi += J[i][v] * vFree[v];
            }
            b[i] = bi;
            for (int k = i; k < n; k++) {
                double sum = 0.0;
                for (int v = 0; v < nv; v++) {
                    sum += J[i][v] * invM[v] * J[k][v];
                }
                A[i][k] = sum;
                A[k][i] = sum;
            }
            A[i][i] += 1e-10; // 保证冗余闭合拓扑下也严格正定
        }

        // state: 0 = FREE, -1 = LOWER, +1 = UPPER
        int[] state = new int[n];
        double[] j = new double[n];
        for (int i = 0; i < n; i++) {
            if (hi[i] - lo[i] <= 1e-12) {
                state[i] = -1;
                j[i] = lo[i];
            } else {
                state[i] = 0;
                j[i] = Math.clamp(0.0, lo[i], hi[i]);
            }
        }

        int iter = 0;
        for (; iter < 24; iter++) {
            int[] freeIdx = new int[n];
            int nf = 0;
            for (int i = 0; i < n; i++) {
                if (state[i] == 0) freeIdx[nf++] = i;
            }

            double[] jTrial = Arrays.copyOf(j, n);
            if (nf > 0) {
                double[][] mat = new double[nf][nf];
                double[] rhs = new double[nf];
                for (int r = 0; r < nf; r++) {
                    int ri = freeIdx[r];
                    double rVal = -b[ri];
                    for (int k = 0; k < n; k++) {
                        if (state[k] != 0) {
                            rVal -= A[ri][k] * j[k];
                        }
                    }
                    rhs[r] = rVal;
                    for (int c = 0; c < nf; c++) {
                        mat[r][c] = A[ri][freeIdx[c]];
                    }
                }
                double[] sol = solveLinearSystem(mat, rhs);
                for (int r = 0; r < nf; r++) {
                    jTrial[freeIdx[r]] = sol[r];
                }
            }

            // 检查是否沿 j -> jTrial 越界：若越界，步进到第一个碰撞边界并锁死该约束
            double alpha = 1.0;
            int blocking = -1;
            int blockSign = 0;
            for (int r = 0; r < nf; r++) {
                int idx = freeIdx[r];
                double d = jTrial[idx] - j[idx];
                if (jTrial[idx] < lo[idx] - 1e-11 && d < 0.0) {
                    double step = (lo[idx] - j[idx]) / d;
                    if (step < alpha) {
                        alpha = step;
                        blocking = idx;
                        blockSign = -1;
                    }
                } else if (jTrial[idx] > hi[idx] + 1e-11 && d > 0.0) {
                    double step = (hi[idx] - j[idx]) / d;
                    if (step < alpha) {
                        alpha = step;
                        blocking = idx;
                        blockSign = +1;
                    }
                }
            }

            for (int r = 0; r < nf; r++) {
                int idx = freeIdx[r];
                j[idx] += alpha * (jTrial[idx] - j[idx]);
            }
            if (blocking >= 0) {
                state[blocking] = blockSign;
                j[blocking] = blockSign < 0 ? lo[blocking] : hi[blocking];
                continue;
            }

            // 全部 FREE 约束已满足且可行：检查对偶最优性（被锁约束是否需要释放）
            int releaseIdx = -1;
            double worstDual = 1e-9;
            for (int i = 0; i < n; i++) {
                if (state[i] == 0 || hi[i] - lo[i] <= 1e-12) continue;
                double grad = b[i];
                for (int k = 0; k < n; k++) grad += A[i][k] * j[k];
                if (state[i] < 0 && grad < -worstDual) {
                    worstDual = -grad;
                    releaseIdx = i;
                } else if (state[i] > 0 && grad > worstDual) {
                    worstDual = grad;
                    releaseIdx = i;
                }
            }
            if (releaseIdx < 0) {
                return new QpSolution(j, iter + 1);
            }
            state[releaseIdx] = 0;
        }
        return new QpSolution(j, iter);
    }

    private static double[] solveLinearSystem(double[][] a, double[] b) {
        int n = b.length;
        for (int i = 0; i < n; i++) {
            int pivot = i;
            double maxAbs = Math.abs(a[i][i]);
            for (int r = i + 1; r < n; r++) {
                double v = Math.abs(a[r][i]);
                if (v > maxAbs) {
                    maxAbs = v;
                    pivot = r;
                }
            }
            if (pivot != i) {
                double[] tmpRow = a[i];
                a[i] = a[pivot];
                a[pivot] = tmpRow;
                double tmpB = b[i];
                b[i] = b[pivot];
                b[pivot] = tmpB;
            }
            double diag = a[i][i];
            if (Math.abs(diag) < 1e-15) continue;
            for (int r = i + 1; r < n; r++) {
                double factor = a[r][i] / diag;
                if (factor == 0.0) continue;
                for (int c = i + 1; c < n; c++) {
                    a[r][c] -= factor * a[i][c];
                }
                b[r] -= factor * b[i];
            }
        }
        double[] x = new double[n];
        for (int i = n - 1; i >= 0; i--) {
            double sum = b[i];
            for (int c = i + 1; c < n; c++) {
                sum -= a[i][c] * x[c];
            }
            x[i] = Math.abs(a[i][i]) < 1e-15 ? 0.0 : sum / a[i][i];
        }
        return x;
    }
}
