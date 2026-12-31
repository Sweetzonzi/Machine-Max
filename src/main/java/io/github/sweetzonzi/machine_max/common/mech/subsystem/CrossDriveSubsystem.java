package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.signal.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.CrossDriveSubsystemAttr;
import lombok.Getter;

import java.util.*;

public class CrossDriveSubsystem extends BasicSubsystem {
    @Getter
    public final CrossDriveSubsystemAttr attr;
    public enum Input { DRIVE, STEERING }
    private final SignalSlotKey[] drive, steering;

    public CrossDriveSubsystem(ISubsystemHost owner, String name, CrossDriveSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        drive = SignalPins.DRIVE_HOLD.slotKeys(attr.staticAttribute.controlInputs);
        steering = SignalPins.STEERING_HOLD.slotKeys(attr.staticAttribute.controlInputs);
    }

    /**
     * 物理线程在本步提交时独立采样两轴。
     * @param input 箱内输入轴
     * @return 输入端保持容量，N·m，释放时为零
     */
    public double holdCapacity(Input input) {
        var model = attr.staticAttribute;
        if (input == Input.DRIVE) return SignalChannel.active(this, drive) ? model.driveHoldTorque : 0;
        return SignalChannel.active(this, steering) ? model.steeringHoldTorque : 0;
    }

    @Override
    public List<String> getAcceptedChannels() {
        return attr.staticAttribute.controlInputs;
    }

    @Override
    public List<SignalPin<?>> getSignalPins() {
        return List.of(SignalPins.DRIVE_HOLD, SignalPins.STEERING_HOLD);
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        return Map.of();
    }
}
