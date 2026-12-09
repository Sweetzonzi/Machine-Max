package io.github.sweetzonzi.machine_max.common.mech.explosion;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ExplosionLightParams} 的两条编码通路口径。
 *
 * <p>内容包的 JSON 只暴露作者该调的字段：近场半径 {@code near_radius} 是殉爆从截断半径推导出的量
 * （{@code r = max(0.75 m, R/4)}），只随起爆包走网络。因此 JSON 既不读它、也不写出它——
 * 写出一个解码时会被忽略的键，等于给作者一个假旋钮。</p>
 */
class ExplosionLightParamsCodecTest {

    @Test
    void jsonDoesNotReadTheDerivedNearRadius() {
        JsonObject json = new JsonObject();
        json.addProperty("radius", 12.0);
        json.addProperty("near_radius", 30.0);

        ExplosionLightParams light = ExplosionLightParams.CODEC
                .parse(JsonOps.INSTANCE, json).result().orElseThrow();

        assertEquals(12f, light.radius(), 1e-6f);
        assertEquals(ExplosionLightParams.DEFAULT_NEAR_RADIUS_M, light.nearRadius(), 0f);
    }

    @Test
    void jsonEncodingOmitsTheDerivedNearRadius() {
        // 每个字段都取与缺省不同的值：编码器会把等于缺省值的字段整条省略，
        // 用缺省值编码就证明不了"这个键不属于本 codec"
        ExplosionLightParams light =
                new ExplosionLightParams(true, 0xFFFFFF, 12f, 4f, 90f, 2f, 2f, 12);

        JsonElement encoded = ExplosionLightParams.CODEC
                .encodeStart(JsonOps.INSTANCE, light).result().orElseThrow();

        JsonObject encodedObject = encoded.getAsJsonObject();
        assertTrue(encodedObject.has("radius"), "其余字段照常写出");
        assertFalse(encodedObject.has("near_radius"),
                "推导量不进 JSON：内容包写它也读不到，写出它只会变成一个假旋钮");
    }
}
