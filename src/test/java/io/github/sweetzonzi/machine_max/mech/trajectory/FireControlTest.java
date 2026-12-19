package io.github.sweetzonzi.machine_max.mech.trajectory;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.ballistics_framework.api.trajectory.BallisticConfig;
import io.github.sweetzonzi.ballistics_framework.api.trajectory.ThrustProfile;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetTypes.EntityIdentity;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControl;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControlConfig;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.TargetMotionTracker;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class FireControlTest {
    private static final Vec3 ORIGIN = new Vec3(0, 62, 0);
    private static final Vec3 FORWARD = new Vec3(1, 0, 0);
    private static final FireControlConfig PREDICT = new FireControlConfig(true, true, false, false, false, 500);

    private static FireControl.Shot shot(float gravity, Vec3 platform, float lifetime) {
        return new FireControl.Shot(ORIGIN, FORWARD, 100, platform,
                new BallisticConfig(0, 1, .001f, gravity, .05f, 100), ThrustProfile.NONE, lifetime);
    }

    private static FireControlConfig decode(String json) {
        return FireControlConfig.FIELD.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
    }

    @Test
    void optionalControlRoundTripsAndRangeAloneDoesNotEnableIt() {
        assertEquals(FireControlConfig.DISABLED, decode("{}"));
        assertEquals(FireControlConfig.DISABLED, decode("{\"fire_control\":{}}"));
        assertFalse(decode("{\"fire_control\":{\"max_range\":46.5}}").enabled());
        var config = decode("""
                {"fire_control": {
                    "predict_impact":true, "predict_lead":true,
                    "compensate_drop":true, "compensate_target_motion":true, "compensate_platform_motion":true
                }}
                """);
        assertEquals(new FireControlConfig(true, true, true, true, true, 1000), config);
        var encoded = FireControlConfig.FIELD.codec().encodeStart(JsonOps.INSTANCE, config).getOrThrow();
        assertEquals(config, decode(encoded.toString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "false", "[]", "{\"predict_impact\":1}", "{\"predict_lead\":null}",
            "{\"compensate_drop\":\"false\"}", "{\"max_range\":0}", "{\"max_range\":-1}",
            "{\"max_range\":1e999}", "{\"max_range\":\"25\"}", "{\"unknown\":true}"})
    void invalidControlIsReportedWithFieldPath(String value) {
        var result = FireControlConfig.FIELD.codec().parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"fire_control\":" + value + "}"));
        assertTrue(result.error().orElseThrow().message().contains("fire_control"));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void eachCompensationOnlyContributesItsOwnVelocity(int mask) {
        boolean drop = (mask & 1) != 0, target = (mask & 2) != 0, platform = (mask & 4) != 0;
        var control = new FireControlConfig(false, false, drop, target, platform, 500);
        var shot = shot(10, new Vec3(0, 0, -3), 5);
        var solution = FireControl.solve(control, shot, ORIGIN.add(100, 0, 0), new Vec3(0, 0, 5));
        assertEquals(10, shot.config().gravity());
        if (mask == 0) {
            assertNull(solution);
            return;
        }
        assertNotNull(solution);
        assertEquals(drop, solution.direction().y > 0);
        assertEquals((target ? 5 : 0) + (platform ? 3 : 0), solution.direction().z * shot.speed(), .02);
        assertEquals(100, solution.direction().x * shot.speed() * solution.flightTime(), .02);
    }

    @Test
    void missingVelocitySkipsOnlyThatCompensationAndInvalidSolutionsAreRejected() {
        var motion = new FireControlConfig(false, false, false, true, false, 100);
        var all = new FireControlConfig(false, false, true, true, true, 100);
        var target = ORIGIN.add(80, 0, 0);
        var shot = shot(10, null, 3);
        assertNull(FireControl.solve(motion, shot, target, null));
        var drop = FireControl.solve(all, shot, target, null);
        assertNotNull(drop);
        assertTrue(drop.direction().y > 0);
        var rising = FireControl.solve(motion, shot, target, new Vec3(0, 2, 0));
        assertNotNull(rising);
        assertEquals(2, rising.direction().y * shot.speed(), .02);
        assertNull(FireControl.solve(all, shot, ORIGIN.add(101, 0, 0), null));
        assertNull(FireControl.solve(all, shot, target, new Vec3(35, 0, 0)));
        assertNull(FireControl.solve(all, shot(10, Vec3.ZERO, .5f), target, Vec3.ZERO));
    }

    @Test
    void sameTraceProvidesFirstContactAndLeadAtMatchingDepth() {
        var ends = new ArrayList<Vec3>();
        var result = FireControl.predict(PREDICT, shot(0, new Vec3(0, 0, 4), 5),
                ORIGIN.add(2.5, 0, 0), new Vec3(0, 0, 3), (from, to) -> {
                    ends.add(to);
                    return from.x < 2 ? null : new FireControl.Hit(.75, .25);
                });
        assertEquals(3, ends.size());
        assertEquals(2.25, result.impact().x, 1e-6);
        assertEquals(.0225, result.impactTime(), 1e-6);
        assertEquals(.025, result.leadTime(), 1e-6);
        assertEquals(2.5, result.projectile().x, 1e-6);
        assertEquals(.1, result.projectile().z, 1e-6);
        assertEquals(.075, result.futureTarget().z, 1e-6);
    }

    @Test
    void wallBeforeTargetDepthHidesLeadEvenInsideSameStep() {
        var result = FireControl.predict(PREDICT, shot(0, Vec3.ZERO, 5),
                ORIGIN.add(.5, 0, 0), Vec3.ZERO, (from, to) -> new FireControl.Hit(.3, .4));
        assertEquals(.3, result.impact().x, 1e-6);
        assertNull(result.projectile());
        assertNull(result.futureTarget());
        assertEquals(-1, result.leadTime());
    }

    @Test
    void forwardPredictionAlwaysIncludesGravityAndRelativeClosingSpeed() {
        var lead = new FireControlConfig(false, true, false, false, false, 100);
        var shot = shot(10, new Vec3(0, 0, 4), 5);
        var target = ORIGIN.add(40, 0, 0);
        var result = FireControl.predict(lead, shot, target, new Vec3(20, 0, 4), (from, to) -> null);
        assertEquals(.5, result.leadTime(), 1e-6);
        assertEquals(50, result.futureTarget().x, 1e-6);
        assertEquals(result.futureTarget().z, result.projectile().z, 1e-5);
        assertTrue(result.projectile().y < result.futureTarget().y);
        assertEquals(FireControl.Prediction.EMPTY, FireControl.predict(lead, shot, target, null,
                (from, to) -> fail("没有目标速度时不需要查询场景")));
    }

    @Test
    void sceneQueriesStopAtRangeLifetimeAndBudgetWithoutInventingContact() {
        var ends = new ArrayList<Vec3>();
        FireControl.Scene clear = (from, to) -> {
            ends.add(to);
            return null;
        };
        var shortRange = new FireControlConfig(true, false, false, false, false, 2.75);
        var longLived = shot(0, Vec3.ZERO, 5);
        assertEquals(FireControl.Prediction.EMPTY, FireControl.predict(shortRange, longLived, null, null, clear));
        assertEquals(2.75, ends.getLast().x, 1e-6);
        ends.clear();
        assertEquals(FireControl.Prediction.EMPTY,
                FireControl.predict(PREDICT, shot(0, Vec3.ZERO, .02f), null, null, clear));
        assertEquals(2, ends.size());
        ends.clear();
        assertEquals(FireControl.Prediction.EMPTY, FireControl.predict(PREDICT, longLived, null, null, clear));
        assertEquals(256, ends.size());
        assertEquals(FireControl.Prediction.EMPTY, FireControl.predict(PREDICT, longLived,
                ORIGIN.add(.5, 0, 0), Vec3.ZERO, (from, to) -> FireControl.Hit.UNKNOWN));
    }

    @Test
    void motionRequiresContinuousSamplesOfSameIdentity() {
        var tracker = new TargetMotionTracker();
        var a = new EntityIdentity(1);
        var b = new EntityIdentity(2);
        assertNull(tracker.sample(a, ORIGIN, 0));
        assertEquals(new Vec3(20, 0, 0), tracker.sample(a, ORIGIN.add(FORWARD), 1));
        assertEquals(new Vec3(20, 0, 0), tracker.sample(a, ORIGIN, 1));
        assertEquals(Vec3.ZERO, tracker.sample(a, ORIGIN.add(FORWARD), 2));
        assertNull(tracker.sample(b, ORIGIN, 3));
        assertNull(tracker.sample(b, ORIGIN, 5));
        assertNull(tracker.sample(b, ORIGIN.add(50, 0, 0), 6));
        assertNull(tracker.sample(null, null, 7));
        assertNull(tracker.sample(b, ORIGIN.add(50, 0, 0), 7));
    }
}
