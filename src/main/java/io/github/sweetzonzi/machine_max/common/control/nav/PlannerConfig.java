package io.github.sweetzonzi.machine_max.common.control.nav;

/**
 * Hybrid A* 规划器参数配置。
 *
 * <p>全部代价均以<strong>时间（秒）</strong>为统一量纲：基代价是边弧长除以该曲率下的限速，
 * 倒车倍率、换挡惩罚、曲率跳变惩罚与贴墙惩罚都折算成等效时间，使规划器自动在“绕远但快”
 * 与“抄近但慢/倒车”之间做一致权衡。</p>
 *
 * @param nominalForwardSpeed 前进名义巡航车速（m/s），须为正
 * @param nominalReverseSpeed 倒车名义车速（m/s），须为正
 * @param allowReverse 是否启用倒车原语（{@code 0, ±1/R_plan}）与 Reeds-Shepp 解析扩张
 * @param headingBins 航向离散分桶数（如 72 表示 5° 一档），须不小于 8
 * @param xyResolution 状态空间水平离散步长（m），须为正；建议接近栅格单格边长
 * @param stepLength 单步展开弧长（m），须大于 {@code xyResolution}（建议约 {@code 1.45 · xyResolution} 以跨格）
 * @param reverseCostMultiplier 倒车时间代价倍率（须 {@code >= 1.0}），抑制无故长距离倒车
 * @param gearSwitchPenalty 前进↔倒车换向惩罚（等效秒），非负
 * @param curvatureChangePenalty 相邻步转向曲率变化惩罚系数（等效秒 / 满舵跳变），非负
 * @param clearancePenaltyWeight 贴墙软惩罚权重（无量纲），非负；0 表示不额外偏置离墙
 * @param preferredClearance 期望额外离墙缓冲（m），非负；净空低于 {@code inscribedRadius + preferredClearance} 时触发软惩罚
 * @param maxExpansions 单次规划最大节点扩展预算，须为正
 * @param goalPositionTolerance 终点位置容差（m），须为正
 * @param goalHeadingTolerance 终点航向容差（rad，仅位姿目标使用），须为正
 */
public record PlannerConfig(
        double nominalForwardSpeed,
        double nominalReverseSpeed,
        boolean allowReverse,
        int headingBins,
        double xyResolution,
        double stepLength,
        double reverseCostMultiplier,
        double gearSwitchPenalty,
        double curvatureChangePenalty,
        double clearancePenaltyWeight,
        double preferredClearance,
        int maxExpansions,
        double goalPositionTolerance,
        double goalHeadingTolerance) {

    public PlannerConfig {
        requirePositive("nominalForwardSpeed", nominalForwardSpeed);
        requirePositive("nominalReverseSpeed", nominalReverseSpeed);
        if (headingBins < 8 || headingBins > 360) {
            throw new IllegalArgumentException("headingBins 必须在 [8, 360] 内，实际为 " + headingBins);
        }
        requirePositive("xyResolution", xyResolution);
        requirePositive("stepLength", stepLength);
        if (!Double.isFinite(reverseCostMultiplier) || reverseCostMultiplier < 1.0) {
            throw new IllegalArgumentException("reverseCostMultiplier 必须 >= 1.0，实际为 " + reverseCostMultiplier);
        }
        requireNonNegative("gearSwitchPenalty", gearSwitchPenalty);
        requireNonNegative("curvatureChangePenalty", curvatureChangePenalty);
        requireNonNegative("clearancePenaltyWeight", clearancePenaltyWeight);
        requireNonNegative("preferredClearance", preferredClearance);
        if (maxExpansions <= 0) {
            throw new IllegalArgumentException("maxExpansions 必须为正，实际为 " + maxExpansions);
        }
        requirePositive("goalPositionTolerance", goalPositionTolerance);
        requirePositive("goalHeadingTolerance", goalHeadingTolerance);
    }

    /** 面向 Minecraft 1 m 格网载具导航的默认配置。 */
    public static PlannerConfig defaults() {
        return new PlannerConfig(
                8.0,
                3.0,
                true,
                36,
                1.0,
                1.45,
                2.0,
                3.0,
                0.25,
                0.35,
                1.5,
                10_000,
                0.4,
                Math.toRadians(5.0));
    }

    public PlannerConfig withAllowReverse(boolean value) {
        return new PlannerConfig(nominalForwardSpeed, nominalReverseSpeed, value, headingBins, xyResolution,
                stepLength, reverseCostMultiplier, gearSwitchPenalty, curvatureChangePenalty,
                clearancePenaltyWeight, preferredClearance, maxExpansions, goalPositionTolerance, goalHeadingTolerance);
    }

    public PlannerConfig withMaxExpansions(int value) {
        return new PlannerConfig(nominalForwardSpeed, nominalReverseSpeed, allowReverse, headingBins, xyResolution,
                stepLength, reverseCostMultiplier, gearSwitchPenalty, curvatureChangePenalty,
                clearancePenaltyWeight, preferredClearance, value, goalPositionTolerance, goalHeadingTolerance);
    }

    public PlannerConfig withGoalPositionTolerance(double value) {
        return new PlannerConfig(nominalForwardSpeed, nominalReverseSpeed, allowReverse, headingBins, xyResolution,
                stepLength, reverseCostMultiplier, gearSwitchPenalty, curvatureChangePenalty,
                clearancePenaltyWeight, preferredClearance, maxExpansions, value, goalHeadingTolerance);
    }

    public PlannerConfig withSpeeds(double forward, double reverse) {
        return new PlannerConfig(forward, reverse, allowReverse, headingBins, xyResolution,
                stepLength, reverseCostMultiplier, gearSwitchPenalty, curvatureChangePenalty,
                clearancePenaltyWeight, preferredClearance, maxExpansions, goalPositionTolerance, goalHeadingTolerance);
    }

    public PlannerConfig withStepAndResolution(double resolution, double step) {
        return new PlannerConfig(nominalForwardSpeed, nominalReverseSpeed, allowReverse, headingBins, resolution,
                step, reverseCostMultiplier, gearSwitchPenalty, curvatureChangePenalty,
                clearancePenaltyWeight, preferredClearance, maxExpansions, goalPositionTolerance, goalHeadingTolerance);
    }

    private static void requirePositive(String name, double value) {
        if (!Double.isFinite(value) || value <= 0.0) {
            throw new IllegalArgumentException(name + " 必须是有限正数，实际为 " + value);
        }
    }

    private static void requireNonNegative(String name, double value) {
        if (!Double.isFinite(value) || value < 0.0) {
            throw new IllegalArgumentException(name + " 必须是非负有限数，实际为 " + value);
        }
    }
}
