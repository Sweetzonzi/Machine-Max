package io.github.sweetzonzi.machine_max.common.mech.signal;

import io.github.sweetzonzi.machine_max.MachineMax;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 一次事件投递的会话：记录已经投递过的 {@code (接收者, 到达频道, 引脚)} 组合，重复到达时跳过。
 *
 * <p>值车道靠值与越级量不变时不转发终止，事件车道用重访检测终止环路。同一接收者在同一个
 * {@code (到达频道, 引脚)} 上只投递一次，经不同到达频道或不同引脚到达时各投一次。
 *
 * <p>会话按线程常驻、每次顶层 emit 清空：{@link #begin()} 把深度加一，由 0 变 1 时清表；
 * {@link #end()} 在 {@code finally} 里减一，归零时再清一次。回调抛异常时 {@code finally} 仍会
 * 减深度，下一次顶层 emit 从空表开始，脏数据不跨 emit 存活。
 *
 * <p><b>线程：</b>会话挂在线程上、不跨线程共享；回调在调用方线程上同步执行。
 */
final class EventDispatch {

    private static final ThreadLocal<EventDispatch> CURRENT = new ThreadLocal<>();

    private final Map<ISignalReceiver, Set<SignalSlotKey>> visited = new IdentityHashMap<>();
    private int depth;

    private EventDispatch() {
    }

    /** 当前线程的投递会话；没有外层 emit 时按需创建。 */
    static EventDispatch current() {
        EventDispatch session = CURRENT.get();
        if (session == null) {
            session = new EventDispatch();
            CURRENT.set(session);
        }
        return session;
    }

    /**
     * 把一次事件投递给一个接收者：首次到达时按角色分派，重访直接返回。
     */
    static void dispatch(ISignalReceiver target, String channel, SignalPin<?> pin, ISignalSender sender,
                         @Nullable Object payload, int priority) {
        if (!current().visit(target, pin.slotKey(channel))) {
            MachineMax.LOGGER.debug("事件重访已抑制：接收者 {} 频道 {} 引脚 {}（发送者 {}）",
                    target.getSignalAddress(), channel, pin.id(),
                    sender instanceof ISignalReceiver receiver ? receiver.getSignalAddress() : sender.getClass().getSimpleName());
            return;
        }
        if (target instanceof ISignalBus bus) bus.broadcastEvent(channel, pin, sender, payload, priority);
        else target.onSignalEvent(channel, pin, sender, payload, priority);
    }

    /** 首次到达返回 {@code true}；同一 {@code (接收者, 频道, 引脚)} 的第二次到达返回 {@code false}。 */
    boolean visit(ISignalReceiver receiver, SignalSlotKey slotKey) {
        return visited.computeIfAbsent(receiver, k -> new HashSet<>(2)).add(slotKey);
    }

    /** 顶层 emit 开始时清表；嵌套 emit 只加深深度。调用点包在 {@code try/finally} 里。 */
    void begin() {
        if (depth++ == 0) visited.clear();
    }

    /** 与 {@link #begin()} 配对；深度归零时清表，脏数据不跨 emit 存活。 */
    void end() {
        if (--depth == 0) visited.clear();
    }
}
