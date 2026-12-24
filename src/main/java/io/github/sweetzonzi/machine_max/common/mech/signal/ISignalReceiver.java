package io.github.sweetzonzi.machine_max.common.mech.signal;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentMap;

public interface ISignalReceiver {
    /**
     * 返回此接收者在信号路由中的寻址名（目标名）。
     * <p>与身份名区分：身份名仅用于日志 / 翻译，不参与任何路由；路由一律使用本方法。
     * 保留地址：{@code "local"}（AbstractPart）、{@code "global"}（装配体）。</p>
     */
    String getSignalAddress();

    ConcurrentMap<SignalSlotKey, SignalChannel> getSignalInputChannels();

    /**
     * 声明本接收者支持的功能引脚列表。
     * <p>默认返回空列表（只参与频道发现、不消费任何功能引脚）。总线与端口等透明传输节点覆写
     * {@link #acceptsPin(SignalPin)} 返回 {@code true}。</p>
     */
    default List<SignalPin<?>> getSignalPins() {
        return List.of();
    }

    /**
     * 判断本接收者是否接受指定引脚。
     */
    default boolean acceptsPin(SignalPin<?> pin) {
        if (pin == null) return false;
        for (SignalPin<?> supported : getSignalPins()) {
            if (supported == pin || supported.id().equals(pin.id())) return true;
        }
        return false;
    }

    /**
     * 返回此接收者的信号存储表，供 Molang 的 {@code get / get_str} 查询。
     * <p>无存储的接收者返回 {@code null}。</p>
     */
    @Nullable
    default Map<String, Object> getSignalStorage() {
        return null;
    }

    default SignalResult onSignalUpdated(String channelName, SignalPin<?> pin, ISignalSender sender) {
        return SignalResult.PASS;
    }

    /**
     * 事件到达。与 {@link #onSignalUpdated(String, SignalPin, ISignalSender)} 并列：
     * 一个表示某来源在某引脚上的持续值变化，一个表示某引脚上刚刚发生了一次瞬时事件。
     * <p>
     * 不写输入槽、不写存储表、没有返回值。同一频道同一引脚重复投递时每次都到达，
     * 去重只发生在投递会话的重访判定（{@code (接收者, 到达频道, 引脚)}）上。
     * <p>
     * <b>调用线程：</b>发送方的线程。本方法不做线程切换；按名投递限主线程，
     * 物理步只按实例投递给不触碰动画状态机的接收者。
     *
     * @param channelName 到达频道（{@link SignalPins#ANIM_EVENT} 时也是动画状态机事件名）
     * @param pin         事件引脚
     * @param sender      原始发送者
     * @param payload     负载；无负载脉冲传 {@code null}
     * @param priority    发送方出口处的频道越级量（0 表示未越级）
     */
    default void onSignalEvent(String channelName, SignalPin<?> pin, ISignalSender sender,
                               @Nullable Object payload, int priority) {
    }

    default SignalChannel getSignalChannel(String channelName, SignalPin<?> pin) {
        SignalChannel channel = getSignalInputChannels().computeIfAbsent(pin.slotKey(channelName),
                k -> new SignalChannel(pin));
        if (channel.getPin() == null) channel.setPin(pin);
        return channel;
    }

    /**
     * 读取指定发送者在 {@code (channelName, pin)} 槽位上的有效值；槽位不存在、已释放（{@link EmptySignal}）
     * 或值不满足引脚类型时返回 {@code null}，不创建空槽。
     */
    @Nullable
    default <T> T getSignalValueFrom(String channelName, SignalPin<T> pin, ISignalSender sender) {
        SignalChannel channel = getSignalInputChannels().get(pin.slotKey(channelName));
        if (channel == null) return null;
        Object value = channel.get(sender);
        if (value == null || value == EmptySignal.INSTANCE) return null;
        return pin.valueType().isInstance(value) ? pin.valueType().cast(value) : null;
    }

    /**
     * 返回此接收者接受处理的全部信号频道列表。
     * 列表顺序表示档位优先级（靠前的频道档位高）。默认返回空列表。
     */
    default List<String> getAcceptedChannels() {
        return List.of();
    }

    /**
     * 是否接受所有经过连接器路由输入的频道（引脚仍需通过 {@link #acceptsPin(SignalPin)} 校验）。
     */
    default boolean acceptAllRoutingInput() {
        return false;
    }

    /**
     * 是否接受所有总线广播输入的频道（引脚仍需通过 {@link #acceptsPin(SignalPin)} 校验）。
     */
    default boolean acceptAllBroadcastInput() {
        return false;
    }
}
