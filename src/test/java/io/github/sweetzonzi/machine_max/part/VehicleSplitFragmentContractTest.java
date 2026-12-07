package io.github.sweetzonzi.machine_max.part;

import com.google.gson.JsonObject;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.BlueprintMeta;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.RegularPartData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.SubPartData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.util.data.PosRotVelVel;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 分裂残件标记的持久化与副本契约。
 *
 * <p>残件身份要跟世界存档和网络同步走，否则重进世界后同一块残骸又会被当成整车；
 * 但收纳、抄录蓝图等会重新放置的副本必须是整车，否则从物品放出来的载具会被永久当成
 * 残件，打掉也不记整车摧毁。这组用例固定这两条方向，不依赖任何具体内容包。</p>
 */
class VehicleSplitFragmentContractTest {

    private static RegularPartData part(String uuid) {
        SubPartData subPart = new SubPartData(1, 1f,
                new PosRotVelVel(new Vector3f(), new Quaternionf(), new Vector3f(), new Vector3f()),
                Map.of(), Map.of());
        return new RegularPartData(ResourceLocation.parse("test:part"), "part", uuid, "default",
                1f, 1f, 99999, false, false, 0, "default", Map.of("main", subPart), 0f);
    }

    private static VehicleData vehicle(boolean splitFragment) {
        RegularPartData part = part("00000000-0000-0000-0000-000000000001");
        Map<String, RegularPartData> parts = new LinkedHashMap<>();
        parts.put(part.uuid, part);
        return new VehicleData("fragment", UUID.randomUUID(), Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, 1f,
                parts, List.of(), List.of(), BlueprintMeta.EMPTY, splitFragment);
    }

    private static JsonObject encode(VehicleData data) {
        return VehicleData.CODEC.encodeStart(JsonOps.INSTANCE, data).getOrThrow().getAsJsonObject();
    }

    @Test
    void jsonRoundTripKeepsSplitFragment() {
        JsonObject json = encode(vehicle(true));
        assertTrue(json.get("split_fragment").getAsBoolean(), "残件标记应写进 JSON");
        assertTrue(VehicleData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().isSplitFragment(),
                "重进世界后残件仍是残件");
    }

    @Test
    void missingFieldMeansWholeVehicle() {
        JsonObject json = encode(vehicle(true));
        json.remove("split_fragment");
        assertFalse(VehicleData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().isSplitFragment(),
                "旧存档没有该字段时应按整车载入");
    }

    @Test
    void respawnableCopiesAreWholeVehicles() {
        VehicleData fragment = vehicle(true);
        assertFalse(fragment.rebased().isSplitFragment(), "收纳后的副本重新放置时是整车");
        assertFalse(fragment.normalized().isSplitFragment(), "蓝图副本重新放置时是整车");
        assertTrue(fragment.withNewName("renamed").isSplitFragment(), "仅改名的世界状态副本仍是残件");
        assertTrue(fragment.withMeta(BlueprintMeta.EMPTY).isSplitFragment(), "附加元信息不改变残件身份");
    }

    @Test
    void wireFormatKeepsSplitFragment() {
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            VehicleData.STREAM_CODEC.encode(buffer, vehicle(true));
            buffer.readerIndex(0);
            VehicleData decoded = VehicleData.STREAM_CODEC.decode(buffer);
            assertTrue(decoded.isSplitFragment(), "客户端副本要能读到与业务无关的残件标记");
            assertEquals(0, buffer.readableBytes(), "解码应消费整个载具数据");
        } finally {
            buffer.release();
        }
    }
}
