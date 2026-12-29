package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.signal.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.WheelDriverSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.util.mechanic.DynamicUtil.WheelContactMotion;
import lombok.Getter;
import net.minecraft.sounds.SoundSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public class WheelDriverSubsystem extends BasicSubsystem implements IDriveAxle {
    private final RollingAxis rolling = new RollingAxis();
    private final SignalSlotKey[] controls, moves;
    @Getter
    public final WheelDriverSubsystemAttr attr;
    @Getter
    public final AdvancedConnector connector;
    private final float MAX_STEERING_SPEED;
    private final float MAX_BRAKE_FORCE;
    private final float MAX_HAND_BRAKE_FORCE;
    private final float MAX_STEERING_FORCE;
    private volatile boolean isBraking = false;
    private boolean wasBraking = false;

    public WheelDriverSubsystem(ISubsystemHost owner, String name, WheelDriverSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        controls = SignalPins.WHEEL_CONTROL.slotKeys(attr.staticAttribute.controlSignalKeys);
        moves = SignalPins.MOVE.slotKeys(attr.staticAttribute.controlSignalKeys);
        MAX_STEERING_SPEED = attr.staticAttribute.steeringAxis.maxSpeed() * (float) Math.PI / 180f;
        MAX_BRAKE_FORCE = attr.staticAttribute.rollingAxis.maxBrakeForce();
        MAX_HAND_BRAKE_FORCE = attr.staticAttribute.rollingAxis.maxHandBrakeForce();
        MAX_STEERING_FORCE = attr.staticAttribute.steeringAxis.maxForce();
        if (owner.getSubPart() != null &&
                owner.getSubPart().getConnector(this.attr.controlledConnector) instanceof AdvancedConnector advancedConnector) {
            this.connector = advancedConnector;
        } else {
            this.connector = null;
            MachineMax.LOGGER.error("轮胎驱动子系统 {} 无法找到特殊连接点 {}", name, this.attr.controlledConnector);
        }
    }

    @Override
    public void onTick() {
        super.onTick();
        if (getLevel().isClientSide()) {
            Vector3f pos = getSubPart().getPosition();
            if (isBraking && !wasBraking) {
                wasBraking = true;
                getLevel().playLocalSound(
                        pos.x, pos.y, pos.z,
                        getAttr().getStaticAttribute().getBrakeOnSound(),
                        SoundSource.NEUTRAL,
                        1f,
                        1f,
                        false
                );
            } else if (!isBraking && wasBraking) {
                wasBraking = false;
                getLevel().playLocalSound(
                        pos.x, pos.y, pos.z,
                        getAttr().getStaticAttribute().getBrakeOffSound(),
                        SoundSource.NEUTRAL,
                        1f,
                        1f,
                        false
                );
            }
        }
    }

    /**
     * 物理线程把滚动轴交给动力图，客户端只更新转向和刹车音效所需的状态。
     */
    @Override
    public void onPrePhysicsTick() {
        super.onPrePhysicsTick();
        if (connector == null || !(connector.joint instanceof New6Dof joint)) {
            isBraking = false;
            return;
        }
        RollingAxis.prepare(joint);
        if (getLevel().isClientSide()) updateSteeringAndBrakes();
    }

    /**
     * 物理线程在控制输入全部分发后更新转向伺服。滚动轴只向动力图申报制动容量。
     * @return 行车制动和手刹的合计容量，N·m。关节脱离或失效时为零
     */
    public double updateSteeringAndBrakes() {
        isBraking = false;
        if (connector == null || !(connector.joint instanceof New6Dof joint)) return 0;
        var steering = joint.getRotationMotor(1);
        steering.setMotorEnabled(true);
        steering.setServoEnabled(true);
        steering.set(MotorParam.MaxMotorForce, MAX_STEERING_FORCE);
        Signal<?> input = isActive() ? getControlInput() : EmptySignal.INSTANCE;
        float brake, parking, angle;
        if (input instanceof WheelControlSignal control) {
            brake = control.getBrakeControl();
            parking = control.getHandBrakeControl();
            angle = control.getSteeringControl();
        } else if (input instanceof MoveInputSignal movement) {
            byte[] values = movement.getMoveInput();
            brake = values[2] / 100f;
            parking = 0;
            angle = values[4];
        } else {
            steering.set(MotorParam.TargetVelocity, 0);
            return 0;
        }
        steering.set(MotorParam.ServoTarget, angle);
        steering.set(MotorParam.TargetVelocity, MAX_STEERING_SPEED);
        float service = Math.clamp(brake, 0, 1) * MAX_BRAKE_FORCE;
        isBraking = service > .05f * MAX_BRAKE_FORCE;
        return service + Math.clamp(parking, 0, 1) * MAX_HAND_BRAKE_FORCE;
    }

    /**
     * 物理线程采样已配置的轮速和转角频道。单次捕获关节，防止两项读数跨越拆装。
     */
    @Override
    public void onPostPhysicsTick() {
        super.onPostPhysicsTick();
        New6Dof joint = connector == null ? null : connector.joint;
        if (!attr.rollingSpeedOutputs.isEmpty()) {
            float speed = -rolling.speed(joint); // 轮速信号沿内容包约定的正方向。
            for (String key : attr.rollingSpeedOutputs.keySet()) publishFeedback(key, speed);
        }
        if (!attr.steeringAngleOutputs.isEmpty()) {
            float angle = joint == null ? 0 : rolling.steeringAngle(joint);
            for (String key : attr.steeringAngleOutputs.keySet()) publishFeedback(key, angle);
        }
    }

    /**
     * 物理线程依照配置顺序读取轮端信号，直接复用移动输入以避免构造中间指令。
     * @return 首个轮控或移动输入，未收到指令时返回空信号
     */
    private Signal<?> getControlInput() {
        for (int i = 0; i < controls.length; ++i) {
            SignalChannel wheelChannel = getSignalInputChannels().get(controls[i]);
            if (wheelChannel != null && wheelChannel.getFirstSignal() instanceof WheelControlSignal wheelControlSignal) {
                return wheelControlSignal;
            }
            SignalChannel moveChannel = getSignalInputChannels().get(moves[i]);
            if (moveChannel != null && moveChannel.getFirstSignal() instanceof MoveInputSignal moveInputSignal) {
                return moveInputSignal;
            }
        }
        return EmptySignal.INSTANCE;
    }

    /**
     * 物理线程按真实关节轴读取两端相对转速。
     * @return 前进为正的滚动角速度，单位 rad/s，脱开时返回零
     */
    @Override
    public float getRollingSpeed() {
        return rolling.speed(connector == null ? null : connector.joint);
    }

    @Override
    public double maxDriveTorque() { return attr.staticAttribute.rollingAxis.maxForce(); }

    @Override
    public double maxDriveSpeed() { return attr.staticAttribute.rollingAxis.maxRpm() * Math.PI / 30; }

    /**
     * 物理线程：轮毂自身及一跳胎面的最大激活半径（m），无轮面时为 0。
     * 胎面连接的 y/z 平移和 yr/zr 旋转须锁定；x/xr 可带自由度或弹簧阻尼。
     * 连接器 X 轴按轮轴布置，原驱动连接及车身不参与候选；轮速由 {@link #getRollingSpeed()} 提供。
     *
     * @return 所有候选有效轮面的最大激活半径（m），无有效驱动连接或轮面时返回 0
     */
    @Override
    public float getRollingRadius() {
        SubPart driven = drivenWheel();
        if (driven == null) return 0f;
        float radius = driven.getMaxActiveWheelRadius();
        for (var link : driven.orderedConnectors()) {
            SubPart coupled = coupledWheel(link);
            if (coupled != null) radius = Math.max(radius, coupled.getMaxActiveWheelRadius());
        }
        return radius;
    }

    /**
     * 查询车轮是否具有上一完整物理步发布的轮面支撑状态。
     * <p>服务端物理线程：与滚动半径查询采用相同的轮组边界，包含轮毂自身及直接连接的同轴胎面，
     * 不沿连接图递归，也不将原驱动连接另一侧的车身作为支撑候选。</p>
     *
     * @return 任一候选轮面有有效支撑时返回 true；驱动连接无效或所有候选均无支撑时返回 false
     */
    boolean hasGroundSupport() {
        SubPart driven = drivenWheel();
        if (driven == null) return false;
        if (driven.isWheelSupported()) return true;
        for (var link : driven.orderedConnectors()) {
            SubPart coupled = coupledWheel(link);
            if (coupled != null && coupled.isWheelSupported()) return true;
        }
        return false;
    }

    /**
     * 服务端物理线程：从轮毂和直接相连的同轴胎面中选择代表支撑接触，读取当前运动。
     *
     * @return 接触最深且具有有效速度的轮面运动；轮组腾空或没有有效样本时返回 {@code null}
     */
    WheelContactMotion supportedWheelMotion() {
        SubPart driven = drivenWheel();
        if (driven == null) return null;
        WheelContactMotion motion = driven.supportedWheelMotion();
        float distance = motion == null ? Float.POSITIVE_INFINITY : driven.wheelSupportContactDistance();
        for (var link : driven.orderedConnectors()) {
            SubPart coupled = coupledWheel(link);
            if (coupled == null) continue;
            float candidateDistance = coupled.wheelSupportContactDistance();
            if (candidateDistance >= distance) continue;
            var candidate = coupled.supportedWheelMotion();
            if (candidate == null) continue;
            distance = candidateDistance;
            motion = candidate;
        }
        return motion;
    }

    /**
     * 物理线程：枚举轮组中带有效胎面的子零件，供逐轮遥测读取刚体。
     * 轮组范围与滚动半径和支撑查询一致，只含被驱动子零件与直接相连的同轴胎面；
     * 跳过已移除或没有正激活半径的候选。同一子零件若经多条连接命中，由调用方去重。
     *
     * @param sink 接收候选胎面的回调，在调用线程同步执行；回调不得修改连接拓扑
     */
    void forEachWheelSurfaceBody(Consumer<SubPart> sink) {
        forEachWheelCandidate(sink, true);
    }

    /**
     * 取得驱动连接点另一侧的轮组刚体所属子零件。
     * <p>物理线程：仅接受存在关节且连接关系双向一致的驱动连接。</p>
     *
     * @return 被驱动的子零件；连接缺失、关节缺失、连接关系不一致或对侧已移除时返回 null
     */
    private SubPart drivenWheel() {
        if (connector == null || connector.joint == null) return null;
        var drivenConnector = connector.attachedConnector;
        if (drivenConnector == null || drivenConnector.attachedConnector != connector) return null;
        return drivenConnector.subPart.isRemoved ? null : drivenConnector.subPart;
    }

    /** 在试算组建立时枚举可能的胎面。条件开关由试算按步读取。 */
    public void forEachWheelCandidate(Consumer<SubPart> sink) {
        forEachWheelCandidate(sink, false);
    }

    private void forEachWheelCandidate(Consumer<SubPart> sink, boolean activeOnly) {
        var driven = drivenWheel();
        if (driven == null) return;
        if (!activeOnly || driven.getMaxActiveWheelRadius() > 0f) sink.accept(driven);
        for (var link : driven.orderedConnectors()) {
            SubPart coupled = coupledWheel(link);
            if (coupled != null && !coupled.isRemoved && (!activeOnly || coupled.getMaxActiveWheelRadius() > 0f))
                sink.accept(coupled);
        }
    }

    /**
     * 判断被驱动轮组的一条直接连接是否属于同轴胎面候选。
     * <p>物理线程：排除原驱动连接与车身，要求四个径向或摆动自由度（y、z、yr、zr）锁定；
     * 允许沿轮轴方向的平移和绕轮轴的旋转。不递归检查更远的连接。</p>
     *
     * @param link 被驱动子零件上的待检查连接点
     * @return 符合同轴关节约束的对侧子零件；连接无效或约束不满足时返回 null
     */
    private SubPart coupledWheel(AbstractConnector link) {
        New6Dof joint = link.joint;
        var other = link.attachedConnector;
        if (joint == null || joint == connector.joint || other == null
                || other.attachedConnector != link || other.subPart == connector.subPart) return null;
        return isLocked(joint, 1) && isLocked(joint, 2) && isLocked(joint, 4) && isLocked(joint, 5)
                ? other.subPart : null;
    }

    private static boolean isLocked(New6Dof joint, int axis) {
        float lower = joint.get(MotorParam.LowerLimit, axis);
        float upper = joint.get(MotorParam.UpperLimit, axis);
        return Float.isFinite(lower) && lower == upper;
    }

    @Override
    public List<String> getAcceptedChannels() {
        return attr.staticAttribute.getControlSignalKeys();
    }

    @Override
    public List<SignalPin<?>> getSignalPins() {
        return List.of(SignalPins.WHEEL_CONTROL, SignalPins.MOVE);
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        Map<String, List<String>> result = new HashMap<>(4);
        result.putAll(attr.rollingSpeedOutputs);
        result.putAll(attr.steeringAngleOutputs);
        return result;
    }
}
