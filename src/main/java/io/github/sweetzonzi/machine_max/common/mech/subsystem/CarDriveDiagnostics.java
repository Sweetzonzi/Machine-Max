package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.physics.body.ManifoldPoint;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import com.jme3.bullet.SolverMode;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreference;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionHandler;
import io.github.sweetzonzi.machine_max.util.QueuedCsvWriter;
import io.github.sweetzonzi.machine_max.util.mechanic.DynamicUtil.WheelContactMotion;
import jme3utilities.math.MyQuaternion;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 汽车行车遥测：求解前记录车身与转向请求，求解后记录实际轮角与轮面支撑冲量。
 * 两份表以同一物理步编号配对。仅由服务端物理线程使用，不修改控制信号、刚体或求解器状态。
 */
final class CarDriveDiagnostics {
    static final String CAR_COLUMNS = ",step,step_s,input_steer,speed_turning_limit,drift_assist_enabled,drift_weight,"
            + "controller_drift_deg,base_lat_accel_mps2,steer_center_x_m,steer_center_z_m,nominal_radius_m,"
            + "nominal_yaw_radps,live_yaw_radps,live_forward_mps,actual_lat_accel_mps2,body_up_y,assist_side_n,assist_multiplier";
    static final String WHEEL_HEADER = "step,wheel,driver_host,pivot_x_m,pivot_z_m,requested_deg,servo_target_deg,"
            + "actual_deg,limit_lo_deg,limit_hi_deg,servo_enabled,servo_speed_degps,servo_torque_cap_nm,rolling_radps,radius_m,"
            + "center_forward_mps,center_side_mps,center_slip_deg,rolling_slip_proxy,support_points,"
            + "normal_impulse_ns,tangent_impulse_abs_sum_ns,cap_weighted_mu,max_contact_usage,curve_contact_points,"
            + "curve_slip_angle_deg,curve_slip_angle_abs_max_deg,curve_slip_speed_mps,curve_slip_forward_mps,"
            + "curve_slip_side_mps,slip_ratio,curve_mu_longitudinal,curve_mu_lateral,curve_mu_effective,"
            + "body_friction,block_friction,wet_factor,curve_center_forward_mps,curve_rolling_forward_mps,"
            + "abs_enabled,abs_center_forward_mps,abs_rolling_forward_mps,abs_braking_slip,brake_pre_abs,brake_post_abs,abs_active";

    private final Quaternion rotation = new Quaternion();
    private final Vector3f velocity = new Vector3f();
    private final Vector3f previousVelocity = new Vector3f();
    private final Vector3f right = new Vector3f();
    private final Vector3f up = new Vector3f();
    private final Vector3f angular = new Vector3f();
    private final Vector3f angles = new Vector3f();
    private final Map<Long, ContactTotals> byBody = new HashMap<>();
    private final List<SubPart> surfaces = new ArrayList<>();

    private DriveTelemetry previousRecorder;
    private DriveTelemetry requestRecorder;
    private int previousStep;
    private Map<WheelDriverSubsystem, String> wheelsForStep = Map.of();
    private final Map<WheelDriverSubsystem, Float> requests = new HashMap<>();
    private final Map<WheelDriverSubsystem, BrakeRequest> brakes = new HashMap<>();

    private record BrakeRequest(boolean enabled, float forward, float rolling, float slip, float raw, float effective) {
        private static final BrakeRequest MISSING = new BrakeRequest(false, Float.NaN, Float.NaN, Float.NaN,
                Float.NaN, Float.NaN);
    }

    /**
     * 物理线程：在求解前锁定本步录制会话，清空上一轮转向请求。
     *
     * @param recorder 本步开始时的录制句柄；未录制时为 {@code null}，不保存转向请求
     * @param bindings 已发布的车轮与控制频道绑定快照，可以为空
     */
    void beginStep(DriveTelemetry recorder, Map<WheelDriverSubsystem, String> bindings) {
        requestRecorder = recorder;
        beginRequests(bindings);
        setWheelFrictionTelemetryEnabled(bindings, recorder != null);
    }

    /**
     * 物理线程：按录制状态控制本步轮胎接触样本采集，并在关闭时释放旧样本。
     *
     * @param bindings 本步车轮与控制频道的绑定快照
     * @param enabled 本步是否采集轮胎摩擦遥测
     */
    private static void setWheelFrictionTelemetryEnabled(Map<WheelDriverSubsystem, String> bindings,
                                                          boolean enabled) {
        for (WheelDriverSubsystem wheel : bindings.keySet()) {
            wheel.forEachWheelSurfaceBody(surface ->
                    surface.collisionHandler.beginWheelFrictionTelemetryStep(enabled));
        }
    }

    /**
     * 物理线程：结束逐轮遥测采集，供停录后释放接触缓存。
     */
    void stop() {
        setWheelFrictionTelemetryEnabled(wheelsForStep, false);
        requestRecorder = null;
        byBody.clear();
        requests.clear();
        brakes.clear();
        wheelsForStep = Map.of();
    }

    /**
     * 物理线程：重置转向请求缓存，并保存这批请求所对应的车轮快照，供求解后配对。
     *
     * @param bindings 与本批控制分发一致的车轮绑定快照，可以为空
     */
    void beginRequests(Map<WheelDriverSubsystem, String> bindings) {
        wheelsForStep = bindings;
        requests.clear();
        brakes.clear();
    }

    /**
     * 物理线程：有录制会话时保存车控发给指定车轮的转角；同轮多次写入只保留末值。
     *
     * @param wheel 接收控制信号的车轮驱动器
     * @param angle 车控请求角（rad），尚未经过伺服执行或机械限位
     */
    void recordRequest(WheelDriverSubsystem wheel, float angle) {
        if (requestRecorder != null) requests.put(wheel, angle);
    }

    /** @return 物理线程是否正在为当前步收集逐轮控制请求 */
    boolean isCapturingRequests() {
        return requestRecorder != null;
    }

    /**
     * 物理线程：保存本步制动指令与 ABS 所用的逐轮速度，不从求解后速度反推。
     *
     * @param wheel 本次接收制动指令的轮组
     * @param enabled 该轮是否配置 ABS
     * @param motion 采自上一完成步支撑几何的当前分速；无有效接触时为 {@code null}
     * @param slip 制动滑移率，低速或缺接触为 {@code NaN}
     * @param raw 进入 ABS 前的脚刹指令，范围 [0, 1]
     * @param effective 下发的脚刹指令，范围 [0, 1]
     */
    void recordBrake(WheelDriverSubsystem wheel, boolean enabled, WheelContactMotion motion, float slip,
                     float raw, float effective) {
        if (requestRecorder == null) return;
        brakes.put(wheel, new BrakeRequest(enabled, motion == null ? Float.NaN : motion.centerForwardMps(),
                motion == null ? Float.NaN : motion.rollingForwardMps(), slip, raw, effective));
    }

    /**
     * 物理线程：在控制信号分发后、刚体求解前追加车身诊断列，并保留求解后配对所需的编号和速度。
     * 横向加速度来自上一个求解步；直行、漂移介入等没有适用几何参考的情况不报告名义偏航角速度。
     *
     * @param car 本步采样的汽车控制器
     * @param recorder 这行整车样本所属的录制句柄
     * @param dt 名义物理步长（s），须大于 0
     * @param row 正在构造的整车 CSV 行，追加列含前导逗号
     * @param radius 有符号的名义转向半径（m）；没有有效转向请求时为 {@code NaN}
     * @param accelerationSetting 当前车速对应的横向加速度配置值（m/s²），不代表限制已启用
     * @param assistSide 本步实际施加的局部侧向辅助力（N），右为正，未施力为 0
     */
    void preStep(CarControllerSubsystem car, DriveTelemetry recorder, float dt, StringBuilder row,
                 float radius, float accelerationSetting, float assistSide) {
        var body = car.getSubPart().body;
        body.getPhysicsRotation(rotation);
        body.getLinearVelocity(velocity);
        body.getAngularVelocity(angular);
        MyQuaternion.rotate(rotation, Vector3f.UNIT_X, right);
        MyQuaternion.rotate(rotation, Vector3f.UNIT_Y, up);
        float rightHorizontal = (float) Math.hypot(right.x, right.z);
        int step = car.physicsTickCount;
        // 只对同一会话内的连续步做差。先在世界系求速度差，再投影到本步的水平车身右方向，
        // 避免把车身坐标轴自身的转动误当成横向加速度。
        float lateral = previousRecorder == recorder && step == previousStep + 1 && rightHorizontal > 1e-4f
                ? ((velocity.x - previousVelocity.x) * right.x + (velocity.z - previousVelocity.z) * right.z)
                    / (dt * rightHorizontal) : Float.NaN;
        previousRecorder = recorder;
        previousStep = step;
        previousVelocity.set(velocity);
        // 开录可能发生在步首和整车采样之间；新会话不能继承本步已下发的请求。
        if (requestRecorder != recorder) {
            requestRecorder = recorder;
            beginRequests(car.getWheels());
            setWheelFrictionTelemetryEnabled(wheelsForStep, recorder != null);
        }
        MyQuaternion.rotateInverse(rotation, velocity, velocity);
        byte[] input = car.moveInput;
        float nominalYaw = Float.isFinite(radius) && radius != 0f && car.driftWeight == 0f
                ? car.speed / radius : Float.NaN;
        var center = car.computedSteeringCenter;
        row.append(',').append(QueuedCsvWriter.row(step, dt, input == null ? Float.NaN : input[4] * 0.01f,
                ControlPreference.shouldLimitSpeedTurning(car) ? 1 : 0, ControlPreference.shouldDriftAssist(car) ? 1 : 0,
                car.driftWeight, degrees(car.driftRad), accelerationSetting, center.x, center.z, radius, nominalYaw,
                angular.y, -velocity.z, lateral, up.y, assistSide, car.attr.staticAttribute.steeringAssistMultiplier));
    }

    /**
     * 物理线程：求解后只为同一步、同一录制会话的整车样本补录逐轮数据。
     * 将同一刚体的支撑冲量集中统计，再按车轮汇总并入队；不会在物理线程写盘。
     *
     * @param car 本步采样的汽车控制器
     * @param recorder 求解后读到的录制句柄；若与求解前不一致，则丢弃配对缓存
     */
    void postStep(CarControllerSubsystem car, DriveTelemetry recorder) {
        // 父类的求解后钩子已把计数推进到下一步；逐轮行仍写求解前保存的编号。
        if (recorder != previousRecorder || car.physicsTickCount != previousStep + 1) {
            setWheelFrictionTelemetryEnabled(wheelsForStep, false);
            previousRecorder = null;
            wheelsForStep = Map.of();
            requests.clear();
            brakes.clear();
            return;
        }
        if (wheelsForStep.isEmpty()) return;
        byBody.clear();
        for (WheelDriverSubsystem wheel : wheelsForStep.keySet()) {
            wheel.forEachWheelSurfaceBody(surface -> {
                if (surface.body.isInWorld()) byBody.computeIfAbsent(surface.body.nativeId(), id -> new ContactTotals(surface));
            });
        }
        if (!byBody.isEmpty()) {
            var world = car.getPhysicsLevel().getWorld();
            boolean twoDirections = (world.getSolverInfo().mode() & SolverMode.Use2Directions) != 0;
            for (long manifold : world.listManifoldIds()) {
                long a = PersistentManifolds.getBodyAId(manifold);
                long b = PersistentManifolds.getBodyBId(manifold);
                ContactTotals sideA = byBody.get(a);
                ContactTotals sideB = byBody.get(b);
                if (sideA != null) collect(manifold, sideA, b, 0, twoDirections);
                if (sideB != null) collect(manifold, sideB, a, 1, twoDirections);
            }
        }
        for (WheelDriverSubsystem wheel : wheelsForStep.keySet()) sampleWheel(car, wheel, recorder);
        byBody.clear();
        surfaces.clear();
    }

    /**
     * 物理线程：将单个碰撞流形中符合轮面支撑判据的接触点累加到指定胎面。
     * 只有有限的正法向冲量参与冲量与摩擦统计。
     *
     * @param manifold 本次求解后的碰撞流形原生 ID
     * @param totals 当前胎面刚体的可变汇总值，方法将累加接触数和冲量
     * @param otherId 接触对侧的碰撞对象原生 ID
     * @param wheelSide 胎面在流形中的一侧，0 为 A，1 为 B
     * @param twoDirections 求解器是否启用了第二个切向摩擦方向
     */
    private static void collect(long manifold, ContactTotals totals, long otherId,
                                int wheelSide, boolean twoDirections) {
        // 休眠刚体没参与本步求解，流形中的旧冲量不能算作本步轮荷。
        if (!totals.surface.body.isActive()) return;
        var other = PhysicsCollisionObject.findInstance(otherId);
        if (other == null) return;
        var owner = PhysicsBodyExtensionKt.getOwner(other);
        int size = PersistentManifolds.countPoints(manifold);
        for (int i = 0; i < size; i++) {
            long point = PersistentManifolds.getPointId(manifold, i);
            float normal = ManifoldPoints.getAppliedImpulse(point);
            if (!totals.surface.collisionHandler.isWheelSupport(owner, new ManifoldPoint(point, wheelSide),
                    new ManifoldPoint(point, 1 - wheelSide), totals.surface.isWheelSupported())) continue;
            totals.points++;
            if (!(normal > 0f) || !Float.isFinite(normal)) continue;
            float friction = ManifoldPoints.getCombinedFriction(point);
            float tangent1 = ManifoldPoints.getAppliedImpulseLateral1(point);
            float tangent2 = twoDirections ? ManifoldPoints.getAppliedImpulseLateral2(point) : 0f;
            totals.normal += normal;
            totals.cap += normal * friction;
            // 缓存方向可能缩短。求解器回传的是行冲量，须乘实际方向向量后求合量。
            ManifoldPoints.getLateralFrictionDir1(point, totals.impulse);
            totals.impulse.multLocal(tangent1);
            if (twoDirections) {
                ManifoldPoints.getLateralFrictionDir2(point, totals.second);
                totals.impulse.addLocal(totals.second.multLocal(tangent2));
            }
            totals.tangent += totals.impulse.length();
            totals.friction.add(totals.surface.collisionHandler.getWheelFrictionTelemetry(point), normal);
            // 双方向模式下 Bullet 分别约束各切向冲量；饱和度取较紧的一轴，不用两轴合量。
            if (friction > 0f) totals.usage = Math.max(totals.usage,
                    Math.max(Math.abs(tangent1), Math.abs(tangent2)) / (normal * friction));
        }
    }

    /**
     * 物理线程：汇总单轮候选胎面的接触读数，读取求解后的关节反馈，并将一行逐轮样本入队。
     * 侧偏和纵滑采用胎面刚体质心速度作为代理，不是生产摩擦曲线读取的接触点滑移。
     *
     * @param car 提供车身局部坐标系的汽车控制器
     * @param wheel 待采样的车轮驱动器
     * @param recorder 已与本步整车样本配对的录制句柄
     */
    private void sampleWheel(CarControllerSubsystem car, WheelDriverSubsystem wheel, DriveTelemetry recorder) {
        var connector = wheel.connector;
        var joint = connector == null ? null : connector.joint;
        Vector3f pivot = joint == null ? null : car.getWheelCarLocalPivot(wheel);
        float rollingSpeed = joint == null ? Float.NaN : wheel.getRollingSpeed();
        float radius = wheel.getRollingRadius();
        float forward = Float.NaN, side = Float.NaN, slip = Float.NaN;
        int points = 0;
        double normal = 0, tangent = 0, cap = 0, usage = Double.NaN;
        FrictionTotals friction = new FrictionTotals();
        ContactTotals representative = null;
        surfaces.clear();
        wheel.forEachWheelSurfaceBody(surface -> { if (!surfaces.contains(surface)) surfaces.add(surface); });
        for (SubPart surface : surfaces) {
            ContactTotals totals = byBody.get(surface.body.nativeId());
            if (totals == null) continue;
            points += totals.points;
            normal += totals.normal;
            tangent += totals.tangent;
            cap += totals.cap;
            friction.merge(totals.friction);
            if (totals.cap > 0) usage = Double.isNaN(usage) ? totals.usage : Math.max(usage, totals.usage);
            // 多个胎面仍合计轮荷；速度代理只取承重最大者，以其轮轴定义纵向和横向。
            if (representative == null || totals.normal > representative.normal) representative = totals;
        }
        if (representative != null) {
            var body = representative.surface.body;
            body.getPhysicsRotation(rotation);
            body.getLinearVelocity(velocity);
            MyQuaternion.rotate(rotation, Vector3f.UNIT_X, right);
            float horizontal = (float) Math.hypot(right.x, right.z);
            if (horizontal > 1e-4f) {
                side = (right.x * velocity.x + right.z * velocity.z) / horizontal;
                forward = (right.z * velocity.x - right.x * velocity.z) / horizontal;
                slip = centerSlipDegrees(forward, side);
            }
        }
        float actual = joint == null ? Float.NaN : joint.getAngles(angles).y;
        var motor = joint == null ? null : joint.getRotationMotor(1);
        var brake = brakes.getOrDefault(wheel, BrakeRequest.MISSING);
        recorder.offerWheel(QueuedCsvWriter.row(previousStep, wheel.getName(), wheel.getSubPart().getId(),
                pivot == null ? Float.NaN : pivot.x, pivot == null ? Float.NaN : pivot.z,
                degrees(requests.getOrDefault(wheel, Float.NaN)), degrees(setting(joint, MotorParam.ServoTarget)),
                degrees(actual), degrees(setting(joint, MotorParam.LowerLimit)), degrees(setting(joint, MotorParam.UpperLimit)),
                motor != null && motor.isMotorEnabled() && motor.isServoEnabled() ? 1 : 0,
                degrees(setting(joint, MotorParam.TargetVelocity)), setting(joint, MotorParam.MaxMotorForce),
                rollingSpeed, radius, forward, side, slip, rollingSlipProxy(forward, rollingSpeed * radius, radius),
                points, normal, tangent, normal > 0 ? cap / normal : Double.NaN, usage,
                friction.points, friction.average(friction.slipAngle), friction.maxAbsSlipAngle,
                friction.average(friction.slipSpeed), friction.average(friction.slipForward),
                friction.average(friction.slipSide), friction.average(friction.slipRatio),
                friction.average(friction.muLongitudinal), friction.average(friction.muLateral),
                friction.average(friction.muEffective), friction.average(friction.bodyFriction),
                friction.average(friction.blockFriction), friction.average(friction.wetFactor),
                friction.motionAverage(friction.centerForward), friction.motionAverage(friction.rollingForward),
                brake == BrakeRequest.MISSING ? -1 : (brake.enabled() ? 1 : 0),
                brake.forward(), brake.rolling(), brake.slip(), brake.raw(), brake.effective(),
                brake == BrakeRequest.MISSING ? -1 : (brake.effective() < brake.raw() ? 1 : 0)));
    }

    /**
     * 物理线程：读取车轮关节的 Y 轴旋转伺服参数（自由度索引 4）。
     *
     * @param joint 本轮驱动关节；关节缺失时为 {@code null}
     * @param setting 待读取的电机参数
     * @return 关节保存的原始值，单位随参数而定；关节缺失时返回 {@code NaN}
     */
    private static float setting(New6Dof joint, MotorParam setting) {
        return joint == null ? Float.NaN : joint.get(setting, 4);
    }

    /**
     * 计算水平胎面质心速度的侧偏代理；纯数学，可在任意线程调用。
     * 倒车时取纵向速度大小，使直线倒车仍为零侧偏，符号只由横向速度决定。
     *
     * @param forward 沿胎面水平滚动方向的速度（m/s），前进为正
     * @param side 沿胎面水平轴向的速度（m/s），向局部右侧为正
     * @return 侧偏角（°，范围 −90 到 90）；水平速度低于 0.5 m/s 或无法定义时返回 {@code NaN}
     */
    static float centerSlipDegrees(float forward, float side) {
        return Math.hypot(forward, side) >= 0.5 ? degrees((float) Math.atan2(side, Math.abs(forward))) : Float.NaN;
    }

    /**
     * 比较滚动线速度与胎面质心纵向速度；纯数学，可在任意线程调用。
     * 保留两种速度的符号，归一化分母至少为 0.5 m/s，避免低速放大微小差值。
     *
     * @param forward 胎面质心纵向速度（m/s），前进为正
     * @param rollingLinear 带符号的滚动线速度，即角速度乘滚动半径（m/s）
     * @param radius 轮组滚动半径（m），须大于 0 才报告该代理量
     * @return 无量纲纵滑代理，范围 −2 到 2；半径不大于 0、半径为 {@code NaN} 或速度非有限时返回 {@code NaN}
     */
    static float rollingSlipProxy(float forward, float rollingLinear, float radius) {
        return radius > 0 && Float.isFinite(forward) && Float.isFinite(rollingLinear)
                ? (rollingLinear - forward) / Math.max(0.5f, Math.max(Math.abs(forward), Math.abs(rollingLinear))) : Float.NaN;
    }

    /**
     * 将关节读数转换为 CSV 使用的角度制；纯数学，可在任意线程调用。
     *
     * @param angle 角度（rad）或角速度（rad/s）
     * @return 对应的角度（°）或角速度（°/s），保留 {@code NaN} 缺测值
     */
    private static float degrees(float angle) { return (float) Math.toDegrees(angle); }

    /** 单个胎面刚体在当前求解步的支撑统计，由物理线程独占。 */
    private static final class ContactTotals {
        private final SubPart surface;
        private final FrictionTotals friction = new FrictionTotals();
        private final Vector3f impulse = new Vector3f(), second = new Vector3f();
        private int points;
        private double normal, tangent, cap, usage;

        /**
         * 物理线程：为单个胎面初始化本步的零值统计。
         *
         * @param surface 拥有该胎面刚体的子零件
         */
        ContactTotals(SubPart surface) { this.surface = surface; }
    }

    /** 单轮有效支撑接触的摩擦曲线读数，按各接触点法向冲量加权。 */
    private static final class FrictionTotals {
        private int points;
        private double impulse;
        private double slipAngle, slipSpeed, slipForward, slipSide, slipRatio;
        private double muLongitudinal, muLateral, muEffective;
        private double bodyFriction, blockFriction, wetFactor;
        private double motionImpulse, centerForward, rollingForward;
        private float maxAbsSlipAngle = Float.NaN;

        /**
         * 物理线程：把一个承重接触点的滑移曲线样本计入轮级汇总。
         *
         * @param sample 接触点本步实际使用的摩擦计算样本；未采集时为 {@code null}
         * @param normalImpulse 本步该接触点法向冲量（N·s），须为正数
         */
        private void add(CollisionHandler.WheelFrictionSample sample, float normalImpulse) {
            if (sample == null || !(normalImpulse > 0f) || !Float.isFinite(normalImpulse)) return;
            if (!Float.isFinite(sample.slipAngleDeg()) || !Float.isFinite(sample.slipRatio())
                    || !Float.isFinite(sample.slipSpeedMps()) || !Float.isFinite(sample.slipForwardMps())
                    || !Float.isFinite(sample.slipSideMps()) || !Float.isFinite(sample.muLongitudinal())
                    || !Float.isFinite(sample.muLateral()) || !Float.isFinite(sample.muEffective())
                    || !Float.isFinite(sample.bodyFriction()) || !Float.isFinite(sample.blockFriction())
                    || !Float.isFinite(sample.wetFactor())) return;

            points++;
            impulse += normalImpulse;
            slipAngle += sample.slipAngleDeg() * normalImpulse;
            slipSpeed += sample.slipSpeedMps() * normalImpulse;
            slipForward += sample.slipForwardMps() * normalImpulse;
            slipSide += sample.slipSideMps() * normalImpulse;
            slipRatio += sample.slipRatio() * normalImpulse;
            muLongitudinal += sample.muLongitudinal() * normalImpulse;
            muLateral += sample.muLateral() * normalImpulse;
            muEffective += sample.muEffective() * normalImpulse;
            bodyFriction += sample.bodyFriction() * normalImpulse;
            blockFriction += sample.blockFriction() * normalImpulse;
            wetFactor += sample.wetFactor() * normalImpulse;
            if (Float.isFinite(sample.centerForwardMps()) && Float.isFinite(sample.rollingForwardMps())) {
                motionImpulse += normalImpulse;
                centerForward += sample.centerForwardMps() * normalImpulse;
                rollingForward += sample.rollingForwardMps() * normalImpulse;
            }
            float absAngle = Math.abs(sample.slipAngleDeg());
            if (!Float.isFinite(maxAbsSlipAngle) || absAngle > maxAbsSlipAngle) maxAbsSlipAngle = absAngle;
        }

        /**
         * 物理线程：合并同一车轮多个胎面刚体的加权样本。
         *
         * @param other 待并入的胎面摩擦汇总
         */
        private void merge(FrictionTotals other) {
            points += other.points;
            impulse += other.impulse;
            slipAngle += other.slipAngle;
            slipSpeed += other.slipSpeed;
            slipForward += other.slipForward;
            slipSide += other.slipSide;
            slipRatio += other.slipRatio;
            muLongitudinal += other.muLongitudinal;
            muLateral += other.muLateral;
            muEffective += other.muEffective;
            bodyFriction += other.bodyFriction;
            blockFriction += other.blockFriction;
            wetFactor += other.wetFactor;
            motionImpulse += other.motionImpulse;
            centerForward += other.centerForward;
            rollingForward += other.rollingForward;
            if (Float.isFinite(other.maxAbsSlipAngle)
                    && (!Float.isFinite(maxAbsSlipAngle) || other.maxAbsSlipAngle > maxAbsSlipAngle))
                maxAbsSlipAngle = other.maxAbsSlipAngle;
        }

        /**
         * 物理线程：读取某项曲线读数的冲量加权平均。
         *
         * @param weightedSum 该项读数乘各自法向冲量后的总和
         * @return 加权平均值；本轮没有有效样本时返回 {@code NaN}
         */
        private float average(double weightedSum) {
            return impulse > 0d ? (float) (weightedSum / impulse) : Float.NaN;
        }

        /**
         * 物理线程：按实际具有有限速度分量的接触点加权。
         *
         * @param weightedSum 纵向速度分量乘对应法向冲量之和
         * @return 纵向分速（m/s）；无有效投影时返回 {@code NaN}
         */
        private float motionAverage(double weightedSum) {
            return motionImpulse > 0d ? (float) (weightedSum / motionImpulse) : Float.NaN;
        }
    }
}
