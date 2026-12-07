package io.github.sweetzonzi.machine_max.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule.AnySelector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.AndCondition;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.ClosingSpeedTerm;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.Condition;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.ConstantTerm;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.DirectionTerm;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.DistanceTerm;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.LeafCondition;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.MaxHealthTerm;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.NotCondition;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.Operation;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.OrCondition;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.Sample;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreTable;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 目标评分的纯数学契约：单项插值、组合结算与观测构造。
 *
 * <p>覆盖：距离两端夹紧与反向配置、方向两侧插值与静止不取横向分、接近速度的双向缩放、耐久阈值恰好命中，
 * 结算的加乘折叠顺序、抵消与舍入样本、多倍率乘积、条件短路与 or 只记一次、只有倍率时为零、负分与 ×0；
 * 以及 {@link Sample#of} 的共同平移、位置重合、样本缺失与非有限输入。</p>
 *
 * <p>这些用例不构造实体：条件只用 {@code any} 叶子，{@code score} 的目标参数因此没有被读取。</p>
 */
class BasicAiTargetScoreMathTest {

    private static final double EPSILON = 1.0e-9;

    @Test
    void distanceTermInterpolatesAndClampsBothEndpointOrders() {
        var nearFull = new DistanceTerm(32, 8, 12);
        assertEquals(12.0, nearFull.delta(distance(8)), EPSILON, "full_at 处得满分");
        assertEquals(6.0, nearFull.delta(distance(20)), EPSILON, "中点得一半");
        assertEquals(0.0, nearFull.delta(distance(32)), EPSILON, "start_at 处得 0");
        assertEquals(12.0, nearFull.delta(distance(4)), EPSILON, "比 full_at 更近时夹紧在满分");
        assertEquals(0.0, nearFull.delta(distance(40)), EPSILON, "比 start_at 更远时夹紧在 0");

        var farFull = new DistanceTerm(8, 32, 12);
        assertEquals(12.0, farFull.delta(distance(32)), EPSILON, "反向配置在 full_at 处得满分");
        assertEquals(6.0, farFull.delta(distance(20)), EPSILON, "反向配置的中点仍是中点");
        assertEquals(0.0, farFull.delta(distance(8)), EPSILON, "反向配置在 start_at 处得 0");
    }

    @Test
    void distanceTermIgnoresMissingObservation() {
        assertEquals(0.0, new DistanceTerm(32, 8, 12).delta(distance(Double.NaN)), EPSILON,
                "距离无效时距离项无贡献");
    }

    @Test
    void directionTermInterpolatesEachHalfFromLateral() {
        var direction = new DirectionTerm(6, 2, -4);
        assertEquals(6.0, direction.delta(direction(1.0)), EPSILON, "正对靠近给 approaching");
        assertEquals(4.0, direction.delta(direction(0.5)), EPSILON, "半程靠近在 lateral 与 approaching 之间");
        assertEquals(2.0, direction.delta(direction(0.0)), EPSILON, "纯横向给 lateral");
        assertEquals(-1.0, direction.delta(direction(-0.5)), EPSILON, "半程远离在 lateral 与 receding 之间");
        assertEquals(-4.0, direction.delta(direction(-1.0)), EPSILON, "正对远离给 receding");
    }

    @Test
    void directionTermGivesZeroForRestAndMissingSide() {
        var direction = new DirectionTerm(6, 3, -4);
        assertEquals(0.0, direction.delta(direction(Double.NaN)), EPSILON,
                "相对静止、位置重合或观测无效时不取 lateral");

        var oneSided = new DirectionTerm(6, 0, 0);
        assertEquals(0.0, oneSided.delta(direction(-1.0)), EPSILON, "缺项按 0 处理");
        assertEquals(6.0, oneSided.delta(direction(1.0)), EPSILON, "写出的那一侧照常生效");
    }

    @Test
    void closingSpeedTermScalesBothSignsAndCaps() {
        var closing = new ClosingSpeedTerm(8, 0.5, -0.5);
        assertEquals(0.5, closing.delta(closing(8)), EPSILON, "满幅接近给 approaching");
        assertEquals(0.25, closing.delta(closing(4)), EPSILON, "半幅接近按比例");
        assertEquals(0.0, closing.delta(closing(0)), EPSILON, "相对静止给 0");
        assertEquals(-0.25, closing.delta(closing(-4)), EPSILON, "半幅远离按比例");
        assertEquals(-0.5, closing.delta(closing(-8)), EPSILON, "满幅远离给 receding");
        assertEquals(-0.5, closing.delta(closing(-80)), EPSILON, "超过满幅时封顶");
        assertEquals(0.0, closing.delta(closing(Double.NaN)), EPSILON, "观测无效时无贡献");
        assertEquals(0.0, new ClosingSpeedTerm(8, 0.5, 0).delta(closing(-8)), EPSILON, "缺项按 0 处理");
    }

    @Test
    void maxHealthTermHitsExactlyAtThresholdAndNeedsSample() {
        var health = new MaxHealthTerm(40, 5);
        assertEquals(5.0, health.delta(new Sample(10, Double.NaN, Double.NaN, 40)), EPSILON,
                "恰好达到阈值时给分");
        assertEquals(5.0, health.delta(new Sample(10, Double.NaN, Double.NaN, 41)), EPSILON, "超过阈值同样给分");
        assertEquals(0.0, health.delta(new Sample(10, Double.NaN, Double.NaN, 39.9)), EPSILON, "低于阈值不给分");
        assertEquals(0.0, health.delta(new Sample(10, Double.NaN, Double.NaN, Double.NaN)), EPSILON,
                "没有耐久样本时不能当成 0 去命中 min");
    }

    @Test
    void sampleUsesThreeDimensionalRelativeMotion() {
        var origin = new Vec3(0, 0, 0);
        var aim = new Vec3(10, 0, 0);

        var approach = Sample.of(origin, aim, Vec3.ZERO, new Vec3(-5, 0, 0), Double.NaN);
        assertEquals(5.0, approach.closingSpeed(), EPSILON, "目标沿连线靠近时接近速度为正");
        assertEquals(1.0, approach.direction(), EPSILON, "纯靠近的方向为 +1");
        assertEquals(10.0, approach.distance(), EPSILON, "距离取瞄准点到扫描原点");

        var host = new Vec3(3, 1, 2);
        var target = new Vec3(-2, 1, 2);
        var translated = Sample.of(origin, aim, host, target, Double.NaN);
        assertEquals(approach.closingSpeed(), translated.closingSpeed(), EPSILON,
                "两份速度同时平移不改变接近速度");
        assertEquals(approach.direction(), translated.direction(), EPSILON,
                "两份速度同时平移不改变方向");
    }

    @Test
    void sampleGivesNoDirectionForRestCoincidenceOrInvalidObservations() {
        var origin = new Vec3(0, 0, 0);
        var aim = new Vec3(10, 0, 0);

        var rest = Sample.of(origin, aim, Vec3.ZERO, Vec3.ZERO, Double.NaN);
        assertEquals(Double.NaN, rest.direction(), "相对静止时不判别方向");

        var coincident = Sample.of(origin, origin, Vec3.ZERO, new Vec3(5, 0, 0), Double.NaN);
        assertEquals(Double.NaN, coincident.direction(), "位置重合时不判别方向");

        var noTargetSample = Sample.of(origin, aim, Vec3.ZERO, null, Double.NaN);
        assertEquals(Double.NaN, noTargetSample.direction(), "缺少目标速度样本时不判别方向");

        var infiniteHost = Sample.of(origin, aim, new Vec3(Double.POSITIVE_INFINITY, 0, 0), Vec3.ZERO, Double.NaN);
        assertEquals(Double.NaN, infiniteHost.closingSpeed(), "非有限观测不产出接近速度");

        var perpendicular = Sample.of(origin, aim, Vec3.ZERO, new Vec3(0, 0, 4), Double.NaN);
        assertEquals(0.0, perpendicular.closingSpeed(), EPSILON, "横向运动没有接近速度");
    }

    @Test
    void scoreIsSumTimesProductRegardlessOfRuleOrder() {
        List<TargetScoreRule> rules = List.of(
                add(new ConstantTerm(12)),
                multiply(new ConstantTerm(0.5)),
                add(new ConstantTerm(8)));

        double expected = 30.0;
        for (List<TargetScoreRule> permutation : permutations(rules)) {
            assertEquals(expected, new TargetScoreTable(permutation).score(null, flat()), EPSILON,
                    "规则顺序不影响结果：" + permutation);
        }
    }

    @Test
    void fixedOrderFoldingKeepsCancellationDeterministic() {
        List<TargetScoreRule> rules = List.of(
                add(new ConstantTerm(1.0e16)),
                add(new ConstantTerm(1)),
                add(new ConstantTerm(-1.0e16)));

        for (List<TargetScoreRule> permutation : permutations(rules)) {
            assertEquals(0.0, new TargetScoreTable(permutation).score(null, flat()), EPSILON,
                    "抵消样本在任意书写顺序下给出同一结果：" + permutation);
        }
    }

    @Test
    void multipleMultipliersMultiply() {
        var table = new TargetScoreTable(List.of(
                add(new ConstantTerm(3)),
                multiply(new ConstantTerm(0.5)),
                multiply(new ConstantTerm(1.0))));

        assertEquals(9.0, table.score(null, flat()), EPSILON, "3 × 1.5 × 2 = 9");
    }

    @Test
    void multiplierOnlyTableScoresZero() {
        var table = new TargetScoreTable(List.of(multiply(new ConstantTerm(1.5))));

        assertEquals(0.0, table.score(null, flat()), EPSILON, "只有倍率时没有基础分");
    }

    @Test
    void negativeScoreMovesTowardsZeroWithSubOneMultiplier() {
        var table = new TargetScoreTable(List.of(
                add(new ConstantTerm(-4)),
                multiply(new ConstantTerm(-0.5))));

        assertEquals(-2.0, table.score(null, flat()), EPSILON, "负分乘 0.5 靠近零");
    }

    @Test
    void zeroMultiplierZeroesEverything() {
        var table = new TargetScoreTable(List.of(
                add(new ConstantTerm(12)),
                multiply(new ConstantTerm(-1.0))));

        assertEquals(0.0, table.score(null, flat()), EPSILON, "×0 得零分");
    }

    @Test
    void conditionMismatchSkipsRuleWithoutDroppingCandidate() {
        var never = new TargetScoreTable(List.of(new TargetScoreRule(Operation.ADD,
                Optional.of(new NotCondition(new LeafCondition(new AnySelector()))), new ConstantTerm(5))));
        assertEquals(0.0, never.score(null, flat()), EPSILON, "条件不命中时整条规则跳过");

        var both = new TargetScoreTable(List.of(new TargetScoreRule(Operation.ADD,
                Optional.of(new AndCondition(List.of(
                        new LeafCondition(new AnySelector()), new LeafCondition(new AnySelector())))),
                new ConstantTerm(5))));
        assertEquals(5.0, both.score(null, flat()), EPSILON, "and 全部成立时生效一次");
    }

    @Test
    void orCountsOnceEvenWithSeveralTrueBranches() {
        var table = new TargetScoreTable(List.of(new TargetScoreRule(Operation.ADD,
                Optional.of(new OrCondition(List.of(
                        new LeafCondition(new AnySelector()), new LeafCondition(new AnySelector())))),
                new ConstantTerm(5))));

        assertEquals(5.0, table.score(null, flat()), EPSILON, "or 多支为真也只记一次");
    }

    @Test
    void zeroResultIsNormalisedToPositiveZero() {
        var table = new TargetScoreTable(List.of(add(new ConstantTerm(-0.0))));

        assertEquals(0L, Double.doubleToRawLongBits(table.score(null, flat())), "−0.0 归为 +0.0");
    }

    @Test
    void emptyTableNeedsNoSamplesAndScoresZero() {
        assertEquals(0.0, TargetScoreTable.EMPTY.score(null, flat()), EPSILON, "空表总分为 0");
        assertFalse(TargetScoreTable.EMPTY.needsMotion(), "空表不需要运动样本");
        assertFalse(TargetScoreTable.EMPTY.needsMaxHealth(), "空表不需要耐久样本");
        assertTrue(new TargetScoreTable(List.of(add(new ClosingSpeedTerm(8, 1, -1)))).needsMotion(),
                "接近速度项需要运动样本");
        assertTrue(new TargetScoreTable(List.of(add(new MaxHealthTerm(40, 1)))).needsMaxHealth(),
                "耐久上限项需要耐久样本");
        assertFalse(new TargetScoreTable(List.of(add(new DistanceTerm(32, 8, 12)))).needsMotion(),
                "距离项不需要运动样本");
    }

    private static TargetScoreRule add(TargetScoreRule.Term term) {
        return new TargetScoreRule(Operation.ADD, Optional.empty(), term);
    }

    private static TargetScoreRule multiply(TargetScoreRule.Term term) {
        return new TargetScoreRule(Operation.MULTIPLY, Optional.empty(), term);
    }

    private static Sample flat() {
        return new Sample(10, Double.NaN, Double.NaN, Double.NaN);
    }

    private static Sample distance(double distance) {
        return new Sample(distance, Double.NaN, Double.NaN, Double.NaN);
    }

    private static Sample direction(double direction) {
        return new Sample(10, direction, Double.NaN, Double.NaN);
    }

    private static Sample closing(double closingSpeed) {
        return new Sample(10, Double.NaN, closingSpeed, Double.NaN);
    }

    private static List<List<TargetScoreRule>> permutations(List<TargetScoreRule> rules) {
        List<List<TargetScoreRule>> result = new ArrayList<>();
        permute(new ArrayList<>(rules), 0, result);
        return result;
    }

    private static void permute(List<TargetScoreRule> current, int index, List<List<TargetScoreRule>> result) {
        if (index == current.size()) {
            result.add(List.copyOf(current));
            return;
        }
        for (int next = index; next < current.size(); next++) {
            java.util.Collections.swap(current, index, next);
            permute(current, index + 1, result);
            java.util.Collections.swap(current, index, next);
        }
    }
}
