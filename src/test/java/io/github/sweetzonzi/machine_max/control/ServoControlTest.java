package io.github.sweetzonzi.machine_max.control;

import io.github.sweetzonzi.machine_max.common.control.ServoControl;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 校验物理线程中步首预测与步末采样的伺服指令。 */
class ServoControlTest {
    private static final float EPS = 1e-6f;

    /** 匀速运动时，两种输入在一次 ERP 修正后都应到达同一个步末位置。 */
    @Test
    void predictionAndSamplingAgreeAtDifferentStepSizesAndErps() {
        for (float erp : new float[]{0.2f, 0.5f, 1f}) {
            float steps = ServoControl.leadSteps(erp);
            for (float dt : new float[]{0.01f, 1f / 60f}) {
                float start = 0.3f;
                float delta = -0.6f * dt;
                float end = start + delta;
                float predicted = ServoControl.advance(start, delta, dt, steps, -1, 1);
                float sampled = ServoControl.sampledTarget(start, end, true, dt, steps, -1, 1);
                assertEquals(end, start + erp * (predicted - start), EPS);
                assertEquals(predicted, sampled, EPS);
            }
        }
    }

    /** 首次接管、目标突跳、停止和无效 ERP 均不应带入上一段运动的速度。 */
    @Test
    void missingOrDiscontinuousTrajectoryUsesPositionOnly() {
        float steps = ServoControl.leadSteps(0.2f);
        for (float previous : new float[]{Float.NaN, 0.4f, -0.8f}) {
            assertEquals(0.4f, ServoControl.sampledTarget(previous, 0.4f, false, 0.01f, steps, -1, 1));
        }
        for (float erp : new float[]{0, -1, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertEquals(0.4f, ServoControl.advance(0.4f, 0.01f, 0.1f, ServoControl.leadSteps(erp), -1, 1));
            assertEquals(0.4f, ServoControl.sampledTarget(0.39f, 0.4f, false, 0.1f, ServoControl.leadSteps(erp), -1, 1));
        }
    }

    /** 连续旋转跨过正负 π 时沿最短弧前进，平动轴和有限转轴不能跨圈取捷径。 */
    @Test
    void onlyContinuousRotationsWrap() {
        float before = (float) Math.PI - 0.01f;
        float after = -before;
        float steps = ServoControl.leadSteps(0.5f);
        assertEquals(after + 0.02f, ServoControl.sampledTarget(before, after, true, 0.05f, steps, 1, -1), EPS);
        assertEquals(before - 0.02f, ServoControl.sampledTarget(after, before, true, 0.05f, steps, 1, -1), EPS);
        assertEquals(after, ServoControl.sampledTarget(before, after, false, 0.05f, steps, 1, -1));
        assertEquals(after, ServoControl.sampledTarget(before, after, true, 0.05f, steps, -3.14f, 3.14f));
    }

    /** 前馈遵守正反向速限及行程，平动轴的单位为米。 */
    @Test
    void leadRespectsSpeedAndTravelLimits() {
        float steps = ServoControl.leadSteps(0.25f);
        assertEquals(0.08f, ServoControl.advance(0, 0.1f, 0.02f, steps, -1, 1), EPS);
        assertEquals(-0.11f, ServoControl.sampledTarget(0, -0.05f, false, 0.02f, steps, -1, 1), EPS);
        assertEquals(0.25f, ServoControl.sampledTarget(0.18f, 0.2f, false, 0.1f, steps, 0, 0.25f), EPS);
        assertEquals(0f, ServoControl.sampledTarget(0.02f, 0f, false, 0.1f, steps, 0, 0));
    }
}
