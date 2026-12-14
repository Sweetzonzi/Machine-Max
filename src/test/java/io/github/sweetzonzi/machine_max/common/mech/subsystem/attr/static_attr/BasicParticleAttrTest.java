package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 型号 JSON 的 {@code particles} 段：缺省为空、按数组解码为效果 id、条目数在解码期受限。
 */
class BasicParticleAttrTest {

    private static DataResult<BasicSubsystemStaticAttr> parse(String json) {
        return BasicSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString(json));
    }

    private static BasicSubsystemStaticAttr decode(String json) {
        DataResult<BasicSubsystemStaticAttr> result = parse(json);
        return result.result().orElseThrow(() -> new AssertionError(
                result.error().map(DataResult.Error::message).orElse("解码失败")));
    }

    @Test
    void defaultsToEmptyList() {
        BasicSubsystemStaticAttr attr = decode("{}");
        assertEquals(BasicSubsystemStaticAttr.BasicParticleAttr.DEFAULT, attr.getBasicAttr().particles());
        assertTrue(attr.getBasicAttr().particles().onDestroyed().isEmpty());
    }

    @Test
    void emptyObjectEqualsUnconfigured() {
        BasicSubsystemStaticAttr attr = decode("{\"particles\": {}}");
        assertTrue(attr.getBasicAttr().particles().onDestroyed().isEmpty());
    }

    @Test
    void decodesOnDestroyedArray() {
        BasicSubsystemStaticAttr attr = decode("""
                {"particles": {"on_destroyed":
                    ["machine_max:burning_smoke", "machine_max:blast_sparks"]}}
                """);
        assertEquals(
                List.of(ResourceLocation.parse("machine_max:burning_smoke"),
                        ResourceLocation.parse("machine_max:blast_sparks")),
                attr.getBasicAttr().particles().onDestroyed());
    }

    @Test
    void rejectsListBeyondCap() {
        String json = """
                {"particles": {"on_destroyed": ["machine_max:a", "machine_max:b", "machine_max:c",
                    "machine_max:d", "machine_max:e"]}}
                """;
        DataResult<BasicSubsystemStaticAttr> result = parse(json);
        assertTrue(result.result().isEmpty(), "条目数超过上限时应拒绝解码");
        String message = result.error().map(DataResult.Error::message).orElse("");
        assertTrue(message.contains("on_destroyed"), () -> "错误信息应点名字段，实际为: " + message);
    }
}
