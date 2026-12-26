package io.github.sweetzonzi.machine_max.common.mech.projectile;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProjectileSurfaceHitTest {
    @Test
    void massVelocityAndSurfaceWorkSelectBoundedPresets() {
        int previous = -1;
        for (double mass : new double[]{0.01, 0.35, 4}) {
            double strength = ProjectileSurfaceHit.intensity(0.5 * mass * 900 * 900, 0.5, false, false);
            int tier = ProjectileSurfaceHit.tier(strength);
            assertEquals(previous + 1, tier);
            float scale = ProjectileSurfaceHit.scale(strength, tier);
            assertTrue(scale >= 0.75 && scale <= 1.3);
            previous = tier;
        }
        assertTrue(ProjectileSurfaceHit.intensity(1e6, 0.02, false, false) >
                ProjectileSurfaceHit.intensity(1e5, 0.5, false, false));
        assertEquals(0, ProjectileSurfaceHit.tier(ProjectileSurfaceHit.intensity(1e7, 1, false, true)));
    }

    @Test
    void grazingWaterThrowsLessSprayAndExtremeValuesStayBounded() {
        double skim = ProjectileSurfaceHit.intensity(1e6, 0, true, false);
        double plunge = ProjectileSurfaceHit.intensity(1e6, 1, true, false);
        assertTrue(skim > 0 && ProjectileSurfaceHit.tier(skim) < ProjectileSurfaceHit.tier(plunge));
        assertEquals(0, ProjectileSurfaceHit.intensity(Double.NaN, 1, false, false));
        assertEquals(1.30f, ProjectileSurfaceHit.scale(1e25, 2));
        assertEquals(0.75f, ProjectileSurfaceHit.scale(0.01, 0));
    }
}
