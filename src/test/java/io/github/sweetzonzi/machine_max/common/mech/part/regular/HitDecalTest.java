package io.github.sweetzonzi.machine_max.common.mech.part.regular;

import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitDecalStyle;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.BlueprintMeta;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleAssemblySyncPayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesHitPayload;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class HitDecalTest {
    /** 测试线程构造方向固定、结果可区分的子件接触。
     * @param index 横坐标与结果索引
     * @return 已确定的局部投影位姿
     */
    private static HitDecal mark(int index) {
        return HitDecal.Contact.freeze(new Vec3(index, 2, -1), new Vec3(1, 0, 0), new Vec3(-1, 0, 0))
                .resolve(28, PenetrationResult.values()[index % 3], HitDecalStyle.DEFAULT);
    }

    /** 测试线程将队列归入夹具的主子件。
     * @param hits 按先后排列的接触
     * @return 用于存档和结构流的独立快照
     */
    private static RegularPartData saved(List<HitDecal> hits) {
        var p = RegularPartDataContractTest.data();
        return new RegularPartData(p.registryKey, p.name, p.uuid, p.variant, p.assemblingProgress,
                p.sharedDurabilityRatio, p.materialAssemblingProgress, p.assembling, p.destroyed, p.destroyTime,
                p.textureName, p.subParts, p.staleness, Map.of("main", hits));
    }

    /** 测试线程核对同资源多位姿、交错资源、相同命中以及收纳和蓝图隔离。 */
    @Test
    void diskAndRepositionPreserveLocalRecordsAndBlueprintExportIsNonDestructive() {
        var hits = List.of(mark(0), mark(1), mark(0), mark(2));
        var part = saved(hits);
        var groups = Map.of("main", hits);
        var tag = RegularPartData.CODEC.encodeStart(NbtOps.INSTANCE, part).getOrThrow();
        assertEquals(groups, RegularPartData.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow().hitDecals);
        var json = RegularPartData.CODEC.encodeStart(JsonOps.INSTANCE, part).getOrThrow();
        var group = json.getAsJsonObject().getAsJsonObject("hit_decals").getAsJsonObject("main");
        assertEquals(2, group.getAsJsonArray("resources").size());
        assertEquals(4, group.getAsJsonArray("poses").size());
        assertFalse(group.toString().contains("uuid"));
        assertFalse(group.toString().contains("caliber_mm"));
        assertEquals(groups, RegularPartData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().hitDecals);
        var vehicle = new VehicleData("test", UUID.randomUUID(), new Vec3(50, 20, 30), Vec3.ZERO, Vec3.ZERO,
                .3f, Map.of(part.uuid, part), List.of(), List.of(), BlueprintMeta.EMPTY);
        var packed = vehicle.rebased();
        assertEquals(groups, packed.parts.get(part.uuid).hitDecals);
        for (var copy : List.of(vehicle.normalized(), vehicle.withoutHitDecals(), packed.normalized())) {
            assertTrue(copy.parts.get(part.uuid).hitDecals.isEmpty());
            assertFalse(VehicleData.serializeToJsonString(copy).contains("hit_decals"));
        }
        assertEquals(vehicle.pos, vehicle.withoutHitDecals().pos);
        assertEquals(vehicle.hpRatio, vehicle.withoutHitDecals().hpRatio);
        assertEquals(groups, part.hitDecals);
        assertThrows(UnsupportedOperationException.class, () -> part.hitDecals.clear());
        assertThrows(UnsupportedOperationException.class, () -> part.hitDecals.get("main").clear());
    }

    /** 测试线程验证损坏的位姿和失效子件不会挤掉合法邻项。 */
    @Test
    void badEntriesDoNotEraseNeighborsOrConsumeCapacity() {
        var json = RegularPartData.CODEC.encodeStart(JsonOps.INSTANCE, saved(List.of(mark(1), mark(2)))).getOrThrow();
        var groups = json.getAsJsonObject().getAsJsonObject("hit_decals");
        groups.add("missing", groups.get("main").deepCopy());
        var array = groups.getAsJsonObject("main").getAsJsonArray("poses");
        var first = array.get(0).getAsJsonObject();
        array.add("bad");
        for (String field : List.of("resource", "width", "height", "incoming")) {
            var broken = first.deepCopy();
            if (field.equals("incoming")) broken.add(field, Vec3.CODEC.encodeStart(JsonOps.INSTANCE, Vec3.ZERO).getOrThrow());
            else broken.addProperty(field, -1);
            array.add(broken);
        }
        assertEquals(Map.of("main", List.of(mark(1), mark(2))), RegularPartData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().hitDecals);
        var overflow = IntStream.range(0, 66).mapToObj(HitDecalTest::mark).toList();
        assertEquals(overflow.subList(2, 66), saved(overflow).hitDecals.get("main"));
        assertNull(HitDecal.Contact.freeze(new Vec3(Double.NaN, 0, 0), new Vec3(1, 0, 0), new Vec3(0, 1, 0)));
        assertNull(HitDecal.Contact.freeze(Vec3.ZERO, Vec3.ZERO, new Vec3(0, 1, 0)));
    }

    /** 测试线程验证 P6 列表按子件读取，畸形与重复 UUID 不参与容量计算。 */
    @Test
    void legacyContactsRetainNewestValidEntriesWithinEachChild() {
        var json = RegularPartData.CODEC.encodeStart(JsonOps.INSTANCE, saved(List.of())).getOrThrow().getAsJsonObject();
        var array = new com.google.gson.JsonArray();
        json.add("hit_decals", array);
        for (int i = 0; i < 66; i++) {
            var record = new com.google.gson.JsonObject();
            record.addProperty("id", new UUID(21, i).toString());
            record.addProperty("sub_part", "main");
            record.add("point_local", Vec3.CODEC.encodeStart(JsonOps.INSTANCE, new Vec3(i, 0, 0)).getOrThrow());
            record.add("incoming_local", Vec3.CODEC.encodeStart(JsonOps.INSTANCE, new Vec3(1, 0, 0)).getOrThrow());
            record.addProperty("caliber_mm", 30);
            record.addProperty("result", "BLOCKED");
            array.add(record);
        }
        array.add(array.get(0).deepCopy());
        array.add("bad");
        for (String field : List.of("sub_part", "id", "incoming_local", "caliber_mm", "result")) {
            var broken = array.get(0).getAsJsonObject().deepCopy();
            broken.addProperty("id", UUID.randomUUID().toString());
            if (field.equals("caliber_mm")) broken.addProperty(field, -1);
            else if (field.equals("incoming_local")) broken.add(field, Vec3.CODEC.encodeStart(JsonOps.INSTANCE, Vec3.ZERO).getOrThrow());
            else broken.addProperty(field, "bad");
            array.add(broken);
        }
        var groups = RegularPartData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().hitDecals;
        assertEquals(Set.of("main"), groups.keySet());
        assertEquals(64, groups.get("main").size());
        assertEquals(2, ((HitDecal.Pose) groups.get("main").getFirst()).pointLocal().x);
        assertEquals(65, ((HitDecal.Pose) groups.get("main").getLast()).pointLocal().x);
    }

    /** 测试线程验证材料倍率、分档、禁用拉伸以及同图不同尺寸的有序持久化。 */
    @Test
    void scaledMaterialPersistsOnlySelectedTextureAndPose() {
        var small = ResourceLocation.parse("test:textures/decals/small.png");
        var large = ResourceLocation.parse("test:textures/decals/large.png");
        var style = new HitDecalStyle(true, Optional.of(small), Optional.of(large), .21, 1.75, 0);
        var contact = HitDecal.Contact.freeze(Vec3.ZERO, new Vec3(1, 2, 3), new Vec3(0, 0, -1));
        var a = contact.resolve(30, PenetrationResult.PENETRATED, style);
        var b = contact.resolve(25, PenetrationResult.PENETRATED, style);
        var c = contact.resolve(200, PenetrationResult.RICOCHET, style);
        assertEquals(large, a.texture());
        assertEquals(small, b.texture());
        assertEquals(large, c.texture());
        assertTrue(c.width() > .52 && c.valid());
        assertEquals(c.width(), c.height());
        List<HitDecal> hits = List.of(a, b, c);
        var json = RegularPartData.CODEC.encodeStart(JsonOps.INSTANCE, saved(hits)).getOrThrow();
        var group = json.getAsJsonObject().getAsJsonObject("hit_decals").getAsJsonObject("main");
        assertEquals(2, group.getAsJsonArray("resources").size());
        assertFalse(group.toString().contains("hit_box"));
        assertFalse(group.toString().contains("tint"));
        assertEquals(hits, RegularPartData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().hitDecals.get("main"));
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            HitDecal.writeList(buf, hits);
            assertEquals(hits, HitDecal.readList(buf));
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }
    }

    /** 测试线程对照负数舍入到零和斜向入射时的实时记录、落盘与挂入快照。 */
    @Test
    void obliqueHitResolvesIdenticallyFromEventSaveAndSnapshot() {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            var direction = new Vec3(-3, 4, -8);
            var normal = new Vec3(1, -2, 5);
            for (double x : new double[] {-.0003, 32767 / 1024d, -32, 400.375}) {
                var contact = HitDecal.Contact.freeze(new Vec3(x, -.00001, .23456), direction, normal);
                var hit = contact.resolve(55, PenetrationResult.RICOCHET, HitDecalStyle.DEFAULT);
                contact.write(buf);
                assertEquals(hit, HitDecal.Contact.read(buf).resolve(55, PenetrationResult.RICOCHET, HitDecalStyle.DEFAULT));
                HitDecal.writeList(buf, List.of(hit));
                assertEquals(List.of(hit), HitDecal.readList(buf));
                var saved = saved(List.of(hit));
                var tag = RegularPartData.CODEC.encodeStart(NbtOps.INSTANCE, saved).getOrThrow();
                assertEquals(saved.hitDecals, RegularPartData.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow().hitDecals);
            }
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }
    }

    /** 测试线程连续读写结构、子件快照、维修和弹道，验证包边界与 64 条上限。 */
    @Test
    void registrationSnapshotRemovalAndTerminalContactPreserveOrderAndFraming() {
        var hits = IntStream.range(2, 66).mapToObj(HitDecalTest::mark).toList();
        var part = saved(hits);
        var common = new AssemblySync(UUID.randomUUID(), List.of(new AssemblySync.Entry(6, List.of()),
                new AssemblySync.Entry(8, List.of())));
        var snapshot = new VehicleAssemblySyncPayload(common, List.of(), Map.of(6, hits, 8, List.of()), Map.of());
        var delta = new VehicleAssemblySyncPayload(common, List.of(), Map.of(), Map.of(6, 64, 8, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new VehicleAssemblySyncPayload(common, List.of(), snapshot.decals(), delta.cleared()));
        var impact = new ProjectilesHitPayload(List.of(
                new ProjectilesHitPayload.HitEntry(23, 2, 3, 4, 1, 0, 0, true, 0, 0, 0, null, 0, 0, 0),
                new ProjectilesHitPayload.HitEntry(24, 3, 4, 5, 0, 1, 0, false, 3, 4, 5, null, 1, 2, 0)));
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            RegularPartData.STREAM_CODEC.encode(buf, part);
            int length = buf.readableBytes();
            assertTrue(RegularPartData.STREAM_CODEC.decode(buf).hitDecals.isEmpty());
            RegularPartData.STREAM_CODEC.encode(buf, saved(List.of()));
            assertEquals(length, buf.readableBytes());
            VehicleAssemblySyncPayload.STREAM_CODEC.encode(buf, snapshot);
            VehicleAssemblySyncPayload.STREAM_CODEC.encode(buf, delta);
            ProjectilesHitPayload.STREAM_CODEC.encode(buf, impact);
            assertTrue(RegularPartData.STREAM_CODEC.decode(buf).hitDecals.isEmpty());
            assertEquals(snapshot, VehicleAssemblySyncPayload.STREAM_CODEC.decode(buf));
            assertEquals(delta, VehicleAssemblySyncPayload.STREAM_CODEC.decode(buf));
            assertEquals(impact, ProjectilesHitPayload.STREAM_CODEC.decode(buf));
            assertFalse(buf.isReadable());
            buf.writeVarInt(65);
            assertThrows(DecoderException.class, () -> HitDecal.readList(buf));
            buf.writeVarInt(1).writeVarInt(1).writeUtf("test:mark").writeByte(1);
            assertThrows(DecoderException.class, () -> HitDecal.readList(buf));
            buf.writeVarInt(Integer.MAX_VALUE);
            assertThrows(DecoderException.class, () -> ProjectilesHitPayload.STREAM_CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }
}
