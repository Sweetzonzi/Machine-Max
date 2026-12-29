package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponFireMode;

import java.util.IdentityHashMap;
import java.util.List;

import static io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr.FireMode.RIPPLE;
import static io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponFireMode.Trigger.*;

/**
 * 一个武器站的业务刻调度。每刻先读扳机，再选管，只有发射器成功取弹后才记账。
 * 首刻齐射的参与管由成功回执确定。未发请求只占一个位置，不保存瞄准点和射手。
 */
final class FireSequence<T> {
    private final IdentityHashMap<T, Integer> remaining = new IdentityHashMap<>();
    private WeaponFireMode mode;
    private long tick, expires = -1, nextRepeat;
    private int rippleLeft;
    private boolean continuing, started, held, spent, requesting;

    /**
     * 主线程在一刻收尾后判断是否保留有限轮次的目标。
     * @return 下刻会继续同一轮射击时为真
     */
    boolean continuing() {
        return continuing;
    }

    void cancel() {
        remaining.clear();
        continuing = started = requesting = held = spent = false;
        expires = -1;
        nextRepeat = 0;
    }

    /** 按下当刻有效，配置的 N 刻从下一刻起计。成功首发后即消费该请求。 */
    boolean begin(WeaponFireMode mode, boolean down, boolean pressed) {
        tick++;
        this.mode = mode;
        started = false;
        if (mode.trigger() == HOLD && (!down || pressed)) {
            continuing = false;
            remaining.clear();
            spent = false;
        }
        held = down;
        if (pressed && tick > expires && (!continuing || mode.inputBuffer() > 0)) {
            expires = tick + mode.inputBuffer();
        }
        boolean permitted = tick <= expires || down && (mode.trigger() == REPEAT || mode.trigger() == HOLD && !spent);
        requesting = continuing || permitted && tick >= nextRepeat;
        return requesting;
    }

    /** 已经开始的轮次不跨换装、失权或整组拒射。短暂冷却的管仍属于本轮。 */
    void retain(List<T> available, java.util.function.Predicate<T> ready) {
        if (!continuing) return;
        if (mode.pattern() == RIPPLE) {
            for (T tube : available) if (ready.test(tube)) return;
        } else {
            remaining.keySet().removeIf(tube -> !available.contains(tube) || !ready.test(tube));
            if (!remaining.isEmpty()) return;
        }
        continuing = requesting = false;
    }

    int limit(T tube) {
        if (!requesting) return 0;
        if (mode.trigger() == HOLD && !held) return 1;
        if (mode.burstCount() == 0) return Integer.MAX_VALUE;
        if (mode.pattern() == RIPPLE) return 1;
        return continuing ? remaining.getOrDefault(tube, 0) : mode.burstCount();
    }

    void committed(T tube) {
        if (!continuing && !started) {
            expires = -1;
            started = true;
            rippleLeft = mode.burstCount();
            if (mode.trigger() == HOLD && mode.burstCount() > 0) spent = true;
        }
        if (mode.burstCount() == 0) return;
        if (mode.trigger() == REPEAT) {
            nextRepeat = tick + Math.max(1, (int) Math.ceil(mode.burstInterval() * 20f));
        }
        if (mode.pattern() == RIPPLE) {
            rippleLeft--;
        } else {
            int left = remaining.getOrDefault(tube, mode.burstCount()) - 1;
            if (left > 0) remaining.put(tube, left);
            else remaining.remove(tube);
        }
    }

    void finishTick() {
        if (!requesting || mode.burstCount() == 0) return;
        continuing = (continuing || started) && (mode.pattern() == RIPPLE ? rippleLeft > 0 : !remaining.isEmpty());
        requesting = false;
    }
}
