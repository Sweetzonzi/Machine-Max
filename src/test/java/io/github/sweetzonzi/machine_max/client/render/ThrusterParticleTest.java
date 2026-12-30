package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleEffectDeserializer;
import cn.solarmoon.spark_core.particle.common.ParticleEmitterInstance;
import cn.solarmoon.spark_core.particle.common.data.ParticleEffectDefinition;
import com.google.gson.JsonParser;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 以 Spark 的反序列化、出生、更新和排空管线核对参数作用域。无世界夹具关闭方块碰撞。 */
class ThrusterParticleTest {
    private static ParticleEffectDefinition definition(String components) {
        var id = ResourceLocation.parse("test:thruster_input");
        var json = JsonParser.parseString("""
                {"particle_effect":{"description":{"identifier":"test:thruster_input"},"components":{
                  "minecraft:emitter_lifetime_once":{"active_time":2},
                  "minecraft:particle_initial_speed":0,
                  "minecraft:particle_lifetime_expression":{"max_lifetime":0.5},
                  "minecraft:particle_appearance_billboard":{"size":[0.1,0.1]},
                  %s
                }}}
                """.formatted(components));
        var fields = json.getAsJsonObject().getAsJsonObject("particle_effect").getAsJsonObject("components");
        if (fields.has("minecraft:emitter_lifetime_looping")) fields.remove("minecraft:emitter_lifetime_once");
        return ParticleEffectDeserializer.deserialize(id, json);
    }

    private static ParticleEmitterInstance start(ParticleEffectDefinition definition) {
        var instance = new ParticleEmitterInstance(definition, null);
        instance.setCollisionEnabled(false);
        return instance;
    }

    private static int tick(ParticleEmitterInstance instance) {
        instance.tick(null, .05f);
        return instance.getDoubleBuffer().getActiveCount();
    }

    @Test
    void eachNozzleUsesItsOwnLiveValuesAndDrainsIndependently() {
        var template = definition("""
                "minecraft:emitter_rate_steady":{"spawn_rate":"80 * v.mm_load","max_particles":64}
                """);
        var a = start(template);
        var b = start(template);
        a.setVariable("mm_load", .25);
        b.setVariable("mm_load", .75);
        assertEquals(1, tick(a));
        assertEquals(3, tick(b));
        b.setVariable("mm_load", 0);
        a.setVariable("mm_load", 1);
        assertEquals(3, tick(b));
        assertEquals(5, tick(a));
        a.stopEmitting();
        b.stopEmitting();
        assertFalse(a.isExpired());
        for (int i = 0; i < 14; i++) {
            tick(a);
            tick(b);
        }
        assertTrue(a.isExpired());
        assertTrue(b.isExpired());
        assertEquals(0, a.getDoubleBuffer().getActiveCount());
        assertEquals(0, b.getDoubleBuffer().getActiveCount());
        assertEquals(0, tick(start(template)));
    }

    @Test
    void flashUsesInstantaneousValuesBeforeFirstBirth() {
        var base = definition("""
                "minecraft:emitter_rate_instant":{"num_particles":"8 * variable.mm_load"},
                "minecraft:emitter_shape_point":{"offset":["v.mm_thrust","v.mm_igniting","v.mm_impulse"]}
                """);
        var emitter = start(base);
        emitter.setVariables(Map.of(
                "mm_load", .75,
                "mm_thrust", 750,
                "mm_igniting", 1,
                "mm_impulse", 12));
        assertEquals(6, tick(emitter));
        var particles = emitter.getDoubleBuffer().getRender();
        assertEquals(750, particles.getPosX(0), 1e-5);
        assertEquals(1, particles.getPosY(0), 1e-5);
        assertEquals(12, particles.getPosZ(0), 1e-5);
        assertEquals(6, tick(emitter));
    }

    @Test
    void finiteFlashRespectsAuthoredDuration() {
        var base = definition("""
                "minecraft:emitter_rate_steady":{"spawn_rate":80,"max_particles":64}
                """);
        var flash = ThrusterParameters.create(true, base, null, 15, 0, 1, true);
        flash.setCollisionEnabled(false);
        assertEquals(4, tick(flash));
        assertTrue(flash.isEmitting());
        assertEquals(8, tick(flash));
        for (int i = 0; i < 60; i++) tick(flash);
        assertTrue(flash.isExpired());
    }

    @Test
    void loopingFlashStopsAfterFirstBirthAndDrains() {
        var base = definition("""
                "minecraft:emitter_lifetime_looping":{"active_time":0.2,"sleep_time":0},
                "minecraft:emitter_rate_steady":{"spawn_rate":80,"max_particles":64}
                """);
        var flash = ThrusterParameters.create(true, base, null, 15, 0, 1, true);
        flash.setCollisionEnabled(false);
        assertEquals(4, tick(flash));
        assertFalse(flash.isEmitting());
        for (int i = 0; i < 20; i++) tick(flash);
        assertTrue(flash.isExpired());
        assertEquals(0, flash.getDoubleBuffer().getActiveCount());
    }

    @Test
    void dustAndProjectileParametersReachTheFirstFrameAndShape() throws IOException {
        var base = ParticleEffectDeserializer.deserialize(ResourceLocation.parse("machine_max:dust_sand"),
                ContentFiles.parse(ContentFiles.PACKS.resolve("Machine-Max_Builtin/machine_max/particles/dust_sand.particle.json")));
        var steady = start(base);
        assertEquals(1, tick(steady));
        var burst = start(base);
        burst.setVariable("ground_burst", 3);
        assertEquals(4, tick(burst));
        assertEquals(2, tick(steady));
        assertEquals(5, tick(burst));

        var impact = definition("""
                "minecraft:emitter_rate_instant":{"num_particles":"v.impact_count"},
                "minecraft:emitter_shape_point":{"offset":["v.impact_row","v.impact_exit","v.impact_tier"]}
                """);
        var emitter = start(impact);
        emitter.setVariables(Map.of(
                "impact_count", 2,
                "impact_row", 16,
                "impact_exit", 1,
                "impact_tier", 2));
        assertEquals(2, tick(emitter));
        var particles = emitter.getDoubleBuffer().getRender();
        assertEquals(16, particles.getPosX(0), 1e-5);
        assertEquals(1, particles.getPosY(0), 1e-5);
        assertEquals(2, particles.getPosZ(0), 1e-5);
    }
}
