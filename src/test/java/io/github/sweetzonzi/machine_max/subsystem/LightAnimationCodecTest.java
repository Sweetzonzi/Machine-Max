package io.github.sweetzonzi.machine_max.subsystem;

import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LightAnimation;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LightingSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 灯光包络字段的静态属性编解码契约。
 *
 * <p>覆盖嵌套对象块的缺省值、全部子字段的解码与回写、越界与非有限数值的拒绝，以及全部第一方
 * 灯光型号定义都能经同一个 Codec 解出。这里验证的是作者 JSON 到静态属性的边界，不固定内容包中
 * 具体有哪些型号。</p>
 */
class LightAnimationCodecTest {

    /**
     * 用外层灯静态属性 Codec 解析一份带 intensity 的最小定义。
     *
     * @param animationField 顶层追加的 JSON 字段片段，空串表示整块省略
     * @return 解码结果，可能为错误
     */
    private static DataResult<LightingSubsystemStaticAttr> parseOuter(String animationField) {
        String separator = animationField.isEmpty() ? "" : ",";
        String json = "{\"type\":\"machine_max:light\",\"intensity\":4" + separator + animationField + "}";
        return LightingSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(json));
    }

    /**
     * 断言一份带指定动画块的灯定义被拒绝。结构或类型错误由 DFU 返回错误结果，范围与模式校验在
     * 构造器里抛出 {@link IllegalArgumentException}；两者都表示内容加载边界拒绝该配置。
     *
     * @param animationJson light_animation 对象或其非法类型
     */
    private static void assertRejected(String animationJson) {
        try {
            DataResult<LightingSubsystemStaticAttr> result = parseOuter("\"light_animation\":" + animationJson);
            assertTrue(result.error().isPresent(), "应当拒绝非法动画配置: " + animationJson);
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage(), "配置拒绝应说明原因: " + animationJson);
        }
    }

    @Test
    void omittedBlockDecodesToSteadyDefaults() {
        LightingSubsystemStaticAttr attr = parseOuter("").getOrThrow();
        LightAnimation animation = attr.getAnimation();
        assertNotNull(animation);
        assertEquals(LightAnimation.DEFAULT, animation);
        assertEquals(LightAnimation.Mode.STEADY, animation.mode());
        assertEquals(1.0f, animation.period());
        assertEquals(0.0f, animation.phase());
        assertEquals(0.0f, animation.minBrightness());
        assertEquals(1.0f, animation.maxBrightness());
        assertEquals(0.5f, animation.dutyCycle());
        assertEquals(1, animation.flashCount());
        assertEquals(0.0f, animation.flashGap());
        assertEquals(0.0f, animation.fadeInTime());
        assertEquals(0.0f, animation.fadeOutTime());
        assertEquals(1.0f, animation.activeFactor(0.0));
        assertEquals(1.0f, animation.activeFactor(123.456));
    }

    @Test
    void emptyObjectAlsoUsesEveryDefault() {
        LightAnimation animation = parseOuter("\"light_animation\":{}").getOrThrow().getAnimation();
        assertEquals(LightAnimation.DEFAULT, animation);
    }

    @Test
    void allNestedFieldsDecodeFromAuthorJson() {
        LightAnimation animation = parseOuter("""
                "light_animation":{
                  "mode":"PULSE",
                  "period":2.4,
                  "phase":0.25,
                  "min_brightness":0.15,
                  "max_brightness":0.85,
                  "duty_cycle":0.3,
                  "flash_count":2,
                  "flash_gap":0.06,
                  "fade_in_time":0.4,
                  "fade_out_time":0.6
                }
                """).getOrThrow().getAnimation();
        // 模式名解码不区分大小写，回写统一为小写枚举名。
        assertEquals(LightAnimation.Mode.PULSE, animation.mode());
        assertEquals(2.4f, animation.period());
        assertEquals(0.25f, animation.phase());
        assertEquals(0.15f, animation.minBrightness());
        assertEquals(0.85f, animation.maxBrightness());
        assertEquals(0.3f, animation.dutyCycle());
        assertEquals(2, animation.flashCount());
        assertEquals(0.06f, animation.flashGap());
        assertEquals(0.4f, animation.fadeInTime());
        assertEquals(0.6f, animation.fadeOutTime());
    }

    @Test
    void partialNestedObjectKeepsUnspecifiedDefaults() {
        LightAnimation animation = parseOuter("""
                "light_animation":{"mode":"blink","period":0.9,"duty_cycle":0.25}
                """).getOrThrow().getAnimation();
        assertEquals(LightAnimation.Mode.BLINK, animation.mode());
        assertEquals(0.9f, animation.period());
        assertEquals(0.25f, animation.dutyCycle());
        assertEquals(0.0f, animation.phase());
        assertEquals(0.0f, animation.minBrightness());
        assertEquals(1.0f, animation.maxBrightness());
        assertEquals(1, animation.flashCount());
        assertEquals(0.0f, animation.flashGap());
        assertEquals(0.0f, animation.fadeInTime());
        assertEquals(0.0f, animation.fadeOutTime());
    }

    @Test
    void nestedBlockRoundTripsThroughOuterCodec() {
        LightingSubsystemStaticAttr original = parseOuter("""
                "light_animation":{
                  "mode":"blink","period":1.2,"phase":0.333,
                  "min_brightness":0.0,"max_brightness":1.0,
                  "duty_cycle":0.04,"flash_count":2,"flash_gap":0.06,
                  "fade_in_time":0.0,"fade_out_time":0.2
                }
                """).getOrThrow();
        var encoded = LightingSubsystemStaticAttr.CODEC.codec()
                .encodeStart(JsonOps.INSTANCE, original).getOrThrow();
        var block = encoded.getAsJsonObject().getAsJsonObject("light_animation");
        assertNotNull(block, "编码结果应保留 light_animation 对象块");
        assertEquals("blink", block.get("mode").getAsString());
        assertEquals(1.2f, block.get("period").getAsFloat());
        assertEquals(2, block.get("flash_count").getAsInt());
        assertEquals(0.06f, block.get("flash_gap").getAsFloat());
        LightingSubsystemStaticAttr decoded = LightingSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, encoded).getOrThrow();
        assertEquals(original.getAnimation(), decoded.getAnimation());
    }

    @Test
    void invalidNestedValuesAreRejectedAtDecodeBoundary() {
        List<String> rejected = List.of(
                "{\"mode\":\"strobe\"}",
                "{\"period\":0}",
                "{\"period\":-1.5}",
                "{\"phase\":-0.01}",
                "{\"phase\":1.0}",
                "{\"min_brightness\":-0.01}",
                "{\"min_brightness\":1.01}",
                "{\"max_brightness\":-0.01}",
                "{\"max_brightness\":1.01}",
                "{\"min_brightness\":0.8,\"max_brightness\":0.2}",
                "{\"duty_cycle\":0.0}",
                "{\"duty_cycle\":-0.2}",
                "{\"duty_cycle\":1.01}",
                "{\"flash_count\":0}",
                "{\"flash_count\":-1}",
                "{\"flash_count\":17}",
                "{\"flash_gap\":-0.01}",
                "{\"period\":1.2,\"duty_cycle\":0.5,\"flash_count\":2,\"flash_gap\":0.06}",
                "{\"fade_in_time\":-0.01}",
                "{\"fade_out_time\":-0.01}",
                "{\"mode\":42}",
                "\"pulse\"",
                "[]"
        );
        for (String animationJson : rejected) {
            assertRejected(animationJson);
        }
    }

    @Test
    void invalidProgrammaticValuesAreRejected() {
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.PULSE, Float.NaN, 0f, 0f, 1f, 0.5f, 1, 0f, 0f, 0f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.PULSE, Float.POSITIVE_INFINITY, 0f, 0f, 1f, 0.5f, 1, 0f, 0f, 0f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.PULSE, 1f, Float.NaN, 0f, 1f, 0.5f, 1, 0f, 0f, 0f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.PULSE, 1f, 0f, Float.NaN, 1f, 0.5f, 1, 0f, 0f, 0f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.PULSE, 1f, 0f, 0f, Float.POSITIVE_INFINITY, 0.5f, 1, 0f, 0f, 0f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.BLINK, 1f, 0f, 0f, 1f, Float.NaN, 1, 0f, 0f, 0f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.BLINK, 1f, 0f, 0f, 1f, 0.1f, 2, Float.NaN, 0f, 0f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.STEADY, 1f, 0f, 0f, 1f, 0.5f, 1, Float.POSITIVE_INFINITY, 0f, 0.2f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.STEADY, 1f, 0f, 0f, 1f, 0.5f, 1, 0f, Float.POSITIVE_INFINITY, 0f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.STEADY, 1f, 0f, 0f, 1f, 0.5f, 1, 0f, 0f, Float.NaN));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(null, 1f, 0f, 0f, 1f, 0.5f, 1, 0f, 0f, 0f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.BLINK, 1f, 0f, 0f, 1f, 0.1f, 0, 0f, 0f, 0f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.BLINK, 1f, 0f, 0f, 1f, 0.1f, 17, 0f, 0f, 0f));
        assertThrows(IllegalArgumentException.class, () ->
                new LightAnimation(LightAnimation.Mode.BLINK, 1.2f, 0f, 0f, 1f, 0.5f, 2, 0.06f, 0f, 0f));
    }

    @Test
    void everyFirstPartyLightDefinitionDecodes() throws IOException {
        List<Path> definitions = ContentFiles.jsonInEveryNamespace("subsystems/light");
        assertFalse(definitions.isEmpty(), "应至少存在一份第一方灯光型号定义");
        for (Path definition : definitions) {
            var result = LightingSubsystemStaticAttr.CODEC.codec()
                    .parse(JsonOps.INSTANCE, ContentFiles.parse(definition));
            String where = ContentFiles.describe(definition);
            assertTrue(result.result().isPresent(), where + " 应可解码为灯静态属性");
            assertNotNull(result.getOrThrow().getAnimation(), where);
        }
    }
}
