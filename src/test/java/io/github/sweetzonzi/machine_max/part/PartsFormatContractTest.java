package io.github.sweetzonzi.machine_max.part;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.BlueprintMeta;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartData;
import io.github.sweetzonzi.machine_max.common.mech.part.data.SubPartData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.util.data.PosRotVelVel;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 零件映射的持久化契约。
 *
 * <p>{@code parts} 落成数组，数组位置就是零件安装序——顺序由容器承载，不需要额外的顺序字段。
 * 历史的对象形状（UUID → 零件）长期可读：对象键被忽略，身份取 DTO 的 {@code uuid}，键序不可靠
 * 因此按 UUID 字符串全序建立确定性基线。这组用例固定的是「顺序能穿过 JSON 与线格式往返、旧形状
 * 仍能被读入、重复身份被拒绝」，不固定任何具体内容包的零件构成。</p>
 */
class PartsFormatContractTest {

    /** 故意不是 UUID 升序：顺序若被重排，断言立刻失败。 */
    private static final List<String> INSTALL_ORDER = List.of(
            "00000000-0000-0000-0000-0000000000c3",
            "00000000-0000-0000-0000-00000000000a",
            "00000000-0000-0000-0000-0000000000b1"
    );

    private static RegularPartData part(String uuid) {
        SubPartData subPart = new SubPartData(1, 1f,
                new PosRotVelVel(new Vector3f(), new Quaternionf(), new Vector3f(), new Vector3f()),
                Map.of(), Map.of());
        return new RegularPartData(ResourceLocation.parse("test:part"), "part", uuid, "default",
                1f, 1f, 99999, false, false, 0, "default", Map.of("main", subPart), 0f);
    }

    private static VehicleData vehicle(List<String> order) {
        Map<String, RegularPartData> parts = new LinkedHashMap<>();
        for (String uuid : order) parts.put(uuid, part(uuid));
        return new VehicleData("ordered", UUID.randomUUID(), Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, 1f,
                parts, List.of(), List.of(), BlueprintMeta.EMPTY);
    }

    private static JsonObject encode(VehicleData data) {
        return VehicleData.CODEC.encodeStart(JsonOps.INSTANCE, data).getOrThrow().getAsJsonObject();
    }

    private static List<String> keyOrder(Map<String, RegularPartData> parts) {
        return new ArrayList<>(parts.keySet());
    }

    @Test
    void jsonWritesPartsAsArrayInInstallOrder() {
        JsonObject json = encode(vehicle(INSTALL_ORDER));
        JsonElement parts = json.get("parts");
        assertTrue(parts.isJsonArray(), "parts 必须落成数组");
        assertEquals(INSTALL_ORDER.size(), parts.getAsJsonArray().size());
        assertFalse(json.has("part_order"), "顺序由数组位置承载，不再写 part_order");
    }

    @Test
    void arrayRoundTripKeepsInstallOrder() {
        JsonObject json = encode(vehicle(INSTALL_ORDER));
        VehicleData decoded = VehicleData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(INSTALL_ORDER, keyOrder(decoded.parts));
    }

    @Test
    void legacyObjectShapeDecodesInUuidOrder() {
        JsonObject json = encode(vehicle(INSTALL_ORDER));
        JsonArray array = json.getAsJsonArray("parts");
        JsonObject legacy = new JsonObject();
        // 键序故意既不是安装序也不是 UUID 升序：反向加入
        for (int i = array.size() - 1; i >= 0; i--) {
            JsonObject part = array.get(i).getAsJsonObject();
            legacy.add(part.get("uuid").getAsString(), part);
        }
        json.remove("parts");
        json.add("parts", legacy);

        VehicleData decoded = VehicleData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        List<String> expected = new ArrayList<>(INSTALL_ORDER);
        Collections.sort(expected);
        assertEquals(expected, keyOrder(decoded.parts), "旧形状没有保存过安装序，只能按 UUID 全序给出确定性基线");
    }

    @Test
    void legacyObjectKeyIsIgnoredInFavourOfDtoUuid() {
        JsonObject json = encode(vehicle(INSTALL_ORDER));
        JsonArray array = json.getAsJsonArray("parts");
        JsonObject legacy = new JsonObject();
        int index = 0;
        for (JsonElement element : array) {
            JsonObject part = element.getAsJsonObject();
            // 键写成另外的 UUID：身份必须仍然取 DTO 自己的 uuid
            legacy.add("00000000-0000-0000-0000-00000000000" + index++, part);
        }
        json.remove("parts");
        json.add("parts", legacy);

        VehicleData decoded = VehicleData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        List<String> expected = new ArrayList<>(INSTALL_ORDER);
        Collections.sort(expected);
        assertEquals(expected, keyOrder(decoded.parts), "对象键只是 DTO uuid 的副本，不得成为第二份身份");
    }

    @Test
    void duplicatePartUuidIsRejected() {
        JsonObject json = encode(vehicle(INSTALL_ORDER));
        JsonArray array = json.getAsJsonArray("parts");
        array.add(array.get(0).deepCopy());
        assertTrue(VehicleData.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent(),
                "数组里出现重复的零件 uuid 时必须拒绝");
    }

    @Test
    void coordinateAndIdentityCopiesPreserveInstallOrder() {
        VehicleData data = vehicle(INSTALL_ORDER);
        List<VehicleData> copies = List.of(
                data.rebased(),
                data.normalized(),
                data.withNewName("renamed"),
                data.withNewUUID(UUID.randomUUID()),
                data.withMeta(BlueprintMeta.EMPTY)
        );
        for (VehicleData copy : copies) {
            assertEquals(INSTALL_ORDER, keyOrder(copy.parts));
        }
    }

    @Test
    void wireFormatKeepsInstallOrder() {
        VehicleData data = vehicle(INSTALL_ORDER);
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            VehicleData.STREAM_CODEC.encode(buffer, data);
            buffer.readerIndex(0);
            VehicleData decoded = VehicleData.STREAM_CODEC.decode(buffer);
            assertEquals(INSTALL_ORDER, keyOrder(decoded.parts));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test
    void respawnableCopiesResetSplitFragmentWhileLegacyMissingFieldDefaultsFalse() {
        Map<String, RegularPartData> parts = new LinkedHashMap<>();
        RegularPartData p = part("00000000-0000-0000-0000-000000000001");
        parts.put(p.uuid, p);
        VehicleData fragment = new VehicleData("fragment", UUID.randomUUID(), Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, 1f,
                parts, List.of(), List.of(), BlueprintMeta.EMPTY, true);

        assertFalse(fragment.rebased().isSplitFragment(), "收纳后的副本重新放置时是整车");
        assertFalse(fragment.normalized().isSplitFragment(), "蓝图副本重新放置时是整车");
        assertTrue(fragment.withNewName("renamed").isSplitFragment(), "仅改名的世界状态副本仍是残件");
        assertTrue(fragment.withMeta(BlueprintMeta.EMPTY).isSplitFragment(), "附加元信息不改变残件身份");

        JsonObject json = encode(fragment);
        assertTrue(VehicleData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().isSplitFragment());
        json.remove("split_fragment");
        assertFalse(VehicleData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().isSplitFragment(),
                "旧存档没有该字段时应按整车载入");
    }
}
