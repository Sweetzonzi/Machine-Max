package io.github.sweetzonzi.machine_max.common.mech.part.attr;

import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitBoxAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 命中箱覆写粒子用途与光照字段时互不影响。 */
class MaterialVisualAttrTest {
    @Test
    void overwriteMergesParticlesByUseAndLightByField() {
        var spall = ResourceLocation.parse("machine_max:armor_spall");
        var deflect = ResourceLocation.parse("machine_max:armor_deflect");
        var special = ResourceLocation.parse("machine_max:special");
        var rgb = new Vec3i(255, 200, 150);
        var base = new MaterialAttr(MaterialAttr.PhysicsAttr.DEFAULT, MaterialAttr.ArmorAttr.DEFAULT,
                MaterialAttr.MaterialSoundAttr.DEFAULT,
                new MaterialAttr.MaterialVisualAttr(Map.of("hit_pen", spall, "hit_un_pen", deflect),
                        Optional.of(new MaterialAttr.ImpactLightAttr(Optional.of(rgb), Optional.of(2f)))));
        var override = new HitBoxAttr.OverwriteAttr(Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.of(new MaterialAttr.MaterialVisualAttr(Map.of("hit_pen", special),
                        Optional.of(new MaterialAttr.ImpactLightAttr(Optional.empty(), Optional.of(0f))))));

        var visual = HitBoxAttr.mergeWithOverwrite(base, override).visual();
        assertEquals(special, visual.hitPen());
        assertEquals(deflect, visual.hitUnPen());
        var light = visual.impactLight().orElseThrow();
        assertEquals(rgb, light.resolvedColor());
        assertEquals(0f, light.resolvedIntensityMultiplier());
    }
}
