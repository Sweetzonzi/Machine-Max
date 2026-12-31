package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.signal.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.TransmissionSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TransmissionSubsystemStaticAttr;
import lombok.Getter;

import java.util.*;

public class TransmissionSubsystem extends BasicSubsystem {
    @Getter
    public final TransmissionSubsystemAttr attr;
    private final SignalSlotKey[] lockInputs;
    private double capacity;

    public TransmissionSubsystem(ISubsystemHost owner, String name, TransmissionSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        lockInputs = SignalPins.DIFF_LOCK.slotKeys(attr.staticAttribute.controlInputs);
        capacity = attr.staticAttribute.limitedSlipTorque;
    }

    /** 物理线程在每步提交前采样一次差速锁。 */
    public void sampleLock() {
        var model = attr.staticAttribute;
        capacity = model.lockable && SignalChannel.active(this, lockInputs)
                ? model.lockTorque : model.limitedSlipTorque;
    }

    /** 物理线程读取本步摩擦行容量。@return 折算轴扭矩，N·m */
    public double lockCapacity() { return capacity; }

    /** 物理线程或主线程读取型号。@return 是否刚性分动 */
    public boolean rigid() { return attr.staticAttribute.mode == TransmissionSubsystemStaticAttr.Mode.RIGID; }

    @Override
    public List<String> getAcceptedChannels() {
        return attr.staticAttribute.controlInputs;
    }

    @Override
    public List<SignalPin<?>> getSignalPins() {
        return List.of(SignalPins.DIFF_LOCK);
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        return Map.of();
    }
}
