package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import io.github.sweetzonzi.machine_max.client.render.gui.screen.AiRuleDragLayout.OffsetMotion;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.AiRuleDragLayout.Slot;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BasicAiRuleDragLayoutTest {
    private static final List<Slot> SLOTS = List.of(new Slot(2, 22), new Slot(26, 58), new Slot(62, 80), new Slot(84, 104));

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
