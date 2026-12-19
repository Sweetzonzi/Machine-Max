package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import io.github.sweetzonzi.machine_max.client.render.gui.hud.FireControlHudData.Frame;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.FireControlHudData.Point;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FireControlHudDataTest {
    private static final Frame RESULTS = new Frame(null, null, null, null, null, null, 750, .85, .75, .72);

    /** 匀速横移时，弹道和相机在同一时刻采样，刻内偏移和换刻边界都应保持稳定。 */
    @Test void movingCameraAndImpactShareTheSamePartialTick() {
        Vec3 start = new Vec3(120, 65, -250);
        Vec3 end = start.add(2, 0, 0);
        for (float t : new float[]{0, .25f, .5f, .75f, 1}) {
            Vec3 eye = new Vec3(120 + 2 * t, 66, 0);
            Vec3 hit = FireControlHudData.interpolate(start, end, t);
            assertEquals(new Vec3(0, -1, -250), hit.subtract(eye));
        }
        assertEquals(FireControlHudData.interpolate(start, end, 1),
                FireControlHudData.interpolate(end, end.add(2, 0, 0), 0));
    }

    /** 高倍率匀速转炮越过正北时，随炮管同速转动的相机应看到落点留在中心。 */
    @Test void unlockedImpactTracksScopeThroughNorthBetweenTicks() {
        Vec3 from = Vec3.directionFromRotation(0, 359).scale(100);
        Vec3 to = Vec3.directionFromRotation(0, 1).scale(100);
        double focalLength = 540 / Math.tan(Math.toRadians(70.0 / 8 / 2));
        for (int i = 0; i <= 10; i++) {
            float t = i / 10f;
            double yaw = Math.toRadians(-1 + 2 * t);
            Vec3 hit = FireControlHudData.interpolate(from, to, t);
            double right = hit.x * Math.cos(yaw) + hit.z * Math.sin(yaw);
            double depth = hit.z * Math.cos(yaw) - hit.x * Math.sin(yaw);
            assertEquals(0, focalLength * right / depth, 1.0);
        }
    }

    /** 丢失、遮挡或切换来源不能让上一个点拖尾，也不能延迟新点出现。 */
    @Test void missingSamplesDoNotInventOrRetainAContact() {
        Vec3 point = new Vec3(1, 2, 3);
        assertNull(FireControlHudData.interpolate(point, null, 0));
        assertNull(FireControlHudData.interpolate(null, null, .5f));
        assertEquals(point, FireControlHudData.interpolate(null, point, 0));
    }

    /**
     * 单测线程验证高倍率下双标记出界时，活动准星使用未裁剪的偏差。
     */
    @Test void movingPipperUsesUnclippedSeparationAndCurrentLock() {
        Point lock = new Point(-15, 20);
        Frame view = RESULTS.project(200, 100, null, new Point(140, 70), new Point(160, 65), lock, null);
        assertNull(view.leadProjectile());
        assertNull(view.leadTarget());
        assertEquals(new Point(-35, 25), view.pipper());
        assertEquals(lock, view.lockedTarget());
        assertEquals(.75, view.leadTime());
    }

    /**
     * 单测线程检查只有未来目标可见时的裁剪结果与世界读数。
     */
    @Test void futureTargetCanStandAloneAndClippingDoesNotInvalidateMeasurements() {
        var future = new Point(-100, 50);
        var view = RESULTS.project(200, 100, new Point(100.1f, 0), null, future, new Point(0, 0), new Point(0, -51));
        assertNull(view.impact());
        assertEquals(750, view.impactDistance());
        assertEquals(.85, view.impactTime());
        assertEquals(future, view.leadTarget());
        assertNull(view.leadProjectile());
        assertNull(view.pipper());
        assertNull(view.solution());
        assertEquals(.72, view.solutionTime());
    }

    /**
     * 单测线程分别让锁定点和准星出界，双标记的可见性不依赖二者。
     */
    @Test void visiblePairSurvivesInvisibleLockButThePipperDoesNot() {
        Point bullet = new Point(-10, 15);
        Point future = new Point(8, 5);
        var view = RESULTS.project(200, 100, null, bullet, future, new Point(101, 0), null);
        assertEquals(bullet, view.leadProjectile());
        assertEquals(future, view.leadTarget());
        assertNull(view.lockedTarget());
        assertNull(view.pipper());
        view = RESULTS.project(200, 100, null, bullet, future, new Point(0, 45), null);
        assertNull(view.pipper());
    }

    /**
     * 单测线程检查段末、贴墙与射程边界外的碰撞形状。
     */
    @Test void blockContactIncludesTheExactSegmentEndAndRejectsOvershoot() {
        var from = new Vec3(0, .5, .5);
        var end = new Vec3(1, .5, .5);
        var wall = new BlockPos(1, 0, 0);
        var hit = FireControlScene.clipShape(Shapes.block(), wall, from, end);
        assertNotNull(hit);
        assertEquals(1, hit.obstacleFraction(), 1e-9);
        assertEquals(Double.POSITIVE_INFINITY, hit.targetFraction());
        assertNull(FireControlScene.clipShape(Shapes.block(), wall, from, new Vec3(.9999995, .5, .5)));
        var near = FireControlScene.clipShape(Shapes.block(), wall, new Vec3(.999, .5, .5), new Vec3(10.999, .5, .5));
        assertNotNull(near);
        assertEquals(.0001, near.obstacleFraction(), 1e-9);
    }

    /**
     * 单测线程验证薄障碍采用形状入口，所在方块的边界不算接触。
     */
    @Test void thinCollisionShapeUsesTheEntranceInsteadOfTheBlockBoundary() {
        var from = new Vec3(.25, .5, .5);
        var hit = FireControlScene.clipShape(Shapes.box(.5, 0, 0, .51, 1, 1), BlockPos.ZERO, from,
                new Vec3(1.25, .5, .5));
        assertNotNull(hit);
        assertEquals(.25, hit.obstacleFraction(), 1e-9);
    }
}
