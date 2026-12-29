package io.github.sweetzonzi.machine_max.probe;

import com.jme3.bullet.CollisionConfiguration;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.SolverMode;
import com.jme3.bullet.StepFlag;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.SphereCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.joints.motors.RotationMotor;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.jme3.bullet.util.NativeLibrary;
import io.github.sweetzonzi.machine_max.common.control.RotationalMotorControl;
import jme3utilities.math.MyQuaternion;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 纯 Bullet 四轮刚体车实验台架（不启动 Minecraft / GameTestServer）。
 *
 * <p>坐标系与 Machine-Max 保持一致：局部 {@code +X} 朝右、{@code +Y} 朝上、{@code +Z} 朝后（{@code -Z} 为前进）。
 * 四个球形车轮通过 {@link New6Dof} 悬挂关节挂在车身刚体上：</p>
 * <ul>
 *     <li>Y 平动轴为弹簧-阻尼减震器（带静平衡偏置与上下行程限位）；</li>
 *     <li>前轮 YR 旋转轴为转向伺服（{@code RotationMotor(1)}），后轮 YR 轴锁死；</li>
 *     <li>滚动轴 XR（{@code RotationMotor(0)}）仅作机械刹车——无刹车时完全关闭电机，
 *         有刹车时开启零速限扭电机（{@code TargetVelocity = 0, MaxMotorForce = brakeTorque}）；</li>
 *     <li>驱动力矩不走关节速度电机，由调用方直接成对反向施加到轮毂刚体与车身刚体
 *         （{@code +τ·a} 与 {@code -τ·a}，天然满足牛顿第三定律与俯仰反力矩）。</li>
 * </ul>
 *
 * <p>每次 {@link #step(StepCommand)} 步进后从 Bullet {@link PersistentManifolds} 与
 * {@link ManifoldPoints} 读取每轮真实法向载荷、纵横向地面冲量与绕轮轴的地面反扭矩，
 * 供后续验证 1D 隐式动力图与控制分配算法。</p>
 */
public final class FourWheelTorqueRig implements AutoCloseable {

    public enum WheelId {
        FL(true, -1f, -1f),
        FR(true, +1f, -1f),
        RL(false, -1f, +1f),
        RR(false, +1f, +1f);

        public final boolean steerable;
        public final float xSign;
        public final float zSign;

        WheelId(boolean steerable, float xSign, float zSign) {
            this.steerable = steerable;
            this.xSign = xSign;
            this.zSign = zSign;
        }
    }

    /** 台架车辆与环境参数。默认取紧凑型后驱车量级（总重 1080 kg，轴距 2.6 m，轮距 1.6 m）。 */
    public record Config(
            float dt,
            float gravity,
            float slopeDegrees,
            float chassisMass,
            Vector3f chassisHalfExtents,
            float wheelMass,
            float wheelRadius,
            float halfTrack,
            float halfWheelbase,
            float mountOffsetY,
            float suspensionLower,
            float suspensionUpper,
            float suspensionEquilibrium,
            float suspensionStiffness,
            float suspensionDamping,
            float maxSteerRad,
            float steerMaxTorque,
            float steerMaxSpeedRadPerSec,
            float tireFriction,
            float groundFriction,
            float rollingResistanceCrr,
            float wallDistanceZ,
            float leftIceFriction,
            boolean useTorqueImpulse
    ) {
        public static Config defaultCar() {
            return new Config(
                    1f / 100f,
                    9.81f,
                    0f,
                    1000f,
                    new Vector3f(0.60f, 0.25f, 1.80f),
                    20f,
                    0.35f,
                    0.85f,
                    1.30f,
                    -0.20f,
                    -0.15f,
                    0.25f,
                    -0.10f,
                    24500f,
                    1730f,
                    (float) Math.toRadians(38.0),
                    3000f,
                    (float) Math.toRadians(180.0),
                    1.0f,
                    1.0f,
                    0.0f,
                    Float.NaN,
                    Float.NaN,
                    true
            );
        }

        public Config withSlope(float degrees) {
            return new Config(dt, gravity, degrees, chassisMass, chassisHalfExtents, wheelMass, wheelRadius,
                    halfTrack, halfWheelbase, mountOffsetY, suspensionLower, suspensionUpper, suspensionEquilibrium,
                    suspensionStiffness, suspensionDamping, maxSteerRad, steerMaxTorque, steerMaxSpeedRadPerSec,
                    tireFriction, groundFriction, rollingResistanceCrr, wallDistanceZ, leftIceFriction, useTorqueImpulse);
        }

        public Config withWallAhead(float distanceMeters) {
            return new Config(dt, gravity, slopeDegrees, chassisMass, chassisHalfExtents, wheelMass, wheelRadius,
                    halfTrack, halfWheelbase, mountOffsetY, suspensionLower, suspensionUpper, suspensionEquilibrium,
                    suspensionStiffness, suspensionDamping, maxSteerRad, steerMaxTorque, steerMaxSpeedRadPerSec,
                    tireFriction, groundFriction, rollingResistanceCrr, distanceMeters, leftIceFriction, useTorqueImpulse);
        }

        public Config withGroundFriction(float friction) {
            return new Config(dt, gravity, slopeDegrees, chassisMass, chassisHalfExtents, wheelMass, wheelRadius,
                    halfTrack, halfWheelbase, mountOffsetY, suspensionLower, suspensionUpper, suspensionEquilibrium,
                    suspensionStiffness, suspensionDamping, maxSteerRad, steerMaxTorque, steerMaxSpeedRadPerSec,
                    tireFriction, friction, rollingResistanceCrr, wallDistanceZ, leftIceFriction, useTorqueImpulse);
        }

        public Config withHalfWheelbase(float newHalfWheelbase) {
            return new Config(dt, gravity, slopeDegrees, chassisMass, chassisHalfExtents, wheelMass, wheelRadius,
                    halfTrack, newHalfWheelbase, mountOffsetY, suspensionLower, suspensionUpper, suspensionEquilibrium,
                    suspensionStiffness, suspensionDamping, maxSteerRad, steerMaxTorque, steerMaxSpeedRadPerSec,
                    tireFriction, groundFriction, rollingResistanceCrr, wallDistanceZ, leftIceFriction, useTorqueImpulse);
        }

        public Config withUseTorqueImpulse(boolean impulseMode) {
            return new Config(dt, gravity, slopeDegrees, chassisMass, chassisHalfExtents, wheelMass, wheelRadius,
                    halfTrack, halfWheelbase, mountOffsetY, suspensionLower, suspensionUpper, suspensionEquilibrium,
                    suspensionStiffness, suspensionDamping, maxSteerRad, steerMaxTorque, steerMaxSpeedRadPerSec,
                    tireFriction, groundFriction, rollingResistanceCrr, wallDistanceZ, leftIceFriction, impulseMode);
        }

        public float totalMass() {
            return chassisMass + 4f * wheelMass;
        }
    }

    /**
     * 单个物理步的控制输入。驱动扭矩前进为正（N·m），刹车扭矩非负（N·m），转向角遵循阿克曼/New6Dof 符号（左转为负）。
     *
     * <p>{@code driveSpeedCaps} 为 {@code null} 或对应元素为 {@code NaN} 时，走纯刚体 {@code applyTorqueImpulse}；
     * 给出有限值（rad/s，前进为正）且无刹车时，走 {@code New6Dof RotationMotor(0)} 限扭空载封顶模式
     * （{@code TargetVelocity = -cap, MaxMotorForce = |driveTorque|}）。</p>
     */
    public record StepCommand(
            float[] driveTorques,
            float[] driveSpeedCaps,
            float[] brakeTorques,
            float[] steerTargetsRad
    ) {
        public StepCommand(float[] driveTorques, float[] brakeTorques, float[] steerTargetsRad) {
            this(driveTorques, null, brakeTorques, steerTargetsRad);
        }

        public static StepCommand coast() {
            return new StepCommand(new float[4], null, new float[4], new float[4]);
        }

        public static StepCommand rwd(float rearEachTorque, float brakeEachTorque, float signedTurnRadius, Config cfg) {
            float[] drive = {0f, 0f, rearEachTorque, rearEachTorque};
            float[] brake = {brakeEachTorque, brakeEachTorque, brakeEachTorque, brakeEachTorque};
            return new StepCommand(drive, null, brake, ackermannTargets(signedTurnRadius, cfg));
        }

        public static StepCommand allWheel(float fl, float fr, float rl, float rr,
                                           float brakeEach, float signedTurnRadius, Config cfg) {
            float[] drive = {fl, fr, rl, rr};
            float[] brake = {brakeEach, brakeEach, brakeEach, brakeEach};
            return new StepCommand(drive, null, brake, ackermannTargets(signedTurnRadius, cfg));
        }

        /** 按后轴中点为转向中心计算四轮目标转角（后轮恒为 0）。NaN 或无穷大表示直行。 */
        public static float[] ackermannTargets(float signedRadius, Config cfg) {
            float[] targets = new float[4];
            if (!Float.isFinite(signedRadius) || Math.abs(signedRadius) < 1e-3f) return targets;
            float wheelbase = 2f * cfg.halfWheelbase();
            float fl = (float) Math.atan(-wheelbase / (signedRadius - cfg.halfTrack()));
            float fr = (float) Math.atan(-wheelbase / (signedRadius + cfg.halfTrack()));
            targets[WheelId.FL.ordinal()] = Math.clamp(fl, -cfg.maxSteerRad(), cfg.maxSteerRad());
            targets[WheelId.FR.ordinal()] = Math.clamp(fr, -cfg.maxSteerRad(), cfg.maxSteerRad());
            return targets;
        }
    }

    /** 单个车轮在一物理步后的观测样本。 */
    public record WheelSample(
            WheelId id,
            float rollingSpeedRadPerSec,
            float preRollingSpeedRadPerSec,
            float chassisSpinAlongAxisRadPerSec,
            float freeWheelInertia,
            float jointInverseInertia,
            float appliedDriveTorque,
            float appliedBrakeTorque,
            float steerAngleRad,
            float suspensionOffsetY,
            int contactPoints,
            float normalForceN,
            float normalForwardForceN,
            float longitudinalForceN,
            float lateralForceN,
            float groundReactionTorqueNm,
            float wheelTorqueResidualNm,
            float effectiveFriction,
            boolean padActive,
            boolean groundSupported
    ) {
        public float linearRollSpeed(float radius) {
            return rollingSpeedRadPerSec * radius;
        }
    }

    /** 整车在一物理步后的观测样本。 */
    public record StepSample(
            int step,
            float timeSec,
            Vector3f position,
            float forwardSpeedMps,
            float lateralSpeedMps,
            float verticalSpeedMps,
            float yawRad,
            float yawRateRadPerSec,
            float pitchDeg,
            float rollDeg,
            float aeroForwardForceN,
            float gravityForwardForceN,
            Map<WheelId, WheelSample> wheels
    ) {
        public WheelSample wheel(WheelId id) {
            return wheels.get(id);
        }
    }

    public static final class WheelAssembly {
        public final WheelId id;
        public final PhysicsRigidBody body;
        public final New6Dof joint;
        public final Vector3f mountLocal;
        public final float radius;

        WheelAssembly(WheelId id, PhysicsRigidBody body, New6Dof joint, Vector3f mountLocal, float radius) {
            this.id = id;
            this.body = body;
            this.joint = joint;
            this.mountLocal = mountLocal;
            this.radius = radius;
        }

        /** 世界坐标系下的车轮正向滚动轴（右手定则下前进滚动为正）。 */
        public Vector3f rollingAxisWorld(Vector3f store) {
            return joint.getAxis(0, store);
        }

        /** 沿关节滚动轴的相对角速度（前进为正，rad/s）。 */
        public float rollingSpeed() {
            Vector3f axis = joint.getAxis(0, new Vector3f());
            Vector3f omegaA = joint.getBodyA().isDynamic() ? joint.getBodyA().getAngularVelocity(null) : Vector3f.ZERO;
            Vector3f omegaB = joint.getBodyB().isDynamic() ? joint.getBodyB().getAngularVelocity(null) : Vector3f.ZERO;
            return axis.dot(omegaB.subtract(omegaA));
        }

        /** 绕自身滚动轴的绝对角速度（前进为正，rad/s），用于验证单刚体欧拉角动量收支。 */
        public float absoluteWheelSpin() {
            Vector3f axis = joint.getAxis(0, new Vector3f());
            return axis.dot(body.getAngularVelocity(null));
        }

        /** 车轮自身绕当前滚动轴的转动惯量（kg·m²）。 */
        public float wheelAxisInertia() {
            Vector3f axis = joint.getAxis(0, new Vector3f());
            float invI = RotationalMotorControl.projectedInverseInertia(body.getInverseInertiaWorld(null), axis);
            return invI > 0f ? 1f / invI : Float.POSITIVE_INFINITY;
        }

        /** 关节两端（车身 + 车轮）绕滚动轴的组合逆惯量（1/(kg·m²)）。 */
        public float jointProjectedInverseInertia() {
            Vector3f axis = joint.getAxis(0, new Vector3f());
            return RotationalMotorControl.projectedInverseInertia(joint.getBodyA().getInverseInertiaWorld(null), axis)
                    + RotationalMotorControl.projectedInverseInertia(joint.getBodyB().getInverseInertiaWorld(null), axis);
        }
    }

    /** 复刻 Machine-Max {@code CollisionHandler} 的抬升垫常量。 */
    public static final float CLIMB_LIFT_PENETRATION = 0.049f;
    public static final float CLIMB_LIFT_CONTACT_BLEND = 0.3f;

    public final Config config;
    public final PhysicsSpace space;
    public final PhysicsRigidBody ground;
    public final PhysicsRigidBody wall;
    public final PhysicsRigidBody chassis;
    public final WheelAssembly[] wheels = new WheelAssembly[4];
    private final List<PhysicsRigidBody> extraBodies = new ArrayList<>();
    private final Set<Long> climbableObstacleIds = new HashSet<>();
    private final Vector3f externalChassisForceWorld = new Vector3f();
    private float aeroDragCoeff;
    private boolean climbLiftPadEnabled;
    /** 供带方块列的试验独占接触改写。返回该接触是否触发了抬升垫。 */
    @FunctionalInterface
    public interface TerrainContact {
        boolean apply(WheelAssembly wheel, boolean wheelIsA, PhysicsCollisionObject terrain, long pointId);
    }
    TerrainContact terrainContact;
    private boolean iceZoneActive;
    private float iceZHigh;
    private float iceZLow;
    private float iceMu = 0.08f;
    private boolean iceLeftOnly;

    private final boolean[] padActiveThisStep = new boolean[4];
    private final boolean[] prevSupported = new boolean[4];
    private final boolean[] supportedThisStep = new boolean[4];
    private final float[] effectiveFrictionThisStep = new float[4];
    private final Vector3f cbNormal = new Vector3f();
    private final Vector3f cbContactPos = new Vector3f();
    private final Vector3f cbWheelCenter = new Vector3f();

    private int stepCount;
    private float accumulatedYaw;
    private float lastHeadingRad;
    private boolean headingInitialized;

    public FourWheelTorqueRig(Config config) {
        NativeLibraryLoader.load();
        this.config = config;
        this.space = new PhysicsSpace(
                new Vector3f(-500f, -100f, -500f),
                new Vector3f(500f, 100f, 500f),
                PhysicsSpace.BroadphaseType.DBVT,
                1,
                new CollisionConfiguration(8192, 1)) {
            @Override
            public void onContactProcessed(PhysicsCollisionObject pcoA, PhysicsCollisionObject pcoB, long id) {
                handleContactProcessed(pcoA, pcoB, id);
            }
        };

        // 对齐 Machine-Max 服务端求解器配置（ObjectManager#loadVehicleData）
        var solver = space.getSolverInfo();
        solver.setMode(solver.mode() | SolverMode.Use2Directions | SolverMode.CacheDirection);
        solver.setGlobalCfm(1e-5f);
        solver.setNumIterations(50);
        solver.setSplitImpulseThreshold(-0.05f);

        // 坡道用倾斜重力表达：上坡时重力沿 +Z（车尾方向）产生下坡分量 g·sin(θ)
        double slopeRad = Math.toRadians(config.slopeDegrees());
        space.setGravity(new Vector3f(
                0f,
                -config.gravity() * (float) Math.cos(slopeRad),
                config.gravity() * (float) Math.sin(slopeRad)
        ));

        this.ground = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(250f, 0.5f, 250f)), 0f);
        this.ground.setPhysicsLocation(new Vector3f(0f, -0.5f, 0f));
        this.ground.setFriction(config.groundFriction());
        this.ground.setRollingFriction(0f);
        this.ground.setRestitution(0f);
        space.addCollisionObject(this.ground);

        if (Float.isFinite(config.wallDistanceZ()) && config.wallDistanceZ() > 0f) {
            this.wall = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(20f, 3f, 0.5f)), 0f);
            this.wall.setPhysicsLocation(new Vector3f(0f, 3f, -(config.wallDistanceZ() + 0.5f)));
            this.wall.setFriction(0.8f);
            this.wall.setRestitution(0f);
            space.addCollisionObject(this.wall);
        } else {
            this.wall = null;
        }

        // 初始把车身放在接近静平衡的高度（轮底刚好贴地：wheelY = radius，chassisY = radius - mountOffsetY）
        float initialChassisY = config.wheelRadius() - config.mountOffsetY();
        this.chassis = new PhysicsRigidBody(new BoxCollisionShape(config.chassisHalfExtents()), config.chassisMass());
        this.chassis.setPhysicsLocation(new Vector3f(0f, initialChassisY, 0f));
        this.chassis.setFriction(0.5f);
        this.chassis.setRestitution(0f);
        this.chassis.setDamping(0f, 0f);
        this.chassis.setSleepingThresholds(0f, 0f);
        space.addCollisionObject(this.chassis);

        // 与 AbstractConnector#attachJoint 一致：关节参考系绕 Y 旋转 180°，使关节 X 指向局部 -X（左）、Z 指向 -Z（前）
        Matrix3f jointFrame = new Quaternion().fromAngles(0f, (float) Math.PI, 0f).toRotationMatrix();

        for (WheelId id : WheelId.values()) {
            Vector3f mount = new Vector3f(
                    id.xSign * config.halfTrack(),
                    config.mountOffsetY(),
                    id.zSign * config.halfWheelbase()
            );
            PhysicsRigidBody wheelBody = new PhysicsRigidBody(
                    new SphereCollisionShape(config.wheelRadius()), config.wheelMass());
            wheelBody.setPhysicsLocation(new Vector3f(mount.x, initialChassisY + mount.y, mount.z));
            wheelBody.setFriction(config.tireFriction());
            wheelBody.setRollingFriction(0f);
            wheelBody.setRestitution(0f);
            wheelBody.setDamping(0f, 0f);
            wheelBody.setSleepingThresholds(0f, 0f);
            space.addCollisionObject(wheelBody);

            New6Dof joint = new New6Dof(
                    chassis, wheelBody,
                    mount, Vector3f.ZERO.clone(),
                    jointFrame.clone(), jointFrame.clone(),
                    RotationOrder.XZY
            );
            // 同装配体车身与车轮互不碰撞（模拟 Machine-Max SubPart.onPreCollision 过滤）
            joint.setCollisionBetweenLinkedBodies(false);

            // 锁死 X/Z 平动和 ZR 旋转
            for (int lockedAxis : new int[]{0, 2, 5}) {
                joint.set(MotorParam.LowerLimit, lockedAxis, 0f);
                joint.set(MotorParam.UpperLimit, lockedAxis, 0f);
            }

            // Y 平动轴（索引 1）：减震弹簧 + 阻尼 + 行程限位
            joint.set(MotorParam.LowerLimit, 1, config.suspensionLower());
            joint.set(MotorParam.UpperLimit, 1, config.suspensionUpper());
            joint.set(MotorParam.MotorCfm, 1, 1e-5f);
            joint.set(MotorParam.StopCfm, 1, 1e-5f);
            joint.setEquilibriumPoint(1, config.suspensionEquilibrium());
            joint.setStiffness(1, config.suspensionStiffness(), true);
            joint.setDamping(1, config.suspensionDamping(), true);
            joint.enableSpring(1, true);

            // XR 旋转轴（索引 3）：自由滚动；RotationMotor(0) 默认关闭，仅在刹车时开启
            joint.set(MotorParam.LowerLimit, 3, 1f);
            joint.set(MotorParam.UpperLimit, 3, -1f);
            RotationMotor rollingMotor = joint.getRotationMotor(0);
            rollingMotor.setMotorEnabled(false);
            rollingMotor.setServoEnabled(false);

            // YR 旋转轴（索引 4）：前轮转向伺服，后轮锁死
            RotationMotor steeringMotor = joint.getRotationMotor(1);
            if (id.steerable) {
                joint.set(MotorParam.LowerLimit, 4, -config.maxSteerRad());
                joint.set(MotorParam.UpperLimit, 4, config.maxSteerRad());
                steeringMotor.setMotorEnabled(true);
                steeringMotor.setServoEnabled(true);
                steeringMotor.set(MotorParam.MaxMotorForce, config.steerMaxTorque());
                steeringMotor.set(MotorParam.TargetVelocity, config.steerMaxSpeedRadPerSec());
                steeringMotor.set(MotorParam.ServoTarget, 0f);
            } else {
                joint.set(MotorParam.LowerLimit, 4, 0f);
                joint.set(MotorParam.UpperLimit, 4, 0f);
                steeringMotor.setMotorEnabled(false);
                steeringMotor.setServoEnabled(false);
            }

            space.addJoint(joint);
            wheels[id.ordinal()] = new WheelAssembly(id, wheelBody, joint, mount, config.wheelRadius());
        }
    }

    /** 开启/关闭对可攀爬障碍物立面的 Machine-Max 抬升垫改写（法线 +Y、深 -0.049 m、0.3 点混合）。 */
    public FourWheelTorqueRig setClimbLiftPadEnabled(boolean enabled) {
        this.climbLiftPadEnabled = enabled;
        return this;
    }

    /** 设置二次空气阻力系数 {@code F_drag = -k * |v| * v}（N·s²/m²）。 */
    public FourWheelTorqueRig setAeroDragCoeff(float kAero) {
        this.aeroDragCoeff = Math.max(0f, kAero);
        return this;
    }

    /** 设置施加在车身质心的持续外部世界力（N，+Z 为向后顶推/拖车阻力，-Z 为向前助推）。 */
    public FourWheelTorqueRig setExternalChassisForceWorld(float fx, float fy, float fz) {
        this.externalChassisForceWorld.set(fx, fy, fz);
        return this;
    }

    /** 设置低摩擦冰面带（车向前开朝 -Z，故通常 zHigh > zLow，例如 zHigh=-8, zLow=-40）。 */
    public FourWheelTorqueRig setIceZone(float zHigh, float zLow, float mu, boolean leftSideOnly) {
        this.iceZoneActive = true;
        this.iceZHigh = Math.max(zHigh, zLow);
        this.iceZLow = Math.min(zHigh, zLow);
        this.iceMu = Math.max(0.005f, mu);
        this.iceLeftOnly = leftSideOnly;
        return this;
    }

    public FourWheelTorqueRig clearIceZone() {
        this.iceZoneActive = false;
        return this;
    }

    /**
     * 添加静态方块/台阶/搓板/跳台障碍物。
     *
     * @param center      世界中心（m）
     * @param halfExtents 半尺寸（m）
     * @param pitchDeg    绕世界 X 轴仰角（正值使 -Z 侧抬高形成上坡跳台）
     * @param friction    表面摩擦系数
     * @param climbable   是否允许抬升垫（PAD）改写其立面
     */
    public PhysicsRigidBody addStaticBox(Vector3f center, Vector3f halfExtents, float pitchDeg,
                                         float friction, boolean climbable) {
        PhysicsRigidBody box = new PhysicsRigidBody(new BoxCollisionShape(halfExtents), 0f);
        box.setPhysicsLocation(center);
        if (pitchDeg != 0f) {
            box.setPhysicsRotation(new Quaternion().fromAngles((float) Math.toRadians(pitchDeg), 0f, 0f));
        }
        box.setFriction(friction);
        box.setRollingFriction(0f);
        box.setRestitution(0f);
        space.addCollisionObject(box);
        extraBodies.add(box);
        if (climbable) {
            climbableObstacleIds.add(box.nativeId());
        }
        return box;
    }

    private void handleContactProcessed(PhysicsCollisionObject pcoA, PhysicsCollisionObject pcoB, long id) {
        if (wheels[0] == null) return;
        int idxA = findWheelIndex(pcoA.nativeId());
        int idxB = findWheelIndex(pcoB.nativeId());
        if (idxA < 0 && idxB < 0) return;

        int wheelIdx = idxA >= 0 ? idxA : idxB;
        boolean wheelIsA = idxA >= 0;
        PhysicsCollisionObject other = wheelIsA ? pcoB : pcoA;
        if (!other.isStatic()) return;

        ManifoldPoints.getNormalWorldOnB(id, cbNormal);
        if (!wheelIsA) cbNormal.negateLocal(); // 统一为：地形 -> 车轮
        float distance = ManifoldPoints.getDistance1(id);
        if (wheelIsA) {
            ManifoldPoints.getPositionWorldOnA(id, cbContactPos);
        } else {
            ManifoldPoints.getPositionWorldOnB(id, cbContactPos);
        }

        // 1. 冰面区域动态改写组合摩擦系数
        if (iceZoneActive && cbContactPos.z <= iceZHigh && cbContactPos.z >= iceZLow
                && (!iceLeftOnly || cbContactPos.x < 0f)) {
            ManifoldPoints.setCombinedFriction(id, iceMu);
            effectiveFrictionThisStep[wheelIdx] = Math.min(effectiveFrictionThisStep[wheelIdx], iceMu);
        }

        // 2. 复刻 Machine-Max CollisionHandler 的抬升垫（PAD）改写
        if (terrainContact != null) {
            padActiveThisStep[wheelIdx] |= terrainContact.apply(wheels[wheelIdx], wheelIsA, other, id);
            ManifoldPoints.getNormalWorldOnB(id, cbNormal);
            if (!wheelIsA) cbNormal.negateLocal();
            distance = ManifoldPoints.getDistance1(id);
        } else if (climbLiftPadEnabled && climbableObstacleIds.contains(other.nativeId())) {
            if (distance < 0f && cbNormal.y < 0.7f) {
                // 立面或底面接触 -> 竖直法线 + 固定侵入 -0.049 m + 0.3 点混合
                ManifoldPoints.setAppliedImpulse(id, 0f);
                ManifoldPoints.setAppliedImpulseLateral1(id, 0f);
                ManifoldPoints.setAppliedImpulseLateral2(id, 0f);
                ManifoldPoints.setNormalWorldOnB(id, wheelIsA ? Vector3f.UNIT_Y : Vector3f.UNIT_Y.negate());
                ManifoldPoints.setDistance1(id, -CLIMB_LIFT_PENETRATION);
                ManifoldPoints.setCombinedRestitution(id, 0f);

                wheels[wheelIdx].body.getPhysicsLocation(cbWheelCenter);
                float r = wheels[wheelIdx].radius;
                float bx = cbWheelCenter.x;
                float by = cbWheelCenter.y - r;
                float bz = cbWheelCenter.z;
                float px = bx + (cbContactPos.x - bx) * CLIMB_LIFT_CONTACT_BLEND;
                float py = by + (cbContactPos.y - by) * CLIMB_LIFT_CONTACT_BLEND;
                float pz = bz + (cbContactPos.z - bz) * CLIMB_LIFT_CONTACT_BLEND;
                cbContactPos.set(px, py, pz);
                ManifoldPoints.setPositionWorldOnA(id, cbContactPos);
                ManifoldPoints.setPositionWorldOnB(id, cbContactPos);

                cbNormal.set(Vector3f.UNIT_Y);
                distance = -CLIMB_LIFT_PENETRATION;
                padActiveThisStep[wheelIdx] = true;
            } else if (cbNormal.y >= 0.7f && distance < -CLIMB_LIFT_PENETRATION) {
                ManifoldPoints.setAppliedImpulse(id, 0f);
                ManifoldPoints.setAppliedImpulseLateral1(id, 0f);
                ManifoldPoints.setAppliedImpulseLateral2(id, 0f);
                ManifoldPoints.setDistance1(id, -CLIMB_LIFT_PENETRATION);
                distance = -CLIMB_LIFT_PENETRATION;
            }
        }

        // 3. 几何支撑判据（同 CollisionHandler#isWheelSupport 带迟滞阈值）
        float enterOrExit = prevSupported[wheelIdx] ? 0.15f : 0.25f;
        if (distance <= 0.01f && cbNormal.y >= enterOrExit) {
            supportedThisStep[wheelIdx] = true;
        }
    }

    private int findWheelIndex(long bodyId) {
        for (int i = 0; i < 4; i++) {
            if (wheels[i] != null && wheels[i].body.nativeId() == bodyId) return i;
        }
        return -1;
    }

    /** 静置指定步数让悬架落稳。 */
    public StepSample settle(int steps) {
        StepSample last = null;
        StepCommand coast = StepCommand.coast();
        for (int i = 0; i < steps; i++) {
            last = step(coast);
        }
        return last;
    }

    /** 推进单个物理步：施加驱动扭矩（直施脉冲或空载封顶马达）、配置刹车/转向关节电机、步进 Bullet、采集接触冲量与力矩闭合诊断。 */
    public StepSample step(StepCommand cmd) {
        return step(cmd, false);
    }

    /** 原生联立探针用零速马达登记两条滚动行，行界为全额容量，步内由端口方程求冲量。 */
    StepSample step(StepCommand cmd, boolean registerDriveRows) {
        float dt = config.dt();
        float[] preRelSpin = new float[4];
        float[] preAbsSpin = new float[4];
        float[] wheelInertia = new float[4];
        Vector3f[] preAxes = new Vector3f[4];
        float defaultCombinedMu = config.tireFriction() * config.groundFriction();
        for (int i = 0; i < 4; i++) {
            prevSupported[i] = supportedThisStep[i];
            supportedThisStep[i] = false;
            padActiveThisStep[i] = false;
            effectiveFrictionThisStep[i] = defaultCombinedMu;
        }

        // 整车气动阻力与持续外力（在约束求解前施加到车身质心）
        Quaternion preRot = chassis.getPhysicsRotation(null);
        Vector3f preForward = MyQuaternion.rotate(preRot, new Vector3f(0f, 0f, -1f), new Vector3f());
        float aeroForwardN = 0f;
        if (aeroDragCoeff > 0f) {
            Vector3f vWorld = chassis.getLinearVelocity(null);
            float spd = vWorld.length();
            if (spd > 1e-4f) {
                Vector3f fAero = vWorld.mult(-aeroDragCoeff * spd);
                chassis.applyCentralForce(fAero);
                chassis.activate();
                aeroForwardN = fAero.dot(preForward);
            }
        }
        if (externalChassisForceWorld.lengthSquared() > 0f) {
            chassis.applyCentralForce(externalChassisForceWorld);
            chassis.activate();
        }
        Vector3f gravityVec = space.getGravity(null);
        float gravityForwardN = config.totalMass() * gravityVec.dot(preForward);

        for (int i = 0; i < 4; i++) {
            WheelAssembly w = wheels[i];
            preAxes[i] = w.rollingAxisWorld(new Vector3f());
            preRelSpin[i] = w.rollingSpeed();
            preAbsSpin[i] = preAxes[i].dot(w.body.getAngularVelocity(null));
            wheelInertia[i] = w.wheelAxisInertia();

            float driveTorque = cmd.driveTorques()[i];
            float speedCap = cmd.driveSpeedCaps() != null ? cmd.driveSpeedCaps()[i] : Float.NaN;
            float brakeTorque = Math.max(0f, cmd.brakeTorques()[i]);
            RotationMotor rollingMotor = w.joint.getRotationMotor(0);

            if (registerDriveRows && !w.id.steerable) {
                rollingMotor.setServoEnabled(false);
                rollingMotor.setMotorEnabled(true);
                rollingMotor.set(MotorParam.TargetVelocity, 0f);
                rollingMotor.set(MotorParam.MaxMotorForce, Math.abs(driveTorque));
                w.body.activate();
                chassis.activate();
            } else if (brakeTorque > 0f) {
                // 刹车：New6Dof 滚动轴零速限扭电机
                rollingMotor.setServoEnabled(false);
                rollingMotor.setMotorEnabled(true);
                rollingMotor.set(MotorParam.TargetVelocity, 0f);
                rollingMotor.set(MotorParam.MaxMotorForce, brakeTorque);
                w.body.activate();
                chassis.activate();
            } else if (Float.isFinite(speedCap) && Math.abs(driveTorque) > 1e-5f) {
                // 单边限速扭矩执行器（零魔法数字）：
                // Bullet 的 RotationMotor 力矩双边对称 [-F, +F]，直接把全扭矩交给马达会在车身爬坎仰头时
                // 误翻号成满额反向刹车。利用恒等式 [0, +τ] ≡ +τ/2 + [-τ/2, +τ/2]：
                //   1) 步前成对直施一半角冲量 ±(0.5·τ·dt)；
                //   2) 同步开启 RotationMotor(0)，TargetVelocity = -speedCap，MaxMotorForce = 0.5·|τ|。
                // 未触顶时合力矩精确等于 +τ；触顶或车身剧烈仰头使 ω_rel > speedCap 时马达最多抵消到 0，
                // 永不误变反向刹车，且在任意尺寸/构型载具上均满足精确牛顿第三定律。
                float halfTorque = 0.5f * driveTorque;
                Vector3f halfImpulse = preAxes[i].mult(halfTorque * dt);
                w.body.applyTorqueImpulse(halfImpulse);
                chassis.applyTorqueImpulse(halfImpulse.negate());

                rollingMotor.setServoEnabled(false);
                rollingMotor.setMotorEnabled(true);
                rollingMotor.set(MotorParam.TargetVelocity, -speedCap);
                rollingMotor.set(MotorParam.MaxMotorForce, Math.abs(halfTorque));
                w.body.activate();
                chassis.activate();
            } else {
                // 纯直接扭矩模式（无刹车时关闭关节滚动电机）
                rollingMotor.setMotorEnabled(false);
                rollingMotor.setServoEnabled(false);
                if (driveTorque != 0f) {
                    if (config.useTorqueImpulse()) {
                        Vector3f impulseVec = preAxes[i].mult(driveTorque * dt);
                        w.body.applyTorqueImpulse(impulseVec);
                        chassis.applyTorqueImpulse(impulseVec.negate());
                    } else {
                        Vector3f torqueVec = preAxes[i].mult(driveTorque);
                        w.body.applyTorque(torqueVec);
                        chassis.applyTorque(torqueVec.negate());
                    }
                    w.body.activate();
                    chassis.activate();
                }
            }

            // 3. 前轮转向：New6Dof YR 轴伺服
            if (w.id.steerable) {
                RotationMotor steerMotor = w.joint.getRotationMotor(1);
                steerMotor.setMotorEnabled(true);
                steerMotor.setServoEnabled(true);
                steerMotor.set(MotorParam.MaxMotorForce, config.steerMaxTorque());
                steerMotor.set(MotorParam.TargetVelocity, config.steerMaxSpeedRadPerSec());
                steerMotor.set(MotorParam.ServoTarget, cmd.steerTargetsRad()[i]);
            }
        }

        // 单子步推进（maxSubSteps = 0 保证严格以 dt 执行一次求解，始终开启 contactProcessed 回调）
        space.update(dt, 0, StepFlag.contactProcessed);
        stepCount++;

        // 车身运动学读数（先算前向基供法向水平投影使用）
        Quaternion rot = chassis.getPhysicsRotation(null);
        Vector3f pos = chassis.getPhysicsLocation(null);
        Vector3f worldVel = chassis.getLinearVelocity(null);
        Vector3f localVel = MyQuaternion.rotateInverse(rot, worldVel, new Vector3f());
        Vector3f localOmega = MyQuaternion.rotateInverse(rot, chassis.getAngularVelocity(null), new Vector3f());

        Vector3f forwardWorld = MyQuaternion.rotate(rot, new Vector3f(0f, 0f, -1f), new Vector3f());
        Vector3f rightWorld = MyQuaternion.rotate(rot, new Vector3f(1f, 0f, 0f), new Vector3f());
        float pitchDeg = (float) Math.toDegrees(Math.asin(Math.clamp(forwardWorld.y, -1f, 1f)));
        float rollDeg = (float) -Math.toDegrees(Math.asin(Math.clamp(rightWorld.y, -1f, 1f)));

        // 采集本步各轮接触冲量（法向载荷、法向前向分量、纵横向地面力、地面反扭矩）
        ContactStats[] contacts = collectWheelContacts(dt, forwardWorld);

        float headingRad = (float) Math.atan2(-forwardWorld.x, -forwardWorld.z);
        if (!headingInitialized) {
            headingInitialized = true;
            lastHeadingRad = headingRad;
            accumulatedYaw = 0f;
        } else {
            float delta = headingRad - lastHeadingRad;
            while (delta > Math.PI) delta -= (float) (2.0 * Math.PI);
            while (delta < -Math.PI) delta += (float) (2.0 * Math.PI);
            accumulatedYaw += delta;
            lastHeadingRad = headingRad;
        }

        Map<WheelId, WheelSample> wheelSamples = new EnumMap<>(WheelId.class);
        Vector3f angles = new Vector3f();
        Vector3f pivotOffset = new Vector3f();
        for (int i = 0; i < 4; i++) {
            WheelAssembly w = wheels[i];
            float postRelSpin = w.rollingSpeed();
            Vector3f postAxis = w.rollingAxisWorld(new Vector3f());
            float postAbsSpin = postAxis.dot(w.body.getAngularVelocity(null));
            float chassisAxisSpin = postAxis.dot(chassis.getAngularVelocity(null));
            w.joint.getAngles(angles);
            w.joint.getPivotOffset(pivotOffset);

            ContactStats cs = contacts[i];
            float driveTorque = cmd.driveTorques()[i];
            float brakeTorque = Math.max(0f, cmd.brakeTorques()[i]);
            float observedNetTorque = wheelInertia[i] * (postAbsSpin - preAbsSpin[i]) / dt;
            // 无刹车时，车轮刚体绕轴角动量改变量应与 (driveTorque + groundReactionTorque) 闭合
            float residual = observedNetTorque - (driveTorque + cs.reactionTorqueNm);

            wheelSamples.put(w.id, new WheelSample(
                    w.id,
                    postRelSpin,
                    preRelSpin[i],
                    chassisAxisSpin,
                    wheelInertia[i],
                    w.jointProjectedInverseInertia(),
                    driveTorque,
                    brakeTorque,
                    angles.y,
                    pivotOffset.y,
                    cs.points,
                    cs.normalForceN,
                    cs.normalForwardForceN,
                    cs.longitudinalForceN,
                    cs.lateralForceN,
                    cs.reactionTorqueNm,
                    residual,
                    effectiveFrictionThisStep[i],
                    padActiveThisStep[i],
                    supportedThisStep[i]
            ));
        }

        return new StepSample(
                stepCount,
                stepCount * dt,
                pos,
                -localVel.z,
                localVel.x,
                localVel.y,
                accumulatedYaw,
                localOmega.y,
                pitchDeg,
                rollDeg,
                aeroForwardN,
                gravityForwardN,
                wheelSamples
        );
    }

    private ContactStats[] collectWheelContacts(float dt, Vector3f chassisForwardWorld) {
        ContactStats[] stats = new ContactStats[4];
        long[] wheelIds = new long[4];
        Vector3f[] wheelCenters = new Vector3f[4];
        Vector3f[] wheelSpinAxes = new Vector3f[4];
        Vector3f[] wheelForwards = new Vector3f[4];
        for (int i = 0; i < 4; i++) {
            stats[i] = new ContactStats();
            wheelIds[i] = wheels[i].body.nativeId();
            wheelCenters[i] = wheels[i].body.getPhysicsLocation(null);
            wheelSpinAxes[i] = wheels[i].rollingAxisWorld(new Vector3f());
            // 车轮前向单位向量 = 滚动轴(左, -X) × 向上(+Y) = 前进方向(-Z)
            wheelForwards[i] = wheelSpinAxes[i].cross(Vector3f.UNIT_Y);
            float fwdLen = wheelForwards[i].length();
            if (fwdLen > 1e-6f) {
                wheelForwards[i].divideLocal(fwdLen);
            } else {
                wheelForwards[i].set(0f, 0f, -1f);
            }
        }

        boolean twoDirs = (space.getSolverInfo().mode() & SolverMode.Use2Directions) != 0;
        Vector3f dir1 = new Vector3f();
        Vector3f dir2 = new Vector3f();
        Vector3f contactPos = new Vector3f();
        Vector3f normalOnB = new Vector3f();
        Vector3f tangentImpulse = new Vector3f();
        Vector3f lever = new Vector3f();
        Vector3f torqueImpulse = new Vector3f();

        for (long manifold : space.listManifoldIds()) {
            long bodyA = PersistentManifolds.getBodyAId(manifold);
            long bodyB = PersistentManifolds.getBodyBId(manifold);
            int idxA = findWheelIndex(wheelIds, bodyA);
            int idxB = findWheelIndex(wheelIds, bodyB);
            if (idxA < 0 && idxB < 0) continue;

            int count = PersistentManifolds.countPoints(manifold);
            for (int p = 0; p < count; p++) {
                long pt = PersistentManifolds.getPointId(manifold, p);
                float jn = ManifoldPoints.getAppliedImpulse(pt);
                float j1 = ManifoldPoints.getAppliedImpulseLateral1(pt);
                float j2 = twoDirs ? ManifoldPoints.getAppliedImpulseLateral2(pt) : 0f;
                if (!Float.isFinite(jn) || !Float.isFinite(j1) || !Float.isFinite(j2)) continue;
                // 注意：滚动球体的持久流形里，上一帧刚刚离开底部的点（life>=2）可能 jn=0，
                // 但 Bullet 的摩擦行仍会往它分配大量切向冲量 j1/j2！不能仅凭 jn<=0 跳过。
                if (!(jn > 0f) && j1 == 0f && j2 == 0f) continue;

                ManifoldPoints.getLateralFrictionDir1(pt, dir1);
                ManifoldPoints.getLateralFrictionDir2(pt, dir2);
                ManifoldPoints.getNormalWorldOnB(pt, normalOnB);

                if (idxA >= 0) {
                    ManifoldPoints.getPositionWorldOnA(pt, contactPos);
                    accumulateContact(stats[idxA], wheelCenters[idxA], wheelSpinAxes[idxA], wheelForwards[idxA],
                            chassisForwardWorld, contactPos, normalOnB, +1f, jn, j1, j2, dir1, dir2, dt,
                            tangentImpulse, lever, torqueImpulse);
                }
                if (idxB >= 0) {
                    ManifoldPoints.getPositionWorldOnB(pt, contactPos);
                    accumulateContact(stats[idxB], wheelCenters[idxB], wheelSpinAxes[idxB], wheelForwards[idxB],
                            chassisForwardWorld, contactPos, normalOnB, -1f, jn, j1, j2, dir1, dir2, dt,
                            tangentImpulse, lever, torqueImpulse);
                }
            }
        }
        return stats;
    }

    private static void accumulateContact(
            ContactStats stat,
            Vector3f wheelCenter,
            Vector3f spinAxis,
            Vector3f wheelForward,
            Vector3f chassisForward,
            Vector3f contactPos,
            Vector3f normalOnB,
            float signOnWheel,
            float jn,
            float j1,
            float j2,
            Vector3f dir1,
            Vector3f dir2,
            float dt,
            Vector3f tangentImpulse,
            Vector3f lever,
            Vector3f torqueImpulse
    ) {
        stat.points++;
        // normalOnB 从 B 指向 A，因此作用在车轮上的法向冲量方向为 signOnWheel * normalOnB
        stat.normalForceN += (jn * Math.max(0f, signOnWheel * normalOnB.y)) / dt;
        stat.normalForwardForceN += (jn * (signOnWheel * normalOnB.dot(chassisForward))) / dt;

        // 作用在车轮上的切向摩擦冲量 = signOnWheel * (j1 * dir1 + j2 * dir2)
        tangentImpulse.set(dir1).multLocal(signOnWheel * j1);
        tangentImpulse.addLocal(dir2.x * signOnWheel * j2, dir2.y * signOnWheel * j2, dir2.z * signOnWheel * j2);

        // 地面沿车轮前向推动车轮的力（前推为正）
        stat.longitudinalForceN += tangentImpulse.dot(wheelForward) / dt;
        // 地面沿车轮左轴（spinAxis）的侧向力
        stat.lateralForceN += tangentImpulse.dot(spinAxis) / dt;

        // 地面切向冲量绕车轮质心产生的角冲量，投影到车轮滚动轴（驱动加速时地面反扭矩为负）
        // 注意：Bullet 步后读取的 PositionWorldOnA 已随车轮自转偏移 v·dt，不能把法向冲量叉乘步后偏移计入
        // 常规滚动反扭矩（否则会引入 N·v·dt 的虚假力矩误差）。
        lever.set(contactPos).subtractLocal(wheelCenter);
        lever.cross(tangentImpulse, torqueImpulse);
        stat.reactionTorqueNm += torqueImpulse.dot(spinAxis) / dt;
    }

    private static int findWheelIndex(long[] wheelIds, long bodyId) {
        for (int i = 0; i < wheelIds.length; i++) {
            if (wheelIds[i] == bodyId) return i;
        }
        return -1;
    }

    private static final class ContactStats {
        int points;
        float normalForceN;
        float normalForwardForceN;
        float longitudinalForceN;
        float lateralForceN;
        float reactionTorqueNm;
    }

    /** 打印指定车轮当前所有 Bullet 接触流形点的原生冲量与摩擦方向，供标定诊断。 */
    public void debugDumpWheelManifold(WheelId id) {
        long wid = wheels[id.ordinal()].body.nativeId();
        Vector3f d1 = new Vector3f(), d2 = new Vector3f(), nB = new Vector3f();
        for (long m : space.listManifoldIds()) {
            long a = PersistentManifolds.getBodyAId(m);
            long b = PersistentManifolds.getBodyBId(m);
            if (a != wid && b != wid) continue;
            int cnt = PersistentManifolds.countPoints(m);
            for (int p = 0; p < cnt; p++) {
                long pt = PersistentManifolds.getPointId(m, p);
                ManifoldPoints.getLateralFrictionDir1(pt, d1);
                ManifoldPoints.getLateralFrictionDir2(pt, d2);
                ManifoldPoints.getNormalWorldOnB(pt, nB);
                System.out.printf(java.util.Locale.ROOT,
                        "  [rig-manifold %s] side=%s p=%d/%d life=%d flags=%d jn=%.3f j1=%.3f j2=%.3f d1=(%.3f,%.3f,%.3f) d2=(%.3f,%.3f,%.3f) nB=(%.3f,%.3f,%.3f)%n",
                        id, a == wid ? "A" : "B", p, cnt,
                        ManifoldPoints.getLifeTime(pt), ManifoldPoints.getFlags(pt),
                        ManifoldPoints.getAppliedImpulse(pt),
                        ManifoldPoints.getAppliedImpulseLateral1(pt),
                        ManifoldPoints.getAppliedImpulseLateral2(pt),
                        d1.x, d1.y, d1.z, d2.x, d2.y, d2.z, nB.x, nB.y, nB.z);
            }
        }
    }

    @Override
    public void close() {
        for (WheelAssembly w : wheels) {
            if (w != null) {
                space.removeJoint(w.joint);
                space.removeCollisionObject(w.body);
            }
        }
        for (PhysicsRigidBody extra : extraBodies) {
            space.removeCollisionObject(extra);
        }
        extraBodies.clear();
        climbableObstacleIds.clear();
        space.removeCollisionObject(chassis);
        if (wall != null) space.removeCollisionObject(wall);
        space.removeCollisionObject(ground);
        space.destroy();
    }
}
