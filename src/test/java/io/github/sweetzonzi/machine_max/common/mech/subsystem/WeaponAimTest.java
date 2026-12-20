package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.control.view.ViewMath;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import jme3utilities.math.MyQuaternion;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 只用世界坐标和瞄准输入验证物理线程的执行指向与主线程的测距边界。 */
class WeaponAimTest {
    /** 固定炮镜使用无稳轴时，另一台共用信号的跟踪武器不能将手动关节角作为微调。 */
    @Test
    void sharedInputKeepsManualJointAnglesOutOfTrackingTrim() {
        var angles = new Vec2(.3f, 1.2f);
        var manual = new Vec3(1, 2, 3);
        var locked = new Vec3(5, 6, 7);
        var origin = new AimInputSignal.Origin(4, null, null, true, true);
        var input = new AimInputSignal(manual, angles, AimTargetState.Mode.PITCH_STABLE, true, 1, null, origin);
        var hand = WeaponAim.resolve(input, null);
        var track = WeaponAim.resolve(input, locked);
        assertSame(manual, hand.aimPoint());
        assertSame(angles, hand.relativeAim());
        assertEquals(AimTargetState.Mode.PITCH_STABLE, hand.mode());
        assertFalse(hand.tracking());
        assertSame(locked, track.aimPoint());
        assertSame(Vec2.ZERO, track.relativeAim());
        assertTrue(track.tracking());
        assertTrue(hand.firing() && track.firing());
    }

    /**
     * 锁定微调在有滚转的座椅局部空间叠加一次。执行信号的偏移归零，基础锁定点供制导继续使用。
     */
    @Test
    void lockedOffsetIsAppliedOnceWithoutTriggeringFire() {
        var mount = new Transform(new Vector3f(4, 3, 2), ViewMath.lookRotation(new Vec2(.2f, -.3f))
                .mult(new Quaternion().fromAngleNormalAxis(.4f, Vector3f.UNIT_Z)));
        var anchor = new Vec3(4, 3, 2);
        var origin = new Vec3(7, 5, 1);
        var target = new Vec3(10, 8, -300);
        var direction = new Vec3(.1, .08, -1).normalize();
        var offset = new Vec2(.05f, -.1f);
        var aim = WeaponAim.resolve(new AimInputSignal(Vec3.ZERO, offset, AimTargetState.Mode.RELATIVE, false, 7), target);
        var command = aim.corrected(origin, target, direction, new AimPose(anchor, mount.getRotation()));
        var solved = origin.add(direction.scale(origin.distanceTo(target)));
        var expected = ViewMath.inherit(mount.getRotation(), anchor, solved).add(offset);
        var actual = ViewMath.inherit(mount.getRotation(), anchor, command.aimPoint());
        assertEquals(expected.x, actual.x, 1e-6);
        assertEquals(expected.y, actual.y, 1e-6);
        assertEquals(anchor.distanceTo(solved), anchor.distanceTo(command.aimPoint()), 1e-4);
        assertSame(Vec2.ZERO, command.relativeAim());
        assertTrue(command.tracking());
        assertFalse(command.firing());
        assertEquals(7, command.priority());
        assertSame(target, aim.aimPoint());
        assertSame(offset, aim.relativeAim());
    }

    /**
     * 手动瞄准的世界点只定义方向。执行点距离取自实际测距，普通相对角不能作为锁定偏移。
     */
    @Test
    void manualCommandUsesMeasuredRangeAndPreservesTrigger() {
        var origin = new Vec3(10, 5, 1);
        var target = new Vec3(10, 5, -149);
        var aim = new AimInputSignal(new Vec3(10, 5, -999), new Vec2(.4f, .8f),
                AimTargetState.Mode.YAW_STABLE, true, -2);
        var direction = new Vec3(0, .04, -1).normalize();
        var command = WeaponAim.resolve(aim, null).corrected(origin, target, direction, null);
        assertEquals(origin.add(direction.scale(150)), command.aimPoint());
        assertEquals(AimTargetState.Mode.WORLD, command.mode());
        assertTrue(command.firing());
        assertFalse(command.tracking());
        assertEquals(-2, command.priority());
    }

    /**
     * 同一采样期内允许微小运动，快速切向其他目标时必须丢弃本次手动测距解。
     */
    @Test
    void manualSampleRejectsLargeDirectionChangesAndMissingInput() {
        var origin = new Vec3(10, 5, 1);
        var sample = origin.add(0, 0, -1000);
        assertTrue(WeaponAim.sameDirection(origin, sample, sample.add(.5, 0, 0)));
        assertTrue(WeaponAim.sameDirection(origin, sample, origin.add(0, 0, -30)));
        assertFalse(WeaponAim.sameDirection(origin, sample, sample.add(0, 2, 0)));
        assertFalse(WeaponAim.sameDirection(origin, sample, origin.add(0, 0, 1000)));
        assertFalse(WeaponAim.sameDirection(origin, null, sample));
    }

    /**
     * 从负区块射向缺口时只查询连续已加载的线段，超大配置范围也不能越过首个缺失区块。
     */
    @Test
    void rangingStopsBeforeTheFirstMissingChunk() {
        var from = new Vec3(-3, 20, 7);
        double length = WeaponAim.loadedLength(from, new Vec3(-1, 0, 0), 60_000_000, (x, z) -> x >= -2);
        assertTrue(length > 28.99 && length < 29);
        double corner = WeaponAim.loadedLength(new Vec3(15, 10, 14), new Vec3(3, 0, 4).normalize(),
                20, (x, z) -> x != 1 || z != 0);
        assertTrue(corner > 1.66 && corner < 5.0 / 3);
    }

    /**
     * 竖直视线不跨区块。位于边界上的观测起点也必须覆盖方块遍历所需的相邻区块。
     */
    @Test
    void verticalAndBoundaryRaysRespectLoadedTerrain() {
        var from = new Vec3(16, 10, 8);
        assertEquals(128, WeaponAim.loadedLength(from, new Vec3(0, 1, 0), 128, (x, z) -> x == 1 && z == 0));
        assertEquals(0, WeaponAim.loadedLength(from, new Vec3(0, -1, 0), 128, (x, z) -> false));
        assertEquals(0, WeaponAim.loadedLength(from, new Vec3(1, 0, 0), 128, (x, z) -> x == 1));
        assertEquals(0, WeaponAim.loadedLength(from, new Vec3(1, 0, 0), -1, (x, z) -> true));
    }

    /**
     * 物理步为排队的 A 弹保留已经到达的局部角，枪口姿态取本步值。
     * 读取方向不能推进伺服，下一发 B 的反向修正只在显式推进后生效。
     */
    @Test
    void queuedShotUsesLiveMountAndOnlyTheAppliedServoAngle() {
        var servo = new LauncherAimCorrection();
        var a = new Vector3f(.05f, .02f, -1).normalize();
        var b = new Vector3f(-.05f, -.02f, -1).normalize();
        var mount = ViewMath.lookRotation(new Vec2(.2f, -.3f));
        servo.update(a, 10, 100, .1f);
        var initial = servo.worldDirection(Quaternion.IDENTITY);
        var queued = servo.worldDirection(mount);
        assertEquals(0, initial.distance(a), 1e-6);
        assertEquals(0, queued.distance(MyQuaternion.rotate(mount, a, null)), 1e-6);
        assertEquals(0, queued.distance(servo.worldDirection(mount)), 1e-6);
        servo.update(b, 10, 100, .1f);
        assertEquals(0, servo.worldDirection(mount).distance(MyQuaternion.rotate(mount, b, null)), 1e-6);
        assertTrue(servo.worldDirection(mount).distance(queued) > .05f);
    }
}
