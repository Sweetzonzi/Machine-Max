package io.github.sweetzonzi.machine_max.client.input;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Quaternion;
import io.github.sweetzonzi.machine_max.common.control.aim.AimAxisLimit;
import io.github.sweetzonzi.machine_max.common.control.view.ViewMath;
import io.github.sweetzonzi.machine_max.util.RotationDamper;
import io.github.sweetzonzi.machine_max.util.ScreenProjectionUtil;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 回归覆盖座椅显示限位、轨道连续性和 NeoForge 相机事件的角度往返。 */
class SeatCameraMathTest {
    @Test
    void recoilFollowsCameraAxesIndependentlyWithoutChangingInput() {
        var camera = new TestCamera();
        var kick = new Vec2(-8, 6);
        for (float pitch : new float[]{0, -89.5f, 80}) {
            var base = camera.apply(new SeatCameraMath.Angles(71, pitch, 14));
            var original = new Quaternionf(base);
            for (float[] weights : new float[][]{{0, 0}, {0, 1}, {1, 0}, {1, 1}, {.25f, .5f}}) {
                var rotation = SeatCameraMath.withRecoil(base, kick, weights[0], weights[1]);
                var displayed = camera.apply(SeatCameraMath.eventAngles(rotation));
                var ray = original.transformInverse(displayed.transform(new Vector3f(0, 0, -1)));
                double right = Math.toRadians(kick.x * weights[0]);
                double up = Math.toRadians(kick.y * weights[1]);
                double angle = Math.hypot(right, up);
                double factor = angle == 0 ? 1 : Math.sin(angle) / angle;
                assertEquals(right * factor, ray.x, 5e-4);
                assertEquals(up * factor, ray.y, 5e-4);
                assertEquals(-Math.cos(angle), ray.z, 5e-4);
                assertRotation(original, base);
            }
        }
    }

    @Test
    void observationZoomDoublesTheScreenOffsetOfTheSameWorldPoint() {
        var camera = new TestCamera();
        camera.apply(new SeatCameraMath.Angles(0, 0, 0));
        Vec3 point = new Vec3(5, 3, 100);
        for (float baseFov : new float[]{30, 70, 110}) {
            assertEquals(baseFov, SeatCameraMath.observationFov(baseFov, 1), 0);
            float zoomedFov = (float) SeatCameraMath.observationFov(baseFov, 2);
            float[] ordinary = ScreenProjectionUtil.worldToScreenOffset(point, camera, baseFov, 1920, 1080);
            float[] enlarged = ScreenProjectionUtil.worldToScreenOffset(point, camera, zoomedFov, 1920, 1080);
            assertEquals(2 * ordinary[0], enlarged[0], 1e-4);
            assertEquals(2 * ordinary[1], enlarged[1], 1e-4);
        }
    }

    /** 逻辑俯仰仍能到达 -105°，但相机和轨道都不会翻到另一侧。 */
    @Test
    void biasedSeatDoesNotFlipTheDisplayOrOrbitBeyondVertical() {
        var view = new ThirdPersonViewpoint();
        var reference = Quaternion.IDENTITY;
        var anchor = new Vec3(10, 5, 20);
        var pivot = anchor.add(1, 1, -.75);
        var pitchLimit = new AimAxisLimit(false, radians(-90), radians(90));
        view.enter(true, reference, anchor, null, radians(15));
        view.update(reference, anchor, new Vec2(radians(-89.9), radians(32)), AimAxisLimit.CONTINUOUS, pitchLimit);
        // 第一人称没有轨道锚点偏移，第三人称有偏移；两者都使用同一份限位后的相对角。
        var fromAnchor = view.displayRotation(reference, anchor, anchor);
        var fromPivot = view.displayRotation(reference, anchor, pivot);
        var damper = new RotationDamper(.05);
        damper.reset(fromPivot, 1_000_000_000L);

        var logical = view.update(reference, anchor, new Vec2(radians(-30), 0), AimAxisLimit.CONTINUOUS, pitchLimit);
        assertEquals(radians(-105), view.relativeLook().x, 1e-6);
        assertTrue(forward(fromAnchor).dot(logical.pose().forward()) < .97);
        assertRotation(fromAnchor, view.displayRotation(reference, anchor, anchor));
        var safeTarget = view.displayRotation(reference, anchor, pivot);
        assertRotation(fromPivot, safeTarget);
        damper.advance(safeTarget, 1_050_000_000L);
        for (float partial : new float[]{0, .5f, 1}) {
            var distance = ViewMath.orbitPosition(pivot, forward(damper.sample(partial)), 6)
                    .distanceTo(ViewMath.orbitPosition(pivot, forward(fromPivot), 6));
            assertEquals(0, distance, 5e-6);
        }
        assertEquals(logical.focusPoint(), view.focusPoint());
        assertEquals(logical.focusPoint(), view.sample(reference, anchor).focusPoint());
    }

    /** 非极点视角保留座椅滚转，偏移轨道锚点后仍看向同一显示焦点。 */
    @Test
    void ordinaryFollowingRetainsSeatBankAndOffsetPivotParallax() {
        var reference = new Quaternionf().rotationYXZ(.2f, -.1f, .3f);
        var look = new Vec2(.4f, -.3f);
        var anchor = new Vec3(4, 20, -10);
        var pivot = anchor.add(3, -1, 2);
        var expected = ViewMath.follow(SparkMathKt.toBQuaternion(reference), look, anchor, 50);
        var fromAnchor = SeatCameraMath.following(reference, look, anchor, anchor, 50);
        assertRotation(SparkMathKt.toQuaternionf(expected.pose().rotation()), fromAnchor);
        var fromPivot = SeatCameraMath.following(reference, look, anchor, pivot, 50);
        assertEquals(0, expected.focusPoint().subtract(pivot).normalize().distanceTo(forward(fromPivot)), 2e-6);
    }

    /** 车体倾过上下两侧的光轴时，自由视角不翻转，保存的世界焦点也不移动。 */
    @Test
    void freeLookKeepsWorldFocusAndBankDoesNotFlipAsSeatTipsThroughTheSightLine() {
        for (int sign : new int[]{-1, 1}) {
            var anchor = new Vec3(7, 18, 20);
            var target = anchor.add(0, 100 * sign, -.01);
            var view = new ThirdPersonViewpoint();
            view.enter(false, Quaternion.IDENTITY, anchor, target, 0);
            var rotation = view.displayRotation(Quaternion.IDENTITY, anchor, anchor);
            var expected = new Quaternionf().rotationX(radians(sign * 89.5));
            assertRotation(expected, rotation);
            var left = new Quaternionf().rotationX(radians(-.1 * sign));
            var right = new Quaternionf().rotationX(radians(.1 * sign));
            assertRotation(rotation, view.displayRotation(SparkMathKt.toBQuaternion(left), anchor, anchor));
            assertRotation(rotation, view.displayRotation(SparkMathKt.toBQuaternion(right), anchor, anchor));
            var banked = view.displayRotation(SparkMathKt.toBQuaternion(new Quaternionf().rotationZ(.3f)), anchor, anchor);
            assertRotation(new Quaternionf(expected).rotateZ(.3f), banked);
            assertEquals(target, view.focusPoint());
        }
    }

    /** 轨道原点或瞄准锚点跨过焦点的正上方／正下方时，非跟随相机不能换向。 */
    @Test
    void freeHeadingSurvivesPivotAndAnchorCrossingThePole() {
        var camera = new TestCamera();
        var reference = Quaternion.IDENTITY;
        var anchor = new Vec3(12, 40, -20);
        for (int sign : new int[]{-1, 1}) {
            var focus = anchor.add(0, sign * 100, -.1);
            var view = new ThirdPersonViewpoint();
            view.enter(false, reference, anchor, focus, 0);
            var before = view.displayRotation(reference, anchor, anchor);
            var eventBefore = SeatCameraMath.eventAngles(before);
            // 轨道偏移可由车身倾斜产生，逻辑锚点本身不动。
            var pivot = anchor.add(0, 2, -.2);
            assertRotation(before, view.displayRotation(reference, anchor, pivot));

            var crossed = anchor.add(0, 0, -.2);
            var logical = view.update(reference, crossed, Vec2.ZERO, AimAxisLimit.CONTINUOUS, AimAxisLimit.CONTINUOUS);
            var after = view.displayRotation(reference, crossed, crossed);
            var eventAfter = SeatCameraMath.eventAngles(after);
            assertEquals(eventBefore.yaw(), eventAfter.yaw(), .001);
            assertCameraRoundTrip(before, camera.apply(eventAfter));
            assertEquals(focus, logical.focusPoint());
            assertEquals(focus, view.focusPoint());

            // 穿过极点后，横转仍按保存的偏航累计；抬头时不跳到焦点背面。
            view.update(reference, crossed, new Vec2(0, radians(35)), AimAxisLimit.CONTINUOUS, AimAxisLimit.CONTINUOUS);
            var turned = view.displayRotation(reference, crossed, crossed);
            assertRotation(new Quaternionf().rotationYXZ(radians(-35), radians(sign * 89.5), 0), turned);
            var lifted = view.update(reference, crossed, new Vec2(radians(-sign * 20), 0),
                    AimAxisLimit.CONTINUOUS, AimAxisLimit.CONTINUOUS);
            assertEquals(radians(35), ViewMath.directionAngles(lifted.pose().forward()).y, 1e-5);
        }
    }

    /** 从两个方向穿过世界竖直时，验证原版重组的未抖动及已抖动姿态都正确。 */
    @Test
    void neoForgeRoundTripAndShakeRemainContinuousThroughEitherWorldPole() {
        var camera = new TestCamera();
        var shake = new Vec3(3, -2, 1);
        for (int sign : new int[]{-1, 1}) {
            Quaternionf last = null;
            for (double pitch : new double[]{89.9, 89.99, 89.9999, 90, 90.0001, 90.01, 90.1}) {
                // 相对俯仰固定在限位内，由车体俯仰让合成后的世界朝向越过竖直。
                var seat = new Quaternionf().rotationYXZ(.4f, radians(sign * (pitch - 80)), 0);
                var rotation = SeatCameraMath.following(seat, new Vec2(radians(sign * 80), 0), Vec3.ZERO, Vec3.ZERO, 100)
                        .rotateZ(-.6f);
                assertCameraRoundTrip(rotation, camera.apply(SeatCameraMath.eventAngles(rotation)));
                var shaken = SeatCameraMath.withShake(rotation, shake);
                var displayed = camera.apply(SeatCameraMath.eventAngles(shaken));
                assertCameraRoundTrip(shaken, displayed);
                if (last != null) {
                    assertTrue(Math.abs(last.dot(displayed)) > .99999f);
                }
                last = displayed;
            }
        }
        // 用恰好竖直的四元数覆盖偏航和滚转合并分支，不依赖浮点 90° 构造出的近似姿态。
        for (int sign : new int[]{-1, 1}) {
            var exact = new Quaternionf(sign * .6f, .4f, -sign * .4f, .6f).normalize();
            assertCameraRoundTrip(exact, camera.apply(SeatCameraMath.eventAngles(exact)));
        }
    }

    private static final class TestCamera extends Camera {
        Quaternionf apply(SeatCameraMath.Angles angles) {
            setRotation(angles.yaw(), angles.pitch(), angles.roll());
            return new Quaternionf(rotation());
        }
    }

    private static void assertCameraRoundTrip(Quaternionf expected, Quaternionf actual) {
        // 原版以单精度从正弦反求余弦，半角接近正负 90° 时会损失精度。
        assertRotation(expected, actual, 5e-4);
    }

    private static Vec3 forward(Quaternionf rotation) {
        var v = rotation.transform(new Vector3f(0, 0, -1));
        return new Vec3(v.x, v.y, v.z).normalize();
    }

    private static float radians(double degrees) {
        return (float) Math.toRadians(degrees);
    }

    private static void assertRotation(Quaternionf expected, Quaternionf actual) {
        assertRotation(expected, actual, 2e-6);
    }

    private static void assertRotation(Quaternionf expected, Quaternionf actual, double tolerance) {
        for (Vector3f axis : new Vector3f[]{new Vector3f(1, 0, 0), new Vector3f(0, 1, 0), new Vector3f(0, 0, 1)}) {
            assertEquals(0, expected.transform(new Vector3f(axis)).distance(actual.transform(new Vector3f(axis))), tolerance);
        }
    }
}
