package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponFireMode;
import org.junit.jupiter.api.Test;

import java.util.*;

import static io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr.FireMode.*;
import static io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponFireMode.Trigger.*;
import static org.junit.jupiter.api.Assertions.*;

class FireSequenceTest {
    private final FireSequence<Object> station = new FireSequence<>();
    private final Object tube = new Object();

    @Test
    void orderedModeTableAndDefaultsRoundTrip() {
        var codec = WeaponControllerSubsystemStaticAttr.CODEC.codec();
        var obj = JsonParser.parseString("""
            {"fire_modes":{"fire_mode.test.z":{"trigger_mode":"PRESS","input_buffer":1},
              "fire_mode.test.a":{"trigger_mode":"REPEAT","burst_count":3,"burst_interval":0.5,"target_fire_rate":550},
              "fire_mode.test.b":{"fire_pattern":"RIPPLE","ripple_interval":0.2}}}
            """).getAsJsonObject();
        var keys = List.of("fire_mode.test.z", "fire_mode.test.a", "fire_mode.test.b");
        for (String id : new String[]{null, "fire_mode.test.a", "bad", ""}) {
            if (id != null) obj.addProperty("default_fire_mode", id);
            var attr = codec.parse(JsonOps.INSTANCE, obj).getOrThrow();
            var encoded = codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow();
            var copy = codec.parse(JsonOps.INSTANCE, encoded).getOrThrow();
            assertEquals(keys, List.copyOf(copy.getFireModes().keySet()));
            assertEquals(attr.getFireModes(), copy.getFireModes());
            assertEquals("fire_mode.test.a".equals(id) ? keys.get(1) : keys.getFirst(), copy.getDefaultFireModeId());
            assertThrows(UnsupportedOperationException.class, () -> copy.getFireModes().clear());
        }
        var legacy = codec.parse(JsonOps.INSTANCE, JsonParser.parseString("{\"fire_mode\":\"RIPPLE\"}")).getOrThrow();
        assertEquals(WeaponFireMode.continuous(RIPPLE, .1f), legacy.getFireModes().firstEntry().getValue());
        assertFalse(codec.encodeStart(JsonOps.INSTANCE, legacy).getOrThrow().getAsJsonObject().has("fire_modes"));
    }

    @Test
    void rejectsInvalidCountsIntervalsAndMixedTables() {
        var codec = WeaponControllerSubsystemStaticAttr.CODEC.codec();
        for (String body : List.of("\"input_buffer\":-1", "\"input_buffer\":0.5", "\"burst_count\":0",
                "\"burst_count\":2.1", "\"trigger_mode\":\"BAD\"", "\"fire_pattern\":\"bad\"",
                "\"burst_interval\":0", "\"ripple_interval\":0", "\"target_fire_rate\":0", "\"target_fire_rate\":1e30",
                "\"trigger_mode\":\"REPEAT\",\"burst_interval\":-1")) {
            assertTrue(codec.parse(JsonOps.INSTANCE, JsonParser.parseString("{\"fire_modes\":{\"test\":{" + body + "}}}")).isError(), body);
        }
        for (String json : List.of("{\"fire_modes\":{}}", "{\"fire_modes\":{\" \":{}}}",
                "{\"fire_mode\":\"SALVO\",\"fire_modes\":{\"m\":{}}}", "{\"ripple_interval\":0,\"fire_modes\":{\"m\":{}}}"))
            assertTrue(codec.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).isError(), json);
    }

    private boolean step(WeaponFireMode mode, boolean down, boolean pressed, boolean ready) {
        boolean fire = station.begin(mode, down, pressed) && ready && station.limit(tube) > 0;
        if (fire) station.committed(tube);
        station.finishTick();
        return fire;
    }

    @Test
    void bufferIncludesDeadlineWithoutRefreshingAndCancelClearsIt() {
        var press = new WeaponFireMode(PRESS, SALVO, 1, -1, -1, 0, 2);
        assertFalse(step(press, false, true, false));
        assertFalse(step(press, false, false, false));
        assertTrue(step(press, false, false, true));
        assertFalse(step(press, false, false, true));
        assertFalse(step(press, false, true, false));
        assertFalse(step(press, false, true, false));
        assertFalse(step(press, false, false, false));
        assertFalse(step(press, false, false, true));
        step(press, false, true, false);
        station.cancel();
        assertFalse(step(press, false, false, true));
        assertTrue(step(press, true, true, true));
        assertFalse(step(press, true, false, true));
    }

    @Test
    void releasedHoldBuffersFirstShotOnlyIncludingHighRateTubes() {
        for (int count : List.of(0, 3)) {
            station.cancel();
            var hold = new WeaponFireMode(HOLD, SALVO, count, -1, -1, 0, 2);
            assertFalse(step(hold, true, true, false));
            assertFalse(step(hold, false, false, false));
            assertTrue(station.begin(hold, false, false));
            assertEquals(1, station.limit(tube));
            station.committed(tube);
            station.finishTick();
            assertFalse(step(hold, false, false, true));
            assertTrue(step(hold, true, true, true));
            assertFalse(step(hold, false, false, true));
        }
    }

    @Test
    void oneBufferedPressCanStartAfterCurrentBurstButDoesNotStack() {
        var burst = new WeaponFireMode(PRESS, SALVO, 3, -1, -1, 0, 2);
        for (int t = 0; t < 8; t++) {
            assertEquals(t < 6, step(burst, false, t < 3, true), "tick " + t);
        }
        var noBuffer = new WeaponFireMode(PRESS, SALVO, 3, -1, -1, 0, 0);
        for (int t = 0; t < 5; t++) {
            assertEquals(t < 3, step(noBuffer, false, t < 3, true), "tick " + t);
        }
    }

    @Test
    void emptyStationEndsUnfinishedBurstAndZeroPauseRequiresNextTick() {
        var mode = new WeaponFireMode(REPEAT, SALVO, 2, 0, -1, 0, 0);
        assertTrue(step(mode, false, true, true));
        assertTrue(station.begin(mode, false, false));
        station.retain(List.of(tube), ignored -> false);
        assertEquals(0, station.limit(tube));
        station.finishTick();
        assertFalse(step(mode, false, false, true));
        for (int i = 0; i < 3; i++) {
            assertTrue(station.begin(mode, true, i == 0));
            var phase = new FirePhase();
            assertEquals(2, phase.tick(FirePhase.intervalUFor(6000), true, station.limit(tube), () -> {
                station.committed(tube);
                return true;
            }));
            station.finishTick();
        }
    }

    @Test
    void sixRoundRippleRespectsIntervalAndStopsWhenAllTubesAreDry() {
        var mode = new WeaponFireMode(PRESS, RIPPLE, 6, -1, .1f, 0, 0);
        var tubes = List.of(tube, new Object());
        for (int available : List.of(4, 6)) {
            var ripple = new RippleSequence();
            var ticks = new ArrayList<Integer>();
            for (int t = 0; t < 15; t++) {
                ripple.tick();
                if (station.begin(mode, false, t == 0)) {
                    station.retain(tubes, ignored -> ticks.size() < available);
                    int i = ripple.select(tubes.size(), n -> station.limit(tubes.get(n)) > 0);
                    if (i >= 0) {
                        assertEquals(ticks.size() % 2, i);
                        station.committed(tubes.get(i));
                        ripple.commit(i, tubes.size(), mode.rippleInterval());
                        ticks.add(t);
                    }
                }
                station.finishTick();
            }
            assertEquals(List.of(0, 2, 4, 6, 8, 10).subList(0, available), ticks);
        }
    }

    @Test
    void semiAutoBufferedByOneTickMatchesContinuousTiming() {
        var single = new WeaponFireMode(PRESS, SALVO, 1, -1, -1, 0, 1);
        var auto = new FirePhase();
        var semi = new FirePhase();
        long period = FirePhase.intervalUFor(550);
        for (int t = 0; t < 200; t++) {
            boolean request = station.begin(single, false, t % 2 == 0);
            int count = semi.tick(period, request, station.limit(tube), () -> { station.committed(tube); return true; });
            assertEquals(auto.tick(period, true, () -> true), count, "tick " + t);
            station.finishTick();
        }
    }

    @Test
    void releaseAndRepeatDependOnModeAndLastSuccessfulShot() {
        for (var trigger : List.of(PRESS, HOLD, REPEAT)) {
            station.cancel();
            var mode = new WeaponFireMode(trigger, SALVO, 3, .5f, -1, 0, 0);
            assertTrue(step(mode, true, true, true));
            assertEquals(trigger != HOLD, step(mode, false, false, true));
            assertEquals(trigger != HOLD, step(mode, false, false, true));
            assertFalse(step(mode, false, false, true));
            station.cancel();
            for (int t = 0; t <= 12; t++) {
                assertEquals(t < 3 || trigger == REPEAT && t == 12, step(mode, true, t == 0, true));
            }
        }
    }

    @Test
    void salvoCountsOnlyParticipatingTubesAndNormalCompletionIsNotStarvation() {
        var mode = new WeaponFireMode(PRESS, SALVO, 3, -1, -1, 0, 0);
        var other = new Object();
        assertTrue(station.begin(mode, true, true));
        station.committed(tube);
        station.committed(other);
        station.finishTick();
        assertTrue(station.begin(mode, false, false));
        assertEquals(0, station.limit(new Object()));
        for (Object member : List.of(tube, other)) {
            var phase = new FirePhase();
            assertEquals(2, phase.tick(FirePhase.intervalUFor(6000), true, station.limit(member), () -> {
                station.committed(member);
                return true;
            }));
            assertFalse(phase.starved());
        }
        station.finishTick();
        assertFalse(station.begin(mode, false, false));
    }

    @Test
    void rippleHasOneBudgetAndOnlyOneRoundPerOpportunity() {
        var mode = new WeaponFireMode(PRESS, RIPPLE, 3, -1, .1f, 0, 0);
        for (int i = 0; i < 3; i++) {
            assertTrue(station.begin(mode, true, i == 0));
            assertEquals(1, station.limit(tube));
            station.committed(new Object());
            station.finishTick();
        }
        assertFalse(station.begin(mode, true, false));
    }
}
