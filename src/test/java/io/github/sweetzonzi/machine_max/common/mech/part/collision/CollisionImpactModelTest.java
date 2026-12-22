package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import com.jme3.math.Matrix3f;
import com.jme3.math.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 碰撞撞击模型的核心几何与分配契约：接近速度符号与地面口径、方向有效质量、护甲分担与掉落衰减。
 */
class CollisionImpactModelTest {

    @Test
    void approachSpeedAndVerticalApproachRespectNormalSignAndIgnoreRolling() {
        Vector3f up = new Vector3f(0f, 1f, 0f);
        assertEquals(3f, CollisionImpactModel.approachSpeed(new Vector3f(0f, -3f, 0f), up), 1e-6f);
        assertEquals(0f, CollisionImpactModel.approachSpeed(new Vector3f(9f, 3f, 4f), up), 1e-6f);

        Vector3f velocity = new Vector3f(-1.5f, 2.5f, -0.75f);
        Vector3f normal = new Vector3f(0.2f, -0.96f, 0f);
        assertEquals(
                CollisionImpactModel.approachSpeed(velocity, normal),
                CollisionImpactModel.approachSpeed(velocity.negate(), normal.negate()),
                1e-6f);

        assertEquals(2.5f, CollisionImpactModel.verticalApproachSpeed(new Vector3f(20f, -2.5f, 3f), up), 1e-6f);
        assertEquals(0f, CollisionImpactModel.verticalApproachSpeed(new Vector3f(20f, 0.02f, 3f), up), 1e-6f);
        Vector3f downward = new Vector3f(-0.05f, -0.99f, 0f);
        assertEquals(0f, CollisionImpactModel.verticalApproachSpeed(new Vector3f(1f, -4f, 0f), downward), 1e-6f);
        assertEquals(4f, CollisionImpactModel.verticalApproachSpeed(new Vector3f(1f, -4f, 0f), downward.negate()), 1e-6f);
    }

    @Test
    void normalEffectiveMassAccountsForOffsetLeverage() {
        assertEquals(1_200f, CollisionImpactModel.normalEffectiveMass(
                1_200f, Vector3f.ZERO, new Vector3f(0f, 1f, 0f), new Matrix3f()), 1e-3f);

        Matrix3f inverseInertia = new Matrix3f();
        inverseInertia.set(0, 0, 1f / 1_000f);
        inverseInertia.set(1, 1, 1f / 1_000f);
        inverseInertia.set(2, 2, 1f / 1_000f);
        float hullMass = 15_000f;
        float effective = CollisionImpactModel.normalEffectiveMass(
                hullMass, new Vector3f(2f, 0f, 0f), new Vector3f(0f, 1f, 0f), inverseInertia);
        assertEquals(1f / (1f / hullMass + 4f / 1_000f), effective, 1e-2f);
        assertTrue(effective < hullMass * 0.05f);
    }

    @Test
    void blockShareFollowsArmorRatioAndBoundaries() {
        assertEquals(0.5f, CollisionImpactModel.blockShare(0f, 0f), 1e-6f);
        assertEquals(0f, CollisionImpactModel.blockShare(0f, 12f), 1e-6f);
        assertEquals(1f, CollisionImpactModel.blockShare(50f, 0f), 1e-6f);
        assertEquals(25f / (25f + 33.6f), CollisionImpactModel.blockShare(25f, 33.6f), 1e-6f);
    }

    @Test
    void dropChanceFallsAsContributionExceedsThreshold() {
        assertEquals(1f, CollisionPostSettlement.dropChance(15_300f, 15_300f), 1e-5f);
        assertEquals((float) Math.exp(-1d), CollisionPostSettlement.dropChance(30_600f, 15_300f), 1e-5f);
        assertEquals(1f, CollisionPostSettlement.dropChance(20_000f, Float.POSITIVE_INFINITY), 1e-5f);
        assertTrue(CollisionPostSettlement.dropChance(45_900f, 15_300f)
                < CollisionPostSettlement.dropChance(30_600f, 15_300f));
    }
}
