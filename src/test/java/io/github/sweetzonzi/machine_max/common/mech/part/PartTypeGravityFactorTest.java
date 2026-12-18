package io.github.sweetzonzi.machine_max.common.mech.part;

import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 部件类型重力倍率的缺省、原样保存与有限性约束。 */
class PartTypeGravityFactorTest {
    private static final class ProbeType extends AbstractPartType {
        ProbeType() {
            super(ResourceLocation.withDefaultNamespace("missingno"), true, 1, Map.of());
        }

        ProbeType(float gravityFactor) {
            super(ResourceLocation.withDefaultNamespace("missingno"), true, 1, gravityFactor, Map.of());
        }

        @Override
        public String kindId() {
            return "machine_max_test:gravity_probe";
        }
    }

    @Test
    void omittedFactorDefaultsToWorldGravity() {
        assertEquals(1.0f, new ProbeType().getGravityFactor());
    }

    @Test
    void finiteFactorIsKeptWithoutRangeClamping() {
        for (float value : new float[]{0f, 0.25f, 1f, 2f, 3.25f, 100f, -0.5f}) {
            assertEquals(value, new ProbeType(value).getGravityFactor());
            Float decoded = AbstractPartType.GRAVITY_FACTOR_CODEC
                    .parse(JsonOps.INSTANCE, new JsonPrimitive(value)).getOrThrow();
            assertEquals(value, decoded);
        }
    }

    @Test
    void nonFiniteFactorIsRejected() {
        assertThrows(PackContentException.class, () -> new ProbeType(Float.NaN));
        assertThrows(PackContentException.class, () -> new ProbeType(Float.POSITIVE_INFINITY));
        assertThrows(PackContentException.class, () -> new ProbeType(Float.NEGATIVE_INFINITY));
        assertTrue(AbstractPartType.GRAVITY_FACTOR_CODEC
                .parse(JsonOps.INSTANCE, new JsonPrimitive(Double.NaN)).error().isPresent());
    }
}
