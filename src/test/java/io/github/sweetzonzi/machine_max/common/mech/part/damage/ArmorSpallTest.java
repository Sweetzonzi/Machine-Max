package io.github.sweetzonzi.machine_max.common.mech.part.damage;

import io.github.sweetzonzi.machine_max.common.mech.part.damage.ArmorSpall;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ArmorSpall} 的数量曲线、单束上限、初速比例与取整契约。
 *
 * <p>示例配置取"每 10 mm 满额 4 片、起产 0.85、满额 2.0"——这是文档里的钢材标定算例，
 * 不是任何内容包的实际取值；断言的是曲线本身，改内容包不会让这些用例变红。</p>
 */
class ArmorSpallTest {

    private static final float PER_10_MM = 4f;
    private static final float START = 0.85f;
    private static final float FULL = 2.0f;

    private static float fragments(float thicknessMm, float relative) {
        return ArmorSpall.expectedFragments(PER_10_MM, thicknessMm, relative, START, FULL);
    }

    @Test
    void thicknessScalesFullYield() {
        // 满额片数只由物理厚度给出：100 mm 板满额 40 片，20 mm 板 8 片，5 mm 板 2 片
        assertEquals(40f, fragments(100f, FULL), 1e-4f);
        assertEquals(8f, fragments(20f, FULL), 1e-4f);
        assertEquals(2f, fragments(5f, FULL), 1e-4f);
    }

    @Test
    void relativePenetrationInterpolatesLinearlyBetweenRatios() {
        assertEquals(0f, fragments(100f, START), 1e-4f, "起产比值本身不出片");
        assertEquals(0f, fragments(100f, 0.5f), 1e-4f, "低于起产线不出片");
        assertEquals(3.4783f, fragments(100f, 0.95f), 1e-3f);
        assertEquals(5.2174f, fragments(100f, 1.0f), 1e-3f);
        assertEquals(20f, fragments(100f, 1.425f), 1e-3f, "区间中点给一半");
        assertEquals(40f, fragments(100f, FULL), 1e-4f);
        assertEquals(40f, fragments(100f, 3.5f), 1e-4f, "超过满额比值不再增加");
    }

    @Test
    void thinPlateNeedsOvermatchToProduceAnything() {
        // 极薄板即使过穿也可能不出片：1 mm 板满额期望 0.4 片
        assertEquals(0.4f, fragments(1f, FULL), 1e-4f);
        assertEquals(0.6957f, fragments(20f, 0.95f), 1e-3f);
        assertEquals(0f, fragments(1f, START), 1e-4f);
    }

    @Test
    void equivalentArmorOnlyMovesRelativePenetration() {
        // 两块都配 100 mm 物理厚度，等效装甲 400 与 800；同一 P_eff = 400 命中 → r = 1 与 0.5
        assertEquals(5.2174f, fragments(100f, 1.0f), 1e-3f);
        assertEquals(0f, fragments(100f, 0.5f), 1e-4f);
    }

    @Test
    void zeroFullYieldNeverProducesFragments() {
        assertEquals(0f, ArmorSpall.expectedFragments(0f, 100f, FULL, START, FULL), 1e-4f);
    }

    @Test
    void degenerateInputsYieldNothing() {
        assertEquals(0f, ArmorSpall.expectedFragments(PER_10_MM, 0f, FULL, START, FULL), 1e-4f);
        assertEquals(0f, ArmorSpall.expectedFragments(PER_10_MM, 100f, Float.NaN, START, FULL), 1e-4f);
        assertEquals(0f, ArmorSpall.expectedFragments(PER_10_MM, 100f, FULL, FULL, FULL), 1e-4f,
                "两个比值相等时区间退化");
        assertEquals(0f, ArmorSpall.expectedFragments(PER_10_MM, 100f, FULL, 2.5f, 2.0f), 1e-4f,
                "起产线高于满额线时区间倒置");
    }

    @Test
    void speedScalesWithIncidentPenetrationAndCapsAtFull() {
        // 80 mm RHA 达到满速：20/40/80/120 → 25%/50%/100%/100%
        assertEquals(75f, ArmorSpall.fragmentSpeed(300f, 20f), 1e-3f);
        assertEquals(150f, ArmorSpall.fragmentSpeed(300f, 40f), 1e-3f);
        assertEquals(300f, ArmorSpall.fragmentSpeed(300f, 80f), 1e-3f);
        assertEquals(300f, ArmorSpall.fragmentSpeed(300f, 120f), 1e-3f);
        assertEquals(0f, ArmorSpall.fragmentSpeed(300f, 0f), 1e-4f);
    }

    @Test
    void burstCountIsCappedAtThirty() {
        // 曲线本身没有上限（100 mm 板满额 40 片），取整后按单束上限截平
        assertEquals(30, ArmorSpall.capBurst(40));
        assertEquals(30, ArmorSpall.capBurst(80));
        assertEquals(30, ArmorSpall.capBurst(30));
        assertEquals(12, ArmorSpall.capBurst(12), "低于上限的片数原样返回");
        assertEquals(0, ArmorSpall.capBurst(0));
        assertEquals(0, ArmorSpall.capBurst(-3));
    }

    @Test
    void integerExpectationNeedsNoDraw() {
        for (int i = 0; i < 1000; i++) {
            assertEquals(3, ArmorSpall.rollFragments(3f));
            assertEquals(0, ArmorSpall.rollFragments(0f));
            assertEquals(0, ArmorSpall.rollFragments(-1f));
        }
    }

    @Test
    void fractionalExpectationRoundsUpWithMatchingProbability() {
        // 期望 2.4 = 60% 给 2 片、40% 给 3 片；长期平均等于期望
        long total = 0;
        int samples = 200_000;
        for (int i = 0; i < samples; i++) {
            int count = ArmorSpall.rollFragments(2.4f);
            assertTrue(count == 2 || count == 3, "只可能给 2 或 3 片，实际 " + count);
            total += count;
        }
        assertEquals(2.4, (double) total / samples, 0.02,
                "长期平均必须收敛到用于舍入的期望片数");
    }
}
