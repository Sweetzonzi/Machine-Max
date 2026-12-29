package io.github.sweetzonzi.machine_max.common.mech.signal;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * 子系统接收端的功能引脚定义：绑定稳定标识、运行时值类型与车道。
 *
 * @param id                 小写下划线稳定标识，用于槽位键、序列化与查表
 * @param valueType          运行时值类型契约；无负载脉冲事件使用 {@code Void.class}
 * @param lane               静态锁定的车道（{@link SignalLane#VALUE} 或 {@link SignalLane#EVENT}）
 * @param playerControllable 是否面向玩家控制绑定与 GUI 动作暴露
 */
public record SignalPin<T>(
        String id,
        Class<T> valueType,
        SignalLane lane,
        boolean playerControllable
) {
    public SignalPin {
        Objects.requireNonNull(id, "id");
        if (id.isEmpty()) throw new IllegalArgumentException("SignalPin id must not be empty");
        Objects.requireNonNull(valueType, "valueType");
        Objects.requireNonNull(lane, "lane");
    }

    /** 校验该值是否满足本引脚的车道与类型契约。 */
    public boolean acceptsValue(@Nullable Object value) {
        if (lane == SignalLane.EVENT) {
            return valueType == Void.class ? value == null : valueType.isInstance(value);
        }
        return value == EmptySignal.INSTANCE || valueType.isInstance(value);
    }

    /** 构造本引脚在指定到达频道上的槽位键。 */
    public SignalSlotKey slotKey(String channel) {
        return new SignalSlotKey(channel, id);
    }

    /**
     * 安装时按配置顺序预制物理线程反复读取的槽键。频道内容和发送方仍由信号总线管理。
     * @param channels 该引脚的有序输入频道
     * @return 各频道的不可变键，按安装实例持有
     */
    public SignalSlotKey[] slotKeys(List<String> channels) {
        SignalSlotKey[] keys = new SignalSlotKey[channels.size()];
        for (int i = 0; i < keys.length; ++i) keys[i] = slotKey(channels.get(i));
        return keys;
    }
}
