package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LauncherRecoilAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LauncherSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr.Aim;
import io.github.sweetzonzi.machine_max.util.geometry.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LogicalRecoilTest {
    private static final UUID PART = UUID.fromString("911fbf41-a2f7-47d3-9061-c01d6a678ba0");
    private static final Vec3 FRONT = new Vec3(0, 0, 100);
    private static final Aim AIM = new Aim(180, .015f, .12f, 2);

    /** 主线程据同一步的基础方向和后坐样本压枪，下一步回正不能修改已捕获的偏角。 */
    @Test
    void manualCorrectionPrecedesFrozenRecoil() {
        var station = new WeaponRecoil();
        station.queue(new Vec2(0, 180));
        station.finishStep();
        station.advance(AIM, .01);
        var sampled = station.offset();
        assertTrue(sampled.y() > 1 && sampled.y() < AIM.freeAimAngle());
        Vec3 base = FRONT.normalize();
        Vec3 straight = WeaponAim.project(Vec3.ZERO, FRONT, base, AIM.freeAimAngle());
        assertEquals(sampled.y(), pitch(station), 1e-9);
        assertEquals(station.apply(Vec3.ZERO, straight), WeaponRecoil.apply(Vec3.ZERO, straight, sampled));
        station.advance(AIM, .01);
        assertNotEquals(sampled, station.offset());
        for (double down : new double[]{0, .5, sampled.y(), 5}) {
            double angle = Math.toRadians(down);
            Vec3 target = new Vec3(0, -Math.sin(angle), Math.cos(angle)).scale(100);
            Vec3 followed = WeaponAim.project(Vec3.ZERO, target, base, AIM.freeAimAngle());
            Vec3 shot = WeaponRecoil.apply(Vec3.ZERO, followed, sampled);
            assertEquals(sampled.y() - Math.min(down, 2), Math.toDegrees(Math.atan2(shot.y, shot.z)), 1e-9);
            assertEquals(100, shot.length(), 1e-9);
        }
    }

    private static LauncherRecoil launcher(String fields) {
        var profile = LauncherRecoilAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(fields)).getOrThrow();
        return new LauncherRecoil(profile, PART, "mount", "gun");
    }

    @Test
    void contentShapeAndBounds() {
        var codec = LauncherSubsystemStaticAttr.CODEC.codec();
        var obj = JsonParser.parseString("""
                {"fire_direction":"logical","recoil":{"vertical":[60,85],"horizontal":15}}
                """).getAsJsonObject();
        var config = codec.parse(JsonOps.INSTANCE, obj).getOrThrow();
        var profile = config.getRecoil().orElseThrow();
        assertEquals(2, profile.meanShotsPerDirection());
        assertEquals(6, profile.shotsToFull());
        assertEquals(15, profile.horizontal().at(.9));
        assertEquals(72.5, profile.vertical().at(.5));
        assertEquals(new LauncherRecoilAttr.RandomAmount(1, .1f), profile.randomAmount());
        var encoded = LauncherRecoilAttr.CODEC.encodeStart(JsonOps.INSTANCE, profile).getOrThrow();
        assertEquals(profile, LauncherRecoilAttr.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow());
        assertEquals(AIM, Aim.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("{\"max_angular_velocity\":180}")).getOrThrow());
        obj.remove("fire_direction");
        assertTrue(codec.parse(JsonOps.INSTANCE, obj).isError());
        obj.addProperty("fire_direction", "logical");
        for (String bad : new String[]{"vertical:-1", "horizontal:[1,-2]", "horizontal:[1]", "vertical:[1,2,3]",
                "random_amount:[0]", "random_amount:[1,1.2]", "horizontal_bias:1.1", "horizontal_bias:-1.1",
                "shots_to_full:1", "mean_shots_per_direction:1", "mean_shots_per_direction:2.5", "shots_to_full:4294967299"}) {
            obj.add("recoil", JsonParser.parseString("{" + bad + "}"));
            assertTrue(codec.parse(JsonOps.INSTANCE, obj).isError(), bad);
        }
        for (float bad : new float[]{0, -1, Float.NaN, Float.POSITIVE_INFINITY}) {
            for (String field : new String[]{"recoil_kick_half_life", "recoil_recovery_half_life"}) {
                var aim = JsonParser.parseString("{max_angular_velocity:180}").getAsJsonObject();
                aim.addProperty(field, bad);
                assertTrue(Aim.CODEC.parse(JsonOps.INSTANCE, aim).isError(), field);
            }
            if (bad == 0) continue;
            obj.getAsJsonObject("recoil").remove("shots_to_full");
            obj.getAsJsonObject("recoil").addProperty("vertical", bad);
            assertTrue(codec.parse(JsonOps.INSTANCE, obj).isError());
        }
    }

    @Test
    void uniformAtEachPhaseAndMeanSameDirectionLength() {
        for (int mean : new int[]{2, 5, 6}) {
            String fields = "{horizontal:1,vertical:1,random_amount:[1,1],mean_shots_per_direction:" + mean;
            var gun = launcher(fields + "}");
            var biased = launcher(fields + ",horizontal_bias:0.16666667}");
            int samples = 80_000;
            int[] right = new int[mean];
            int[][] bins = new int[mean][10];
            double last = 0, xy = 0;
            int changes = 0;
            for (int n = 1; n <= samples * mean; n++) {
                var kick = gun.sample(n, 0);
                double x = kick.x();
                xy += x * (kick.y() - 1);
                if (x * last < 0) changes++;
                last = x;
                bins[n % mean][(int) ((x + 1) * 5)]++;
                if (biased.sample(n, 0).x() > 0) right[n % mean]++;
            }
            assertEquals(mean, (double) samples * mean / changes, .06);
            assertEquals(0, xy / (samples * mean), .004);
            for (int r = 0; r < mean; r++) {
                assertEquals(.60, right[r] / (double) samples, .008);
                for (int bin : bins[r]) assertEquals(.1, bin / (double) samples, .006);
            }
        }
    }

    @Test
    void confirmedBurstUsesExactAuthorityIncludingLateJoinAndLongSequenceNumbers() {
        String spec = "{horizontal:[1,2],vertical:[1,8],mean_shots_per_direction:6}";
        var client = launcher(spec);
        var server = launcher(spec);
        long start = (1L << 54) + 85;
        server.baseline(start);
        client.baseline(start);
        assertEquals(start, client.shotIndex());
        Vec2 last = Vec2.ZERO;
        for (int i = 0; i < 10; ++i) {
            var expected = server.commit(i);
            last = client.sample(start + i + 1, i);
            assertEquals(server.shotIndex(), client.shotIndex());
            assertEquals(expected, last);
        }
        assertNotEquals(last.x(), client.sample(server.shotIndex() + 1, 0).x());
    }

    @Test
    void strengthFollowsSuccessfulRoundsAtAllFireRates() {
        for (int rpm : new int[]{75, 550, 3600}) {
            long interval = FirePhase.intervalUFor(rpm);
            var gun = launcher("{vertical:[60,85],random_amount:[0,0]}");
            var phase = new FirePhase();
            for (int tick = 0; tick < 160 && gun.shotIndex() < 10; tick++) {
                phase.tick(interval, true, () -> {
                    var kick = gun.commit(phase.roundsInBurst());
                    assertEquals(60 + 5 * Math.min(5, gun.shotIndex() - 1), kick.y(), 1e-6);
                    return true;
                });
            }
            assertTrue(gun.shotIndex() >= 10);
            assertEquals(gun.shotIndex(), phase.roundsInBurst());
        }
    }

    @Test
    void oneTickReleaseRestartsStrengthButKeepsCooldownAndNoiseSequence() {
        var gun = launcher("{vertical:[60,85],horizontal:15,mean_shots_per_direction:5,random_amount:[1,0]}");
        var phase = new FirePhase();
        long interval = FirePhase.intervalUFor(400);
        for (int tick = 0; tick < 16; tick++) {
            phase.tick(interval, true, () -> {
                gun.commit(phase.roundsInBurst());
                return true;
            });
        }
        assertEquals(6, gun.shotIndex());
        phase.stop();
        assertEquals(0, phase.roundsInBurst());
        assertEquals(0, phase.tick(interval, true, () -> fail("冷却未满不得扣弹")));
        assertEquals(1, phase.tick(interval, true, () -> {
        gun.commit(phase.roundsInBurst());
        assertEquals(7, gun.shotIndex());
            return true;
        }));
    }

    @Test
    void heldTriggerKeepsStrengthAcrossFailedAttemptsWithoutCountingThem() {
        var gun = launcher("{horizontal:[10,30],vertical:[60,80],horizontal_bias:1,shots_to_full:3,random_amount:[0,0]}");
        var phase = new FirePhase();
        long interval = FirePhase.intervalUFor(3000);
        // 同一刻的第三次尝试失败。继续持有开火请求时只保留前两发的进度。
        assertEquals(2, phase.tick(interval, true, () -> {
            if (gun.shotIndex() == 2) return false;
            var kick = gun.commit(phase.roundsInBurst());
            assertEquals(10 * gun.shotIndex(), kick.x());
            assertEquals(50 + 10 * gun.shotIndex(), kick.y());
            return true;
        }));
        for (int tick = 0; tick < 30; tick++) assertEquals(0, phase.tick(interval, true, () -> false));
        assertTrue(phase.starved());
        assertTrue(phase.isBurstActive());
        assertEquals(2, phase.roundsInBurst());
        assertEquals(2, gun.shotIndex());
        assertEquals(3, phase.tick(interval, true, () -> {
            var kick = gun.commit(phase.roundsInBurst());
            assertEquals(30, kick.x());
            assertEquals(80, kick.y());
            return true;
        }));
        assertEquals(5, phase.roundsInBurst());
        assertEquals(5, gun.shotIndex());
    }

    private static double pitch(WeaponRecoil station) {
        return Math.toDegrees(Math.asin(station.apply(Vec3.ZERO, FRONT).y / FRONT.z));
    }

    /** 客户端收包时累计，快照处只消费一次，后续与服务端的同批出膛结果逐步一致。 */
    @Test
    void confirmedKicksMatchPhysicsQueueAcrossCaptures() {
        var client = new WeaponRecoil();
        var server = new WeaponRecoil();
        for (var kick : new Vec2[]{new Vec2(-12.0000001, 47.25), new Vec2(12, 15)}) {
            client.confirm(kick);
            server.queue(kick);
        }
        client.capture();
        assertEquals(Vec2.ZERO, client.offset());
        for (int i = 0; i < 10; ++i) {
            server.finishStep();
            client.finishStep();
            server.advance(AIM, .01);
            client.advance(AIM, .01);
            client.capture();
            assertTrue(server.offset().x() < 0);
            assertEquals(server.offset(), client.offset());
            assertEquals(server.offset(), client.interpolate(1));
        }
    }

    @Test
    void presentationFollowsSnapshotsAndCannotAdvanceRecovery() {
        var station = new WeaponRecoil();
        station.capture();
        station.queue(new Vec2(-30, 60));
        station.finishStep();
        station.advance(AIM, .05);
        assertEquals(0, station.interpolate(1).lengthSquared());
        station.capture();
        double peak = Math.toDegrees(Math.acos(station.apply(Vec3.ZERO, FRONT).normalize().z));
        var angle = station.interpolate(1);
        assertEquals(peak, angle.length(), 1e-5);
        assertEquals(-angle.y() / 2, angle.x(), 1e-6);
        assertTrue(angle.y() > 0);
        assertEquals(0, station.interpolate(0).lengthSquared());
        assertEquals(angle.y() / 2, station.interpolate(.5f).y(), 1e-6);
        station.advance(AIM, .15);
        assertEquals(angle.x(), station.interpolate(1).x());
        station.capture();
        assertEquals(angle.y(), station.interpolate(0).y());
        assertTrue(station.interpolate(1).y() < angle.y());
        assertEquals(0, new WeaponRecoil().interpolate(1).lengthSquared());
    }

    @Test
    void analyticResponseHasNoInstantJumpAndStableEqualRateLimit() {
        for (int hz : new int[]{60, 100}) {
            for (Aim aim : new Aim[]{AIM, new Aim(180, .12f, .12f, 2),
                    new Aim(180, .12f, Math.nextUp(.12f), 2)}) {
                var station = new WeaponRecoil();
                station.queue(new Vec2(0, 60));
                station.finishStep();
                assertSame(FRONT, station.apply(Vec3.ZERO, FRONT));
                for (int i = 1; i <= hz; i++) {
                    station.advance(aim, 1.0 / hz);
                    if (i == hz / 20 && aim == AIM) assertEquals(.965, pitch(station), .001);
                    if (i == hz / 10) {
                        assertEquals(aim == AIM ? .818 : 6 * Math.pow(.5, .1 / .12), pitch(station), .001);
                        station.queue(new Vec2(0, 60));
                        double before = pitch(station);
                        station.finishStep();
                        assertEquals(before, pitch(station));
                    }
                }
                assertTrue(pitch(station) < .6);
            }
        }
    }

    @Test
    void salvoOrderDoesNotChangeStepOrFeedBackIntoTracking() {
        for (int hz : new int[]{60, 100}) {
            var a = new WeaponRecoil();
            var b = new WeaponRecoil();
            a.queue(new Vec2(-40, 30));
            a.advance(AIM, 1.0 / hz);
            a.queue(new Vec2(80, 40));
            b.queue(new Vec2(80, 40));
            b.queue(new Vec2(-40, 30));
            b.advance(AIM, 1.0 / hz);
            assertSame(FRONT, a.apply(Vec3.ZERO, FRONT));
            assertSame(FRONT, b.apply(Vec3.ZERO, FRONT));
            a.finishStep();
            b.finishStep();
            var tracker = new WeaponAim.Tracker();
            tracker.step(Vec3.ZERO, FRONT, AIM, 1.0 / hz);
            Vec3 target = new Vec3(100, 0, 100);
            for (int step = 1; step <= hz / 4; step++) {
                a.advance(AIM, 1.0 / hz);
                b.advance(AIM, 1.0 / hz);
                var followed = tracker.step(Vec3.ZERO, target, AIM, 1.0 / hz);
                var base = tracker.direction();
                assertEquals(180.0 * step / hz, Math.toDegrees(Math.atan2(base.x, base.z)), 1e-9);
                assertEquals(Math.min(45, 180.0 * step / hz + AIM.freeAimAngle()),
                        Math.toDegrees(Math.atan2(followed.x, followed.z)), 1e-9);
                if (step == hz / 4) assertTrue(followed.distanceTo(target) < 1e-9);
                Vec3 q = a.apply(Vec3.ZERO, followed);
                assertEquals(q, b.apply(Vec3.ZERO, followed));
                assertEquals(target.length(), q.length(), 1e-9);
                assertTrue(q.y > 0 && q.x < followed.x);
                assertEquals(100, a.apply(Vec3.ZERO, new Vec3(0, 100, 0)).length(), 1e-9);
            }
        }
    }
}
