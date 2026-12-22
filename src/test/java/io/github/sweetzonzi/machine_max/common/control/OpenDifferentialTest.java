package io.github.sweetzonzi.machine_max.common.control;

import io.github.sweetzonzi.machine_max.common.mech.energy.MechPower;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 验证机械开放差速器在直行、转弯、下坡超转、极端打滑与反拖场景下的力学契约。 */
class OpenDifferentialTest {
    private static final float EPS = 1e-4f;

    /** 直行对称工况下，正反向输入与正负/不同减速比均退化为等功率、输入折算轴速，零减速比与未连接端被忽略。 */
    @Test
    void straightLineSymmetryMatchesEqualSplitAndIgnoresZeroRatio() {
        Map<String, Float> ratios = Map.of(
                "left", 2f,
                "right", -2f,
                "rear", 4f,
                "ignored", 0f,
                "disconnected", 2f
        );
        for (float inputSpeed : new float[]{10f, -10f}) {
            // 输入侧等效转速均为 inputSpeed * 0.6
            Map<String, Float> feedbacks = Map.of(
                    "left", inputSpeed * 0.6f / 2f,
                    "right", inputSpeed * 0.6f / -2f,
                    "rear", inputSpeed * 0.6f / 4f,
                    "ignored", 500f
            );
            Map<String, MechPower> out = OpenDifferential.distribute(1200f, inputSpeed, ratios, feedbacks);
            assertEquals(3, out.size());
            assertFalse(out.containsKey("ignored"));
            assertFalse(out.containsKey("disconnected"));

            float totalPower = 0f;
            float expectedInputTorque = 1200f / (3f * Math.abs(inputSpeed));
            for (String key : new String[]{"left", "right", "rear"}) {
                float ratio = ratios.get(key);
                MechPower mp = out.get(key);
                assertNotNull(mp);
                assertEquals(400f, mp.power(), EPS);
                assertEquals(inputSpeed / ratio, mp.speed(), EPS);
                assertEquals(expectedInputTorque, inputSideTorque(mp, ratio), EPS);
                totalPower += mp.power();
            }
            assertEquals(1200f, totalPower, EPS);
        }

        // 单有效输出端应原样透传功率与折算轴速
        Map<String, MechPower> single = OpenDifferential.distribute(
                500f, 8f, Map.of("only", -2f, "ignored", 0f), Map.of("only", -3f, "ignored", 99f));
        assertEquals(1, single.size());
        assertEquals(500f, single.get("only").power(), EPS);
        assertEquals(-4f, single.get("only").speed(), EPS);
    }

    /** 转弯差速时外侧目标轴速高于平均折算轴速、内侧低于平均折算轴速，各端折算扭矩相等且总功率守恒。 */
    @Test
    void corneringAsymmetryShiftsTargetsPreservesEqualTorqueAndConservesPower() {
        // 1. 正向与反向，对称相反减速比（典型左右驱动轮）
        Map<String, Float> ratios = Map.of("left", 2f, "right", -2f);
        for (float direction : new float[]{1f, -1f}) {
            float inputSpeed = direction * 10f;
            // 内侧左轮折算输入侧速度 8，外侧右轮折算输入侧速度 12
            Map<String, Float> feedbacks = Map.of(
                    "left", direction * 4f,
                    "right", -direction * 6f
            );
            Map<String, MechPower> out = OpenDifferential.distribute(1000f, inputSpeed, ratios, feedbacks);
            MechPower left = out.get("left");
            MechPower right = out.get("right");

            float baseLeft = inputSpeed / 2f;
            float baseRight = inputSpeed / -2f;
            assertTrue(Math.abs(right.speed()) > Math.abs(baseRight), "外侧目标轴速应高于平均折算轴速");
            assertTrue(Math.abs(left.speed()) < Math.abs(baseLeft), "内侧目标轴速应低于平均折算轴速");
            assertEquals(direction * 4f, left.speed(), EPS);
            assertEquals(-direction * 6f, right.speed(), EPS);
            assertEquals(400f, left.power(), EPS);
            assertEquals(600f, right.power(), EPS);
            assertEquals(1000f, left.power() + right.power(), EPS);

            float expectedInputTorque = 1000f / (2f * Math.abs(inputSpeed));
            assertEquals(expectedInputTorque, inputSideTorque(left, 2f), EPS);
            assertEquals(expectedInputTorque, inputSideTorque(right, -2f), EPS);
        }

        // 2. 不等减速比与四轮差速
        Map<String, Float> unequalRatios = Map.of("fl", 2f, "fr", 4f, "rl", 2f, "rr", 4f);
        // 折算输入侧速度：内侧 fl/rl = 8，外侧 fr/rr = 12
        Map<String, Float> fourWheelFb = Map.of("fl", 4f, "fr", 3f, "rl", 4f, "rr", 3f);
        Map<String, MechPower> fourOut = OpenDifferential.distribute(2000f, 10f, unequalRatios, fourWheelFb);
        assertEquals(4, fourOut.size());
        float sumPower = 0f;
        float expectedInputTorque = 2000f / (4f * 10f);
        for (var entry : fourOut.entrySet()) {
            float ratio = unequalRatios.get(entry.getKey());
            sumPower += entry.getValue().power();
            assertEquals(expectedInputTorque, inputSideTorque(entry.getValue(), ratio), EPS);
        }
        assertEquals(2000f, sumPower, EPS);
        assertEquals(4f, fourOut.get("fl").speed(), EPS);
        assertEquals(3f, fourOut.get("fr").speed(), EPS);
    }

    /** 下坡超转时所有车轮都快于输入轴速，各端目标轴速仍须低于实测轮速以保留发动机制动。 */
    @Test
    void downhillOverspeedKeepsAllTargetsBelowActualWheelSpeeds() {
        Map<String, Float> ratios = Map.of("left", 1f, "right", 1f);
        for (float direction : new float[]{1f, -1f}) {
            float inputSpeed = direction * 10f;
            float actualLeft = direction * 14f;
            float actualRight = direction * 16f;
            Map<String, MechPower> out = OpenDifferential.distribute(
                    1000f, inputSpeed, ratios, Map.of("left", actualLeft, "right", actualRight));
            MechPower left = out.get("left");
            MechPower right = out.get("right");

            assertEquals(direction * 9f, left.speed(), EPS);
            assertEquals(direction * 11f, right.speed(), EPS);
            assertTrue(Math.abs(left.speed()) < Math.abs(actualLeft), "下坡超转时左轮目标应低于实测轮速");
            assertTrue(Math.abs(right.speed()) < Math.abs(actualRight), "下坡超转时右轮目标应低于实测轮速");
            assertEquals(1000f, left.power() + right.power(), EPS);
            assertEquals(inputSideTorque(left, 1f), inputSideTorque(right, 1f), EPS);
        }

        // 极端不对称下坡超转触发上限钳位，双轮目标依然低于实测轮速
        Map<String, MechPower> extreme = OpenDifferential.distribute(
                1000f, 10f, ratios, Map.of("left", 15f, "right", 45f));
        assertTrue(extreme.get("left").speed() < 15f);
        assertTrue(extreme.get("right").speed() < 45f);
        assertEquals(10f * OpenDifferential.MIN_EFF_SPEED_SCALE, extreme.get("left").speed(), EPS);
        assertEquals(10f * OpenDifferential.MAX_EFF_SPEED_SCALE, extreme.get("right").speed(), EPS);
        assertEquals(1000f, extreme.get("left").power() + extreme.get("right").power(), EPS);
    }

    /** 单轮剧烈空转或内侧反转时不得换号或产生 NaN/Inf，目标转速有界、功率守恒且折算扭矩依然相等。 */
    @Test
    void extremeWheelSpinAndReversingInnerWheelStayBoundedAndEqualTorque() {
        Map<String, Float> ratios = Map.of("left", 2f, "right", -2f);
        float[][] feedbackCases = {
                // 内侧反转、外侧快转（前进）
                {10f, -5f, -25f},
                // 内侧静止、外侧剧烈空转（前进）
                {10f, 0f, -500f},
                // 反向行驶时内侧朝前反转、外侧剧烈空转
                {-10f, 5f, 300f}
        };
        for (float[] c : feedbackCases) {
            float inputSpeed = c[0];
            Map<String, MechPower> out = OpenDifferential.distribute(
                    1000f, inputSpeed, ratios, Map.of("left", c[1], "right", c[2]));
            MechPower left = out.get("left");
            MechPower right = out.get("right");

            assertFinite(left);
            assertFinite(right);
            assertTrue(left.speed() * (inputSpeed / 2f) > 0f, "内侧车轮目标转速不得换号");
            assertTrue(right.speed() * (inputSpeed / -2f) > 0f, "外侧车轮目标转速不得换号");

            float minWheelSpeed = Math.abs(inputSpeed) * OpenDifferential.MIN_EFF_SPEED_SCALE / 2f;
            float maxWheelSpeed = Math.abs(inputSpeed) * OpenDifferential.MAX_EFF_SPEED_SCALE / 2f;
            assertTrue(Math.abs(left.speed()) >= minWheelSpeed - EPS && Math.abs(left.speed()) <= maxWheelSpeed + EPS);
            assertTrue(Math.abs(right.speed()) >= minWheelSpeed - EPS && Math.abs(right.speed()) <= maxWheelSpeed + EPS);

            assertEquals(1000f, left.power() + right.power(), EPS);
            assertEquals(inputSideTorque(left, 2f), inputSideTorque(right, -2f), EPS);
        }
    }

    /** 负功率（反拖制动）保持等分与输入折算轴速；零功率输出零功率且维持连续的目标轴速。 */
    @Test
    void negativePowerAndZeroPowerBehaveCleanly() {
        Map<String, Float> ratios = Map.of("left", 2f, "right", -2f);
        Map<String, Float> cornerFb = Map.of("left", 4f, "right", -6f);

        // 负功率反拖：无论直行或转弯都均分功率并使用 inputSpeed / ratio，确保制动扭矩一致
        for (float inputSpeed : new float[]{10f, -10f}) {
            Map<String, MechPower> neg = OpenDifferential.distribute(-1000f, inputSpeed, ratios, cornerFb);
            assertEquals(-500f, neg.get("left").power(), EPS);
            assertEquals(-500f, neg.get("right").power(), EPS);
            assertEquals(inputSpeed / 2f, neg.get("left").speed(), EPS);
            assertEquals(inputSpeed / -2f, neg.get("right").speed(), EPS);
            assertEquals(inputSideTorque(neg.get("left"), 2f), inputSideTorque(neg.get("right"), -2f), EPS);
        }

        // 零功率（含 -0.0f）：各端功率均为 0，转弯目标轴速与正功率极限连续
        for (float zero : new float[]{0f, -0.0f}) {
            Map<String, MechPower> out = OpenDifferential.distribute(zero, 10f, ratios, cornerFb);
            assertEquals(0f, out.get("left").power(), 0f);
            assertEquals(0f, out.get("right").power(), 0f);
            assertEquals(4f, out.get("left").speed(), EPS);
            assertEquals(-6f, out.get("right").speed(), EPS);
        }
    }

    /** 无效输入返回空分配；单端非有限反馈安全退回等分直通，不得污染健康车轮。 */
    @Test
    void invalidInputsReturnEmptyAndNonFiniteFeedbackFallsBackSafely() {
        Map<String, Float> ratios = Map.of("left", 2f, "right", -2f);
        Map<String, Float> validFb = Map.of("left", 4f, "right", -6f);

        assertTrue(OpenDifferential.distribute(1000f, 0f, ratios, validFb).isEmpty());
        assertTrue(OpenDifferential.distribute(1000f, OpenDifferential.MIN_INPUT_SPEED * 0.5f, ratios, validFb).isEmpty());
        assertTrue(OpenDifferential.distribute(Float.NaN, 10f, ratios, validFb).isEmpty());
        assertTrue(OpenDifferential.distribute(Float.POSITIVE_INFINITY, 10f, ratios, validFb).isEmpty());
        assertTrue(OpenDifferential.distribute(1000f, Float.NaN, ratios, validFb).isEmpty());
        assertTrue(OpenDifferential.distribute(1000f, Float.NEGATIVE_INFINITY, ratios, validFb).isEmpty());
        assertTrue(OpenDifferential.distribute(1000f, 10f, Map.of("left", 0f, "right", Float.NaN), validFb).isEmpty());
        assertTrue(OpenDifferential.distribute(1000f, 10f, ratios, Map.of()).isEmpty());
        assertTrue(OpenDifferential.distribute(1000f, 10f, null, validFb).isEmpty());
        assertTrue(OpenDifferential.distribute(1000f, 10f, ratios, null).isEmpty());

        for (float bad : new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            Map<String, Float> badFb = new HashMap<>();
            badFb.put("left", bad);
            badFb.put("right", -6f);
            Map<String, MechPower> out = OpenDifferential.distribute(1000f, 10f, ratios, badFb);
            assertEquals(2, out.size());
            assertFinite(out.get("left"));
            assertFinite(out.get("right"));
            assertEquals(500f, out.get("left").power(), EPS);
            assertEquals(500f, out.get("right").power(), EPS);
            assertEquals(5f, out.get("left").speed(), EPS);
            assertEquals(-5f, out.get("right").speed(), EPS);
        }
    }

    private static float inputSideTorque(MechPower mp, float ratio) {
        return mp.power() / Math.abs(mp.speed()) / Math.abs(ratio);
    }

    private static void assertFinite(MechPower mp) {
        assertNotNull(mp);
        assertTrue(Float.isFinite(mp.power()), "功率必须有限: " + mp);
        assertTrue(Float.isFinite(mp.speed()), "转速必须有限: " + mp);
    }
}
