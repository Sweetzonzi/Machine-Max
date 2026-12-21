package io.github.sweetzonzi.machine_max.common.mech.part.attr;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitBoxAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 命中箱的产片覆写（{@code overwrite.armor.spall}）与材质配置的逐字段合并契约。
 *
 * <p>覆写只说"这个箱子与材质不同在哪"，未写的字段必须回到材质值。判据固定在这里，改材质的
 * 具体数值不会让用例变红。</p>
 */
class SpallOverwriteTest {

    private static final ResourceLocation LIGHT = ResourceLocation.parse("machine_max:steel_spall");
    private static final ResourceLocation HEAVY = ResourceLocation.parse("machine_max:spall_heavy");

    /**
     * 解析一份材质：只写产片段，其余字段由 codec 补默认值。
     *
     * @param spallJson {@code armor.spall} 的 JSON 片段；空字符串表示材质不配产片
     * @return 解析出的材质
     */
    private static MaterialAttr material(String spallJson) {
        String armor = spallJson.isEmpty() ? "{}" : "{\"spall\":" + spallJson + "}";
        return MaterialAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"armor\":" + armor + "}")).getOrThrow();
    }

    /**
     * 解析一份碰撞箱覆写。
     *
     * @param json {@code overwrite} 段的 JSON
     * @return 解析出的覆写
     */
    private static HitBoxAttr.OverwriteAttr overwrite(String json) {
        return HitBoxAttr.OverwriteAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString(json)).getOrThrow();
    }

    @Test
    void overwriteWithoutSpallKeepsMaterialConfig() {
        MaterialAttr base = material("""
                {"projectile":"machine_max:steel_spall","full_fragments_per_10_mm":4}
                """);
        MaterialAttr merged = HitBoxAttr.mergeWithOverwrite(base, overwrite("""
                {"armor":{"rha":2.0}}
                """));
        assertSame(base.armor().spall(), merged.armor().spall(),
                "没写产片覆写时应当原样沿用材质的那一份配置");
    }

    @Test
    void projectileOnlyOverrideKeepsCountAndRatios() {
        MaterialAttr base = material("""
                {"projectile":"machine_max:steel_spall","full_fragments_per_10_mm":4,
                 "start_ratio":0.5,"full_ratio":3.0}
                """);
        MaterialAttr merged = HitBoxAttr.mergeWithOverwrite(base, overwrite("""
                {"armor":{"spall":{"projectile":"machine_max:spall_heavy"}}}
                """));
        MaterialAttr.SpallAttr spall = merged.armor().spall();
        assertEquals(HEAVY, spall.projectileId(), "覆写的弹种生效");
        assertEquals(4f, spall.fullFragmentsPer10Mm(), 1e-6f, "片数沿用材质");
        assertEquals(0.5f, spall.startRatio(), 1e-6f, "起产比值沿用材质");
        assertEquals(3.0f, spall.fullRatio(), 1e-6f, "满额比值沿用材质");
    }

    @Test
    void partialNumberOverrideLeavesOtherFieldsAlone() {
        MaterialAttr base = material("""
                {"projectile":"machine_max:steel_spall","full_fragments_per_10_mm":4,
                 "start_ratio":0.6,"full_ratio":2.5}
                """);
        MaterialAttr merged = HitBoxAttr.mergeWithOverwrite(base, overwrite("""
                {"armor":{"spall":{"full_fragments_per_10_mm":2}}}
                """));
        MaterialAttr.SpallAttr spall = merged.armor().spall();
        assertEquals(LIGHT, spall.projectileId(), "弹种仍是材质的");
        assertEquals(2f, spall.fullFragmentsPer10Mm(), 1e-6f, "只有片数被改写");
        assertEquals(base.armor().spall().startRatio(), spall.startRatio(), 1e-6f, "起产比值沿用材质");
        assertEquals(base.armor().spall().fullRatio(), spall.fullRatio(), 1e-6f, "满额比值沿用材质");
    }

    @Test
    void emptySentinelTurnsSpallOffForThatBox() {
        MaterialAttr base = material("""
                {"projectile":"machine_max:steel_spall","full_fragments_per_10_mm":4}
                """);
        MaterialAttr merged = HitBoxAttr.mergeWithOverwrite(base, overwrite("""
                {"armor":{"spall":{"projectile":"machine_max:empty"}}}
                """));
        assertTrue(merged.armor().spall().projectileId() == null,
                "哨兵弹种等于这个箱子不产片");
    }

    @Test
    void materialWithoutSpallStaysSilentUnderOverride() {
        MaterialAttr base = material("");
        MaterialAttr merged = HitBoxAttr.mergeWithOverwrite(base, overwrite("""
                {"armor":{"rha":1.0}}
                """));
        assertTrue(merged.armor().spall().projectileId() == null,
                "材质本就不产片时，没写覆写的箱子也不产片");
        assertTrue(!merged.armor().spall().usable(), "不可用配置不应被当成产片配置");
    }
}
