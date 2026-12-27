package io.github.sweetzonzi.machine_max.common.mech.part.attr;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link HitBoxAttr#mergeWithOverwrite} 对产片哨兵、视觉映射叠加、音效 FMOD 空块拒绝与物理字段保留的合并契约。
 */
class HitBoxAttrOverwriteTest {

    private static MaterialAttr material(String json) {
        return MaterialAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
    }

    private static MaterialAttr merge(MaterialAttr base, String overwriteJson) {
        var overwrite = HitBoxAttr.OverwriteAttr.CODEC
                .parse(JsonOps.INSTANCE, JsonParser.parseString(overwriteJson)).getOrThrow();
        return HitBoxAttr.mergeWithOverwrite(base, overwrite);
    }

    @Test
    void spallOverwriteMergesPartiallyAndEmptySentinelDisablesSpall() {
        MaterialAttr base = material("""
                {"armor":{"spall":{"projectile":"machine_max:steel_spall","full_fragments_per_10_mm":4,
                 "start_ratio":0.5,"full_ratio":3.0}}}
                """);

        MaterialAttr partial = merge(base, """
                {"armor":{"spall":{"projectile":"machine_max:spall_heavy"}}}
                """);
        assertEquals(ResourceLocation.parse("machine_max:spall_heavy"), partial.armor().spall().projectileId());
        assertEquals(4f, partial.armor().spall().fullFragmentsPer10Mm(), 1e-6f);
        assertEquals(0.5f, partial.armor().spall().startRatio(), 1e-6f);

        MaterialAttr disabled = merge(base, """
                {"armor":{"spall":{"projectile":"machine_max:empty"}}}
                """);
        assertNull(disabled.armor().spall().projectileId());
        assertFalse(disabled.armor().spall().usable());
    }

    @Test
    void visualOverwriteMergesParticlesByUseAndLightByField() {
        var spall = ResourceLocation.parse("machine_max:armor_spall");
        var deflect = ResourceLocation.parse("machine_max:armor_deflect");
        var special = ResourceLocation.parse("machine_max:special");
        var rgb = new Vec3i(255, 200, 150);
        var base = new MaterialAttr(MaterialAttr.PhysicsAttr.DEFAULT, MaterialAttr.ArmorAttr.DEFAULT,
                MaterialAttr.MaterialSoundAttr.DEFAULT,
                new MaterialAttr.MaterialVisualAttr(Map.of("hit_pen", spall, "hit_un_pen", deflect),
                        Optional.of(new MaterialAttr.ImpactLightAttr(Optional.of(rgb), Optional.of(2f)))),
                MaterialAttr.MountAttr.EMPTY);
        var override = new HitBoxAttr.OverwriteAttr(Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.of(new MaterialAttr.MaterialVisualAttr(Map.of("hit_pen", special),
                        Optional.of(new MaterialAttr.ImpactLightAttr(Optional.empty(), Optional.of(0f))))),
                Optional.empty());

        var visual = HitBoxAttr.mergeWithOverwrite(base, override).visual();
        assertEquals(special, visual.hitPen());
        assertEquals(deflect, visual.hitUnPen());
        var light = visual.impactLight().orElseThrow();
        assertEquals(rgb, light.resolvedColor());
        assertEquals(0f, light.resolvedIntensityMultiplier());
    }

    @Test
    void soundOverwritePreservesOtherChannelsAndRejectsEmptyFmodBlock() {
        MaterialAttr base = material("""
                {"sounds":{
                    "hit_pen":{"sound_id":"test:penetrate","range":30},
                    "hit_un_pen":{"sound_id":"test:ricochet","range":40},
                    "fmod":{"bank":"test:material_sounds"}
                }}
                """);
        MaterialAttr merged = merge(base, """
                {"sounds":{"fmod":{"bank":"test:other_sounds"}}}
                """);
        assertEquals(ResourceLocation.parse("test:other_sounds"), merged.sounds().fmod().orElseThrow().bank());
        assertEquals(base.sounds().onHitPen(), merged.sounds().onHitPen());
        assertEquals(base.sounds().onHitUnPen(), merged.sounds().onHitUnPen());

        assertTrue(HitBoxAttr.OverwriteAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"sounds\":{\"fmod\":{}}}")).error().isPresent());
    }

    @Test
    void physicsOverwritePreservesUndeclaredImpactMinSpeed() {
        MaterialAttr base = material("{\"physics\":{\"impact_min_speed\":2.5}}");
        MaterialAttr merged = merge(base, "{\"physics\":{\"friction\":[0.9,0.9,0.9]}}");
        assertEquals(2.5f, merged.physics().impactMinSpeed(), 1e-6f);
        assertEquals(0.9f, (float) merged.physics().friction().x, 1e-6f);
    }
}
