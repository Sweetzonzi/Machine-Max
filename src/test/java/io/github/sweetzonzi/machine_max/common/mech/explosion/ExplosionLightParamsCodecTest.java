package io.github.sweetzonzi.machine_max.common.mech.explosion;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExplosionLightParamsCodecTest {
    @Test
    void nearRadiusDefaultsAndRoundTripsIndependentlyOfRange() {
        JsonObject json = new JsonObject();
        json.addProperty("radius", 12.0);
        var defaults = ExplosionLightParams.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(.75f, defaults.nearRadius());
        json.addProperty("near_radius", 1.5);
        var light = ExplosionLightParams.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(12f, light.radius());
        assertEquals(1.5f, light.nearRadius());
        assertEquals(defaults.intensity(), light.intensity());
        JsonElement encoded = ExplosionLightParams.CODEC.encodeStart(JsonOps.INSTANCE, light).getOrThrow();
        assertEquals(json, encoded);
    }

    @Test
    void rejectsInvalidNearRadius() {
        for (float radius : new float[]{-1f, 0f, 65f, Float.NaN, Float.POSITIVE_INFINITY}) {
            JsonObject json = new JsonObject();
            json.addProperty("near_radius", radius);
            assertTrue(ExplosionLightParams.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent());
        }
    }
}
