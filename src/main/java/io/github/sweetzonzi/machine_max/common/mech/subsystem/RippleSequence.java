package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import java.util.function.IntPredicate;

/** 主线程按游戏刻调度轮射。计时单位与每管射速相同，空过的机会不累积。 */
final class RippleSequence {
    private int cursor;
    private long remaining;

    void reset() {
        cursor = 0;
        remaining = 0;
    }

    int cursor() {
        return cursor;
    }

    /** 到期刻保留不足一刻的余量。错过本刻则按下一次实际发射重新计时。 */
    void tick() {
        remaining = remaining > 0 ? remaining - FirePhase.TICK_UNITS : 0;
    }

    boolean ready() {
        return remaining <= 0;
    }

    /** 在稳定的整组下标中跳过不可用的管，只有成功扣弹才推进。 */
    int select(int size, IntPredicate eligible) {
        if (!ready()) return -1;
        for (int offset = 0; offset < size; offset++) {
            int index = (cursor + offset) % size;
            if (eligible.test(index)) return index;
        }
        return -1;
    }

    /** 本刻获准的管提交首发时消费一次轮射机会。 */
    void commit(int index, int size, float seconds) {
        if (!ready()) return;
        cursor = (index + 1) % size;
        remaining += Math.max(FirePhase.TICK_UNITS, Math.round(seconds * 20.0 * FirePhase.TICK_UNITS));
    }
}
