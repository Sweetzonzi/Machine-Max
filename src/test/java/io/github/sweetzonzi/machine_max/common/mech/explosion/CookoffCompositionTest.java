package io.github.sweetzonzi.machine_max.common.mech.explosion;

import io.github.sweetzonzi.machine_max.common.registry.MMDamageTypes;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CookoffComposition} 的合成规则与标定锚。
 *
 * <p>合成式：{@code D = Σn·d}、{@code S = Σn·j²}、{@code W = Σn·d·p}，
 * {@code J = √S}、{@code P = W/D}（{@code D = 0} 时 {@code P = 0}）；
 * 截断半径 {@code clamp(√(D/D_REF), 1 m, 128 m)}，{@code D_REF = 1.5}，只有伤害通道参与。</p>
 *
 * <p>7.62×54R 的标定锚取单发发射药贡献 {@code (p=0, d=0.1, j=1.0)}：
 * 1500 发 → 10 m、2000 发 → 约 11.5 m、100 发 → 约 2.6 m、500 发 → 约 5.8 m。</p>
 *
 * <p>两个表现尺度都由同一个半径派生：粒子 {@code clamp(R/10, 0.25, 6)}；
 * 火光 {@code R_light = 2R}、{@code T = 2R} tick、{@code d_min = max(0.75 m, R/4)}、
 * {@code I = 20·d_min²}。</p>
 */
class CookoffCompositionTest {

    /** 第一方 7.62×54R 的单发发射药贡献：d = 0.1、j = 1.0，没有穿深通道。 */
    private static CookoffContribution propellant762() {
        return new CookoffContribution(0.0, 0.1, 1.0);
    }

    private static CookoffComposition compositionOf(CookoffContribution contribution, int count) {
        CookoffComposition composition = new CookoffComposition();
        composition.add(contribution, count);
        return composition;
    }

    // ==================== 合成式 ====================

    @Test
    void accumulatesDamageLinearlyAndImpulseByRootSumOfSquares() {
        CookoffComposition composition = new CookoffComposition();
        composition.add(new CookoffContribution(10.0, 1.0, 2.0), 3);
        composition.add(new CookoffContribution(20.0, 3.0, 1.0), 2);

        // D = 3·1 + 2·3
        assertEquals(9.0, composition.totalDamage(), 0.0);
        // J = √(3·2² + 2·1²)，不是各份冲量直接相加
        assertEquals(Math.sqrt(14.0), composition.impulse(), 0.0);
        // P = (3·1·10 + 2·3·20) / 9
        assertEquals(150.0 / 9.0, composition.penetration(), 1e-12);
        assertFalse(composition.isEmpty());
    }

    @Test
    void penetrationIsDamageWeightedAverageBetweenContributions() {
        CookoffComposition composition = new CookoffComposition();
        composition.add(new CookoffContribution(10.0, 1.0, 0.0));
        composition.add(new CookoffContribution(20.0, 3.0, 0.0));
        // (1·10 + 3·20) / (1 + 3) = 17.5
        assertEquals(17.5, composition.penetration(), 1e-12);
        assertEquals(4.0, composition.totalDamage(), 0.0);
    }

    @Test
    void sameRecipeKeepsPenetrationAndScalesDamageAndImpulse() {
        CookoffContribution contribution = new CookoffContribution(30.0, 0.5, 1.0);
        CookoffComposition once = compositionOf(contribution, 1);
        CookoffComposition many = compositionOf(contribution, 100);

        assertEquals(30.0, once.penetration(), 0.0);
        assertEquals(30.0, many.penetration(), 0.0);
        assertEquals(0.5, once.totalDamage(), 0.0);
        assertEquals(50.0, many.totalDamage(), 0.0);
        assertEquals(1.0, once.impulse(), 0.0);
        assertEquals(10.0, many.impulse(), 0.0);
    }

    @Test
    void zeroDamageContributionDoesNotEnterPenetrationAverage() {
        CookoffComposition composition = new CookoffComposition();
        composition.add(new CookoffContribution(100.0, 0.0, 5.0), 2);
        composition.add(new CookoffContribution(10.0, 1.0, 0.0));

        // 只有 d·p 项进 W：零伤害贡献不改变 P，但仍提供冲量
        assertEquals(10.0, composition.penetration(), 1e-12);
        assertEquals(1.0, composition.totalDamage(), 0.0);
        assertEquals(Math.sqrt(50.0), composition.impulse(), 1e-12);
    }

    @Test
    void zeroDamageMeansZeroPenetrationButCanStillHaveImpulse() {
        CookoffComposition composition = compositionOf(new CookoffContribution(60.0, 0.0, 4.0), 3);
        assertEquals(0.0, composition.totalDamage(), 0.0);
        assertEquals(0.0, composition.penetration(), 0.0);
        assertEquals(Math.sqrt(48.0), composition.impulse(), 1e-12);
        assertFalse(composition.isEmpty());
    }

    @Test
    void nullContributionAndNonPositiveCountAreNoOps() {
        CookoffComposition composition = new CookoffComposition();
        composition.add(null);
        composition.add(null, 5);
        composition.add(CookoffContribution.ZERO);
        composition.add(new CookoffContribution(10.0, 1.0, 1.0), 0);
        composition.add(new CookoffContribution(10.0, 1.0, 1.0), -3);

        assertTrue(composition.isEmpty());
        assertEquals(0.0, composition.totalDamage(), 0.0);
        assertEquals(0.0, composition.impulse(), 0.0);
        assertEquals(0.0, composition.penetration(), 0.0);
    }

    // ==================== isEmpty ====================

    @Test
    void emptyCompositionHasNoExplosion() {
        CookoffComposition composition = new CookoffComposition();
        assertTrue(composition.isEmpty());
        assertEquals(1.0, composition.maxRadius(), 0.0);
        // 粒子缩放的下限对空合成同样成立；调用方必须先确认 isEmpty 再构造爆炸
        assertEquals(CookoffComposition.PARTICLE_SCALE_MIN, composition.particleScale(), 0.0f);
    }

    @Test
    void penetrationOnlyContributionIsAnEmptyComposition() {
        CookoffComposition composition = compositionOf(new CookoffContribution(60.0, 0.0, 0.0), 4);
        assertTrue(composition.isEmpty());
        assertEquals(0.0, composition.penetration(), 0.0);
        assertEquals(0.0, composition.impulse(), 0.0);
    }

    @Test
    void damageOrImpulseMakesTheCompositionNonEmpty() {
        assertFalse(compositionOf(new CookoffContribution(0.0, 0.1, 0.0), 1).isEmpty());
        assertFalse(compositionOf(new CookoffContribution(0.0, 0.0, 1.0), 1).isEmpty());
    }

    // ==================== maxRadius 标定锚 ====================

    @Test
    void beltRadiusAnchorsMatchTheCalibration() {
        // 1500 发 → 10 m
        assertEquals(10.0, compositionOf(propellant762(), 1500).maxRadius(), 1e-6);
        // 2000 发 → 约 11.5 m
        assertEquals(11.5, compositionOf(propellant762(), 2000).maxRadius(), 0.05);
        // 100 发 → 约 2.6 m
        assertEquals(2.6, compositionOf(propellant762(), 100).maxRadius(), 0.05);
        // 500 发 → 约 5.8 m
        assertEquals(5.8, compositionOf(propellant762(), 500).maxRadius(), 0.05);
    }

    @Test
    void radiusFollowsTheDamageContour() {
        // 半径只由伤害给出：√(N·d/D_REF) = √(N/15)，1500 发时是 10
        assertEquals(Math.sqrt(1500.0 / 15.0),
                compositionOf(propellant762(), 1500).maxRadius(), 1e-9);
        assertEquals(Math.sqrt(100.0 / 15.0),
                compositionOf(propellant762(), 100).maxRadius(), 1e-9);
        assertEquals(Math.sqrt(500.0 / 15.0),
                compositionOf(propellant762(), 500).maxRadius(), 1e-9);
        assertEquals(Math.sqrt(2000.0 / 15.0),
                compositionOf(propellant762(), 2000).maxRadius(), 1e-9);
    }

    @Test
    void impulseAndPenetrationDoNotChangeTheRadius() {
        // 同样的伤害，冲量差三个数量级、穿深从 0 到 500，半径逐位相同
        double damageOnly = compositionOf(new CookoffContribution(0.0, 15.0, 0.0), 1).maxRadius();
        assertEquals(damageOnly, compositionOf(new CookoffContribution(0.0, 15.0, 1.0), 1).maxRadius(), 0.0);
        assertEquals(damageOnly, compositionOf(new CookoffContribution(0.0, 15.0, 1000.0), 1).maxRadius(), 0.0);
        assertEquals(damageOnly, compositionOf(new CookoffContribution(500.0, 15.0, 0.0), 1).maxRadius(), 0.0);
    }

    @Test
    void impulseOnlyCompositionFallsToTheFloor() {
        // 只推不伤：D = 0，半径落 1 m 地板，冲量仍照常进入 base_impulse
        CookoffComposition composition = compositionOf(new CookoffContribution(0.0, 0.0, 900.0), 1);
        assertEquals(1.0, composition.maxRadius(), 0.0);
        assertEquals(900.0, composition.impulse(), 0.0);
    }

    @Test
    void radiusCapsAtOneHundredTwentyEightMetres() {
        // D = 30000 的伤害等值线是 141.4 m，按上限收敛
        CookoffComposition composition = compositionOf(new CookoffContribution(0.0, 30000.0, 0.0), 1);
        assertEquals(CookoffComposition.R_MAX, composition.maxRadius(), 0.0);
        assertEquals(128.0, composition.maxRadius(), 0.0);
        assertEquals(CookoffComposition.R_MAX,
                composition.toExplosionParams().maxRadius(), 0.0f);
        // 上限之内不收敛：D = 24576 恰好给出 128
        assertEquals(128.0, compositionOf(new CookoffContribution(0.0, 24576.0, 0.0), 1).maxRadius(), 1e-9);
    }

    @Test
    void radiusFloorsAtOneMetreBelowFifteenRounds() {
        for (int rounds : new int[]{1, 2, 5, 10, 14}) {
            assertEquals(1.0, compositionOf(propellant762(), rounds).maxRadius(), 0.0, "N=" + rounds);
        }
        // N = 15 时两个通道恰好为 1，取 max 后仍是 1 m 地板
        assertEquals(1.0, compositionOf(propellant762(), 15).maxRadius(), 1e-12);
        // N = 16 起超过地板
        assertTrue(compositionOf(propellant762(), 16).maxRadius() > 1.0);
    }

    @Test
    void singleRoundNeverExtrapolatesToLargeRadius() {
        // 单发弹药不会被按量外推：半径由标定锚反推，不取“单发半径 × √N”
        assertEquals(1.0, compositionOf(propellant762(), 1).maxRadius(), 0.0);
    }

    // ==================== particleScale ====================

    @Test
    void particleScaleFollowsTheRadius() {
        // 10 m 锚点 → 1.0；半径 25 m → 2.5；地板半径 → 0.25 下限
        assertEquals(1.0f, compositionOf(propellant762(), 1500).particleScale(), 1e-6f);
        assertEquals(2.5f, compositionOf(new CookoffContribution(0.0, 937.5, 0.0), 1).particleScale(), 1e-6f);
        assertEquals(CookoffComposition.PARTICLE_SCALE_MIN,
                compositionOf(propellant762(), 1).particleScale(), 0.0f);
    }

    @Test
    void particleScaleIsClampedAtBothEnds() {
        // R = 1 m 时 R/10 = 0.1，落 0.25 下限
        assertEquals(CookoffComposition.PARTICLE_SCALE_MIN,
                compositionOf(propellant762(), 15).particleScale(), 0.0f);
        // R = 60 m 起触上限
        assertEquals(CookoffComposition.PARTICLE_SCALE_MAX,
                compositionOf(new CookoffContribution(0.0, 5400.0, 0.0), 1).particleScale(), 0.0f);
        assertEquals(CookoffComposition.PARTICLE_SCALE_MAX,
                compositionOf(new CookoffContribution(0.0, 30000.0, 0.0), 1).particleScale(), 0.0f);
    }

    @Test
    void particleScaleIgnoresImpulseAndPenetration() {
        CookoffComposition composition = new CookoffComposition();
        composition.add(new CookoffContribution(500.0, 15.0, 0.0));
        composition.add(new CookoffContribution(0.0, 0.0, 900.0));
        assertEquals((float) (composition.maxRadius() / 10.0), composition.particleScale(), 1e-6f);
    }

    // ==================== 火光 ====================

    @Test
    void lightScalesWithTheRadius() {
        // R = 10 m：照射半径 2R、寿命 2R tick、近场半径 R/4、辐照度 20·r²
        ExplosionLightParams light = compositionOf(propellant762(), 1500).toExplosionParams().light();
        assertEquals(20f, light.radius(), 1e-6f);
        assertEquals(20, light.durationTicks());
        assertEquals(2.5f, light.nearRadius(), 1e-6f);
        assertEquals(125f, light.intensity(), 1e-4f);

        // R = 32 m：近场半径与照射半径同比放大，近场亮度仍是 20
        ExplosionLightParams large =
                compositionOf(new CookoffContribution(0.0, 1536.0, 0.0), 1).toExplosionParams().light();
        assertEquals(64f, large.radius(), 1e-6f);
        assertEquals(64, large.durationTicks());
        assertEquals(8f, large.nearRadius(), 1e-6f);
        assertEquals(1280f, large.intensity(), 1e-3f);
    }

    @Test
    void lightNearRadiusFloorsAtTheDefault() {
        // R = 1 m：2R 半径、2R tick 撞 6 tick 地板、近场半径撞 0.75 m 地板
        ExplosionLightParams light = compositionOf(propellant762(), 1).toExplosionParams().light();
        assertEquals(2f, light.radius(), 1e-6f);
        assertEquals(6, light.durationTicks());
        assertEquals(ExplosionLightParams.DEFAULT_NEAR_RADIUS_M, light.nearRadius(), 0.0f);
        assertEquals(20f * 0.75f * 0.75f, light.intensity(), 1e-4f);
    }

    @Test
    void lightRespectsTheContentCaps() {
        // R = 128 m：三个上限同时咬合
        ExplosionLightParams light = compositionOf(
                new CookoffContribution(0.0, 30000.0, 0.0), 1).toExplosionParams().light();
        assertEquals(ExplosionLightParams.MAX_RADIUS_M, light.radius(), 0.0f);
        assertEquals(ExplosionLightParams.MAX_DURATION_TICKS, light.durationTicks());
        assertEquals(32f, light.nearRadius(), 0.0f);
        assertEquals(ExplosionLightParams.MAX_INTENSITY, light.intensity(), 0.0f);
    }

    // ==================== 普通爆炸参数出口 ====================

    @Test
    void toExplosionParamsCarriesCompositionIntoStandardExplosion() {
        CookoffComposition composition = new CookoffComposition();
        composition.add(new CookoffContribution(12.0, 30.0, 9.0));
        ExplosionParams params = composition.toExplosionParams();

        assertEquals(12.0f, params.basePenetration(), 1e-6f);
        assertEquals(30.0f, params.baseDamage(), 1e-6f);
        assertEquals(9.0f, params.baseImpulse(), 1e-6f);
        assertEquals(1.0f, params.nearRadius(), 0.0f);
        assertEquals((float) composition.maxRadius(), params.maxRadius(), 1e-6f);
        assertEquals(20.0f, params.frontSpeed(), 0.0f);
        assertEquals(1, params.particles().size());
        assertEquals(CookoffComposition.BLAST_MEDIUM_PARTICLE, params.particles().get(0));
        assertEquals(composition.particleScale(), params.particleScale(), 0.0f);
        // 火光与半径同源：照射半径 2R、寿命 2R tick
        assertEquals((float) (2.0 * composition.maxRadius()), params.light().radius(), 1e-5f);
        assertEquals((int) Math.round(2.0 * composition.maxRadius()), params.light().durationTicks());
        // 殉爆有独立伤害类型：命中箱据此在 impact_modifiers 之后再乘常量
        // HitBox.COOKOFF_IMPACT_MULTIPLIER，使内部起爆不按"外向内"的装甲折减结算
        assertEquals(MMDamageTypes.COOKOFF, params.damageType());
        assertFalse(params.causesFire());
    }
}
