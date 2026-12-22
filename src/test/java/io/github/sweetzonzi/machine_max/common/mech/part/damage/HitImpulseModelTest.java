package io.github.sweetzonzi.machine_max.common.mech.part.damage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link HitImpulseModel} 的调和饱和核心规律与极端/退化输入保护。
 */
class HitImpulseModelTest {

    @Test
    void harmonicSaturationIsLinearAtSmallRatiosScaleInvariantAndBoundedByMassVelocity() {
        float cHit = 6f;
        float vHit = 5f;
        float durability = 30f;
        float mass = 24f;

        // 小伤害比接近线性段 C·(damage/durability)
        float small = HitImpulseModel.impulse(0.3f, durability, mass, cHit, vHit);
        assertEquals(cHit * (0.3f / durability), small, 0.001f);

        // 伤害与耐久同比例缩放保持冲量不变
        float baseline = HitImpulseModel.impulse(5f, durability, mass, cHit, vHit);
        float scaled = HitImpulseModel.impulse(500f, durability * 100f, mass, cHit, vHit);
        assertEquals(baseline, scaled, 1e-6f);

        // 高伤害进入饱和并被 m·V 渐近线约束
        float heavy = HitImpulseModel.impulse(1_200f, durability, mass, cHit, vHit);
        assertEquals(80f, heavy, 0.05f);
        float asymptote = mass * vHit;
        float huge = HitImpulseModel.impulse(30f * 1.0e6f, durability, mass, cHit, vHit);
        assertTrue(huge > heavy && huge < asymptote && huge > asymptote * 0.999f);
    }

    @Test
    void degenerateAndExtremeInputsStaySafeAndFinite() {
        assertEquals(0f, HitImpulseModel.impulse(0f, 30f, 24f, 6f, 5f), 0f);
        assertEquals(0f, HitImpulseModel.impulse(-5f, 30f, 24f, 6f, 5f), 0f);
        assertEquals(0f, HitImpulseModel.impulse(Float.NaN, 30f, 24f, 6f, 5f), 0f);
        assertEquals(0f, HitImpulseModel.impulse(5f, 0f, 24f, 6f, 5f), 0f);
        assertEquals(0f, HitImpulseModel.impulse(5f, 30f, 0f, 6f, 5f), 0f);

        float hugeDamage = HitImpulseModel.impulse(Float.MAX_VALUE, 1e-20f, 1e-20f, 6f, 5f);
        assertTrue(Float.isFinite(hugeDamage) && hugeDamage >= 0f);
        float hugeMass = HitImpulseModel.impulse(5f, 30f, Float.MAX_VALUE, 6f, 5f);
        assertTrue(Float.isFinite(hugeMass) && hugeMass > 0f);
    }
}
