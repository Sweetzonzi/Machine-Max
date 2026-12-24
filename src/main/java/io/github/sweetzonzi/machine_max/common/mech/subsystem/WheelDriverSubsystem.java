package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.joints.motors.RotationMotor;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.energy.IMechPowerConsumer;
import io.github.sweetzonzi.machine_max.common.mech.energy.MechPower;
import io.github.sweetzonzi.machine_max.common.mech.signal.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.WheelDriverSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.common.control.RotationalMotorControl;
import io.github.sweetzonzi.machine_max.util.mechanic.DynamicUtil.WheelContactMotion;
import lombok.Getter;
import net.minecraft.sounds.SoundSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public class WheelDriverSubsystem extends BasicSubsystem implements IMechPowerConsumer {
    @Getter
    public final WheelDriverSubsystemAttr attr;
    @Getter
    public final AdvancedConnector connector;
    private final float MAX_SPEED;
    private final float MAX_STEERING_SPEED;
    private final float MAX_DRIVE_FORCE;
    private final float MAX_BRAKE_FORCE;
    private final float MAX_HAND_BRAKE_FORCE;
    private final float MAX_STEERING_FORCE;
    /** 反推驱动扭矩时目标转速的分母下限(rad/s)，避免目标转速趋近 0 时扭矩被无限放大 */
    private static final float MIN_SPEED_FOR_TORQUE = 0.25f;
    private volatile boolean isBraking = false;
    private boolean wasBraking = false;

    private MechPower receivedPower = MechPower.ZERO;
    private float feedbackSpeed = 0;

    public WheelDriverSubsystem(ISubsystemHost owner, String name, WheelDriverSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        MAX_SPEED = attr.staticAttribute.rollingAxis.maxRpm() * (float) Math.PI / 30f;
        MAX_STEERING_SPEED = attr.staticAttribute.steeringAxis.maxSpeed() * (float) Math.PI / 180f;
        MAX_DRIVE_FORCE = attr.staticAttribute.rollingAxis.maxForce();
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
        if (this.connector != null && this.connector.joint instanceof New6Dof joint) {
            //检查并设置关节的旋转顺序 Check and set joint rotation order
            if (RotationOrder.XZY != joint.getRotationOrder()) {
                joint.setRotationOrder(RotationOrder.XZY);
            }
        }
        // 播放音效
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

    @Override
    public void onPrePhysicsTick() {
        super.onPrePhysicsTick();
        //计算收到的机械功率 Calculate received mechanical power
        float totalPower = receivedPower.power();//下发的功率 = 期望驱动扭矩 × 目标转速，正功率代表加速，负功率代表减速
        float speed = receivedPower.speed();//动力链下发的目标转速，正代表前进，负代表倒车
        if (Float.isNaN(totalPower) || Float.isNaN(speed)) {
            totalPower = 0f;
            speed = 0f;
        }
        if (this.connector != null && this.connector.joint instanceof New6Dof joint) {
            Signal<?> controlSignal = getControlInput();
            RotationMotor rollingMotor = joint.getRotationMotor(0);
            RotationMotor steeringMotor = joint.getRotationMotor(1);

            if (this.isActive() && !isDestroyed() && controlSignal instanceof WheelControlSignal wheelControlSignal) {
                //处理轮胎旋转 Handle rolling
                rollingMotor.setMotorEnabled(true);
                float torque;
                float brakeTorque = wheelControlSignal.getBrakeControl() * MAX_BRAKE_FORCE;
                if (brakeTorque > 0.05 * MAX_BRAKE_FORCE && !isBraking) {
                    isBraking = true;
                } else if (brakeTorque < 0.05 * MAX_BRAKE_FORCE && isBraking) {
                    isBraking = false;
                }
                float handBrakeTorque = wheelControlSignal.getHandBrakeControl() * MAX_HAND_BRAKE_FORCE;
                //由下发功率与目标转速反推驱动扭矩：P = τ × |ω|，目标转速过小时按下限计算避免扭矩被放大
                torque = totalPower / Math.max(Math.abs(speed), MIN_SPEED_FOR_TORQUE);//正扭矩代表加速，负扭矩代表减速
                float rawTorque = torque;
                torque = Math.clamp(torque, -MAX_DRIVE_FORCE, MAX_DRIVE_FORCE);//限制最大驱动力 Limit maximum drive force
                float clampedTorque = torque;
                torque -= brakeTorque + handBrakeTorque;//施加刹车力矩 Apply braking torque
                PowertrainTrace.log(getLevel(), physicsTickCount, 5, "wheel",
                        "{} sig={} active={} destroyed={} p={} w={} tq_raw={} tq_clamp={} brake={} hbrake={} tq_out={} roll={} support={} maxf={} maxw={}",
                        getName(), controlSignal.getClass().getSimpleName(), isActive(), isDestroyed(),
                        totalPower, speed, rawTorque, clampedTorque, brakeTorque, handBrakeTorque, torque,
                        getRollingSpeed(), hasGroundSupport(), MAX_DRIVE_FORCE, MAX_SPEED);
                rollingMotor.set(MotorParam.MaxMotorForce, Math.abs(torque));
                if (torque > 0 && speed != 0f) {
                    Vector3f axis = joint.getAxis(0, null);
                    float inverseInertia = RotationalMotorControl.projectedInverseInertia(joint.getBodyA().getInverseInertiaWorld(null), axis)
                            + RotationalMotorControl.projectedInverseInertia(joint.getBodyB().getInverseInertiaWorld(null), axis);
                    float target = RotationalMotorControl.driveTarget(speed, torque,
                            inverseInertia, 1f / getPhysicsLevel().getTps());
                    PowertrainTrace.log(getLevel(), physicsTickCount, 5, "wheel",
                            "{} drive inv_i={} target={} capped={}",
                            getName(), inverseInertia, target, Math.clamp(target, -MAX_SPEED, MAX_SPEED));
                    rollingMotor.set(MotorParam.TargetVelocity, -Math.clamp(target, -MAX_SPEED, MAX_SPEED));
                } else {//减速过程 Decelerating
                    rollingMotor.set(MotorParam.TargetVelocity, 0);
                }
                //处理转向 Handle steering
                steeringMotor.setMotorEnabled(true);
                steeringMotor.setServoEnabled(true);
                steeringMotor.set(MotorParam.MaxMotorForce, MAX_STEERING_FORCE);
                steeringMotor.set(MotorParam.ServoTarget, wheelControlSignal.getSteeringControl());
                steeringMotor.set(MotorParam.TargetVelocity, MAX_STEERING_SPEED);
            } else {
                PowertrainTrace.log(getLevel(), physicsTickCount, 5, "wheel",
                        "{} sig={} active={} destroyed={} p={} w={} motor=off",
                        getName(), controlSignal == null ? "null" : controlSignal.getClass().getSimpleName(),
                        isActive(), isDestroyed(), totalPower, speed);
                rollingMotor.setMotorEnabled(false);
                steeringMotor.setMotorEnabled(true);
                steeringMotor.setServoEnabled(true);
                steeringMotor.set(MotorParam.TargetVelocity, 0f);
                rollingMotor.set(MotorParam.MaxMotorForce, MAX_STEERING_FORCE);
            }
        }
    }

    @Override
    public void onPostPhysicsTick() {
        super.onPostPhysicsTick();
        if (this.connector != null && this.connector.joint instanceof New6Dof) {
            Vector3f relativeAngle = getRelativeAngle();
            feedbackSpeed = getRollingSpeed();
            for (String signalKey : attr.rollingSpeedOutputs.keySet())//转动速度信号
                publishFeedback(signalKey, -feedbackSpeed);//信号沿关节旋转符号，动力反馈沿前进符号
            for (String signalKey : attr.steeringAngleOutputs.keySet())//转向位置信号
                publishFeedback(signalKey, relativeAngle.get(1));
        }
    }

    @Override
    public void onMechPowerReceived(String producerName, MechPower power) {
        this.receivedPower = power;
    }

    @Override
    public float getFeedbackSpeed() {
        return feedbackSpeed;
    }

    @Override
    public void setFeedbackSpeed(float speed) {
        this.feedbackSpeed = speed;
    }

    private Signal<?> getControlInput() {
        for (String signalKey : attr.staticAttribute.controlSignalKeys) {
            SignalChannel wheelChannel = getSignalInputChannels().get(SignalPins.WHEEL_CONTROL.slotKey(signalKey));
            if (wheelChannel != null && wheelChannel.getFirstSignal() instanceof WheelControlSignal wheelControlSignal) {
                return wheelControlSignal;
            }
            SignalChannel moveChannel = getSignalInputChannels().get(SignalPins.MOVE.slotKey(signalKey));
            if (moveChannel != null && moveChannel.getFirstSignal() instanceof MoveInputSignal moveInputSignal) {
                return new WheelControlSignal(
                        moveInputSignal.getMoveInput()[2] / 100f,
                        moveInputSignal.getMoveInput()[4]
                );
            }
        }
        return EmptySignal.INSTANCE;
    }

    public Vector3f getRelativeAngle() {
        Vector3f result = new Vector3f();
        connector.joint.getAngles(result);
        return result;
    }

    /** 物理线程：按 Bullet 的关节轴读取前进为正的实测滚动速度。 */
    public float getRollingSpeed() {
        if (connector == null || !(connector.joint instanceof New6Dof joint)) return 0f;
        Vector3f axis = joint.getAxis(0, null);
        Vector3f velocityA = joint.getBodyA().isDynamic() ? joint.getBodyA().getAngularVelocity(null) : Vector3f.ZERO;
        Vector3f velocityB = joint.getBodyB().isDynamic() ? joint.getBodyB().getAngularVelocity(null) : Vector3f.ZERO;
        return axis.dot(velocityB.subtract(velocityA));
    }

    /**
     * 物理线程：轮毂自身及一跳胎面的最大激活半径（m），无轮面时为 0。
     * 胎面连接的 y/z 平移和 yr/zr 旋转须锁定；x/xr 可带自由度或弹簧阻尼。
     * 连接器 X 轴按轮轴布置，原驱动连接及车身不参与候选；轮速由 {@link #getRollingSpeed()} 提供。
     *
     * @return 所有候选有效轮面的最大激活半径（m），无有效驱动连接或轮面时返回 0
     */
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
        SubPart driven = drivenWheel();
        if (driven == null) return;
        if (driven.getMaxActiveWheelRadius() > 0f) sink.accept(driven);
        for (var link : driven.orderedConnectors()) {
            SubPart coupled = coupledWheel(link);
            if (coupled != null && !coupled.isRemoved && coupled.getMaxActiveWheelRadius() > 0f) sink.accept(coupled);
        }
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
