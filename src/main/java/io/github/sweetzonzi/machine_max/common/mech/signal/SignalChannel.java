package io.github.sweetzonzi.machine_max.common.mech.signal;

import org.jetbrains.annotations.Nullable;

import java.util.concurrent.ConcurrentHashMap;

public class SignalChannel extends ConcurrentHashMap<ISignalSender, Object> {
    private final ConcurrentHashMap<ISignalSender, Integer> priorities = new ConcurrentHashMap<>(2);
    @Nullable
    private volatile ISignalSender lastSender;
    private volatile ISignalSender[] contenders;
    @Nullable
    private volatile SignalPin<?> pin;

    public SignalChannel() {
    }

    public SignalChannel(@Nullable SignalPin<?> pin) {
        this.pin = pin;
    }

    @Nullable
    public SignalPin<?> getPin() {
        return pin;
    }

    public void setPin(@Nullable SignalPin<?> pin) {
        this.pin = pin;
    }

    /**
     * 物理线程读取布尔值。越级量优先，其次是频道顺序和发送者安装序。
     * @param receiver 接收者
     * @param keys 按优先顺序冻结的槽位
     * @return 获胜者的值，全部释放时为 false
     */
    public static boolean active(ISignalReceiver receiver, SignalSlotKey[] keys) {
        int best = -1;
        boolean value = false;
        for (var key : keys) {
            var c = receiver.getSignalInputChannels().get(key);
            if (c == null || c.isEmpty()) continue;
            var sender = c.lastSender;
            if (sender != null && c.size() == 1) {
                int p = c.priorityOf(sender);
                if (p > best && c.get(sender) instanceof Boolean v) {
                    best = p;
                    value = v;
                }
                continue;
            }
            ISignalSender selected = null;
            var senders = c.contenders;
            if (senders == null || senders.length != c.size())
                c.contenders = senders = c.keySet().toArray(ISignalSender[]::new);
            for (var candidate : senders) {
                var entry = c.get(candidate);
                if (entry == null) c.contenders = null;
                if (!(entry instanceof Boolean v)) continue;
                int p = c.priorityOf(candidate);
                if (p > best || p == best && selected != null
                        && ISignalSender.compareSenders(candidate, selected) < 0) {
                    selected = candidate;
                    best = p;
                    value = v;
                }
            }
        }
        return value;
    }

    public Object getFirstSignal() {
        // 单发送者频道直接读表。多发送者保留原生遍历顺序，移除、清空和并发写入均以表为准。
        if (isEmpty()) return null;
        var sender = lastSender;
        if (sender != null && size() == 1) {
            var value = get(sender);
            if (value != null) return value;
        }
        var it = values().iterator();
        return it.hasNext() ? it.next() : null;
    }

    @Override
    public Object put(ISignalSender key, Object value) {
        return put(key, value, Signal.priorityOf(value));
    }

    public Object put(ISignalSender key, Object value, int priority) {
        int effective = value == EmptySignal.INSTANCE ? 0 : Math.max(0, priority);
        if (effective > 0) priorities.put(key, effective);
        else priorities.remove(key);
        Object previous = super.put(key, value);
        if (previous == null) contenders = null;
        if (lastSender != key) lastSender = key;
        return previous;
    }

    public int priorityOf(ISignalSender sender) {
        Integer recorded = priorities.get(sender);
        if (recorded != null) return recorded;
        return Signal.priorityOf(get(sender));
    }

    @Override
    public Object remove(Object key) {
        if (lastSender == key) lastSender = null;
        priorities.remove(key);
        Object removed = super.remove(key);
        contenders = null;
        return removed;
    }

    @Override
    public void clear() {
        lastSender = null;
        priorities.clear();
        super.clear();
        contenders = null;
    }
}
