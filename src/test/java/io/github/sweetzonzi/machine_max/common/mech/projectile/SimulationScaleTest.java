package io.github.sweetzonzi.machine_max.common.mech.projectile;

import com.google.gson.JsonParser;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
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

    /** 测试线程在同一世界空速下切换会话，分别验证线性黏性项、升阻力和跨音速增益。 */
    @Test
    void vehicleAerodynamicsUseWorldAirspeedAtEveryEngagementScale() {
        var previous = SimulationScale.current();
        var area = new Vec3(1, 2, 3);
        var pair = List.of(.1f, .4f);
        try {
            for (boolean advanced : new boolean[]{false, true}) {
                var point = new HydrodynamicAttr(1, 1, 5, pair, pair, pair, pair, pair, pair,
                        0, .5f, 0, advanced, AdvancedAeroAttr.DEFAULT);
                var speed = new Vector3f(2, 1, -8);
                // 150 格/秒低于世界跨音速区间，在 K=3 的弹道参考速度下则超过音速。
                var fast = new Vector3f(2, 1, -150);
                SimulationScale.install(new SimulationScale(1));
                var highSpeedForce = DynamicUtil.aeroDynamicForce(1.29f, 1.8e-5f, area, point, fast);
                var reference = DynamicUtil.aeroDynamicForce(1, 0, area, point, speed);
                assertTrue(Math.abs(reference.y) > 0.01);
                assertTrue(reference.dot(speed) < 0);
                for (float k : new float[]{1, 2.5f, 3, 8}) {
                    SimulationScale.install(new SimulationScale(k));
                    assertEquals(highSpeedForce, DynamicUtil.aeroDynamicForce(1.29f, 1.8e-5f, area, point, fast));
                    for (float density : new float[]{1, 2}) {
                        var actual = DynamicUtil.aeroDynamicForce(density, 1, area, point, speed);
                        // 湿表面积为 12，线性阻力为 -0.1 × 12 × v，独立于密度。
                        var expected = reference.mult(density).subtract(speed.mult(1.2f));
                        assertEquals(expected.x, actual.x, .0001);
                        assertEquals(expected.y, actual.y, .0001);
                        assertEquals(expected.z, actual.z, .0001);
                    }
                }
            }
        } finally {
            SimulationScale.install(previous);
        }
    }

    /** 测试线程按世界音速检查跨音速区间两端和中点，阻力系数与迎风面积均为 1。 */
    @Test
    void transonicDragUsesTheSameWorldSpeedAsPropagatingSound() {
        var previous = SimulationScale.current();
        var pair = List.of(0f, 1f);
        var point = new HydrodynamicAttr(1, 1, 5, pair, pair, pair, pair, pair, pair,
                0, 0, 0, false, AdvancedAeroAttr.DEFAULT);
        assertEquals(340.29f, DynamicUtil.SPEED_OF_SOUND);
        try {
            for (float k : new float[]{1, 3, 8}) {
                SimulationScale.install(new SimulationScale(k));
                for (float mach : new float[]{.8f, 1, 1.2f}) {
                    float v = mach * 340.29f;
                    var force = DynamicUtil.aeroDynamicForce(1, 0, new Vec3(1, 1, 1), point, new Vector3f(0, 0, -v));
                    assertEquals(mach < 1 ? 1 : mach > 1 ? 5 : 3, force.z / (.5f * v * v), .00001);
                }
            }
        } finally {
            SimulationScale.install(previous);
        }
    }

    @Test
    void barrelBonusAndTerminalEffectsUseTheSameMuzzleReference() {
        for (float k : new float[]{1, 2.5f, 3, 4}) {
            var scale = new SimulationScale(k);
            float muzzle = scale.muzzleSpeed(900, .9f, 90);
            assertEquals(900f / k, muzzle, .0001);
            assertEquals(900 / 340.29, scale.referenceSpeed(muzzle) / DynamicUtil.SPEED_OF_SOUND, .0001);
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
