package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalSlotKey;

import java.util.List;

/** 两类动力源共用的输入顺序。同一频道中，油门指令优先于驾驶员的纵向输入。 */
final class ThrottleInput {
    private final SignalSlotKey[] throttles;
    private final SignalSlotKey[] moves;

    /**
     * 主线程在安装时预计算引脚键，物理步只查表。
     * @param channels 按优先级从高到低排列的输入频道
     */
    ThrottleInput(List<String> channels) {
        throttles = SignalPins.THROTTLE.slotKeys(channels);
        moves = SignalPins.MOVE.slotKeys(channels);
    }

    /**
     * 物理线程读取第一个有效频道。直接驾驶时，内燃机用纵向输入的大小，电机保留方向。
     * @param source 接收控制信号的动力源
     * @param reversible 动力源是否接受负电门
     * @return 发动机为 [0, 1]，可反转电机为 [-1, 1]，缺失或非有限输入为零
     */
    double read(AbstractSubsystem source, boolean reversible) {
        for (int i = 0; i < throttles.length; i++) {
            var throttle = source.signalInputChannels.get(throttles[i]);
            if (throttle != null && throttle.getFirstSignal() instanceof Float value) {
                return Float.isFinite(value) ? Math.clamp(value, reversible ? -1f : 0f, 1f) : 0;
            }
            var movement = source.signalInputChannels.get(moves[i]);
            if (movement != null && movement.getFirstSignal() instanceof MoveInputSignal move) {
                float value = Math.clamp(move.getMoveInput()[2] / 100f, -1f, 1f);
                return reversible ? value : Math.abs(value);
            }
        }
        return 0;
    }
}
