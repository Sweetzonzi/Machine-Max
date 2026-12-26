package io.github.sweetzonzi.machine_max.client.render;

import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionEffectManager.CollisionSnapshot;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static io.github.sweetzonzi.machine_max.client.render.DustTrail.Source.*;
import static io.github.sweetzonzi.machine_max.client.render.DustTrail.Surface.*;
import static io.github.sweetzonzi.machine_max.client.render.DustTrail.scale;
import static org.junit.jupiter.api.Assertions.*;

class DustTrailTest {
    /**
     * 构造轮面快照。材质由各测试单独指定，无需启动游戏注册表。
     *
     * @param z 接触点纵坐标，格
     * @param speed 纵向地速，米每秒
     * @param slip 纵向滑速，米每秒
     * @return 可直接用于主线程汇总的接触
     */
    private static CollisionSnapshot wheel(double z, double speed, float slip) {
        return new CollisionSnapshot(null, new Vec3(0, 0, slip), new Vec3(0, 0, z),
                new Vec3(0, 0, speed), 0, 0.35f, Math.abs(slip), 0);
    }

    @Test
    void dryTravelFavorsLooseMaterialsAndLeavesGrassQuiet() {
        float sand = scale(SAND, false, TIRE, 8, 0);
        float soil = scale(SOIL, false, TIRE, 8, 0);
        assertTrue(sand > soil && soil > 0);
        assertTrue(scale(GRAVEL, false, TIRE, 8, 0) > 0);
        assertEquals(sand, scale(RED_SAND, false, TRACK, 8, 0));
        assertTrue(scale(SNOW, false, TRACK, 8, 0) > 0);
        for (var surface : new DustTrail.Surface[]{GRASS, MUD, PAVEMENT, OTHER})
            assertEquals(0, scale(surface, false, TIRE, 8, 0));
    }

    @Test
    void slipCanThrowDirtWithoutTranslationAndRainSuppressesDust() {
        assertTrue(scale(SOIL, false, TRACK, 0, 6) > 0);
        assertTrue(scale(SAND, false, TRACK, 8, 6) > scale(SAND, false, TRACK, 8, 0));
        assertTrue(scale(GRASS, false, TRACK, 0, 6) > 0);
        assertEquals(0, scale(MUD, false, TRACK, 8, 6));
        for (var surface : DustTrail.Surface.values()) {
            assertEquals(0, scale(surface, false, TRACK, 0, 0));
            assertEquals(0, scale(surface, true, TIRE, 12, 8));
        }
    }

    @Test
    void hardSurfaceSmokeRequiresASettledTireSkid() {
        assertEquals(0, scale(PAVEMENT, false, TRACK, 10, 10));
        assertEquals(0, scale(PAVEMENT, false, TIRE, 10, 0.1f));
        assertTrue(scale(PAVEMENT, false, TIRE, 10, 10) > 0);
    }

    @Test
    void eachBeltSamplesSupportedRearHalfAndReversesWithMotion() {
        for (int direction : new int[]{1, -1}) {
            var track = new DustTrail();
            var positions = new java.util.HashSet<Double>();
            for (float random : new float[]{0, 0.3f, 0.6f, 0.99f}) {
                for (int z : new int[]{1, -3, 3, -1}) track.include(wheel(z, direction * 5, 0));
                var hit = track.take(TRACK, random);
                positions.add(hit.worldContactPoint().z * direction);
                assertEquals(-direction, Math.cos(DustTrail.yaw(hit)), 1e-5);
                assertNull(track.take(TRACK, random));
            }
            assertEquals(java.util.Set.of(-3.0, -1.0), positions);
        }
    }

    @Test
    void dustMovesOutwardOnEitherSideEvenWhenBackingUp() {
        for (double speed : new double[]{8, -8}) {
            var hit = wheel(0, speed, 0);
            assertTrue(DustTrail.outward(hit, new Vec3(-1, 0, 0)).x > 0);
            assertTrue(DustTrail.outward(hit, new Vec3(1, 0, 0)).x < 0);
        }
        assertEquals(Vec3.ZERO, DustTrail.outward(wheel(0, 0, 5), Vec3.ZERO));
    }

    @Test
    void bodyRespondsToLandingAndDragButNotChassisSpeedOrHardRoad() {
        var slide = wheel(0, 7, 4);
        var drop = new CollisionSnapshot(null, new Vec3(0, -8, 1), Vec3.ZERO, Vec3.ZERO, 0, 0, 1, 0, 8, null);
        var body = new DustTrail();
        body.include(drop);
        body.include(slide);
        assertSame(drop, body.take(BODY, 0.5f));
        assertEquals(8f, drop.disturbance());
        assertTrue(scale(SAND, false, BODY, 0, drop.disturbance()) > 0);
        assertTrue(scale(SOIL, false, BODY, 7, slide.disturbance()) > 0);
        assertEquals(0, scale(SAND, false, BODY, 12, 0));
        assertEquals(0, scale(SAND, false, BODY, 0, 0.5f));
        assertEquals(0, scale(PAVEMENT, false, BODY, 12, 12));
        assertEquals(0, scale(SOIL, true, BODY, 0, 9));
    }

    @Test
    void pivotTurnKeepsTheStrongestSlipDirection() {
        var trail = new DustTrail();
        trail.include(wheel(0, 0, 5));
        trail.include(wheel(2, 0, -7));
        trail.include(wheel(1, 0, 3));
        assertEquals(-1, Math.cos(DustTrail.yaw(trail.take(TRACK, 0.5f))), 1e-5);
    }

    @Test
    void limitsApplyToBothVehicleAndFleet() {
        var normal = new VehicleDustEffects.Budget(false);
        var reduced = new VehicleDustEffects.Budget(true);
        Object first = new Object();
        int a = 0, b = 0;
        for (int i = 0; i < 16; i++) {
            if (normal.available(first)) { normal.reserve(first); a++; }
            if (reduced.available(first)) { reduced.reserve(first); b++; }
        }
        assertTrue(a > b && b >= 2 && a < 16);
        assertTrue(normal.available(new Object()));
        for (int i = 0; i < 100; i++) {
            Object next = new Object();
            if (normal.available(next)) { normal.reserve(next); a++; }
            if (reduced.available(next)) { reduced.reserve(next); b++; }
        }
        assertTrue(a > b && b > 2 && a < 100);
        assertFalse(normal.available(new Object()));
        assertFalse(reduced.available(new Object()));
    }
}
