package io.github.sweetzonzi.machine_max.common.worldgen;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 结构载具生成配置与区块待办条目的 Codec 往返与非法值拒绝（从 VehicleWorldgenGameTest 迁移）。
 */
class VehicleWorldgenCodecTest {

    @Test
    void spawnCodecsRoundTrip() {
        var input = JsonParser.parseString("""
                {"spawns":[
                  {"template":"machine_max:mini_ev","offset":[0,1,0],"yaw":0},
                  {"template":"machine_max:mini_ev","offset":[16,1,0],"yaw":45.5}
                ]}
                """);
        var processorCodec = VehicleSpawnProcessor.CODEC.codec();
        var processor = processorCodec.parse(JsonOps.INSTANCE, input).getOrThrow();
        assertEquals(input, processorCodec.encodeStart(JsonOps.INSTANCE, processor).getOrThrow(),
                "两个车位的 JSON 应能无损往返");

        for (var invalid : List.of("{\"spawns\":[]}", """
                {"spawns":[
                  {"template":"machine_max:mini_ev","offset":[0,1,0],"yaw":0},
                  {"template":"machine_max:mini_ev","offset":[0,1,0],"yaw":90}
                ]}
                """, """
                {"spawns":[{"template":"machine_max:mini_ev","offset":[0,1,0],"yaw":1e999}]}
                """, """
                {"spawns":[{"template":"machine_max:mini_ev","offset":[0,1.5,0],"yaw":0}]}
                """)) {
            assertTrue(processorCodec.parse(JsonOps.INSTANCE, JsonParser.parseString(invalid)).error().isPresent(),
                    "应拒绝无效的生成配置：" + invalid);
        }

        var template = ResourceLocation.parse("machine_max:mini_ev");
        var entries = List.of(
                new PendingVehicleSpawn(template, new BlockPos(-16, 75, 18), 135.5),
                new PendingVehicleSpawn(template, new BlockPos(-15, 76, 19), 0));
        var pendingCodec = PendingVehicleSpawn.CODEC.listOf();
        var saved = pendingCodec.encodeStart(NbtOps.INSTANCE, entries).getOrThrow();
        assertEquals(entries, pendingCodec.parse(NbtOps.INSTANCE, saved).getOrThrow(),
                "区块待办的模板、世界坐标和朝向应能随 NBT 往返");
    }
}
