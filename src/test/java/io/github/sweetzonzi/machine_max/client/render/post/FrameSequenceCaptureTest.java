package io.github.sweetzonzi.machine_max.client.render.post;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FrameSequenceCaptureTest {
    @Test
    void frameClockCanSampleSeveralTimesInOneTick() {
        var clock = new FrameSequenceCapture.Clock("frame", 2);
        assertTrue(clock.sample(0, 0));
        assertFalse(clock.sample(1, 0));
        assertTrue(clock.sample(2, 0));
        assertFalse(clock.sample(3, 8));
        assertTrue(clock.sample(4, 8));
    }

    @Test
    void tickClockSkipsDuplicatesAndDoesNotCatchUpWithCopies() {
        var clock = new FrameSequenceCapture.Clock("tick", 2);
        assertTrue(clock.sample(0, 1));
        assertFalse(clock.sample(1, 1));
        assertFalse(clock.sample(2, 2));
        assertTrue(clock.sample(3, 7));
        assertFalse(clock.sample(4, 7));
        assertFalse(clock.sample(5, 8));
        assertTrue(clock.sample(6, 9));
    }

    @Test
    void rejectsUnknownClockAndInvalidIntervals() {
        assertThrows(IllegalArgumentException.class, () -> new FrameSequenceCapture.Clock("", 1));
        assertThrows(IllegalArgumentException.class, () -> new FrameSequenceCapture.Clock("tick", 0));
        assertThrows(IllegalArgumentException.class, () -> new FrameSequenceCapture.Clock("frame", -1));
    }
}
