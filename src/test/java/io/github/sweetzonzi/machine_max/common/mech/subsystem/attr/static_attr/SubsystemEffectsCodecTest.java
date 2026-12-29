package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.RecordBuilder;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import net.neoforged.bus.api.BusBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 型号通用声音、粒子和专属字段都在各自的顶层对象内往返。 */
class SubsystemEffectsCodecTest {
    private static final String SMOKE = "machine_max:burning_smoke";

    @BeforeAll
    static void registerBus() {
        MachineMax.REGISTER.register(BusBuilder.builder().build());
    }

    @ParameterizedTest
    @ValueSource(strings = {"basic", "basic_ai", "launcher", "camera", "sight", "fast_item_storage"})
    void independentEffectsWithSingleTopLevelKeys(String type) {
        for (int effects = 0; effects < 4; effects++) {
            boolean sound = (effects & 1) != 0;
            boolean smoke = (effects & 2) != 0;
            JsonObject model = new JsonObject();
            model.addProperty("type", "machine_max:" + type);
            if (type.equals("basic_ai")) model.add("observe", JsonParser.parseString("{\"scan_range\":16}"));
            if (type.equals("camera")) {
                model.add("targeting", JsonParser.parseString("{\"search_range\":400,\"lock_range\":250}"));
                model.addProperty("base_zoom", 2);
                model.addProperty("max_zoom", 6);
                model.addProperty("allow_cycle", false);
            }
            if (sound) model.add("sounds", JsonParser.parseString("""
                    {"on_destroyed":{"sound_id":"test:broken","range":24}}
                    """));
            if (smoke) model.add("particles", JsonParser.parseString("""
                    {"on_destroyed":["machine_max:burning_smoke"]}
                    """));
            JsonObject encoded = roundTrip(model);
            assertEquals(sound, encoded.has("sounds"));
            assertEquals(smoke, encoded.has("particles"));
            if (sound) assertEquals("test:broken", encoded.getAsJsonObject("sounds")
                    .getAsJsonObject("on_destroyed").get("sound_id").getAsString());
            if (smoke) assertEquals(model.get("particles"), encoded.get("particles"));
            if (type.equals("camera")) {
                assertEquals(250, encoded.getAsJsonObject("targeting").get("lock_range").getAsInt());
                assertEquals(2, encoded.get("base_zoom").getAsInt());
                assertFalse(encoded.get("allow_cycle").getAsBoolean());
            }
            if (type.equals("sight")) assertFalse(encoded.has("targeting"));
        }
    }

    @Test
    void engineModelsPreserveDeclaredFmodEventsAndDestroyedSmoke() throws IOException {
        for (var file : ContentFiles.jsonInEveryNamespace("subsystems/engine")) {
            var model = ContentFiles.json(file);
            if (!model.has("type") || !model.get("type").getAsString().equals("machine_max:engine")) continue;
            var encoded = roundTrip(model);
            if (model.has("sounds") && model.getAsJsonObject("sounds").has("fmod")) {
                assertEquals(model.getAsJsonObject("sounds").get("fmod"), encoded.getAsJsonObject("sounds").get("fmod"));
            }
            if (model.has("particles") && model.getAsJsonObject("particles").has("on_destroyed")
                    && !model.getAsJsonObject("particles").getAsJsonArray("on_destroyed").isEmpty()) {
                assertEquals(model.get("particles"), encoded.get("particles"));
            }
        }
    }

    @Test
    void externalTrackingWorksIndependentlyOfLocalTargeting() {
        var model = JsonParser.parseString("""
                {"type":"machine_max:camera","tracking_target_inputs":["remote"],
                 "scope_hud_layout":"test:hud","discovery_inputs":[]}
                """).getAsJsonObject();
        var encoded = roundTrip(model);
        assertFalse(encoded.has("targeting"));
        for (String key : List.of("tracking_target_inputs", "scope_hud_layout", "discovery_inputs")) {
            assertEquals(model.get(key), encoded.get(key));
        }
    }

    @Test
    void destroyedListIsBoundedAndImmutable() {
        var model = JsonParser.parseString("""
                {"type":"machine_max:basic","particles":{"on_destroyed":[]}}
                """).getAsJsonObject();
        var effects = model.getAsJsonObject("particles").getAsJsonArray("on_destroyed");
        for (int i = 0; i < 4; i++) effects.add(SMOKE);
        assertEquals(model.get("particles"), roundTrip(model).get("particles"));
        var decoded = (BasicSubsystemStaticAttr) AbstractSubsystemStaticAttr.CODEC.parse(JsonOps.INSTANCE, model).getOrThrow();
        assertThrows(UnsupportedOperationException.class, () -> decoded.getParticleAttr().onDestroyed().clear());
        effects.add(SMOKE);
        var error = AbstractSubsystemStaticAttr.CODEC.parse(JsonOps.INSTANCE, model).error().orElseThrow();
        assertTrue(error.message().contains("particles.on_destroyed"), error::message);
    }

    private static JsonObject roundTrip(JsonObject model) {
        var codec = AbstractSubsystemStaticAttr.CODEC;
        var attr = assertInstanceOf(BasicSubsystemStaticAttr.class, codec.parse(JsonOps.INSTANCE, model).getOrThrow());
        var encoded = codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow().getAsJsonObject();
        var restored = assertInstanceOf(BasicSubsystemStaticAttr.class, codec.parse(JsonOps.INSTANCE, encoded).getOrThrow());
        assertEquals(attr.getBasicAttr(), restored.getBasicAttr());
        assertEquals(attr.getParticleAttr(), restored.getParticleAttr());
        assertSame(attr.codec(), restored.codec());
        var keys = attr.codec().keys(JsonOps.INSTANCE).map(k -> k.getAsString()).toList();
        for (String name : List.of("sounds", "particles")) {
            assertTrue(keys.contains(name));
            assertEquals(encoded.has(name) ? 1 : 0, encoded.toString().split("\"" + name + "\":", -1).length - 1);
        }
        assertSingleWrite(attr);
        return encoded;
    }

    // MapCodec.keys 同时枚举读写端。直接观察编码器的每一次 append，防止 JsonObject 覆盖重复键。
    @SuppressWarnings("unchecked")
    private static <T extends BasicSubsystemStaticAttr> void assertSingleWrite(T attr) {
        var codec = (MapCodec<T>) attr.codec();
        codec.encode(attr, JsonOps.INSTANCE, new RecordBuilder.AbstractStringBuilder<JsonElement, JsonObject>(JsonOps.INSTANCE) {
            @Override
            protected JsonObject initBuilder() {
                return new JsonObject();
            }

            @Override
            protected JsonObject append(String key, JsonElement value, JsonObject result) {
                assertFalse(result.has(key), key);
                result.add(key, value);
                return result;
            }

            @Override
            protected DataResult<JsonElement> build(JsonObject result, JsonElement prefix) {
                return DataResult.success(result);
            }
        }).build(JsonOps.INSTANCE.empty()).getOrThrow();
    }
}
