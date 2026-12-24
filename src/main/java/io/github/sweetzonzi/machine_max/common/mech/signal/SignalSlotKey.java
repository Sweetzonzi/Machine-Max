package io.github.sweetzonzi.machine_max.common.mech.signal;

import java.util.Objects;

/**
 * 接收者输入槽位的二维键：{@code (到达频道, 引脚标识)}。
 * <p>保留到达频道名用于按接收者的频道顺序计算档位，同时按引脚标识隔离同频道下的不同功能槽位。</p>
 */
public record SignalSlotKey(String channel, String pinId) {
    public SignalSlotKey {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(pinId, "pinId");
    }
}
