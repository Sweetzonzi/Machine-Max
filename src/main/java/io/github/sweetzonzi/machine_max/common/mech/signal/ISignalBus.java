package io.github.sweetzonzi.machine_max.common.mech.signal;

import io.github.sweetzonzi.machine_max.MachineMax;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 载具级 / 部件级信号总线接口。
 * <p>
 * 同时继承 {@link ISignalReceiver} 和 {@link ISignalSender}，作为透明传输节点接受全部引脚；
 * 具体分发由总线实现按引脚类型区分为 MoLang 存储写入（{@link SignalPins#STORAGE}）、动画事件
 * （{@link SignalPins#ANIM_EVENT}）以及向匹配 {@code (频道, 引脚)} 订阅者的业务广播。
 */
public interface ISignalBus extends ISignalReceiver, ISignalSender {

    @Override
    default boolean acceptsPin(SignalPin<?> pin) {
        return pin != null;
    }

    /**
     * 将业务值车道信号广播给所有接受该 {@code (频道, 引脚)} 的订阅者，保留原始发送者身份与越级量。
     */
    default void broadcast(String channel, SignalPin<?> pin, Object value, ISignalSender originalSender, int priority) {
        for (ISignalReceiver sub : getAllSubscribers()) {
            if ((sub.acceptAllBroadcastInput() || sub.getAcceptedChannels().contains(channel))
                    && sub.acceptsPin(pin)) {
                SignalChannel subChannel = sub.getSignalChannel(channel, pin);
                subChannel.put(originalSender, value, priority);
                sub.onSignalUpdated(channel, pin, originalSender);
            }
        }
    }

    default void broadcast(String channel, SignalPin<?> pin, Object value, ISignalSender originalSender) {
        broadcast(channel, pin, value, originalSender, Signal.priorityOf(value));
    }

    /** 获取所有已注册的订阅者 */
    Set<ISignalReceiver> getAllSubscribers();

    /**
     * 把一次事件分发给总线自己与接受该 {@code (频道, 引脚)} 的订阅者。
     * 总线自身先收到一次 {@link ISignalReceiver#onSignalEvent}，再按接受条件向订阅者分发。
     */
    default void broadcastEvent(String channel, SignalPin<?> pin, ISignalSender sender, @Nullable Object payload) {
        broadcastEvent(channel, pin, sender, payload, 0);
    }

    default void broadcastEvent(String channel, SignalPin<?> pin, ISignalSender sender,
                                @Nullable Object payload, int priority) {
        if (channel == null || channel.isEmpty() || pin == null
                || pin.lane() != SignalLane.EVENT || !pin.acceptsValue(payload)) {
            MachineMax.LOGGER.error("总线事件广播被拒：频道 {}，引脚 {}，负载 {}", channel, pin, payload);
            return;
        }
        int effectivePriority = Math.max(0, priority);
        EventDispatch session = EventDispatch.current();
        session.begin();
        try {
            onSignalEvent(channel, pin, sender, payload, effectivePriority);
            for (ISignalReceiver sub : getAllSubscribers()) {
                if ((sub.acceptAllBroadcastInput() || sub.getAcceptedChannels().contains(channel))
                        && sub.acceptsPin(pin)) {
                    EventDispatch.dispatch(sub, channel, pin, sender, payload, effectivePriority);
                }
            }
        } finally {
            session.end();
        }
    }

    /** 注册接收者为订阅者 */
    void subscribe(ISignalReceiver subscriber);

    /** 取消接收者的订阅 */
    void unsubscribe(ISignalReceiver subscriber);

    @Override
    default Map<String, Map<String, ISignalReceiver>> getTargets() {
        return Map.of();
    }

    @Override
    default Map<String, List<String>> getTargetNames() {
        return Map.of();
    }
}
