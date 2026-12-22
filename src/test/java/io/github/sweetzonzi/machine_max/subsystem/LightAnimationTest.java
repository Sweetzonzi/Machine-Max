package io.github.sweetzonzi.machine_max.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.LightAnimationState;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LightAnimation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 发光包络纯函数与客户端动画时间线的契约。
 *
 * <p>固定波形取值、占空比边界、相位与周期回绕、平滑开关沿，以及点亮、熄灭冻结、淡出尾段、
 * 重新点亮、硬切与到期清理的状态转换。测试不依赖 Minecraft 运行环境。</p>
 */
class LightAnimationTest {
    private static final float EPSILON = 1.0e-6f;

    /**
     * 构造测试用脉动配置。
     *
     * @param period        周期秒数
     * @param phase         归一化相位
     * @param min           波谷倍率
     * @param max           波峰倍率
     * @param fadeIn        淡入秒数
     * @param fadeOut       淡出秒数
     * @return 常驻测试配置
     */
    private static LightAnimation pulse(float period, float phase, float min, float max, float fadeIn, float fadeOut) {
        return new LightAnimation(LightAnimation.Mode.PULSE, period, phase, min, max, 0.5f,
                1, 0.0f, fadeIn, fadeOut);
    }

    /**
     * 构造测试用闪烁配置。
     *
     * @param period    周期秒数
     * @param phase     归一化相位
     * @param min       暗段倍率
     * @param max       亮段倍率
     * @param dutyCycle 高亮段比例
     * @param fadeOut   淡出秒数
     * @return 测试配置
     */
    private static LightAnimation blink(float period, float phase, float min, float max, float dutyCycle, float fadeOut) {
        return new LightAnimation(LightAnimation.Mode.BLINK, period, phase, min, max, dutyCycle,
                1, 0.0f, 0.0f, fadeOut);
    }

    /**
     * 构造测试用多脉冲闪烁配置，无开关渐变。
     *
     * @param period     周期秒数
     * @param phase      归一化相位
     * @param min        脉冲外与暗间隔的倍率
     * @param max        脉冲内倍率
     * @param dutyCycle  单个脉冲宽度占周期比例
     * @param flashCount 每周期脉冲数
     * @param flashGap   同一组内相邻脉冲间的暗段秒数
     * @return 测试配置
     */
    private static LightAnimation burst(float period, float phase, float min, float max,
                                        float dutyCycle, int flashCount, float flashGap) {
        return new LightAnimation(LightAnimation.Mode.BLINK, period, phase, min, max, dutyCycle,
                flashCount, flashGap, 0.0f, 0.0f);
    }

    @Test
    void steadyIsConstantOneAcrossAllAges() {
        LightAnimation steady = LightAnimation.DEFAULT;
        assertEquals(1.0f, steady.activeFactor(-5.0), EPSILON);
        assertEquals(1.0f, steady.activeFactor(0.0), EPSILON);
        assertEquals(1.0f, steady.activeFactor(0.001), EPSILON);
        assertEquals(1.0f, steady.activeFactor(9999.0), EPSILON);
    }

    @Test
    void pulseUsesRaisedCosineTroughAndPeak() {
        LightAnimation animation = pulse(2.0f, 0.0f, 0.2f, 1.0f, 0.0f, 0.0f);
        assertEquals(0.2f, animation.activeFactor(0.0), EPSILON, "u=0 起于波谷");
        assertEquals(0.6f, animation.activeFactor(0.5), EPSILON, "u=0.25 在中点");
        assertEquals(1.0f, animation.activeFactor(1.0), EPSILON, "u=0.5 到波峰");
        assertEquals(0.6f, animation.activeFactor(1.5), EPSILON, "下降沿对称");
        assertEquals(0.2f, animation.activeFactor(2.0), EPSILON, "整周期回到波谷");
        assertEquals(0.6f, animation.activeFactor(10.5), EPSILON, "多周期后保持周期");
        assertEquals(0.2f, animation.activeFactor(-1.0), EPSILON, "负年龄按 0");
    }

    @Test
    void phaseOffsetsShiftTheSameWaveform() {
        float period = 3.0f;
        LightAnimation red = pulse(period, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f);
        LightAnimation green = pulse(period, 1.0f / 3.0f, 0.0f, 1.0f, 0.0f, 0.0f);
        LightAnimation blue = pulse(period, 2.0f / 3.0f, 0.0f, 1.0f, 0.0f, 0.0f);
        // 周期起点红在谷底，绿蓝各占一相；等强三通道的瞬时线性光总量恒定。
        assertEquals(0.0f, red.activeFactor(0.0), EPSILON);
        assertEquals(0.75f, green.activeFactor(0.0), EPSILON);
        assertEquals(0.75f, blue.activeFactor(0.0), EPSILON);
        for (double t = 0.0; t < period * 2.0; t += 0.05) {
            float sum = red.activeFactor(t) + green.activeFactor(t) + blue.activeFactor(t);
            assertEquals(1.5f, sum, 2.0e-5f, "三通道等强同周期时线性总光通量守恒，t=" + t);
        }
    }

    @Test
    void pulseCanReachFullDepthAndStayWithinLimits() {
        LightAnimation full = pulse(1.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f);
        for (double t = 0.0; t < 4.0; t += 0.017) {
            float value = full.activeFactor(t);
            assertTrue(value >= 0.0f && value <= 1.0f, "亮度系数应落在 [0,1]，t=" + t + " value=" + value);
        }
        assertEquals(0.0f, full.activeFactor(0.0), EPSILON);
        assertEquals(1.0f, full.activeFactor(0.5), EPSILON);
    }

    @Test
    void blinkIsSquareWaveWithDutyBoundaryInDarkSegment() {
        LightAnimation animation = blink(1.0f, 0.0f, 0.0f, 1.0f, 0.25f, 0.0f);
        assertEquals(1.0f, animation.activeFactor(0.0), EPSILON);
        assertEquals(1.0f, animation.activeFactor(0.249), EPSILON);
        assertEquals(0.0f, animation.activeFactor(0.25), EPSILON, "高亮段右边界归暗段");
        assertEquals(0.0f, animation.activeFactor(0.999), EPSILON);
        assertEquals(1.0f, animation.activeFactor(1.0), EPSILON, "整周期回绕回亮段");
        assertEquals(0.0f, animation.activeFactor(1.25), EPSILON);
    }

    @Test
    void blinkBetweenTwoNonzeroLevelsAndPhaseOffset() {
        LightAnimation animation = blink(0.8f, 0.5f, 0.2f, 0.9f, 0.5f, 0.0f);
        assertEquals(0.2f, animation.activeFactor(0.0), EPSILON, "半周期相位使起点落在暗段");
        assertEquals(0.2f, animation.activeFactor(0.39), EPSILON);
        assertEquals(0.9f, animation.activeFactor(0.41), EPSILON);
        assertEquals(0.9f, animation.activeFactor(0.79), EPSILON);
        assertEquals(0.2f, animation.activeFactor(0.81), EPSILON);
    }

    @Test
    void doubleFlashMatchesStrobeTimingAndLeavesLongDarkTail() {
        // 周期 1.2s，每闪 48ms，两闪之间 60ms：脉冲区间 [0, .048) 与 [.108, .156)。
        LightAnimation animation = burst(1.2f, 0.0f, 0.0f, 1.0f, 0.04f, 2, 0.06f);
        assertEquals(1.0f, animation.activeFactor(0.0), EPSILON, "周期起点第一闪亮");
        assertEquals(1.0f, animation.activeFactor(0.047), EPSILON, "第一闪末尾仍亮");
        assertEquals(0.0f, animation.activeFactor(0.0481), EPSILON, "第一闪结束后进入暗间隔");
        assertEquals(0.0f, animation.activeFactor(0.107), EPSILON, "第二闪尚未开始");
        assertEquals(1.0f, animation.activeFactor(0.1081), EPSILON, "第二闪开始");
        assertEquals(1.0f, animation.activeFactor(0.155), EPSILON, "第二闪末尾仍亮");
        assertEquals(0.0f, animation.activeFactor(0.1561), EPSILON, "第二闪结束后长灭");
        assertEquals(0.0f, animation.activeFactor(0.6), EPSILON, "周期中段保持熄灭");
        assertEquals(0.0f, animation.activeFactor(1.199), EPSILON, "周期末尾保持熄灭");
        double nextCycle = animation.period();
        assertEquals(1.0f, animation.activeFactor(nextCycle), EPSILON, "下一周期重新从第一闪开始");
        assertEquals(1.0f, animation.activeFactor(nextCycle + 0.109), EPSILON, "下一周期第二闪出现在相同偏移");
        assertEquals(0.0f, animation.activeFactor(nextCycle + 0.20), EPSILON);
    }

    @Test
    void darkIntervalsReadMinBrightnessWhileFlashesReadMax() {
        LightAnimation animation = burst(1.0f, 0.0f, 0.2f, 0.9f, 0.05f, 2, 0.1f);
        assertEquals(0.9f, animation.activeFactor(0.02), EPSILON);
        assertEquals(0.2f, animation.activeFactor(0.08), EPSILON, "两闪之间落在波谷");
        assertEquals(0.9f, animation.activeFactor(0.17), EPSILON);
        assertEquals(0.2f, animation.activeFactor(0.5), EPSILON, "整组之后回到波谷");
    }

    @Test
    void zeroGapMergesAdjacentPulsesIntoContiguousBrightSpan() {
        LightAnimation animation = burst(1.0f, 0.0f, 0.0f, 1.0f, 0.1f, 3, 0.0f);
        for (double t : new double[]{0.0, 0.05, 0.15, 0.299}) {
            assertEquals(1.0f, animation.activeFactor(t), EPSILON, "连续亮段 t=" + t);
        }
        assertEquals(0.0f, animation.activeFactor(0.3001), EPSILON);
    }

    @Test
    void burstMayFillTheWholePeriodExactly() {
        LightAnimation animation = burst(1.0f, 0.0f, 0.0f, 1.0f, 0.2f, 2, 0.6f);
        assertEquals(1.0f, animation.activeFactor(0.1), EPSILON, "第一闪");
        assertEquals(0.0f, animation.activeFactor(0.5), EPSILON, "两闪之间的暗段");
        assertEquals(1.0f, animation.activeFactor(0.9), EPSILON, "第二闪填满周期末尾");
        assertEquals(1.0f, animation.activeFactor(1.05), EPSILON, "下一周期从第一闪继续");
        assertEquals(0.0f, animation.activeFactor(1.5), EPSILON);
    }

    @Test
    void phaseShiftsTheWholeBurstAsOneUnit() {
        LightAnimation animation = burst(1.0f, 0.75f, 0.0f, 1.0f, 0.05f, 2, 0.1f);
        // 基础脉冲位于 u∈[0,.05) 与 [.15,.2)；相位 0.75 使其在周期内整体移到 [.25,.30) 与 [.40,.45)。
        assertEquals(0.0f, animation.activeFactor(0.02), EPSILON);
        assertEquals(1.0f, animation.activeFactor(0.27), EPSILON);
        assertEquals(0.0f, animation.activeFactor(0.35), EPSILON, "两闪之间仍保留完整暗间隔");
        assertEquals(1.0f, animation.activeFactor(0.42), EPSILON);
        assertEquals(0.0f, animation.activeFactor(0.47), EPSILON);
    }

    @Test
    void tripleFlashIsSupportedByTheSameTwoParameters() {
        LightAnimation animation = burst(1.2f, 0.0f, 0.0f, 1.0f, 0.03f, 3, 0.07f);
        // 单闪 36ms；starts = 0, .106, .212；ends = .036, .142, .248。
        assertEquals(1.0f, animation.activeFactor(0.02), EPSILON);
        assertEquals(0.0f, animation.activeFactor(0.07), EPSILON);
        assertEquals(1.0f, animation.activeFactor(0.12), EPSILON);
        assertEquals(0.0f, animation.activeFactor(0.17), EPSILON);
        assertEquals(1.0f, animation.activeFactor(0.23), EPSILON);
        assertEquals(0.0f, animation.activeFactor(0.3), EPSILON);
    }

    @Test
    void fadeInIsSmoothstepAndRampsToSteadyOutput() {
        LightAnimation animation = new LightAnimation(LightAnimation.Mode.STEADY, 1.0f, 0.0f, 0.0f, 1.0f,
                0.5f, 1, 0.0f, 0.4f, 0.0f);
        assertEquals(0.0f, animation.activeFactor(0.0), EPSILON);
        assertEquals(0.15625f, animation.activeFactor(0.1), EPSILON, "进度 0.25 的 smoothstep 为 0.25²×(3−0.5)");
        assertEquals(0.5f, animation.activeFactor(0.2), EPSILON, "进度一半处平滑阶跃为 0.5");
        assertEquals(1.0f, animation.activeFactor(0.4), EPSILON);
        assertEquals(1.0f, animation.activeFactor(1.0), EPSILON);
    }

    @Test
    void fadeInMultipliesThePeriodicWave() {
        LightAnimation animation = pulse(2.0f, 0.0f, 0.2f, 1.0f, 0.4f, 0.0f);
        // age=0.2s：淡入进度 0.5 → 乘数 0.5；u=0.1 → 波形 (1-cos 0.2π)/2 ≈ 0.0954915；k ≈ 0.2+0.8×0.0954915。
        float expected = (float) ((0.2 + 0.8 * (0.5 - 0.5 * Math.cos(0.2 * Math.PI))) * 0.5);
        assertEquals(expected, animation.activeFactor(0.2), EPSILON);
        assertEquals(0.0f, animation.activeFactor(0.0), EPSILON, "有淡入时点亮瞬间从全黑起步");
        assertEquals(0.6f, animation.activeFactor(0.5), EPSILON, "淡入结束后只剩周期波形，u=0.25 时为上下限中点");
    }

    @Test
    void fadeOutDecaysFromOneToZeroWithSmoothstep() {
        LightAnimation animation = new LightAnimation(LightAnimation.Mode.STEADY, 1.0f, 0.0f, 0.0f, 1.0f,
                0.5f, 1, 0.0f, 0.0f, 0.6f);
        assertEquals(1.0f, animation.fadeOutFactor(0.0), EPSILON);
        assertEquals(0.5f, animation.fadeOutFactor(0.3), EPSILON);
        assertEquals(0.0f, animation.fadeOutFactor(0.6), EPSILON);
        assertEquals(0.0f, animation.fadeOutFactor(10.0), EPSILON);
        assertEquals(1.0f, animation.fadeOutFactor(-1.0), 1.0e-5f, "负经过时间按 0 处理，衰减尚未开始");
    }

    @Test
    void fadeOutDisabledReturnsZeroMultiplier() {
        LightAnimation animation = pulse(1.0f, 0.0f, 0.2f, 1.0f, 0.0f, 0.0f);
        assertEquals(0.0f, animation.fadeOutFactor(0.0), EPSILON);
        assertEquals(0.0f, animation.fadeOutFactor(5.0), EPSILON);
    }

    @Test
    void stateStartsOffAndSteadyDefaultMatchesLegacyOutput() {
        LightAnimationState state = new LightAnimationState();
        assertFalse(state.isActive());
        assertFalse(state.isFading());
        assertEquals(0.0f, state.sample(100L, 0.5f, LightAnimation.DEFAULT), EPSILON);

        state.start(100L);
        assertTrue(state.isActive());
        assertFalse(state.isFading());
        assertEquals(1.0f, state.sample(100L, 0.0f, LightAnimation.DEFAULT), EPSILON);
        assertEquals(1.0f, state.sample(123L, 0.75f, LightAnimation.DEFAULT), EPSILON);
    }

    @Test
    void activeSampleUsesGameTicksPlusPartialTick() {
        LightAnimationState state = new LightAnimationState();
        LightAnimation animation = pulse(2.0f, 0.0f, 0.2f, 1.0f, 0.0f, 0.0f);
        state.start(100L);
        // 10 tick + 0.5 tick = 0.525 秒，u=0.2625，在波峰上升沿。
        float expected = (float) (0.2 + 0.8 * (0.5 - 0.5 * Math.cos(2.0 * Math.PI * 0.2625)));
        assertEquals(expected, state.sample(110L, 0.5f, animation), EPSILON);
    }

    @Test
    void stopFreezesCurrentEffectiveBrightnessBeforeDecaying() {
        LightAnimationState state = new LightAnimationState();
        LightAnimation animation = pulse(2.0f, 0.0f, 0.0f, 1.0f, 0.0f, 1.0f);
        state.start(100L);
        assertEquals(0.5f, state.sample(110L, 0.0f, animation), EPSILON, "半秒时处于半亮");

        state.stop(110L, animation);
        assertFalse(state.isActive());
        assertTrue(state.isFading());
        assertEquals(0.5f, state.sample(110L, 0.0f, animation), EPSILON, "刚熄灭时保持冻结亮度");
        assertEquals(0.25f, state.sample(120L, 0.0f, animation), EPSILON,
                "尾段衰减一半后为冻结值×0.5；未冻结的周期波形此刻本应回到峰值");
        assertEquals(0.0f, state.sample(130L, 0.0f, animation), EPSILON);
    }

    @Test
    void stopDuringFadeInFreezesPartialOutput() {
        LightAnimationState state = new LightAnimationState();
        LightAnimation animation = new LightAnimation(LightAnimation.Mode.STEADY, 1.0f, 0.0f, 0.0f, 1.0f,
                0.5f, 1, 0.0f, 1.0f, 0.5f);
        state.start(100L);
        assertEquals(0.5f, state.sample(110L, 0.0f, animation), EPSILON, "1 秒淡入进行一半");
        state.stop(110L, animation);
        assertTrue(state.isFading());
        assertEquals(0.5f, state.sample(110L, 0.0f, animation), EPSILON);
        assertEquals(0.25f, state.sample(115L, 0.0f, animation), EPSILON);
        state.pruneExpired(130L, animation);
        assertFalse(state.isFading());
    }

    @Test
    void stoppingWithoutFadeOrInDarkSegmentTurnsOffImmediately() {
        LightAnimationState noFade = new LightAnimationState();
        noFade.start(100L);
        noFade.stop(110L, pulse(1.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f));
        assertFalse(noFade.isActive());
        assertFalse(noFade.isFading());
        assertEquals(0.0f, noFade.sample(110L, 0.0f, LightAnimation.DEFAULT), EPSILON);

        LightAnimationState darkBlink = new LightAnimationState();
        LightAnimation blink = blink(1.0f, 0.0f, 0.0f, 1.0f, 0.5f, 1.0f);
        darkBlink.start(100L);
        assertEquals(0.0f, darkBlink.sample(110L, 0.0f, blink), EPSILON, "半秒处进入闪烁暗段");
        darkBlink.stop(110L, blink);
        assertFalse(darkBlink.isActive());
        assertFalse(darkBlink.isFading(), "暗段没有可见亮度可冻结，不留淡出尾段");
        assertEquals(0.0f, darkBlink.sample(112L, 0.0f, blink), EPSILON);
    }

    @Test
    void reactivationDuringFadeRestartsAgeAndDropsTail() {
        LightAnimationState state = new LightAnimationState();
        LightAnimation animation = new LightAnimation(LightAnimation.Mode.STEADY, 1.0f, 0.0f, 0.0f, 1.0f,
                0.5f, 1, 0.0f, 0.2f, 0.5f);
        state.start(100L);
        state.stop(110L, animation);
        assertTrue(state.isFading());
        assertEquals(0.5f, state.sample(115L, 0.0f, animation), EPSILON);

        state.start(115L);
        assertTrue(state.isActive());
        assertFalse(state.isFading());
        assertEquals(0.0f, state.sample(115L, 0.0f, animation), EPSILON, "新一次点亮重新从淡入 0 起步");
        assertEquals(0.5f, state.sample(117L, 0.0f, animation), EPSILON);
        assertEquals(1.0f, state.sample(119L, 0.0f, animation), EPSILON);
    }

    @Test
    void resetHardCutsBothLitAndFadingOutput() {
        LightAnimationState state = new LightAnimationState();
        LightAnimation animation = new LightAnimation(LightAnimation.Mode.STEADY, 1.0f, 0.0f, 0.0f, 1.0f,
                0.5f, 1, 0.0f, 0.0f, 1.0f);
        state.start(100L);
        state.reset();
        assertFalse(state.isActive());
        assertFalse(state.isFading());
        assertEquals(0.0f, state.sample(100L, 0.0f, animation), EPSILON);

        state.start(110L);
        state.stop(110L, animation);
        assertTrue(state.isFading());
        state.reset();
        assertFalse(state.isFading());
        assertEquals(0.0f, state.sample(110L, 0.0f, animation), EPSILON, "摧毁与拆除不保留尾光");
    }

    @Test
    void expiredTailIsPrunedOnlyAtItsEnd() {
        LightAnimationState state = new LightAnimationState();
        LightAnimation animation = new LightAnimation(LightAnimation.Mode.STEADY, 1.0f, 0.0f, 0.0f, 1.0f,
                0.5f, 1, 0.0f, 0.0f, 0.5f);
        state.start(100L);
        state.stop(110L, animation);
        state.pruneExpired(119L, animation);
        assertTrue(state.isFading(), "未到终点仍有尾光");
        assertEquals(0.0f, state.sample(130L, 0.0f, animation), EPSILON, "超期采样即使尚未清理也为零");
        state.pruneExpired(120L, animation);
        assertFalse(state.isFading(), "到终点后清理快照");
        assertFalse(state.isActive());
    }

    @Test
    void repeatedStopAndPruneOnOffAreNoOps() {
        LightAnimationState state = new LightAnimationState();
        LightAnimation animation = pulse(1.0f, 0.0f, 0.0f, 1.0f, 0.0f, 1.0f);
        state.stop(100L, animation);
        state.pruneExpired(100L, animation);
        assertFalse(state.isActive());
        assertFalse(state.isFading());

        state.start(100L);
        state.stop(101L, animation);
        float frozen = state.sample(101L, 0.0f, animation);
        state.stop(105L, animation);
        assertEquals(frozen, state.sample(101L, 0.0f, animation), 0f,
                "重复关闭不重置冻结起点与亮度");
    }

    @Test
    void rejectsInvertedBrightnessAndOverfullBurst() {
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.PULSE, 1.0f, 0f, 0.8f, 0.2f, 0.5f, 1, 0f, 0f, 0f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.BLINK, 1.2f, 0f, 0f, 1f, 0.5f, 2, 0.06f, 0f, 0f));
    }
}
