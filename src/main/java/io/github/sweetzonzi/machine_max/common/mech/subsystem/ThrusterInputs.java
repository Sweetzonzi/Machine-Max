package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalSlotKey;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** 原子标志交接跨线程脉冲，物理线程独占本步命令，油门始终读取当前来源。 */
final class ThrusterInputs {
    private final SignalSlotKey[] slots;
    private final AtomicBoolean pending = new AtomicBoolean();
    boolean requested;
    boolean cut;
    float direct = Float.NaN;

    ThrusterInputs(List<String> channels) {
        slots = SignalPins.THROTTLE.slotKeys(channels);
    }

    /** 当前物理线程在申报功率前发送的脉冲可参与本步，其余请求在下一步开始时收取。 */
    void request(boolean currentStep) {
        if (currentStep) requested = true;
        else pending.set(true);
    }

    void begin() {
        requested = pending.getAndSet(false);
        cut = false;
        direct = Float.NaN;
    }

    /** 主线程丢弃尚未被物理步接收的请求。直接指令与已收取请求仅在物理线程本步有效。 */
    void clear() {
        pending.set(false);
    }

    float throttle(Map<SignalSlotKey, SignalChannel> channels) {
        return Float.isNaN(direct) ? selectThrottle(channels, slots) : direct;
    }

    /**
     * 物理线程按越级量、频道声明序、同槽最大有效值依次选择。每步从当前表读取，来源释放后立即让位。
     *
     * @param channels 信号槽表
     * @param slots 按配置顺序预制的油门键
     * @return 有效目标开度，无来源时为零
     */
    static float selectThrottle(Map<SignalSlotKey, SignalChannel> channels, SignalSlotKey[] slots) {
        int priority = -1, tier = -1;
        float target = 0;
        for (int i = 0; i < slots.length; i++) {
            SignalChannel channel = channels.get(slots[i]);
            if (channel == null || channel.isEmpty()) continue;
            for (var sender : channel.keySet()) {
                if (!(channel.get(sender) instanceof Float value) || !Float.isFinite(value)) continue;
                int candidate = channel.priorityOf(sender);
                if (candidate > priority || candidate == priority && tier == i && value > target) {
                    priority = candidate;
                    tier = i;
                    target = Math.clamp(value, 0f, 1f);
                }
            }
        }
        return target;
    }
}
