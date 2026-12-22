package io.github.sweetzonzi.machine_max.common.mech;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CarControllerSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.EngineSubsystemStaticAttr.EngineSoundAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.GearboxSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LauncherSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LauncherSubsystemStaticAttr.LauncherSoundAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.MotorbikeControllerSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TrackControllerSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import net.neoforged.bus.api.BusBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** 子系统具名 FMOD 事件的路径校验、空事件组拒绝与内容包解码冒烟。 */
class FmodSoundAttrTest {
    @BeforeAll
    static void registerBus() {
        MachineMax.REGISTER.register(BusBuilder.builder().build());
    }

    @Test
    void rejectsInvalidStudioPathAndEmptyEventGroup() {
        assertTrue(LauncherSoundAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                { "fmod": { "bank": "test:firing", "fire": "event:/" } }
                """)).error().isPresent());
        assertTrue(EngineSoundAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                { "fmod": { "bank": "test:engine" } }
                """)).error().isPresent());
        assertTrue(EngineSoundAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                { "fmod": { "bank": "test:engine", "start": "event:/start" } }
                """)).error().isEmpty());
    }

    @Test
    void configuredOperationSoundsDecodeWithTheirSubsystemCodec() throws Exception {
        try (var paths = Files.walk(ContentFiles.PACKS)) {
            for (var path : paths.filter(Files::isRegularFile)
                    .filter(file -> file.toString().endsWith(".json"))
                    .filter(file -> file.toString().replace('\\', '/').contains("/subsystems/"))
                    .filter(file -> !file.toString().replace('\\', '/').contains("/docs/")).toList()) {
                var input = ContentFiles.json(path);
                if (!input.has("type")) continue;
                var codec = switch (input.get("type").getAsString()) {
                    case "machine_max:launcher" -> LauncherSubsystemStaticAttr.CODEC.codec();
                    case "machine_max:gearbox" -> GearboxSubsystemStaticAttr.CODEC.codec();
                    case "machine_max:car_controller" -> CarControllerSubsystemStaticAttr.CODEC.codec();
                    case "machine_max:motorbike_controller" -> MotorbikeControllerSubsystemStaticAttr.CODEC.codec();
                    case "machine_max:track_controller" -> TrackControllerSubsystemStaticAttr.CODEC.codec();
                    default -> null;
                };
                if (codec == null) continue;
                var result = codec.parse(JsonOps.INSTANCE, input);
                assertTrue(result.error().isEmpty(), () -> ContentFiles.describe(path) + ": " + result.error());
            }
        }
    }
}
