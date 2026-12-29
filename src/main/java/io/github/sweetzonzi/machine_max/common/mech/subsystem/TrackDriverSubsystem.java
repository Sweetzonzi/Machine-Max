package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.bullet.joints.New6Dof;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalSlotKey;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.TrackControlSignal;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.TrackDriverSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import lombok.Getter;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 履带主动轮提供滚动关节和制动输入，动力图结算后发布实测轮速和驱动力。 */
public class TrackDriverSubsystem extends BasicSubsystem implements IDriveAxle {
    private final RollingAxis rolling = new RollingAxis();
    private final SignalSlotKey[] controls;
    @Getter
    public final TrackDriverSubsystemAttr attr;
    @Getter
    public final AdvancedConnector connector;
    private final float MAX_BRAKE_TORQUE;
    private final float MAX_HAND_BRAKE_TORQUE;

    private static final TrackControlSignal FAIL_SAFE_CONTROL =
            new TrackControlSignal(1f, 0f, false);

    private volatile float rollingSpeed = 0f;
    /** 主动轮实际获得的驱动矩，单位 N·m，物理线程写入，行车记录仪读取。 */
    @Getter
    private volatile float driveTorque = 0f;

    public TrackDriverSubsystem(ISubsystemHost owner, String name, TrackDriverSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        controls = SignalPins.TRACK_CONTROL.slotKeys(attr.staticAttribute.controlInputKeys);
        this.MAX_BRAKE_TORQUE = attr.staticAttribute.maxBrakeTorque;
        this.MAX_HAND_BRAKE_TORQUE = attr.staticAttribute.maxHandBrakeTorque;

        AbstractConnector candidate = owner.getSubPart().connectors.get(attr.controlledConnector);
        if (candidate instanceof AdvancedConnector advancedConnector) {
            this.connector = advancedConnector;
        } else {
            this.connector = null;
            MachineMax.LOGGER.error("履带驱动子系统 {} 无法找到特殊连接点 {}", name, attr.controlledConnector);
        }
    }

    /** 物理线程按履带约定设置关节轴序，并让动力图独占滚动轴。 */
    @Override
    public void onPrePhysicsTick() {
        super.onPrePhysicsTick();
        driveTorque = 0;
        if (connector == null || !(connector.joint instanceof New6Dof joint)) return;
        RollingAxis.prepare(joint);
    }

    private TrackControlSignal control = FAIL_SAFE_CONTROL;

    /** 物理线程在地面控制器提交完两侧指令后采样一次，转向离合和制动共用这份输入。 */
    public void sampleDriveControl() {
        control = isActive() && isDriveUsable() ? getControlInput() : FAIL_SAFE_CONTROL;
        driveTorque = 0;
    }

    /** @return 物理线程本步转向离合是否接合。 */
    public boolean steeringEngaged() { return control.clutchEngaged(); }

    /** @return 物理线程本步主动轮制动容量，N·m。内侧离合分离不影响制动。 */
    public double brakeDemand() {
        return isActive() ? Math.clamp(control.brakeControl(), 0, 1) * MAX_BRAKE_TORQUE
                + Math.clamp(control.handBrakeControl(), 0, 1) * MAX_HAND_BRAKE_TORQUE : 0;
    }

    /**
     * 物理线程在车端反馈发布前保存主动轮的实交驱动矩，扣除独立制动行。
     * @param torque 有符号驱动力矩，N·m
     */
    public void reportDrive(double torque) { driveTorque = (float) torque; }

    /**
     * 物理线程在求解后发布带速和驱动力。离合分离时可测带速，关节脱开时两个频道都归零。
     */
    @Override
    public void onPostPhysicsTick() {
        super.onPostPhysicsTick();
        New6Dof joint = connector == null ? null : connector.joint;
        rollingSpeed = rolling.speed(joint);
        if (joint == null) driveTorque = 0;
        if (attr.speedOutputs.isEmpty() && attr.forceOutputs.isEmpty()) return;
        float radius = radius();
        for (String key : attr.speedOutputs.keySet()) publishFeedback(key, rollingSpeed * radius);
        for (String key : attr.forceOutputs.keySet()) publishFeedback(key, radius > 0 ? driveTorque / radius : 0);
    }

    @Override
    public void onVehicleStructureChanged() {
        super.onVehicleStructureChanged();
        control = FAIL_SAFE_CONTROL;
        rollingSpeed = 0f;
        driveTorque = 0f;
    }

    public boolean isDriveUsable() {
        if (isDestroyed()) return false;
        if (connector == null || connector.joint == null || connector.attachedConnector == null) {
            return false;
        }
        SubPart driven = drivenSubPart();
        return driven != null && !driven.isDestroyed() && radius() > 0f;
    }

    /**
     * 连接器另一侧的被驱动轮。
     */
    public SubPart drivenSubPart() {
        if (connector == null || connector.attachedConnector == null) return null;
        SubPart other = connector.attachedConnector.subPart;
        if (other == null || other == connector.subPart) return null;
        return other;
    }

    @Override
    public double maxDriveTorque() { return attr.staticAttribute.maxDriveTorque; }

    @Override
    public double maxDriveSpeed() { return attr.staticAttribute.maxSpeed; }

    @Override
    public float getRollingRadius() { return radius(); }

    public float radius() {
        SubPart driven = drivenSubPart();
        if (driven == null) return 0f;
        float value = driven.getMaxWheelRadius();
        return Float.isFinite(value) && value > 0f ? value : 0f;
    }

    public float linearSpeed() {
        return rollingSpeed * radius();
    }

    /**
     * 物理线程采集履带行车记录。
     * @return 转向离合接合时的主动轮实测角速度，单位 rad/s，分离时为零
     */
    public float inputSpeed() {
        return steeringEngaged() ? rollingSpeed : 0;
    }

    private TrackControlSignal getControlInput() {
        for (int i = 0; i < controls.length; ++i) {
            SignalChannel channel = getSignalInputChannels().get(controls[i]);
            if (channel == null) continue;
            Object signal = channel.getFirstSignal();
            if (signal == null || signal instanceof EmptySignal) continue;
            if (signal instanceof TrackControlSignal control) {
                return control;
            }
        }
        return FAIL_SAFE_CONTROL;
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
    public List<String> getAcceptedChannels() {
        return attr.staticAttribute.getControlInputKeys();
    }

    @Override
    public List<SignalPin<?>> getSignalPins() {
        return List.of(SignalPins.TRACK_CONTROL);
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        Map<String, List<String>> result = new HashMap<>(4);
        result.putAll(attr.speedOutputs);
        result.putAll(attr.forceOutputs);
        return result;
    }
}
