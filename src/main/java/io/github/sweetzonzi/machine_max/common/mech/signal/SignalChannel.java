package io.github.sweetzonzi.machine_max.common.mech.signal;

import org.jetbrains.annotations.Nullable;

import java.util.concurrent.ConcurrentHashMap;

public class SignalChannel extends ConcurrentHashMap<ISignalSender, Object> {
    private final ConcurrentHashMap<ISignalSender, Integer> priorities = new ConcurrentHashMap<>(2);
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

    public Object getFirstSignal() {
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
        return super.put(key, value);
    }

    public int priorityOf(ISignalSender sender) {
        Integer recorded = priorities.get(sender);
        if (recorded != null) return recorded;
        return Signal.priorityOf(get(sender));
    }

    @Override
    public Object remove(Object key) {
        priorities.remove(key);
        return super.remove(key);
    }

    @Override
    public void clear() {
        priorities.clear();
        super.clear();
    }
}
