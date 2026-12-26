package io.github.sweetzonzi.machine_max.common.mech.projectile;

import io.github.sweetzonzi.ballistics_framework.api.trajectory.BallisticConfig;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.TrajectoryStep;
import io.github.sweetzonzi.machine_max.util.mechanic.ArmorUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProjectileStabilityTest {
    @Test
    void blockCostUsesSquareRootOfProtectionBeforeCoverage() {
        assertEquals(0, ArmorUtil.projectileStabilityWeight(0));
        assertEquals(1, ArmorUtil.projectileStabilityWeight(90));
        assertEquals(0.5, ArmorUtil.projectileStabilityWeight(22.5f));
        assertEquals(1.5, ArmorUtil.projectileStabilityWeight(202.5f));
        double weight = 0.25 * ArmorUtil.projectileStabilityWeight(90)
                + 0.5 * ArmorUtil.projectileStabilityWeight(22.5f);
        assertEquals(500, ProjectileStability.advance(1000, 1000, 1000, weight));
        assertEquals(-250, ProjectileStability.advance(1000, 375, 1000, weight));
    }

    @Test
    void disabledOrUnspentStabilityIgnoresAir() {
        assertEquals(0, ProjectileStability.advance(0, 0, 1000, 1));
        assertEquals(1, ProjectileStability.efficiency(0, -1, 0));
        assertEquals(100, ProjectileStability.equivalentLength(0, 0, 100, 1, 0));
        assertEquals(3, ProjectileStability.advance(15, 3, 30000, 0));
        assertEquals(0, ProjectileStability.airExposure(15, 3, 30000));
        assertEquals(0, ProjectileStability.airExposure(0, 0, 30000));
    }

    @Test
    void onlyMaterialBeforeThresholdIsWeighted() {
        double d = 500;
        double state = ProjectileStability.advance(d, d, 1000, 0.25);
        assertEquals(250, state);
        assertEquals(0, ProjectileStability.advance(d, state, 500, 0.5));
        assertEquals(-100, ProjectileStability.advance(d, state, 600, 0.5));
        assertEquals(-100, ProjectileStability.advance(d, state, 2100, 0.5 * 0.25));
        assertEquals(-200, ProjectileStability.advance(d, -100, 100, 0.25));
        assertEquals(-200, ProjectileStability.advance(d, -100, 100, 0));
        assertEquals(-d, ProjectileStability.advance(d, -100, 8000, 0));
        assertEquals(0.55, ProjectileStability.efficiency(d, -250, 0.1), 1e-12);
        assertEquals(0.1, ProjectileStability.efficiency(d, -d, 0.1), 1e-12);
    }

    @Test
    void splitAndCoalescedMaterialAgreeIncludingStops() {
        for (double weight : new double[]{0.0625, 0.25, 0.5, 0.75, 1,
                ArmorUtil.projectileStabilityWeight(24), ArmorUtil.projectileStabilityWeight(200)}) {
            for (double floor : new double[]{0.01, 0.1, 0.3, 0.99999999, 1}) {
                double d = 97, state = 79;
                double cost = 0;
                for (int i = 0; i < 48; ++i) {
                    cost += ProjectileStability.equivalentLength(d, state, 62.5, weight, floor);
                    state = ProjectileStability.advance(d, state, 62.5, weight);
                }
                assertEquals(ProjectileStability.equivalentLength(d, 79, 3000, weight, floor), cost, 1e-8);
                assertEquals(-d, state);
                for (double depth : new double[]{1, 79 / weight, 79 / weight + 20, 2000}) {
                    double budget = ProjectileStability.equivalentLength(d, 79, depth, weight, floor);
                    assertEquals(depth, ProjectileStability.depth(d, 79, 3000, weight, floor, budget), 0.0001);
                }
            }
        }
    }

    @Test
    void zeroEfficiencyHasFiniteStopAndNoPenetrationBeyondIt() {
        assertTrue(Double.isInfinite(ProjectileStability.equivalentLength(100, 0, 100, 1, 0)));
        assertEquals(100 * (1 - Math.exp(-1)), ProjectileStability.depth(100, 0, 200, 1, 0, 100), 1e-5);
        assertEquals(100 * (1 - Math.exp(-1)), ProjectileStability.depth(100, 0, 200, 0, 0, 100), 1e-5);
        assertEquals(0, ProjectileStability.depth(100, -100, 500, 1, 0, 500));
        assertEquals(0, Penetration.afterContact(200, 200, 0, 0, 0));
    }

    @Test
    void layerCostsUseRawBalanceAndOneEfficiencyConversion() {
        float left = Penetration.afterContact(200, 200, 100, 100, 40);
        assertEquals(120, left);
        assertEquals(60, left * 0.5f);
        assertEquals(80, Penetration.afterContact(left, 200, 100, 100, 20));
        assertEquals(80, Penetration.afterContact(left, 120, 60, 60, 20));
        assertEquals(80, Penetration.afterContact(200, 200, 100, 80, 40));
        assertEquals(200, Penetration.afterContact(200, 200, 100, 120, 0));
        assertEquals(300, Penetration.exitSpeed(300, 200, left, 0));
        assertEquals(180, Penetration.exitSpeed(300, 200, left, 1));
    }

    @Test
    void actualDevelopmentLengthIsIndependentOfCompressionAndDragUsesItOnce() {
        double exposure = ProjectileStability.airExposure(2000, 0, 5000);
        assertEquals(4, exposure, 1e-12);
        assertEquals(0.25, ProjectileStability.airExposure(2000, 0, 1000), 1e-12);
        assertEquals(0.75, ProjectileStability.airExposure(2000, -1000, 1000), 1e-12);
        for (float scale : new float[]{1, 3}) {
            var cfg = new BallisticConfig(0.5f * scale, 1f, 0.01f, 9.81f, 0.01f, 100);
            double retention = TrajectoryStep.extraDragRetention(cfg, 1, 1, 10, exposure);
            assertEquals(Math.exp(-0.0025 * scale * 9 * 4), retention, 1e-8);
            double state = 0, split = 1;
            for (int i = 0; i < 20; i++) {
                split *= TrajectoryStep.extraDragRetention(cfg, 1, 1, 10,
                        ProjectileStability.airExposure(2000, state, 250));
                state = ProjectileStability.advance(2000, state, 250, 0);
                if (i == 3) assertEquals(0.5, ProjectileStability.progress(2000, state));
                if (i == 7) assertEquals(1, ProjectileStability.progress(2000, state));
            }
            assertEquals(retention, split, 1e-12);
            assertEquals(1, TrajectoryStep.extraDragRetention(cfg, 1, 0, 10, exposure));
            assertEquals(1, TrajectoryStep.extraDragRetention(cfg, 1, 1, 1, exposure));
            assertEquals(0, TrajectoryStep.extraDragRetention(cfg, 1, 1, Float.MAX_VALUE, exposure));
        }
    }
}
