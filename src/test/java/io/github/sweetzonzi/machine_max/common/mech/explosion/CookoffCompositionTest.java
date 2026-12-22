package io.github.sweetzonzi.machine_max.common.mech.explosion;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.registry.MMDamageTypes;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CookoffComposition} 与 {@link CookoffContribution} 的合成、钳制、参数映射与校验契约。
 */
class CookoffCompositionTest {

    private static CookoffComposition compositionOf(CookoffContribution contribution, int count) {
        CookoffComposition composition = new CookoffComposition();
        composition.add(contribution, count);
        return composition;
    }

    @Test
    void composesMultipleContributionsWithDamageWeightedPenetrationAndRssImpulse() {
        CookoffComposition composition = new CookoffComposition();
        composition.add(new CookoffContribution(10.0, 1.0, 2.0), 3);
        composition.add(new CookoffContribution(20.0, 3.0, 1.0), 2);
        // 零伤害项不参与穿深加权，但保留冲量
        composition.add(new CookoffContribution(100.0, 0.0, 5.0), 1);

        assertEquals(9.0, composition.totalDamage(), 0.0);
        assertEquals(Math.sqrt(39.0), composition.impulse(), 1e-12);
        assertEquals(150.0 / 9.0, composition.penetration(), 1e-12);
        assertFalse(composition.isEmpty());

        assertTrue(compositionOf(new CookoffContribution(60.0, 0.0, 0.0), 4).isEmpty());
        assertFalse(compositionOf(new CookoffContribution(0.0, 0.0, 4.0), 1).isEmpty());
    }

    @Test
    void clampsRadiusParticleScaleAndLightAtFloorsAndCaps() {
        CookoffContribution small = new CookoffContribution(0.0, 0.1, 1.0);
        CookoffComposition tiny = compositionOf(small, 1);
        assertEquals(1.0, tiny.maxRadius(), 0.0);
        assertEquals(CookoffComposition.PARTICLE_SCALE_MIN, tiny.particleScale(), 0.0f);
        ExplosionLightParams tinyLight = tiny.toExplosionParams().light();
        assertEquals(6, tinyLight.durationTicks());
        assertEquals(ExplosionLightParams.DEFAULT_NEAR_RADIUS_M, tinyLight.nearRadius(), 0.0f);

        CookoffComposition medium = compositionOf(small, 1500);
        assertEquals(10.0, medium.maxRadius(), 1e-6);
        assertEquals(1.0f, medium.particleScale(), 1e-6f);
        ExplosionLightParams mediumLight = medium.toExplosionParams().light();
        assertEquals(20f, mediumLight.radius(), 1e-6f);
        assertEquals(20, mediumLight.durationTicks());
        assertEquals(2.5f, mediumLight.nearRadius(), 1e-6f);
        assertEquals(125f, mediumLight.intensity(), 1e-4f);

        CookoffComposition huge = compositionOf(new CookoffContribution(0.0, 30000.0, 0.0), 1);
        assertEquals(CookoffComposition.R_MAX, huge.maxRadius(), 0.0);
        assertEquals(CookoffComposition.PARTICLE_SCALE_MAX, huge.particleScale(), 0.0f);
        ExplosionLightParams hugeLight = huge.toExplosionParams().light();
        assertEquals(ExplosionLightParams.MAX_RADIUS_M, hugeLight.radius(), 0.0f);
        assertEquals(ExplosionLightParams.MAX_DURATION_TICKS, hugeLight.durationTicks());
        assertEquals(ExplosionLightParams.MAX_INTENSITY, hugeLight.intensity(), 0.0f);
    }

    @Test
    void toExplosionParamsCarriesCompositionIntoStandardExplosion() {
        CookoffComposition composition = compositionOf(new CookoffContribution(12.0, 30.0, 9.0), 1);
        ExplosionParams params = composition.toExplosionParams();

        assertEquals(12.0f, params.basePenetration(), 1e-6f);
        assertEquals(30.0f, params.baseDamage(), 1e-6f);
        assertEquals(9.0f, params.baseImpulse(), 1e-6f);
        assertEquals((float) composition.maxRadius(), params.maxRadius(), 1e-6f);
        assertEquals(1, params.particles().size());
        assertEquals(CookoffComposition.BLAST_MEDIUM_PARTICLE, params.particles().get(0));
        assertEquals(composition.particleScale(), params.particleScale(), 0.0f);
        assertEquals(MMDamageTypes.COOKOFF, params.damageType());
        assertFalse(params.causesFire());
    }

    @Test
    void contributionCodecDefaultsToZeroAndRejectsInvalidValues() {
        assertEquals(CookoffContribution.ZERO,
                CookoffContribution.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).getOrThrow());

        CookoffContribution full = new CookoffContribution(30.0, 0.25, 9.0);
        var encoded = CookoffContribution.CODEC.encodeStart(JsonOps.INSTANCE, full).getOrThrow();
        assertEquals(full, CookoffContribution.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow());

        assertTrue(CookoffContribution.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"damage\": -1.0}")).error().isPresent());
        assertTrue(CookoffContribution.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"penetration\": \"NaN\"}")).error().isPresent());
        assertThrows(IllegalArgumentException.class, () -> new CookoffContribution(0.0, Double.POSITIVE_INFINITY, 0.0));
    }
}
