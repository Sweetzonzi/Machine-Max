package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 只通过主线程的游戏刻、候选与扣弹结果验证轮射时序。 */
class RippleSequenceTest {
    @Test
    void expiryUsesGameTimeAndPreservesFractions() {
        assertEquals(List.of(0, 20, 40), shots(1, 41));
        assertEquals(List.of(0, 4, 8, 12), shots(.2f, 13));
        assertEquals(List.of(0, 3, 5, 8, 10), shots(.125f, 11));
    }

    private static List<Integer> shots(float seconds, int ticks) {
        var times = new ArrayList<Integer>();
        var sequence = new RippleSequence();
        for (int tick = 0; tick < ticks; tick++) {
            sequence.tick();
            int index = sequence.select(3, i -> true);
            if (index < 0) continue;
            assertEquals(times.size() % 3, index);
            times.add(tick);
            sequence.commit(index, 3, seconds);
            assertFalse(sequence.ready());
        }
        return times;
    }

    @Test
    void onlySuccessfulConsumptionMovesTheCursorOrStartsTheInterval() {
        var sequence = new RippleSequence();
        assertEquals(-1, sequence.select(0, i -> true));
        assertEquals(-1, sequence.select(4, i -> false));
        assertEquals(2, sequence.select(4, i -> i >= 2));
        // 遮挡导致选中的管未扣弹。下一刻可以从同一位置选择。
        sequence.tick();
        assertEquals(0, sequence.select(4, i -> true));
        sequence.commit(2, 4, .125f);
        for (int i = 0; i < 20; i++) sequence.tick();
        assertEquals(3, sequence.select(4, i -> true));
        sequence.commit(3, 4, .125f);
        sequence.tick();
        sequence.tick();
        assertFalse(sequence.ready());
        sequence.tick();
        assertEquals(0, sequence.select(4, i -> true));
    }
}
