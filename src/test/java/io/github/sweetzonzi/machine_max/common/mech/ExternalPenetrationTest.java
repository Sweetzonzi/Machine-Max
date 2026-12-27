package io.github.sweetzonzi.machine_max.common.mech;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 无需加载枪械模组，用固定输入验证各类外部命中的共同穿深规则。 */
class ExternalPenetrationTest {
    /**
     * 任意线程核对 TaCZ 步枪、反器材步枪、L2A6 两种炮弹及全穿甲高伤害样本。
     */
    @Test
    void matchesReferenceHits() {
        assertEquals(5.174419, ExternalPenetration.estimate(7f, 0.2f), 1e-5);
        assertEquals(6.764502, ExternalPenetration.estimate(9f, 0.25f), 1e-5);
        assertEquals(48.852465, ExternalPenetration.estimate(75f, 0.75f), 1e-5);
        assertEquals(113.417901, ExternalPenetration.estimate(200f, 1f), 1e-5);
        assertEquals(32.958369, ExternalPenetration.estimate(100f, 0f), 1e-5);
        assertEquals(279.518526, ExternalPenetration.estimate(700f, 1f), 2e-5);
    }

    /**
     * 任意线程检查分数伤害与极小伤害的精度，并验证两端均能随高伤害持续增长。
     */
    @Test
    void bothCurvesRetainFractionalDamageAndHaveNoCeiling() {
        assertEquals(0.29850993, ExternalPenetration.estimate(0.5f, 0f), 1e-6);
        assertEquals(6e-21, ExternalPenetration.estimate(1e-20f, 0f), 1e-27);
        assertEquals(91.335673, ExternalPenetration.estimate(1000f, 0f), 1e-5);
        assertEquals(361.359943, ExternalPenetration.estimate(1000f, 1f), 2e-5);
        for (float ratio : new float[]{0f, 0.5f, 1f}) {
            float large = ExternalPenetration.estimate(1_000_000f, ratio);
            float max = ExternalPenetration.estimate(Float.MAX_VALUE, ratio);
            assertTrue(large > ExternalPenetration.estimate(1000f, ratio));
            assertTrue(Float.isFinite(max) && max > large);
        }
    }

    /**
     * 任意线程验证比例对完整伤害的两端结果线性插值，伤害等步长增长时穿深增量递减。
     */
    @Test
    void blendsWholeHitEstimatesLinearlyWithDiminishingDamageReturns() {
        for (float d : new float[]{1, 6, 10, 30, 100, 1000}) {
            float low = ExternalPenetration.estimate(d, 0f);
            float high = ExternalPenetration.estimate(d, 1f);
            assertTrue(low < high);
            for (float ratio : new float[]{0f, 0.25f, 0.5f, 0.75f, 1f}) {
                float first = ExternalPenetration.estimate(d, ratio);
                assertEquals(low * (1.0 - ratio) + high * ratio, first, Math.ulp(first));
                float next = ExternalPenetration.estimate(2 * d, ratio);
                float last = ExternalPenetration.estimate(3 * d, ratio);
                assertTrue(first < next && next < last && next - first > last - next);
            }
        }
    }

    /**
     * 任意线程验证非有限伤害、非正伤害与越界穿甲比例的处理。
     */
    @Test
    void handlesInvalidInputs() {
        for (float bad : new float[]{Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY}) {
            assertEquals(0f, ExternalPenetration.estimate(bad, 0.5f));
            assertEquals(ExternalPenetration.estimate(8f, 0f), ExternalPenetration.estimate(8f, bad));
        }
        assertEquals(0f, ExternalPenetration.estimate(-1f, 1f));
        assertEquals(0f, ExternalPenetration.estimate(0f, 1f));
        assertEquals(ExternalPenetration.estimate(8f, 0f), ExternalPenetration.estimate(8f, -0.1f));
        assertEquals(ExternalPenetration.estimate(8f, 1f), ExternalPenetration.estimate(8f, 2f));
    }
}
