package io.github.sweetzonzi.machine_max.common.mech.part.attr;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitBoxAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 材质撞击资格门（{@code physics.impact_min_speed}）的配置入口与合并规则。
 *
 * <p>碰撞箱覆写只改声明了的物理字段，未声明的撞击门沿用基础材质。</p>
 */
class MaterialImpactGateTest {

    @Test
    void codecReadsImpactMinSpeedFromMaterialJson() {
        var json = JsonParser.parseString("""
                { "physics": { "impact_min_speed": 3.0 } }
                """);
        MaterialAttr attr = MaterialAttr.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(3.0f, attr.physics().impactMinSpeed(), 1e-6f);
    }

    @Test
    void hitBoxOverwriteKeepsTheMaterialGate() {
        MaterialAttr base = new MaterialAttr(
                new MaterialAttr.PhysicsAttr(
                        new Vec3(0.5, 0.5, 0.5), 0.5f, MaterialAttr.PhysicsAttr.SlipCurveAttr.DEFAULT,
                        0.2f, 0f, 0.1f, 1.0f, 2.5f),
                MaterialAttr.ArmorAttr.DEFAULT,
                MaterialAttr.MaterialSoundAttr.DEFAULT,
                MaterialAttr.MaterialVisualAttr.EMPTY);
        HitBoxAttr.OverwriteAttr overwrite = new HitBoxAttr.OverwriteAttr(
                Optional.of(new HitBoxAttr.PhysicsOverwriteAttr(
                        Optional.of(new Vec3(0.9, 0.9, 0.9)),
                        Optional.empty(), Optional.empty(), Optional.empty(),
                        Optional.empty(), Optional.empty(), Optional.empty())),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());

        MaterialAttr merged = HitBoxAttr.mergeWithOverwrite(base, overwrite);

        assertEquals(2.5f, merged.physics().impactMinSpeed(), 1e-6f);
        assertEquals(0.9f, (float) merged.physics().friction().x, 1e-6f);
        assertEquals(0.1f, merged.physics().restitution(), 1e-6f);
    }

    @Test
    void hitBoxWithoutOverwriteUsesTheMaterialAsIs() {
        MaterialAttr base = new MaterialAttr(
                new MaterialAttr.PhysicsAttr(
                        new Vec3(0.5, 0.5, 0.5), 0.5f, MaterialAttr.PhysicsAttr.SlipCurveAttr.DEFAULT,
                        0.2f, 0f, 0.1f, 1.0f, 0.8f),
                MaterialAttr.ArmorAttr.DEFAULT,
                MaterialAttr.MaterialSoundAttr.DEFAULT,
                MaterialAttr.MaterialVisualAttr.EMPTY);
        assertEquals(base, HitBoxAttr.mergeWithOverwrite(base, null));
    }
}
