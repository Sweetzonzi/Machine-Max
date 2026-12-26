package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionEffectManager.*;
import static org.junit.jupiter.api.Assertions.*;

class CollisionDustTest {
    @Test
    void landingUsesIncomingSpeedWhenContactArrivesAfterDeceleration() {
        assertEquals(9f, impactSpeed(-9, 1, -9, 0));
        assertEquals(9f, impactSpeed(-0.2f, 1, -0.2, 9));
        assertEquals(0f, impactSpeed(0, 1, -9, 9));
        assertEquals(0f, impactSpeed(0, 0, 0, 9));
        assertEquals(0f, impactSpeed(4, -1, 0, 9));
        assertEquals(0f, impactSpeed(0, 1, 0, 0.2f));
    }

    @Test
    void aBriefImpactSurvivesAQuietStepAndTiesUseCurrentContact() {
        var impact = new CollisionSnapshot(null, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, 0, 0, 0, 0, 8, null);
        var scrape = new CollisionSnapshot(null, new Vec3(4, 0, 0), Vec3.ZERO, Vec3.ZERO, 0, 0, 4, 0);
        var last = new CollisionSnapshot(null, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, 0, 0, 0, 0, 8, null);
        assertSame(impact, strongerDisturbance(null, impact));
        assertSame(impact, strongerDisturbance(impact, scrape));
        assertSame(impact, strongerDisturbance(scrape, impact));
        assertSame(last, strongerDisturbance(impact, last));
    }
}
