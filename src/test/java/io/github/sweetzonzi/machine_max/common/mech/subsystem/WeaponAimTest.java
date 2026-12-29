package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.google.gson.JsonParser;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.control.view.ViewMath;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LauncherSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr.Aim;
import jme3utilities.math.MyQuaternion;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 只用世界坐标和瞄准输入验证物理线程的执行指向与主线程的测距边界。 */
class WeaponAimTest {
    private static final Aim LIMITED = new Aim(180, .015f, .12f, 0);

    /** 关闭自由瞄准时，主线程只重建世界点。一次游戏刻内反复判定不会消耗转向预算。 */
    @Test
    void projectUsesNewRangeAndSampledWorldDirectionWithoutStepping() {
        var tracker = new WeaponAim.Tracker();
        Vec3 eye = new Vec3(5, 2, 3);
        Vec3 target = eye.add(30, 0, 0);
        assertEquals(target, WeaponAim.project(eye, target, tracker.direction(), 0));
        tracker.step(Vec3.ZERO, new Vec3(0, 0, 1), LIMITED, .01);
        for (int i = 0; i < 100; i++) {
            assertEquals(eye.add(0, 0, 30), WeaponAim.project(eye, target, tracker.direction(), 0));
        }
        assertEquals(eye.add(0, 0, 5), WeaponAim.project(eye, eye.add(3, 4, 0), tracker.direction(), 0));
        assertNull(WeaponAim.project(eye, eye, tracker.direction(), 0));
        assertNull(WeaponAim.project(null, target, tracker.direction(), 0));
    }

    /** 主线程与本次扳机一起收到的新目标可以用完整半角，斜向偏差也只有一个角度预算。 */
    @Test
    void freeAimUsesCurrentTargetWithinOneCone() {
        var eye = new Vec3(5, 8, -7);
        var front = new Vec3(0, 0, 1);
        for (double degrees : new double[]{0, .5, 1, 1.999, 2, 2.001, 10, 90}) {
            double angle = Math.toRadians(degrees);
            double xy = 60 * Math.sin(angle) / Math.sqrt(2);
            Vec3 target = eye.add(xy, xy, 60 * Math.cos(angle));
            Vec3 point = WeaponAim.project(eye, target, front, 2);
            Vec3 delta = point.subtract(eye);
            assertEquals(60, delta.length(), 1e-9);
            assertEquals(delta.x, delta.y, 1e-9);
            double actual = Math.toDegrees(Math.atan2(Math.hypot(delta.x, delta.y), delta.z));
            assertEquals(Math.min(2, degrees), actual, 1e-9);
            if (degrees < 2) assertSame(target, point);
        }
        Vec3 back = eye.add(0, 0, -24);
        assertSame(back, WeaponAim.project(eye, back, front, 180));
        Vec3 edge = WeaponAim.project(eye, back, front, 2).subtract(eye);
        assertEquals(2, Math.toDegrees(Math.acos(edge.normalize().z)), 1e-9);
        assertEquals(24, edge.length(), 1e-9);
    }

    /** 两种物理频率下连续转向，反复重算执行点不能把自由偏角累加进基础方向。 */
    @Test
    void movingAimCannotAccumulateFreeAngle() {
        var aim = new Aim(180, .015f, .12f, 2);
        for (int hz : new int[]{60, 100}) {
            var tracker = new WeaponAim.Tracker();
            tracker.step(Vec3.ZERO, new Vec3(0, 0, 50), aim, 1.0 / hz);
            for (int i = 1; i <= 20; i++) {
                double angle = Math.toRadians(6 * i);
                Vec3 target = new Vec3(Math.sin(angle), 0, Math.cos(angle)).scale(50);
                Vec3 point = tracker.step(Vec3.ZERO, target, aim, 1.0 / hz);
                Vec3 base = tracker.direction();
                double limit = 180.0 * i / hz;
                assertEquals(limit, Math.toDegrees(Math.atan2(base.x, base.z)), 1e-9);
                assertEquals(limit + 2, Math.toDegrees(Math.atan2(point.x, point.z)), 1e-9);
                for (int n = 0; n < 3; n++) {
                    assertEquals(point, WeaponAim.project(Vec3.ZERO, target, base, 2));
                }
            }
        }
    }

    /** 内容包加载时缺省半角为 2 度，端点可用，拒绝越界和非有限角度。 */
    @Test
    void freeAimAngleDefaultsAndBounds() {
        var codec = Aim.CODEC;
        var json = JsonParser.parseString("{\"max_angular_velocity\":180}").getAsJsonObject();
        assertEquals(2f, codec.parse(JsonOps.INSTANCE, json).getOrThrow().freeAimAngle());
        json.addProperty("recoil_kick_half_life", .03f);
        json.addProperty("recoil_recovery_half_life", .1f);
        assertEquals(new Aim(180, .03f, .1f, 2), codec.parse(JsonOps.INSTANCE, json).getOrThrow());
        for (float angle : new float[]{0, .25f, 2, 180}) {
            json.addProperty("free_aim_angle", angle);
            var aim = codec.parse(JsonOps.INSTANCE, json).getOrThrow();
            assertEquals(angle, aim.freeAimAngle());
            assertEquals(aim, codec.parse(JsonOps.INSTANCE, codec.encodeStart(JsonOps.INSTANCE, aim).getOrThrow()).getOrThrow());
        }
        for (float bad : new float[]{-.01f, 180.01f, Float.NaN, Float.POSITIVE_INFINITY}) {
            json.addProperty("free_aim_angle", bad);
            assertTrue(codec.parse(JsonOps.INSTANCE, json).isError());
        }
    }

    /** 型号缺省必须保持刚性炮管和无站级限速的组合，逻辑管独立支持反解。 */
    @Test
    void codecsDistinguishRigidServoAndLogicalAuthority() {
        var launcher = LauncherSubsystemStaticAttr.CODEC.codec();
        var rigid = launcher.parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).getOrThrow();
        assertEquals(LauncherSubsystemStaticAttr.FireDirection.LOCAL, rigid.getFireDirection());
        assertEquals(0, rigid.getFireCorrectionMaxAngle());
        assertEquals(30, rigid.getFireCorrectionMaxAngularVelocity());
        assertFalse(rigid.canSteer());
        var legacy = JsonParser.parseString("{\"fire_correction_max_angle\":1}").getAsJsonObject();
        assertTrue(launcher.parse(JsonOps.INSTANCE, legacy).getOrThrow().canSteer());
        legacy.addProperty("fire_correction_max_angular_velocity", 0);
        assertFalse(launcher.parse(JsonOps.INSTANCE, legacy).getOrThrow().canSteer());
        legacy.addProperty("fire_direction", "logical");
        var logical = launcher.parse(JsonOps.INSTANCE, legacy).getOrThrow();
        assertTrue(logical.canSteer());
        assertFalse(logical.canSteer(false));
        var mode = JsonParser.parseString("{\"fire_direction\":\"logical\"}").getAsJsonObject();
        assertTrue(launcher.parse(JsonOps.INSTANCE, mode).getOrThrow().canSteer());
        mode.addProperty("fire_direction", "bore");
        assertTrue(launcher.parse(JsonOps.INSTANCE, mode).isError());

        var controller = WeaponControllerSubsystemStaticAttr.CODEC.codec();
        var direct = controller.parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).getOrThrow();
        assertTrue(direct.getAim().isEmpty());
        assertFalse(controller.encodeStart(JsonOps.INSTANCE, direct).getOrThrow().getAsJsonObject().has("aim"));
        var spec = JsonParser.parseString("{\"aim\":{\"max_angular_velocity\":180}}").getAsJsonObject();
        var limited = controller.parse(JsonOps.INSTANCE, spec).getOrThrow();
        assertEquals(new Aim(180, .015f, .12f, 2), limited.getAim().orElseThrow());
        var encoded = controller.encodeStart(JsonOps.INSTANCE, limited).getOrThrow().getAsJsonObject();
        assertEquals(spec.get("aim"), encoded.get("aim"));
        for (float bad : new float[]{0, -1, Float.NaN, Float.POSITIVE_INFINITY}) {
            spec.getAsJsonObject("aim").addProperty("max_angular_velocity", bad);
            assertTrue(controller.parse(JsonOps.INSTANCE, spec).isError());
        }
    }

    @Test
    void stationRatesAreOptionalOrderedAndRepresentable() {
        var codec = WeaponControllerSubsystemStaticAttr.CODEC.codec();
        for (String input : new String[]{"{}", "{\"fire_rates\":[350]}", "{\"fire_rates\":[725.5,300,400]}"}) {
            var json = JsonParser.parseString(input).getAsJsonObject();
            var station = codec.parse(JsonOps.INSTANCE, json).getOrThrow();
            var encoded = codec.encodeStart(JsonOps.INSTANCE, station).getOrThrow().getAsJsonObject();
            assertEquals(json.get("fire_rates"), encoded.get("fire_rates"));
            assertEquals(station.getFireRates(), codec.parse(JsonOps.INSTANCE, encoded).getOrThrow().getFireRates());
        }
        for (String invalid : new String[]{"[]", "[100,100.0]", "[0]", "[-1]", "[1e-17]", "[1e30]", "[1e60]", "10"}) {
            var json = JsonParser.parseString("{\"fire_rates\":" + invalid + "}");
            assertTrue(codec.parse(JsonOps.INSTANCE, json).isError(), invalid);
        }
    }

    @Test
    void logicalLauncherPreservesLocalCorrectionForModeSwitches() {
        var codec = LauncherSubsystemStaticAttr.CODEC.codec();
        var config = JsonParser.parseString("""
                {"fire_direction":"logical","fire_correction_max_angle":5,"fire_correction_max_angular_velocity":60}
                """).getAsJsonObject();
        var logical = codec.parse(JsonOps.INSTANCE, config).getOrThrow();
        assertEquals(LauncherSubsystemStaticAttr.FireDirection.LOGICAL, logical.getFireDirection());
        assertTrue(logical.canSteer(false));
        var encoded = codec.encodeStart(JsonOps.INSTANCE, logical).getOrThrow().getAsJsonObject();
        encoded.addProperty("fire_direction", "local");
        var local = codec.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        assertEquals(5, local.getFireCorrectionMaxAngle());
        assertEquals(60, local.getFireCorrectionMaxAngularVelocity());
        assertTrue(local.canSteer());

        config.addProperty("fire_correction_max_angle", 181);
        assertTrue(codec.parse(JsonOps.INSTANCE, config).isError());
        config.addProperty("fire_correction_max_angle", 5);
        config.addProperty("fire_correction_max_angular_velocity", -1);
        assertTrue(codec.parse(JsonOps.INSTANCE, config).isError());
    }

    @Test
    void directAndSuppressionPoliciesRoundTripIndependently() {
        var codec = BasicAiSubsystemStaticAttr.DecideAttr.CODEC.codec();
        var json = JsonParser.parseString("{\"aim_tolerance_deg\":1,\"suppression_tolerance_deg\":6}").getAsJsonObject();
        var policy = codec.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(1f, policy.aimToleranceDeg().orElseThrow());
        assertEquals(6f, policy.suppressionToleranceDeg().orElseThrow());
        assertEquals(json, codec.encodeStart(JsonOps.INSTANCE, policy).getOrThrow());
        json.addProperty("suppression_tolerance_deg", 181);
        assertTrue(codec.parse(JsonOps.INSTANCE, json).isError());
    }

    /** 先静止再转向，按 60/100 Hz 预算，扳机和起点平移均不影响角速度。 */
    @Test
    void stationTurnsInWorldSpaceAndOnlyConsumesOneBudgetPerStep() {
        for (int hz : new int[]{60, 100}) {
            var tracker = new WeaponAim.Tracker();
            var start = new Vec3(0, 0, 64);
            assertNull(tracker.step(null, start, LIMITED, 1.0 / hz));
            assertNull(tracker.step(start, start, LIMITED, 1.0 / hz));
            assertSame(start, tracker.step(Vec3.ZERO, start, LIMITED, 1.0 / hz));
            for (int i = 1; i <= hz / 4; i++) {
                var eye = new Vec3(.01 * i, 5, .1);
                var point = eye.add(48, 0, 48);
                var q = tracker.step(eye, point, LIMITED, 1.0 / hz);
                Vec3 line = q.subtract(eye);
                assertEquals(180.0 * i / hz, Math.toDegrees(Math.atan2(line.x, line.z)), 1e-8);
                assertEquals(eye.distanceTo(point), line.length(), 1e-8);
                if (i == hz / 4) assertTrue(point.distanceTo(q) < 1e-9);
            }
        }
    }

    @Test
    void missingInputPausesAndTeleportResetsEvenAnAntipodalTurn() {
        var tracker = new WeaponAim.Tracker();
        Vec3 front = new Vec3(0, 0, 30);
        Vec3 back = front.scale(-1);
        tracker.step(Vec3.ZERO, front, LIMITED, .01);
        assertNull(tracker.step(Vec3.ZERO, new Vec3(Double.NaN, 0, 0), LIMITED, .01));
        Vec3 mid = tracker.step(Vec3.ZERO, back, LIMITED, .5);
        assertEquals(0, mid.z, 1e-8);
        assertEquals(30, mid.length(), 1e-8);
        tracker.reset();
        assertSame(back, tracker.step(Vec3.ZERO, back, LIMITED, .01));
    }

    @Test
    void twoMovingMuzzlesConvergeAndPoliciesCompareAgainstDesiredPoint() {
        Vec3 q = new Vec3(0, 0, 64);
        for (Vec3 m : new Vec3[]{new Vec3(2, 0, 1), new Vec3(-1, 3, 0)}) {
            Vec3 f = LauncherAimCorrection.toward(m, q);
            assertTrue(m.add(f.scale(m.distanceTo(q))).distanceTo(q) < 1e-9);
            assertTrue(LauncherAimCorrection.within(f, f, 0));
        }
        Vec3 f = LauncherAimCorrection.toward(Vec3.ZERO, q);
        Vec3 desired = new Vec3(Math.sin(Math.toRadians(4)), 0, Math.cos(Math.toRadians(4)));
        assertTrue(LauncherAimCorrection.within(f, desired, 180));
        assertFalse(LauncherAimCorrection.within(f, desired, 1));
        assertTrue(LauncherAimCorrection.within(f, desired, 6));
        assertFalse(LauncherAimCorrection.within(f, LauncherAimCorrection.toward(q, q), 180));
    }

    @Test
    void priorityAndTriggerCopiesPreserveIntentAndViewOnlyDropsPermission() {
        var source = new AimInputSignal.Origin(3, null, null, true, false);
        var point = new Vec3(10, 0, 1);
        var input = new AimInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD, false, 0, null,
                source, Vec3.ZERO, 180f);
        var pressed = input.withPriority(4).withFiring(true);
        assertTrue(input.sameIntent(pressed));
        assertEquals(180f, pressed.aimToleranceDeg);
        assertFalse(pressed.viewOnly().firing);
        assertNull(pressed.viewOnly().aimToleranceDeg);
        assertFalse(pressed.viewOnly().withPriority(6).withFiring(true).firing);
        assertSame(Vec3.ZERO, pressed.viewOnly().aimOrigin);
        assertFalse(pressed.sameIntent(pressed.viewOnly()));
        assertFalse(input.sameIntent(new AimInputSignal(point.scale(-1), Vec2.ZERO, AimTargetState.Mode.WORLD,
                true, 0, null, source, Vec3.ZERO, 1f)));
        for (float bad : new float[]{-1, 181, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> new AimInputSignal(point, Vec2.ZERO,
                    AimTargetState.Mode.WORLD, true, 0, null, source, Vec3.ZERO, bad));
        }
    }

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
