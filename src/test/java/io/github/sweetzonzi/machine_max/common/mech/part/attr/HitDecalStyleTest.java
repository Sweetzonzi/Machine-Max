package io.github.sweetzonzi.machine_max.common.mech.part.attr;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.github.sweetzonzi.ballistics_framework.api.PenetrationResult.*;
import static org.junit.jupiter.api.Assertions.*;

class HitDecalStyleTest {
    private static final String WOOD = "rack:textures/decals/wood.png";
    private static final String SPLIT = "rack:textures/decals/split.png";

    /**
     * 测试线程按材料加载器的实际结构解码弹痕配置。
     *
     * @param rules 按穿甲结果分组的 JSON 对象
     * @return 已解析的材料属性
     */
    private static MaterialAttr material(String rules) {
        var json = JsonParser.parseString("{\"visual\":{\"hit_decals\":" + rules + "}}");
        return MaterialAttr.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
    }

    /**
     * 测试线程检查无配置材料的尺寸边界、角度响应和启用状态。
     */
    @Test
    void genericMarksKeepBothCaliberLimitsAndTheAngleResponse() {
        var empty = material("{}").visual();
        assertSame(HitDecalStyle.DEFAULT, empty.hitDecal(PENETRATED));
        assertSame(HitDecalStyle.DEFAULT, empty.hitDecal(RICOCHET));
        var fallback = empty.hitDecal(BLOCKED);
        assertEquals(.09, fallback.width(7.62f));
        assertEquals(.4, fallback.width(100));
        assertEquals(.52, fallback.width(250));
        var scaled = material("""
                {"blocked":{"large_texture":"%s","scale":100},"penetrated":{"scale":0.00001}}
                """.formatted(WOOD)).visual();
        assertEquals(1.25, scaled.hitDecal(BLOCKED).width(250));
        assertEquals(1.0 / 1024, scaled.hitDecal(PENETRATED).width(30));
        assertEquals(fallback.textureFor(BLOCKED, .1), scaled.hitDecal(BLOCKED).textureFor(BLOCKED, .1));
        assertEquals(WOOD, scaled.hitDecal(BLOCKED).textureFor(BLOCKED, .25).toString());
        assertEquals(.13, fallback.height(BLOCKED, .1, .5), 1e-12);
        assertEquals(.3, fallback.height(RICOCHET, .1, .5), 1e-12);
        assertEquals(1.25, fallback.height(RICOCHET, .52, 1));
        assertTrue(fallback.enabled());
    }

    /**
     * 测试线程验证分档使用实际宽度，编解码保留纹理和尺寸参数。
     */
    @Test
    void scaledWidthChoosesBothSizesAndPreservesStyleOnRoundTrip() {
        var attr = material("""
                {"penetrated":{"texture":"%s","large_texture":"%s","large_at":0.5,
                   "scale":1.25,"stretch":0},
                 "blocked":{"texture":"%s"}}
                """.formatted(WOOD, SPLIT, WOOD));
        var style = attr.visual().hitDecal(PENETRATED);
        assertEquals(.5, style.width(100));
        assertEquals(WOOD, style.textureFor(PENETRATED, style.width(99)).toString());
        assertEquals(SPLIT, style.textureFor(PENETRATED, style.width(100)).toString());
        assertEquals(.5, style.height(PENETRATED, .5, .9));
        assertEquals(0, style.stretch());
        assertTrue(style.enabled());
        assertEquals(WOOD, attr.visual().hitDecal(RICOCHET).textureFor(RICOCHET, 1.0).toString());
        var json = MaterialAttr.CODEC.encodeStart(JsonOps.INSTANCE, attr).getOrThrow();
        assertEquals(attr.visual(), MaterialAttr.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().visual());
        assertThrows(UnsupportedOperationException.class, () -> attr.visual().hitDecals().clear());
    }

    /**
     * 测试线程验证按结果合并时材料与其他命中箱不受局部覆写影响。
     */
    @Test
    void hitBoxReplacesOnlyTheSpecifiedOutcomes() {
        var material = material("""
                {"penetrated":{"texture":"%s"},"blocked":{"texture":"%s","scale":1.25}}
                """.formatted(WOOD, SPLIT));
        var override = HitBoxAttr.OverwriteAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"visual":{"hit_decals":{"blocked":{"enabled":false},"ricochet":{"texture":"%s","stretch":2}}}}
                """.formatted(WOOD))).getOrThrow();
        var merged = HitBoxAttr.mergeWithOverwrite(material, override).visual();
        assertSame(material.visual().hitDecal(PENETRATED), merged.hitDecal(PENETRATED));
        assertFalse(merged.hitDecal(BLOCKED).enabled());
        assertEquals(1, merged.hitDecal(BLOCKED).scale());
        assertTrue(merged.hitDecal(RICOCHET).enabled());
        assertEquals(.5, merged.hitDecal(RICOCHET).height(RICOCHET, .1, .5), 1e-12);
        assertTrue(material.visual().hitDecal(BLOCKED).enabled());
        assertSame(material.visual().hitDecal(BLOCKED), material.visual().hitDecal(RICOCHET));
        assertFalse(material("{\"blocked\":{\"enabled\":false}}").visual().hitDecal(RICOCHET).enabled());
    }

    /**
     * 测试线程校验没有材料声明的命中箱可以独立配置图案。
     */
    @Test
    void defaultMaterialAlsoAllowsLocalMarksWithoutChangingArmor() {
        var box = HitBoxAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"type":"box","overwrite":{"visual":{"hit_decals":{"penetrated":{"texture":"%s"}}}}}
                """.formatted(WOOD))).getOrThrow();
        assertEquals(WOOD, box.hitDecal(PENETRATED).textureFor(PENETRATED, .1).toString());
        assertEquals(MaterialAttr.DEFAULT.armor(), box.getEffectiveMaterial().armor());
    }

    /** 测试线程保证两档纹理在材料装载时就符合子件挂入快照的长度上限。 */
    @Test
    void texturesMustFitTheSnapshot() {
        String prefix = "test:textures/decals/";
        String full = prefix + "a".repeat(HitDecalStyle.MAX_TEXTURE_LENGTH - prefix.length() - 4) + ".png";
        for (String key : new String[]{"texture", "large_texture"}) {
            String rule = "{\"blocked\":{\"" + key + "\":\"%s\"}}";
            assertTrue(material(rule.formatted(full)).visual().hitDecal(BLOCKED).enabled());
            rejectsInvalidStylesDuringMaterialDecode(rule.formatted("a" + full));
        }
    }

    /**
     * 测试线程验证结果名、数值范围、资源标识与未知字段的拒收边界。
     *
     * @param rules 一组无效的弹痕规则
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "null", "{\"bounced\":{}}", "{\"BLOCKED\":{}}", "{\"blocked\":42}",
            "{\"blocked\":{\"enabld\":false}}", "{\"blocked\":{\"texture\":null}}",
            "{\"blocked\":{\"enabled\":0}}", "{\"ricochet\":{\"scale\":true}}",
            "{\"penetrated\":null}", "{\"blocked\":{\"tint\":[255,255,255,255]}}",
            "{\"blocked\":{\"scale\":0}}", "{\"blocked\":{\"scale\":1e309}}",
            "{\"blocked\":{\"stretch\":-1}}", "{\"blocked\":{\"large_at\":1.26}}",
            "{\"blocked\":{\"large_at\":0}}", "{\"blocked\":{\"texture\":\"a:bad.png\"}}",
            "{\"blocked\":{\"texture\":\"textures/decals/a.png\"}}",
            "{\"blocked\":{\"texture\":\"a:textures/../x.png\"}}",
            "{\"blocked\":{\"large_texture\":\"a:textures/decals/t.dds\"}}",
            "{\"blocked\":{\"texture\":\"a:textures//bad.png\"}}", "{\"blocked\":{\"large_texture\":null}}",
            "{\"blocked\":{\"large_at\":null}}"
    })
    void rejectsInvalidStylesDuringMaterialDecode(String rules) {
        var json = JsonParser.parseString("{\"visual\":{\"hit_decals\":" + rules + "}}");
        var result = MaterialAttr.CODEC.parse(JsonOps.INSTANCE, json);
        assertTrue(result.error().isPresent(), () -> "应在装载期拒绝 " + rules);
        var override = HitBoxAttr.OverwriteAttr.CODEC.parse(JsonOps.INSTANCE, json);
        assertTrue(override.error().isPresent(), () -> "命中箱覆写应拒绝 " + rules);
    }
}
