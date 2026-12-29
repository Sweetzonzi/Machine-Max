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
    private boolean diffLock;

    public TransmissionSubsystem(ISubsystemHost owner, String name, TransmissionSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        lockInputs = SignalPins.DIFF_LOCK.slotKeys(attr.staticAttribute.manualDiffLockInputChannels);
        diffLock = attr.staticAttribute.diffLock == TransmissionSubsystemStaticAttr.diffLockMode.TRUE;
    }

    /**
     * 物理线程取上一子步折到输入端的轮速差，仅调节限滑行的容量。
     * @param mean 输入端平均转速，rad/s
     * @param spread 各输出折算转速相对平均值的最大绝对偏差，rad/s
     * @return 限滑强度，0 为开差，1 为可用的全部限滑容量
     */
    public double lockFraction(double mean, double spread) {
        if (attr.staticAttribute.diffLock == TransmissionSubsystemStaticAttr.diffLockMode.AUTO) {
            diffLock = automaticLock(mean, spread);
        } else if (attr.staticAttribute.diffLock == TransmissionSubsystemStaticAttr.diffLockMode.MANUAL) {
            for (int i = 0; i < lockInputs.length; i++) {
                SignalChannel channel = getSignalInputChannels().get(lockInputs[i]);
                if (channel != null && channel.getFirstSignal() instanceof Boolean locked) {
                    diffLock = locked;
                    break;
                }
            }
        }
        return diffLock ? Math.clamp(attr.staticAttribute.diffLockSensitivity, 0, 1) : 0;
    }

    private boolean automaticLock(double mean, double spread) {
        double threshold = Math.max(.1, Math.abs(mean) * attr.staticAttribute.autoDiffLockThreshold / 100);
        return spread > threshold;
    }

    /** 手动锁读取实际提交的开关，自动锁按候选端速判断。 */
    public double previewLockFraction(double mean, double spread) {
        boolean engaged = attr.staticAttribute.diffLock == TransmissionSubsystemStaticAttr.diffLockMode.AUTO
                ? automaticLock(mean, spread) : diffLock;
        return engaged ? Math.clamp(attr.staticAttribute.diffLockSensitivity, 0, 1) : 0;
    }

    @Override
    public List<String> getAcceptedChannels() {
        return attr.staticAttribute.getManualDiffLockInputChannels();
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
