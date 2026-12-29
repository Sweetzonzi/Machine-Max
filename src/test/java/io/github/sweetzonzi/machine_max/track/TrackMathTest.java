package io.github.sweetzonzi.machine_max.track;

import io.github.sweetzonzi.machine_max.common.mech.signal.TrackControlSignal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 测试台架的单流伺服模型，单独核对多输入分摊与功率换算。
 */
class TrackMathTest {

    @Test
    void singleInputFeedbackReturnsMeasuredSpeed() {
        assertEquals(7.5f, TrackServoReference.feedbackForProducer(7.5f, 12f, 12f, 12f, 120f), 1e-5f);
        assertEquals(-7.5f, TrackServoReference.feedbackForProducer(-7.5f, -12f, -12f, 12f, 120f), 1e-5f);
    }

    @Test
    void multiInputFeedbackSumsToMeasuredSpeed() {
        float actual = 9f;
        float total = 6f + 3f;
        float absTotal = 9f;
        float a = TrackServoReference.feedbackForProducer(actual, 6f, total, absTotal, 120f);
        float b = TrackServoReference.feedbackForProducer(actual, 3f, total, absTotal, 120f);
        assertEquals(actual, a + b, 1e-5f);
        assertEquals(6f, a, 1e-5f);
        assertEquals(3f, b, 1e-5f);
    }

    @Test
    void opposingInputsFallBackToCommandWithoutNaN() {
        float a = TrackServoReference.feedbackForProducer(4f, 5f, 0f, 10f, 120f);
        float b = TrackServoReference.feedbackForProducer(4f, -5f, 0f, 10f, 120f);
        assertEquals(5f, a, 1e-5f);
        assertEquals(-5f, b, 1e-5f);
        assertTrue(Float.isFinite(a) && Float.isFinite(b));
    }

    @Test
    void feedbackIsClampedToMaxSpeed() {
        float value = TrackServoReference.feedbackForProducer(1e6f, 1f, 1f, 1f, 120f);
        assertEquals(120f, value, 1e-5f);
    }

    @Test
    void controlSignalClampsBrakeFields() {
        TrackControlSignal signal = new TrackControlSignal(2f, -1f, true);
        assertEquals(1f, signal.brakeControl(), 1e-5f);
        assertEquals(0f, signal.handBrakeControl(), 1e-5f);
        assertTrue(signal.clutchEngaged());
    }
}
