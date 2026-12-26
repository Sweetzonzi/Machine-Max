package io.github.sweetzonzi.machine_max.common.mech.projectile;

import com.google.gson.JsonParser;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.AdvancedAeroAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HydrodynamicAttr;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.guidance.AuthorityLimits;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.guidance.GuidanceContext;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.guidance.PurePursuitGuidance;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.TrajectoryStep;
import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;
import io.github.sweetzonzi.machine_max.network.payload.SimulationScalePayload;
import io.github.sweetzonzi.machine_max.util.mechanic.DynamicUtil;
import io.netty.buffer.Unpooled;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.BusBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SimulationScaleTest {
    @BeforeAll
    static void registerBus() {
        MachineMax.REGISTER.register(BusBuilder.builder().build());
    }

    @Test
    void loginUsesServerSnapshotAndRejectsInvalidScales() {
        var wire = Unpooled.buffer();
        try {
            var packet = new SimulationScalePayload(new SimulationScale(2.5f));
            SimulationScalePayload.STREAM_CODEC.encode(wire, packet);
            assertEquals(packet, SimulationScalePayload.STREAM_CODEC.decode(wire));
            assertFalse(wire.isReadable());
            for (float invalid : new float[]{0, -1, Float.NaN, Float.POSITIVE_INFINITY, SimulationScale.MAX + 1}) {
                wire.clear().writeFloat(invalid);
                assertThrows(IllegalArgumentException.class, () -> SimulationScalePayload.STREAM_CODEC.decode(wire));
            }
        } finally {
            wire.release();
        }
    }

    @Test
    void airPressureScalesLiftAndDragButLeavesViscosityAlone() {
        var area = new Vec3(1, 2, 3);
        var speed = new Vector3f(2, 1, -8);
        var pair = List.of(.1f, .4f);
        for (boolean advanced : new boolean[]{false, true}) {
            var point = new HydrodynamicAttr(1, 1, 1, pair, pair, pair, pair, pair, pair,
                    0, .5f, 0, advanced, AdvancedAeroAttr.DEFAULT);
            var reference = DynamicUtil.aeroDynamicForce(1, 0, area, point, speed);
            assertTrue(Math.abs(reference.y) > 0.01);
            // 有攻角时升力也有 z 分量，阻力沿速度的投影必须做负功。
            assertTrue(reference.dot(speed) < 0);
            for (float k : new float[]{1, 2.5f, 3}) {
                float multiplier = new SimulationScale(k).dynamicPressureMultiplier();
                var actual = DynamicUtil.aeroDynamicForce(multiplier, 1, area, point, speed);
                // 湿表面积为 12，线性阻力为 -0.1 × 12 × v。
                var expected = reference.mult(k * k).subtract(speed.mult(1.2f));
                assertEquals(expected.x, actual.x, .0001);
                assertEquals(expected.y, actual.y, .0001);
                assertEquals(expected.z, actual.z, .0001);
            }
        }
    }

    @Test
    void barrelBonusAndTerminalEffectsUseTheSameMuzzleReference() {
        for (float k : new float[]{1, 2.5f, 3, 4}) {
            var scale = new SimulationScale(k);
            float muzzle = scale.muzzleSpeed(900, .9f, 90);
            assertEquals(k * k, scale.dynamicPressureMultiplier());
            assertEquals(900f / k, muzzle, .0001);
            assertEquals(900 / 340.29, muzzle / scale.soundSpeed(), .0001);
            assertEquals(1800, scale.momentum(2, muzzle), .001);
            assertEquals(810000, scale.kineticEnergy(2, muzzle * muzzle), .1);
            assertEquals(607500, scale.kineticEnergy(2, .75 * muzzle * muzzle), .1);
            float pen = Penetration.atSpeed(muzzle, scale.muzzleSpeed(900, 1, 0), 200, 1.2f);
            assertEquals(200, pen, .001);
            float exit = Penetration.exitSpeed(muzzle, pen, 100, 1.2f);
            assertEquals(100, Penetration.atSpeed(exit, muzzle, 200, 1.2f), .001);
            assertEquals(1800 * (1 - Math.pow(.5, 1 / 1.2)), scale.momentum(2, muzzle - exit), .001);
        }
    }

    @Test
    void sameTypeRebuildsFlightDataOnSwitchingServers() {
        var previous = SimulationScale.current();
        try {
            var ammo = fixture(true);
            for (float k : new float[]{1, 3, 1}) {
                SimulationScale.install(new SimulationScale(k));
                assertEquals(900 / k, ammo.getBaseVelocity(), .0001);
                assertEquals(765 / k, ammo.muzzleSpeed(.8f, 45), .0001);
                assertEquals(.4f * k, ammo.getBallisticConfig().dragCoefficient(), .0001);
                assertEquals(9.81, ammo.getBallisticConfig().gravity(), .001);
                assertEquals(360 / k, ammo.getThrustProfile().forceAt(.25f), .001);
                assertEquals(0, ammo.getThrustProfile().forceAt(.6f));
                assertEquals(2.25, ammo.getThrustProfile().massAt(.25f, 2), .001);
                assertEquals(900, ammo.getExternal().baseVelocity());
            }
        } finally {
            SimulationScale.install(previous);
        }
    }

    @Test
    void liftLimitUsesReferencePressureWhileDragDeceleratesWorldSpeed() {
        var previous = SimulationScale.current();
        try {
            var guidance = new PurePursuitGuidance(3f, new AuthorityLimits(20f, 1f, .02f, .1f, 600f));
            for (float k : new float[]{1, 3, 4}) {
                SimulationScale.install(new SimulationScale(k));
                var context = new GuidanceContext(0, 62, 0, 100 / k, 0, 0, 0, 162, 0, 1, .02f, 1);
                var acceleration = new Vector3f();
                assertTrue(guidance.computeAcceleration(context, acceleration));
                // 垂直指令使升力饱和，参考动压 5000 Pa 作用于 0.02 m²。
                assertEquals(100, acceleration.y, .001);
                assertEquals(-10 / k, acceleration.x, .001);
                assertEquals(0, acceleration.z, .001);
            }
        } finally {
            SimulationScale.install(previous);
        }
    }

    @Test
    void correspondingRangesKeepFlightTimeDropAndSpeedFraction() {
        var previous = SimulationScale.current();
        try {
            for (boolean powered : new boolean[]{false, true}) {
                var ammo = fixture(powered);
                var reference = advance(ammo, 1);
                var compressed = advance(ammo, 3);
                assertEquals(reference[0], compressed[0] * 3, .02);
                assertEquals(reference[1], compressed[1], .01);
                assertEquals(reference[3], compressed[3] * 3, .02);
                // 无推力弹由阻力减速。推进段 360 N 超过初始阻力 318 N。
                if (powered) assertTrue(reference[3] > 900);
                else assertTrue(reference[3] < 900);
            }
        } finally {
            SimulationScale.install(previous);
        }
    }

    private static float[] advance(BallisticProjectileType ammo, float k) {
        SimulationScale.install(new SimulationScale(k));
        float[] state = {0, 62, 0, ammo.muzzleSpeed(1, 0), 0, 0};
        for (int step = 0; step < 50; step++) {
            TrajectoryStep.step(state[0], state[1], 0, state[3], state[4], 0, step * .01f,
                    ammo.getBallisticConfig(), ammo.getThrustProfile(), TrajectoryStep.NORMALIZED_DENSITY,
                    0, 0, 0, .01f, state);
        }
        return state;
    }

    private static BallisticProjectileType fixture(boolean powered) {
        var json = JsonParser.parseString("""
            {
              "external":{"mass":2,"caliber":50,"base_velocity":900,"gravity_factor":1,"drag_factor":0.4,
                          "thrust":[{"force":360,"start":0,"duration":0.5,"propellant_mass":0.5}]},
              "terminal":{"base_penetration":200,"base_damage":40}
            }
            """).getAsJsonObject();
        if (!powered) json.getAsJsonObject("external").remove("thrust");
        return BallisticProjectileType.CODEC.codec().parse(JsonOps.INSTANCE, json).getOrThrow();
    }
}
