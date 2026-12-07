package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import io.github.sweetzonzi.machine_max.client.render.gui.screen.AiRuleDragLayout.OffsetMotion;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.AiRuleDragLayout.Slot;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BasicAiRuleDragLayoutTest {
    private static final List<Slot> SLOTS = List.of(
            row(2, 22), row(26, 58), row(62, 80), row(84, 104));

    private static Slot row(double top, double bottom) {
        return new Slot(top, bottom, top, bottom, false);
    }

    @Test
    void usesUnshiftedNeighborCentersInEitherDirection() {
        var layout = new AiRuleDragLayout(SLOTS, 1);
        assertEquals(1, layout.destination(28));
        assertEquals(2, layout.destination(30));
        assertEquals(3, layout.destination(100));
        assertEquals(1, layout.destination(-30));
        assertEquals(0, layout.destination(-31));
        assertEquals(1, layout.destination(0));
    }

    @Test
    void opensExactlyOneSourceSlotWhenMovingDown() {
        var layout = new AiRuleDragLayout(SLOTS, 1);
        assertEquals(0, layout.offsetFor(0, 3));
        assertEquals(46, layout.offsetFor(1, 3));
        assertEquals(-36, layout.offsetFor(2, 3));
        assertEquals(-36, layout.offsetFor(3, 3));
    }

    @Test
    void opensExactlyOneSourceSlotWhenMovingUpAndRestoresOnCancel() {
        var layout = new AiRuleDragLayout(SLOTS, 2);
        assertEquals(-60, layout.offsetFor(2, 0));
        assertEquals(22, layout.offsetFor(0, 0));
        assertEquals(22, layout.offsetFor(1, 0));
        assertEquals(0, layout.offsetFor(3, 0));
        for (int i = 0; i < SLOTS.size(); i++) assertEquals(0, layout.offsetFor(i, 2));
    }

    @Test
    void crossesTheHeaderOfAnExpandedEntryButMovesItsFullHeight() {
        var slots = List.of(row(0, 20), new Slot(24, 184, 24, 44, true), row(188, 208), row(212, 232));
        var collapsed = new AiRuleDragLayout(slots, 0);
        assertEquals(0, collapsed.destination(23));
        assertEquals(1, collapsed.destination(24));
        assertEquals(164, collapsed.offsetFor(0, 1));

        var expanded = new AiRuleDragLayout(slots, 1);
        assertEquals(0, expanded.destination(-25));
        assertEquals(1, expanded.destination(19));
        assertEquals(2, expanded.destination(20));
        assertEquals(2, expanded.destination(43));
        assertEquals(3, expanded.destination(44));
        assertEquals(24, expanded.offsetFor(1, 2));
        assertEquals(-164, expanded.offsetFor(2, 2));
        assertEquals(1, expanded.destination(0));
    }

    @Test
    void preservesTheExpandedEntryWhenItMovesOrAnotherEntryPassesIt() {
        assertEquals(3, AiRuleList.selectionAfterMove(1, 1, 3));
        assertEquals(0, AiRuleList.selectionAfterMove(2, 2, 0));
        assertEquals(1, AiRuleList.selectionAfterMove(2, 0, 3));
        assertEquals(3, AiRuleList.selectionAfterMove(2, 3, 0));
        assertEquals(3, AiRuleList.selectionAfterMove(3, 0, 1));
        assertEquals(-1, AiRuleList.selectionAfterMove(-1, 0, 1));
    }

    @Test
    void shiftsThroughIntermediatePositionsAndReversesFromTheCurrentOffset() {
        var layout = new AiRuleDragLayout(SLOTS, 1);
        long start = 10;
        long duration = OffsetMotion.DURATION_NANOS;
        var shift = new OffsetMotion(0, layout.offsetFor(2, 2), start);
        long reverseAt = start + duration / 2;
        double current = shift.at(reverseAt);
        assertTrue(shift.to() < current && current < 0);
        assertFalse(shift.finished(reverseAt));

        var reverse = new OffsetMotion(current, 0, reverseAt);
        assertEquals(current, reverse.at(reverseAt));
        assertTrue(reverse.at(reverseAt + duration / 2) > current);
        assertEquals(0, reverse.at(reverseAt + duration));
        assertTrue(reverse.finished(reverseAt + duration));
    }
}
