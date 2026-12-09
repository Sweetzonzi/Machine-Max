package io.github.sweetzonzi.machine_max.common.mech.projectile;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType.VisualProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VisualProperties#tracerLightNearRadius()} 的三条口径。
 *
 * <p>曳光的近场半径（光源自身的球半径）由内容给出，不由口径折算：口径只决定迎流面积与风阻
 * 截面积，弹体长度与它无关。字段缺省表示"取载体缺省值"，由消费方
 * {@code ProjectileTracerLightSource} 填 0.5 m。</p>
 */
class VisualPropertiesNearRadiusTest {

    @Test
    void absentFieldMeansCarrierDefault() {
        VisualProperties visual = parse(new JsonObject());

        assertTrue(visual.tracerLightNearRadius().isEmpty(), "缺省哨兵交给消费方给值");
    }

    @Test
    void explicitValueRoundTrips() {
        JsonObject json = new JsonObject();
        json.addProperty("tracer_light_near_radius", 0.25);

        assertEquals(0.25, parse(json).tracerLightNearRadius().orElseThrow(), 1e-9);
    }

    @Test
    void outOfRangeValueIsRejected() {
        JsonObject tooLarge = new JsonObject();
        tooLarge.addProperty("tracer_light_near_radius", 64.5);
        JsonObject negative = new JsonObject();
        negative.addProperty("tracer_light_near_radius", -0.1);
        JsonObject notFinite = new JsonObject();
        notFinite.addProperty("tracer_light_near_radius", Double.NaN);

        assertTrue(VisualProperties.CODEC.parse(JsonOps.INSTANCE, tooLarge).error().isPresent());
        assertTrue(VisualProperties.CODEC.parse(JsonOps.INSTANCE, negative).error().isPresent());
        assertTrue(VisualProperties.CODEC.parse(JsonOps.INSTANCE, notFinite).error().isPresent());
    }

    private static VisualProperties parse(JsonObject json) {
        return VisualProperties.CODEC.parse(JsonOps.INSTANCE, json).result().orElseThrow();
    }
}
