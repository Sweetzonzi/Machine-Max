package io.github.sweetzonzi.machine_max.client.render;

import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionEffectManager.CollisionSnapshot;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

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
        float sand = scale(SAND, false, true, 8, 0);
        float soil = scale(SOIL, false, true, 8, 0);
        assertTrue(sand > soil && soil > 0);
        assertEquals(sand, scale(RED_SAND, false, false, 8, 0));
        assertTrue(scale(SNOW, false, false, 8, 0) > 0);
        for (var surface : new DustTrail.Surface[]{GRASS, MUD, PAVEMENT, OTHER})
            assertEquals(0, scale(surface, false, true, 8, 0));
    }

    @Test
    void slipCanThrowDirtWithoutTranslationAndRainSuppressesDust() {
        assertTrue(scale(SOIL, false, false, 0, 6) > 0);
        assertTrue(scale(SAND, false, false, 8, 6) > scale(SAND, false, false, 8, 0));
        assertTrue(scale(GRASS, false, false, 0, 6) > 0);
        assertEquals(0, scale(MUD, false, false, 8, 6));
        for (var surface : DustTrail.Surface.values()) {
            assertEquals(0, scale(surface, false, false, 0, 0));
            assertEquals(0, scale(surface, true, true, 12, 8));
        }
    }

    @Test
    void hardSurfaceSmokeRequiresASettledTireSkid() {
        assertEquals(0, scale(PAVEMENT, false, false, 10, 10));
        assertEquals(0, scale(PAVEMENT, false, true, 10, 0.1f));
        assertTrue(scale(PAVEMENT, false, true, 10, 10) > 0);
    }

    @Test
    void eachBeltPicksItsTrailingEndOnceAndReversesWithMotion() {
        var left = new DustTrail();
        var right = new DustTrail();
        for (int z : new int[]{0, 1, -2, 2, -1, -2}) {
            left.include(wheel(z, 5, 0));
            right.include(wheel(z, -5, 0));
        }
        var a = left.take();
        var b = right.take();
        assertEquals(-2, a.worldContactPoint().z);
        assertEquals(2, b.worldContactPoint().z);
        assertEquals(-1, Math.cos(DustTrail.yaw(a)), 1e-5);
        assertEquals(1, Math.cos(DustTrail.yaw(b)), 1e-5);
        assertNull(left.take());
        assertNull(right.take());
    }

    @Test
    void pivotTurnKeepsTheStrongestSlipDirection() {
        var trail = new DustTrail();
        trail.include(wheel(0, 0, 5));
        trail.include(wheel(2, 0, -7));
        trail.include(wheel(1, 0, 3));
        assertEquals(-1, Math.cos(DustTrail.yaw(trail.take())), 1e-5);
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
