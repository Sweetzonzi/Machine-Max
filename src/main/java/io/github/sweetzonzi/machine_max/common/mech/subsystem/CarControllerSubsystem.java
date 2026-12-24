package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreference;
import io.github.sweetzonzi.machine_max.common.control.AntiRollBar;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.WheelControlSignal;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.CarControllerSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CarControllerSubsystemStaticAttr.HandBrakeSoundAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.util.MMMath;
import io.github.sweetzonzi.machine_max.common.control.PIDController;
import io.github.sweetzonzi.machine_max.common.control.SteeringAssist;
import io.github.sweetzonzi.machine_max.util.mechanic.DynamicUtil;
import jme3utilities.math.MyQuaternion;
import lombok.AccessLevel;
import lombok.Getter;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Getter
public class CarControllerSubsystem extends AbstractGroundControllerSubsystem {

    /**
     * AI 驾驶输入频道：跟踪器把踏板写成 6 字节 {@code MoveInputSignal} 投到这里。
     * <p>
     * 它排在内容包声明的输入频道之后，因此席位有人时玩家先命中、AI 自然让位；席位空着时
     * 才轮到它。内容包不需要在自己的 {@code control_inputs} 里写这一条。
     */
    public static final String AUTOPILOT_MOVE = "autopilot_move";

    public final CarControllerSubsystemAttr attr;
    Vector3f[] vs = new Vector3f[6];
    public float avgSlipRatio = 0.0f;

    /** 输入频道快照：内容包声明的那几条，末位追加 {@link #AUTOPILOT_MOVE}。物理线程只读。 */
    @Getter(AccessLevel.NONE)
    private final List<String> controlInputKeys;

    /** 发现阶段的临时绑定表；主线程写，完成后整体发布。 */
    private final Map<WheelDriverSubsystem, String> pendingWheels = new LinkedHashMap<>();
    /** 车轮绑定快照：物理线程只读。 */
    private volatile Map<WheelDriverSubsystem, String> wheels = Map.of();

    /** 防倾杆同轴左右轮配对快照：主线程在握手完成后发布，物理线程只读。 */
    private record AntiRollAxle(WheelDriverSubsystem left, WheelDriverSubsystem right) {
    }

    @Getter(AccessLevel.NONE)
    private volatile List<AntiRollAxle> antiRollAxles = List.of();

    private final PIDController driftingPD;
    /** 物理线程独占的转向辅助姿态与力向量暂存。 */
    @Getter(AccessLevel.NONE)
    private final Vector3f steeringAssistForce = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Quaternion steeringAssistRotation = new Quaternion();
    /** 物理线程独占的防倾杆施力暂存对象，避免 100 Hz 热路径分配。 */
    @Getter(AccessLevel.NONE)
    private final Quaternion arbRot = new Quaternion();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbChassisUp = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbAxisL = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbAxisR = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbOffsetL = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbOffsetR = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbPivot = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbRelAL = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbRelAR = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbVelA = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbVelB = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbOmega = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbCross = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Vector3f arbForce = new Vector3f();
    @Getter(AccessLevel.NONE)
    private final Matrix3f arbInvInertiaAL = new Matrix3f();
    @Getter(AccessLevel.NONE)
    private final Matrix3f arbInvInertiaAR = new Matrix3f();
    private static final Matrix3f ZERO_MATRIX = new Matrix3f(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f);
    @Getter(AccessLevel.NONE)
    private CarDriveDiagnostics driveDiagnostics;
    @Getter(AccessLevel.NONE)
    private float appliedAssistSide;
    /**
     * 漂移角，弧度制
     */
    public float driftRad = 0.0f;
    public boolean drifting = false;
    private final float DRIFT_START_RAD = SparkMathKt.toRadians(5.0f);
    private final float DRIFT_END_RAD = SparkMathKt.toRadians(3.0f);
    /**
     * 漂移控制与一般控制的融合权重，0为纯原生控制，1为漂移接管
     */
    protected float driftWeight = 0;
    /**
     * 漂移转向输入，弧度制
     */
    private float driftControl = 0;

    /** 当前车体局部 Y 轴角速度，由 onGroundControlBegin 读取 */
    protected float bodyYawRate = 0f;

    /**
     * 根据已装配车轮几何位置自动计算的转向中心，用于阿克曼转向和漂移判断。
     * <p>有非转向轮时取它们的平均位置；全是转向轮时取全部轮的平均位置（例如八轮全转的装甲车）；
     * 全是转向轮但挤在一根轴上时退回宿主子零件质心（见 {@link #recalculateSteeringCenter()}）。</p>
     */
    protected volatile Vec3 computedSteeringCenter = Vec3.ZERO;

    /**
     * 判定「转向轮全挤在同一根轴上」的最大纵向偏移（格），量的是每根轴到它们均值的距离。
     * <p>这种布局没有第二根轴可以定出转向中心，{@link #ackermannSteering} 的纵向距离恒为 0、
     * 转角恒为 0，车能开能刹却打不动方向。{@code checkContent} 第 14 条用的是同一个量与同一个阈值，
     * 只是那边量的是模型定位器。</p>
     */
    private static final float MIN_STEER_AXLE_DEVIATION = 0.5f;

    public CarControllerSubsystem(ISubsystemHost owner, String name, CarControllerSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        this.driftingPD = new PIDController(1.5, 0.01, 0.1, 1.0 / getPhysicsLevel().getTps(), -1, 1);
        // 输入频道在一次构造期内不变：内容包那几条按声明序在前，AI 驾驶线追加在末位。
        // 逐物理步重建列表会让 100 Hz 的输入读取每步都分配一次。
        List<String> keys = new ArrayList<>(attr.staticAttribute.getControlInputKeys());
        keys.add(AUTOPILOT_MOVE);
        this.controlInputKeys = List.copyOf(keys);
    }

    @Override
    protected void onGroundControlBegin() {
        Vector3f localVel = getOwner().getSubPart().getLinearVelocityLocal();
        this.driftRad = (float) Math.atan2(localVel.x, Math.abs(localVel.z) + 0.1f);
        this.bodyYawRate = getOwner().getSubPart().body.getAngularVelocityLocal(null).y;

        if (drifting && Math.abs(driftRad) < DRIFT_END_RAD) {
            drifting = false;
        } else if (!drifting && Math.abs(driftRad) > DRIFT_START_RAD && speed > 0) {
            drifting = true;
        }
        if (!ControlPreference.shouldDriftAssist(this)) {
            driftWeight = 0.0f;
        } else if (actualHandBrake > 0.5f && localVel.lengthSquared() > 4) {
            driftWeight = 1.0f;
        } else if (drifting && localVel.lengthSquared() > 4) {
            driftWeight = 1.0f;
        } else {
            driftWeight = 0.0f;
        }
    }

    /**
     * 更新漂移控制量，并在正常转向时计算和施加辅助力。
     * <p>物理线程：由基类在本步输入平滑完成后、控制信号分发前调用；没有驾驶输入时不执行控制。</p>
     */
    @Override
    protected void onGroundControlAfterInput() {
        if (this.moveInput != null) {
            float maxDriftAngularVelocity = attr.staticAttribute.getMaxDriftAngularVelocityAtSpeed(Math.abs(speed))
                    * (float) Math.PI / 180f;
            if (driftWeight > 1e-4) {
                driftControl = (float) driftingPD.step(actualSteering * maxDriftAngularVelocity, bodyYawRate);
            } else {
                driftControl = 0.0f;
                driftingPD.resetError();
            }
            applySteeringAssist();
        }
        applyAntiRollBar();
    }

    /**
     * 物理线程：按同轴左右车轮的悬挂压缩差和相对垂向速度施加成对的反向防倾转移力。
     * <p>作为被动机械扭杆模型，有无驾驶输入均可生效；任一端拆离、锁死 Y 轴、或全部刚体处于休眠态时跳过，
     * 不会凭空唤醒静置车辆。</p>
     */
    private void applyAntiRollBar() {
        float stiffnessRatio = attr.staticAttribute.getAntiRollStiffnessRatio();
        float dampingRatio = attr.staticAttribute.getAntiRollDampingRatio();
        if ((!(stiffnessRatio > 0f) && !(dampingRatio > 0f)) || getLevel().isClientSide()) return;

        List<AntiRollAxle> axles = antiRollAxles;
        if (axles.isEmpty()) return;

        var chassis = getSubPart();
        if (!(chassis.part.assembly instanceof VehicleCore vehicle)
                || vehicle.isRemoved || vehicle.isWaitingForTerrain()) return;

        float tps = getPhysicsLevel().getTps();
        if (!(tps > 0f)) return;
        float dt = 1f / tps;

        chassis.body.getPhysicsRotation(arbRot);
        MyQuaternion.rotate(arbRot, Vector3f.UNIT_Y, arbChassisUp);

        for (AntiRollAxle axle : axles) {
            if (axle.left().isDestroyed() || axle.right().isDestroyed()) continue;
            AdvancedConnector connL = axle.left().connector;
            AdvancedConnector connR = axle.right().connector;
            if (connL == null || connR == null || connL.joint == null || connR.joint == null
                    || connL.attachedConnector == null || connR.attachedConnector == null) continue;
            if (connL.subPart.part.assembly != vehicle || connR.subPart.part.assembly != vehicle) continue;

            New6Dof jointL = connL.joint;
            New6Dof jointR = connR.joint;
            if (isYAxisLocked(jointL) || isYAxisLocked(jointR)) continue;

            PhysicsRigidBody bodyAL = jointL.getBodyA();
            PhysicsRigidBody bodyBL = jointL.getBodyB();
            PhysicsRigidBody bodyAR = jointR.getBodyA();
            PhysicsRigidBody bodyBR = jointR.getBodyB();
            if (bodyAL == null || bodyBL == null || bodyAR == null || bodyBR == null) continue;
            if (!bodyAL.isInWorld() || !bodyBL.isInWorld() || !bodyAR.isInWorld() || !bodyBR.isInWorld()) continue;
            if (!bodyAL.isDynamic() || !bodyBL.isDynamic() || !bodyAR.isDynamic() || !bodyBR.isDynamic()) continue;
            if (!bodyAL.isActive() && !bodyBL.isActive() && !bodyAR.isActive() && !bodyBR.isActive()) continue;

            float kL = jointL.get(MotorParam.Stiffness, 1);
            float kR = jointR.get(MotorParam.Stiffness, 1);
            float dL = jointL.get(MotorParam.Damping, 1);
            float dR = jointR.get(MotorParam.Damping, 1);
            if (!(Math.min(kL, kR) > 0f && stiffnessRatio > 0f)
                    && !(Math.min(dL, dR) > 0f && dampingRatio > 0f)) continue;

            jointL.getAxis(1, arbAxisL);
            jointR.getAxis(1, arbAxisR);
            float signL = arbAxisL.dot(arbChassisUp) >= 0f ? 1f : -1f;
            float signR = arbAxisR.dot(arbChassisUp) >= 0f ? 1f : -1f;
            if (signL < 0f) arbAxisL.negateLocal();
            if (signR < 0f) arbAxisR.negateLocal();

            jointL.getPivotOffset(arbOffsetL);
            jointR.getPivotOffset(arbOffsetR);
            float dispL = signL * (clampYOffset(jointL, arbOffsetL.y) - jointL.get(MotorParam.Equilibrium, 1));
            float dispR = signR * (clampYOffset(jointR, arbOffsetR.y) - jointR.get(MotorParam.Equilibrium, 1));

            worldPivotOffset(bodyAL, jointL.getPivotA(arbPivot), arbRelAL);
            worldPivotOffset(bodyAR, jointR.getPivotA(arbPivot), arbRelAR);

            float velL = relativeVelocityAlongAxis(bodyAL, arbRelAL, bodyBL, arbAxisL);
            float velR = relativeVelocityAlongAxis(bodyAR, arbRelAR, bodyBR, arbAxisR);

            bodyAL.getInverseInertiaWorld(arbInvInertiaAL);
            bodyAR.getInverseInertiaWorld(arbInvInertiaAR);
            float pairInvMass = AntiRollBar.pairInverseMass(
                    bodyAL == bodyAR,
                    inverseMass(bodyAL), inverseMass(bodyBL),
                    inverseMass(bodyAR), inverseMass(bodyBR),
                    arbInvInertiaAL, ZERO_MATRIX,
                    arbInvInertiaAR, ZERO_MATRIX,
                    arbRelAL, Vector3f.ZERO, arbRelAR, Vector3f.ZERO,
                    arbAxisL, arbAxisR
            );

            float force = AntiRollBar.computeForce(
                    dispL, dispR, velL, velR,
                    kL, kR, dL, dR,
                    stiffnessRatio, dampingRatio,
                    pairInvMass, dt
            );
            if (force == 0f) continue;

            // 车架侧施在连接点（产生绕局部 Z 的抗侧倾恢复力矩），车轮侧施在质心（避免偏心轮毂连接点产生寄生 zr 歪轮力矩）。
            arbForce.set(arbAxisL).multLocal(force);
            bodyAL.applyForce(arbForce, arbRelAL);
            arbForce.negateLocal();
            bodyBL.applyCentralForce(arbForce);

            arbForce.set(arbAxisR).multLocal(-force);
            bodyAR.applyForce(arbForce, arbRelAR);
            arbForce.negateLocal();
            bodyBR.applyCentralForce(arbForce);
        }
    }

    private static float inverseMass(PhysicsRigidBody body) {
        float mass = body.getMass();
        return Float.isFinite(mass) && mass > 0f ? 1f / mass : 0f;
    }

    private static boolean isYAxisLocked(New6Dof joint) {
        float lower = joint.get(MotorParam.LowerLimit, 1);
        float upper = joint.get(MotorParam.UpperLimit, 1);
        return Float.isFinite(lower) && lower == upper;
    }

    private static float clampYOffset(New6Dof joint, float rawY) {
        float lower = joint.get(MotorParam.LowerLimit, 1);
        float upper = joint.get(MotorParam.UpperLimit, 1);
        if (Float.isFinite(lower) && Float.isFinite(upper) && lower < upper) {
            return Math.clamp(rawY, lower, upper);
        }
        return rawY;
    }

    private void worldPivotOffset(PhysicsRigidBody body, Vector3f localPivot, Vector3f store) {
        body.getPhysicsRotation(arbRot);
        MyQuaternion.rotate(arbRot, localPivot, store);
    }

    private float relativeVelocityAlongAxis(
            PhysicsRigidBody bodyA, Vector3f relA,
            PhysicsRigidBody bodyB,
            Vector3f unitAxis
    ) {
        bodyA.getLinearVelocity(arbVelA);
        bodyA.getAngularVelocity(arbOmega);
        arbOmega.cross(relA, arbCross);
        arbVelA.addLocal(arbCross);

        bodyB.getLinearVelocity(arbVelB);
        return arbVelB.subtractLocal(arbVelA).dot(unitAxis);
    }

    /**
     * 在车控附着的刚体质心施加本物理步的转向辅助力。
     * <p>只在服务端物理线程、正常转向、有驾驶输入且至少一个已绑定车轮具有上一物理步的轮面支撑时执行。
     * 辅助倍率非正、无转向输入、车速为零、手刹制动、漂移接管、等待地形或刚体未入世时跳过。</p>
     * <p>力的大小以宿主刚体实时质量与车体局部前向速度计算，方向沿宿主刚体的局部侧向轴；
     * 每步至多施加一次中央力，不按轮数叠加，也不直接修改速度或姿态。</p>
     * 力的计算由 {@link SteeringAssist#calculateForce(float, float, float, float, Quaternion, Vector3f)} 完成。
     * 录制期间只记实际施加的力，正值表示沿刚体局部右侧施力。
     */
    private void applySteeringAssist() {
        float multiplier = attr.staticAttribute.steeringAssistMultiplier;
        if (!(multiplier > 0f) || getLevel().isClientSide() || actualSteering == 0f
                || driftWeight > 0f || handBrake || actualHandBrake > 0.1f || speed == 0f) return;

        var chassis = getSubPart();
        var body = chassis.body;
        if (!(chassis.part.assembly instanceof VehicleCore vehicle) || vehicle.isRemoved || vehicle.isWaitingForTerrain()
                || !body.isInWorld() || body.isKinematic()) return;

        for (WheelDriverSubsystem wheel : wheels.keySet()) {
            // 支撑必须来自本装配体内已绑定的车轮；任一合格轮面即可满足接地条件。
            if (wheel.getSubPart().part.assembly != vehicle || !wheel.hasGroundSupport()) continue;
            body.getPhysicsRotation(steeringAssistRotation);
            if (SteeringAssist.calculateForce(multiplier, body.getMass(), speed,
                    getSteeringRadius(actualSteering), steeringAssistRotation, steeringAssistForce)) {
                body.applyCentralForce(steeringAssistForce);
                if (isTelemetryActive()) {
                    appliedAssistSide = Math.copySign(steeringAssistForce.length(), -actualSteering);
                }
            }
            return;
        }
    }

    @Override
    protected void onActuatorDiscovered(ISignalSender sender, String channel) {
        if (sender instanceof WheelDriverSubsystem wheel) {
            pendingWheels.put(wheel, channel);
        }
    }

    @Override
    protected void clearActuatorBindings() {
        super.clearActuatorBindings();
        pendingWheels.clear();
        wheels = Map.of();
        antiRollAxles = List.of();
    }

    @Override
    protected void onHandShakeComplete() {
        wheels = Collections.unmodifiableMap(new LinkedHashMap<>(pendingWheels));
        recalculateSteeringCenter();
    }

    /**
     * 根据已装配车轮的关节枢轴位置自动计算转向中心。<br>
     * 遍历所有受控车轮驱动子系统，读取关节 Y 轴旋转限位以区分转向/非转向轮：
     * 有非转向轮时取它们的枢轴均值（常规车即后轴，X 自然落在左右对称中心）；
     * 全是转向轮时取全部车轮的枢轴均值（八轮全转的装甲车绕车心转向，后四轮随之反打）；
     * 全是转向轮、且每根轴到它们均值的纵向偏移都不足 {@link #MIN_STEER_AXLE_DEVIATION} 格时，
     * 没有第二根轴可用，退回宿主子零件质心——刚体局部原点就是质心（{@code SubPartAttr} 建碰撞形状时
     * 按 {@code mass_center} 定位器或子形状均值把它移到原点），也就是这个零件在模型里的几何中心。
     * 这一档同时打一条 WARN：纵向距离只剩「轴心到车心」，转弯半径约为型号标定值的两倍。
     */
    protected void recalculateSteeringCenter() {
        float sumNonSteerX = 0, sumNonSteerZ = 0;
        int nonSteerCount = 0;
        float sumAllX = 0, sumAllZ = 0;
        int allCount = 0;
        float minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;

        var carBody = getOwner().getSubPart().body;

        List<WheelDriverSubsystem> indexedWheels = new ArrayList<>();
        List<AntiRollBar.WheelStation> wheelStations = new ArrayList<>();

        for (WheelDriverSubsystem wheel : getWheels().keySet()) {
            if (wheel.connector == null || wheel.connector.joint == null) continue;

            New6Dof joint = wheel.connector.joint;
            Vector3f pivotLocal = new Vector3f();
            if (wheel.connector.subPart.body == joint.getBodyA()) {
                joint.getPivotA(pivotLocal);
            } else {
                joint.getPivotB(pivotLocal);
            }
            // 统一转换到车控子系统的刚体局部坐标系，确保不同 SubPart 上的车轮在同一空间内对比
            Vector3f worldPivot = MMMath.relPointWorldPos(pivotLocal, wheel.connector.subPart.body);
            Vector3f carLocalPivot = MMMath.worldPointLocalPos(worldPivot, carBody);
            wheelStations.add(new AntiRollBar.WheelStation(indexedWheels.size(), carLocalPivot.x, carLocalPivot.z));
            indexedWheels.add(wheel);

            // 检查 Y 轴旋转自由度范围判断是否为转向轮（带 1e-4 容差）
            double lowerYr = joint.get(MotorParam.LowerLimit, 4);
            double upperYr = joint.get(MotorParam.UpperLimit, 4);
            boolean isSteering = Math.abs(upperYr - lowerYr) > 1e-4;

            if (!isSteering) {
                sumNonSteerX += carLocalPivot.x;
                sumNonSteerZ += carLocalPivot.z;
                nonSteerCount++;
            }
            sumAllX += carLocalPivot.x;
            sumAllZ += carLocalPivot.z;
            allCount++;
            minZ = Math.min(minZ, carLocalPivot.z);
            maxZ = Math.max(maxZ, carLocalPivot.z);
        }

        float avgX, avgZ;
        if (nonSteerCount > 0) {
            avgX = sumNonSteerX / nonSteerCount;
            avgZ = sumNonSteerZ / nonSteerCount;
        } else if (allCount > 0) {
            float meanZ = sumAllZ / allCount;
            float deviation = Math.max(Math.abs(minZ - meanZ), Math.abs(maxZ - meanZ));
            if (deviation >= MIN_STEER_AXLE_DEVIATION) {
                avgX = sumAllX / allCount;
                avgZ = meanZ;
            } else {
                // 全轮转向却挤在一根轴上：转向中心退回宿主子零件质心，即刚体局部原点，
                // 投影到车体局部坐标系后它就是 (0,0,0)。
                MachineMax.LOGGER.warn(
                        "车控 {} 绑定的 {} 个轮驱动全是转向轮，最外侧轴只偏离它们的均值 {} 格，"
                                + "定不出转向中心，改以宿主零件质心为转向中心。这种布局通常是漏装了后轮驱动"
                                + "（后轮即使不驱动，也要提供制动与转向基准）",
                        getName(), allCount, String.format(Locale.ROOT, "%.2f", deviation));
                avgX = 0;
                avgZ = 0;
            }
        } else {
            // 一个受控车轮都没有（握手前、或底盘上没装轮驱动）：同样只有宿主子零件质心可用。
            avgX = 0;
            avgZ = 0;
        }

        this.computedSteeringCenter = new Vec3(avgX, 0, avgZ);
        List<AntiRollBar.AxlePair> paired = AntiRollBar.pairAxles(
                wheelStations,
                AntiRollBar.DEFAULT_AXLE_Z_TOLERANCE,
                AntiRollBar.DEFAULT_MIN_HALF_TRACK
        );
        List<AntiRollAxle> rebuiltAxles = new ArrayList<>(paired.size());
        for (AntiRollBar.AxlePair pair : paired) {
            rebuiltAxles.add(new AntiRollAxle(
                    indexedWheels.get(pair.leftIndex()),
                    indexedWheels.get(pair.rightIndex())
            ));
        }
        this.antiRollAxles = List.copyOf(rebuiltAxles);
    }

    /**
     * 物理线程：按本轮绑定快照向各轮下发转向与制动指令，并为录制保留车控发出的请求角。
     * 请求角取自分发点，尚未经过轮驱动端的伺服执行和机械限位。
     */
    @Override
    protected void distributeDriveControl() {
        var bindings = wheels;
        // 请求记录与控制分发共用这份快照，避免中途换绑时错配请求和车轮。
        if (driveDiagnostics != null) driveDiagnostics.beginRequests(bindings);
        for (Map.Entry<WheelDriverSubsystem, String> entry : bindings.entrySet()) {
            String channel = entry.getValue();
            WheelDriverSubsystem wheel = entry.getKey();
            if (wheel.connector.joint != null) {
                float steeringInput = steering(actualSteering, wheel.connector);
                if (driveDiagnostics != null) driveDiagnostics.recordRequest(wheel, steeringInput);
                // 漂移差动制动偏置：叠加到驾驶员刹车后走 ABS
                float driftBrakeBias = calculateDriftBrakeBias(wheel, getWheelCarLocalPivot(wheel));
                float effectiveBrake = calculateEffectiveBrake(wheel,
                        Math.clamp(actualBrake + driftBrakeBias, 0f, 1f));
                sendSignalToTarget(channel, SignalPins.WHEEL_CONTROL, wheel,
                        new WheelControlSignal(effectiveBrake, actualHandBrake, steeringInput));
            }
        }
    }

    protected float steering(float steeringInput, AdvancedConnector wheelDrive) {
        if (driftWeight <= 0f) {
            return ackermannSteering(steeringInput, wheelDrive);
        }
        return (1 - driftWeight) * ackermannSteering(steeringInput, wheelDrive)
                + driftWeight * driftSteering(wheelDrive);
    }

    /**
     * 主线程：提供汽车逐轮伴随表的完整列头，顺序与求解后的逐轮样本一致。
     *
     * @return 含步号、轮角、滑移代理与接触冲量的 CSV 表头，不含换行
     */
    @Override
    protected String telemetryWheelHeader() {
        return CarDriveDiagnostics.WHEEL_HEADER;
    }

    /**
     * 主线程：提供整车表的汽车专用诊断列，顺序与求解前追加的数值一致。
     *
     * @return 以逗号开头的车身诊断列名，不含换行
     */
    @Override
    protected String telemetryExtraColumns() {
        return CarDriveDiagnostics.CAR_COLUMNS;
    }

    /**
     * 物理线程：在父类处理输入和采样前，为本步初始化转向请求缓存与辅助力读数。
     * 未开录时不创建诊断对象。
     */
    @Override
    public void onPrePhysicsTick() {
        appliedAssistSide = 0f;
        DriveTelemetry recorder = currentTelemetry();
        if (recorder != null && driveDiagnostics == null) driveDiagnostics = new CarDriveDiagnostics();
        if (driveDiagnostics != null) driveDiagnostics.beginStep(recorder, wheels);
        super.onPrePhysicsTick();
    }

    /**
     * 物理线程：在控制分发后、求解前记录车身诊断量，供同一步的逐轮样本配对。
     * 无有效转向时名义半径记为 {@code NaN}；加速度配置值即使在关闭高速转向限制时也照常记录。
     *
     * @param row 正在构造的整车 CSV 行，追加列含前导逗号
     * @param recorder 本行整车数据将写入的录制句柄
     * @param dt 名义物理步长（s），须大于 0
     */
    @Override
    protected void appendTelemetrySample(StringBuilder row, DriveTelemetry recorder, float dt) {
        // 主线程也可能在步首之后开录，此时只补建采样对象，不补记已发出的转向请求。
        if (driveDiagnostics == null) driveDiagnostics = new CarDriveDiagnostics();
        boolean driving = isActive() && moveInput != null;
        float radius = driving && actualSteering != 0f ? getSteeringRadius(actualSteering) : Float.NaN;
        float accelSetting = attr.staticAttribute.getLateralAccelerationAtSpeed(speed);
        driveDiagnostics.preStep(this, recorder, dt, row, radius, accelSetting, appliedAssistSide);
    }

    /**
     * 物理线程：让父类推进步号后，读取刚求解完成的轮角与接触冲量。
     * 录制已停止时释放诊断缓存，不扫描碰撞流形。
     */
    @Override
    public void onPostPhysicsTick() {
        super.onPostPhysicsTick();
        if (driveDiagnostics == null) return;
        DriveTelemetry recorder = currentTelemetry();
        if (recorder == null) {
            driveDiagnostics.stop();
            driveDiagnostics = null;
        }
        else driveDiagnostics.postStep(this, recorder);
    }

    /**
     * 按转向中心、车轮关节枢轴位置及期望半径计算单轮的阿克曼转向角。
     * <p>物理线程：正常转向时生成车轮伺服目标；与转向辅助共用 {@link #getSteeringRadius(float)}。</p>
     *
     * @param steeringInput 平滑后的无量纲转向输入，通常在 [-1, 1] 内，正值为左转、负值为右转
     * @param wheelDrive 目标车轮的驱动连接点，须持有有效关节
     * @return 该车轮的期望关节转角（rad）；转向输入为零时返回 0
     */
    protected float ackermannSteering(float steeringInput, AdvancedConnector wheelDrive) {
        New6Dof joint = wheelDrive.joint;
        Vector3f pivot = new Vector3f();
        if (wheelDrive.subPart.body == joint.getBodyA()) {
            joint.getPivotA(pivot);
        } else {
            joint.getPivotB(pivot);
        }
        if (steeringInput == 0) {
            return 0;
        } else {
            return AckermannSteering.wheelAngle(getSteeringRadius(steeringInput),
                    pivot.x - computedSteeringCenter.x, pivot.z - computedSteeringCenter.z);
        }
    }

    /**
     * 计算阿克曼转向与转向辅助共用的带符号期望半径。
     * <p>物理线程：按驾驶员的高速转向限制设置选择速度相关的半径或型号的最小半径，
     * 再除以本步转向输入；输入幅度越小，期望转弯越缓。</p>
     *
     * @param steeringInput 平滑后的无量纲非零转向输入，正值为左转、负值为右转
     * @return 期望转向半径（m），正常配置下左转为正、右转为负；非实际测得的轨迹半径
     */
    private float getSteeringRadius(float steeringInput) {
        float baseRadius = ControlPreference.shouldLimitSpeedTurning(this)
                ? attr.staticAttribute.getSteeringRadiusAtSpeed(speed)
                : attr.staticAttribute.getMinSteeringRadius();
        return baseRadius / steeringInput;
    }

    /**
     * 漂移模式下自动反打方向，并使用PD控制器逼近目标角速度，仅前轮转向
     *
     * @return 轮胎转向角度，以弧度为单位
     */
    protected float driftSteering(AdvancedConnector wheelDrive) {
        New6Dof joint = wheelDrive.joint;
        Vector3f pivot = new Vector3f();
        if (wheelDrive.subPart.body == joint.getBodyA()) {
            joint.getPivotA(pivot);
        } else {
            joint.getPivotB(pivot);
        }
        return pivot.z <= computedSteeringCenter.z ? 0.5f * driftRad - driftControl : 0;
    }

    @Override
    protected List<String> getControlInputKeys() {
        return controlInputKeys;
    }

    @Override
    protected Map<String, List<String>> getControlOutputTargets() {
        return attr.getControlOutputTargets();
    }

    @Override
    protected Map<String, List<String>> getSpeedOutputTargets() {
        return attr.getSpeedOutputTargets();
    }

    @Override
    protected Map<String, List<String>> getThrottleOutputTargets() {
        return attr.getThrottleOutputTargets();
    }

    @Override
    protected Map<String, List<String>> getSteeringOutputTargets() {
        return attr.getSteeringOutputTargets();
    }

    @Override
    protected Map<String, List<String>> getBrakeOutputTargets() {
        return attr.getBrakeOutputTargets();
    }

    @Override
    protected Map<String, List<String>> getHandbrakeOutputTargets() {
        return attr.getHandbrakeOutputTargets();
    }

    @Override
    protected HandBrakeSoundAttr getHandBrakeSounds() {
        return getAttr().getStaticAttribute().getSounds();
    }

    @Override
    public boolean isAutoHandBrakeEnabled() {
        return attr.staticAttribute.isAutoHandBrake();
    }

    @Override
    public boolean isManualGearShift() {
        return attr.staticAttribute.isManualGearShift();
    }

    /**
     * 公开车控的四项座舱读数，供 MoLang {@code local.subsystem_value} 按本件实例读取。
     * <p>
     * 字段与数值口径见 {@link AbstractGroundControllerSubsystem.ControlSample}：转向是表现转向量
     * （无驾驶输入时回中）、油门是踏板开度绝对值、制动是平滑后的行车制动力、车速是车身纵向速度。
     * 需要实际轮角时读车轮连接点的关节角，那是执行后的机械量，不是这里的请求量。
     * <p>
     * <b>调用线程：</b>主线程或物理线程，只读已发布样本。
     *
     * @param field 精确小写字段键：{@code steering}／{@code throttle}／{@code brake}／{@code speed}
     * @return 读数；不是这四项之一时交给父类按无读数处理
     */
    @Override
    protected double readPresentationValue(String field) {
        return switch (field) {
            case "steering" -> presentationSteering();
            case "throttle" -> presentationThrottle();
            case "brake" -> presentationBrake();
            case "speed" -> presentationSpeed();
            default -> super.readPresentationValue(field);
        };
    }

    /**
     * 物理线程：有有效接地速度时才按本轮的制动滑移调整脚刹指令；手刹独立下发。
     *
     * @param wheel 轮胎驱动子系统，提供轮面支撑与 ABS 配置
     * @param rawBrake 进入 ABS 前的脚刹指令（含差动制动偏置，范围 [0, 1]）
     * @return 发给该轮的脚刹指令，范围 [0, 1]
     */
    protected float calculateEffectiveBrake(WheelDriverSubsystem wheel, float rawBrake) {
        var wheelAttr = wheel.attr.staticAttribute;
        boolean enabled = wheelAttr.isAbsEnabled();
        boolean recording = driveDiagnostics != null && driveDiagnostics.isCapturingRequests();
        var motion = ((enabled && rawBrake > 0f) || recording) ? wheel.supportedWheelMotion() : null;
        float slip = motion == null ? Float.NaN : motion.brakingSlipRatio();
        float effective = enabled ? DynamicUtil.brakeAfterAbs(rawBrake, slip, wheelAttr.getAbsTargetSlipRatio()) : rawBrake;
        if (recording) driveDiagnostics.recordBrake(wheel, enabled, motion, slip, rawBrake, effective);
        return effective;
    }

    /**
     * 获取轮子关节在车体局部坐标系下的枢轴位置。
     */
    Vector3f getWheelCarLocalPivot(WheelDriverSubsystem wheel) {
        New6Dof joint = wheel.connector.joint;
        Vector3f pivotLocal = new Vector3f();
        if (wheel.connector.subPart.body == joint.getBodyA()) {
            joint.getPivotA(pivotLocal);
        } else {
            joint.getPivotB(pivotLocal);
        }
        Vector3f worldPivot = MMMath.relPointWorldPos(pivotLocal, wheel.connector.subPart.body);
        return MMMath.worldPointLocalPos(worldPivot, getOwner().getSubPart().body);
    }

    /**
     * 计算漂移差动制动的刹车偏置量。
     */
    private float calculateDriftBrakeBias(WheelDriverSubsystem wheel, Vector3f carLocalPivot) {
        if (driftWeight <= 1e-4f || Math.abs(driftRad) <= 0.05f) {
            return 0f;
        }

        boolean isFront = carLocalPivot.z <= computedSteeringCenter.z;
        boolean isOuter = Math.signum(carLocalPivot.x) == Math.signum(driftRad);

        float driftIntensity = driftWeight * Math.abs(driftRad) / (float) Math.PI;

        if (isFront && isOuter) {
            return driftIntensity * attr.staticAttribute.getDriftFrontOuterBrakeGain();
        } else if (!isFront && !isOuter) {
            return driftIntensity * attr.staticAttribute.getDriftRearInnerBrakeGain();
        }
        return 0f;
    }

}
