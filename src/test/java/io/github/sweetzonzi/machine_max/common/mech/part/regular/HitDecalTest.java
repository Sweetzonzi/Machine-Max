package io.github.sweetzonzi.machine_max.common.mech.part.regular;

import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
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
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class HitDecalTest {
    private static HitDecal mark(int index) {
        return new HitDecal(new UUID(21, index), "main", new Vec3(.25, 2, -1), new Vec3(1, 0, 0),
                28, PenetrationResult.values()[index % 3], index % 2 == 0 ? "装甲_" + index : "");
    }

    private static RegularPartData saved(List<HitDecal> hits) {
        var p = RegularPartDataContractTest.data();
        return new RegularPartData(p.registryKey, p.name, p.uuid, p.variant, p.assemblingProgress,
                p.sharedDurabilityRatio, p.materialAssemblingProgress, p.assembling, p.destroyed, p.destroyTime,
                p.textureName, p.subParts, p.staleness, hits);
    }

    /**
     * 测试线程模拟内容包关闭某种弹痕。被过滤的项不应挤掉有效项，或占用相同的记录标识。
     */
    @Test
    void hiddenContactsDoNotReserveSlotsOrRepairOrder() {
        var hits = IntStream.range(0, HitDecal.LIMIT).mapToObj(HitDecalTest::mark).toList();
        var records = new ArrayList<>(hits);
        var h = hits.getFirst();
        records.addFirst(new HitDecal(h.id(), h.subPart(), h.pointLocal(), h.incomingLocal(),
                h.caliberMm(), h.result(), "hidden"));
        records.add(new HitDecal(UUID.randomUUID(), h.subPart(), h.pointLocal(), h.incomingLocal(),
                h.caliberMm(), h.result(), "hidden"));
        assertEquals(hits, HitDecal.validated(records, Set.of("main"), hit -> !hit.hitBoxKey().equals("hidden")));
    }

    @Test
    void diskAndRepositionPreserveLocalRecordsAndBlueprintExportIsNonDestructive() {
        var hits = List.of(mark(1), mark(2), mark(3));
        var part = saved(hits);
        var tag = RegularPartData.CODEC.encodeStart(NbtOps.INSTANCE, part).getOrThrow();
        assertEquals(hits, RegularPartData.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow().hitDecals);
        var vehicle = new VehicleData("test", UUID.randomUUID(), new Vec3(50, 20, 30), Vec3.ZERO, Vec3.ZERO,
                .3f, Map.of(part.uuid, part), List.of(), List.of(), BlueprintMeta.EMPTY);
        var packed = vehicle.rebased();
        assertEquals(hits, packed.parts.get(part.uuid).hitDecals);
        for (var copy : List.of(vehicle.normalized(), vehicle.withoutHitDecals(), packed.normalized())) {
            assertTrue(copy.parts.get(part.uuid).hitDecals.isEmpty());
            assertFalse(VehicleData.serializeToJsonString(copy).contains("hit_decals"));
        }
        assertEquals(vehicle.pos, vehicle.withoutHitDecals().pos);
        assertEquals(vehicle.hpRatio, vehicle.withoutHitDecals().hpRatio);
        assertEquals(hits, part.hitDecals);
        assertThrows(UnsupportedOperationException.class, () -> part.hitDecals.clear());
    }

    @Test
    void badEntriesDoNotEraseNeighborsOrConsumeCapacity() {
        var json = RegularPartData.CODEC.encodeStart(JsonOps.INSTANCE, saved(List.of(mark(1), mark(2)))).getOrThrow();
        var array = json.getAsJsonObject().getAsJsonArray("hit_decals");
        var first = array.get(0).getAsJsonObject();
        var duplicate = first.deepCopy();
        duplicate.addProperty("caliber_mm", 12);
        array.add(duplicate);
        array.add("bad");
        assertFalse(first.has("hit_box"));
        for (var invalid : List.of("  ", "x".repeat(HitDecal.NAME_LIMIT + 1))) {
            var broken = first.deepCopy();
            broken.addProperty("id", UUID.randomUUID().toString());
            broken.addProperty("hit_box", invalid);
            array.add(broken);
        }
        for (String field : List.of("sub_part", "id", "incoming_local", "caliber_mm", "result")) {
            var broken = first.deepCopy();
            broken.addProperty("id", UUID.randomUUID().toString());
            if (field.equals("caliber_mm")) broken.addProperty(field, -1);
            else if (field.equals("incoming_local")) broken.add(field, Vec3.CODEC.encodeStart(JsonOps.INSTANCE, Vec3.ZERO).getOrThrow());
            else broken.addProperty(field, "bad");
            array.add(broken);
        }
        assertEquals(List.of(mark(1), mark(2)), RegularPartData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().hitDecals);
        var overflow = new ArrayList<HitDecal>();
        for (int i = 0; i < HitDecal.LIMIT + 2; i++) overflow.add(mark(i));
        overflow.add(mark(0));
        assertEquals(overflow.subList(2, HitDecal.LIMIT + 2), saved(overflow).hitDecals);
        assertFalse(new HitDecal(UUID.randomUUID(), "main", new Vec3(Double.NaN, 0, 0),
                new Vec3(0, 1, 0), 30, PenetrationResult.BLOCKED).valid());
    }

    @Test
    void repairFollowsContactOrderWithinTheDurabilityPool() {
        var first = new HitDecal(UUID.randomUUID(), "door", Vec3.ZERO, new Vec3(1, 0, 0), 30, PenetrationResult.BLOCKED);
        var hits = List.of(first, mark(1), mark(2));
        assertEquals(List.of(first.id()), HitDecal.repairIds(hits, "main", true, false));
        assertEquals(List.of(first.id(), mark(1).id(), mark(2).id()), HitDecal.repairIds(hits, "main", true, true));
        assertEquals(List.of(mark(1).id()), HitDecal.repairIds(hits, "main", false, false));
        assertEquals(List.of(mark(1).id(), mark(2).id()), HitDecal.repairIds(hits, "main", false, true));
        assertTrue(HitDecal.repairIds(hits, "wheel", false, true).isEmpty());
    }

    /**
     * 测试线程按部件上限构造挂入快照和整批维修清单，检查多字节 VarInt 计数及紧随其后的命中包。
     * 末尾额外验证超限计数和重复标识会被拒收。
     */
    @Test
    void registrationSnapshotRemovalAndTerminalContactPreserveOrderAndFraming() {
        var hits = IntStream.range(2, HitDecal.LIMIT + 2).mapToObj(HitDecalTest::mark).toList();
        var part = saved(hits);
        var common = new AssemblySync(UUID.randomUUID(), List.of(new AssemblySync.Entry(6, List.of()),
                new AssemblySync.Entry(8, List.of())));
        var snapshot = new VehicleAssemblySyncPayload(common, List.of(), Map.of(6, hits, 8, List.of()), Map.of());
        var cleared = HitDecal.repairIds(hits, "main", true, true);
        assertEquals(hits.stream().map(HitDecal::id).toList(), cleared);
        var delta = new VehicleAssemblySyncPayload(common, List.of(), Map.of(), Map.of(6, cleared));
        assertThrows(IllegalArgumentException.class,
                () -> new VehicleAssemblySyncPayload(common, List.of(), snapshot.decals(), delta.cleared()));
        var h = hits.getLast();
        var segment = new ProjectilesHitPayload.Decal(h.id(), 8, h.pointLocal(), h.incomingLocal(), h.result(), "风挡左", mark(1).id());
        var impact = new ProjectilesHitPayload(List.of(
                new ProjectilesHitPayload.HitEntry(23, 2, 3, 4, 1, 0, 0, true, 0, 0, 0, null, 0, 0, 0, segment),
                new ProjectilesHitPayload.HitEntry(24, 3, 4, 5, 0, 1, 0, false, 3, 4, 5, null, 1, 2, 0)));
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            RegularPartData.STREAM_CODEC.encode(buf, part);
            VehicleAssemblySyncPayload.STREAM_CODEC.encode(buf, snapshot);
            VehicleAssemblySyncPayload.STREAM_CODEC.encode(buf, delta);
            ProjectilesHitPayload.STREAM_CODEC.encode(buf, impact);
            assertEquals(hits, RegularPartData.STREAM_CODEC.decode(buf).hitDecals);
            assertEquals(snapshot, VehicleAssemblySyncPayload.STREAM_CODEC.decode(buf));
            assertEquals(delta, VehicleAssemblySyncPayload.STREAM_CODEC.decode(buf));
            assertEquals(impact, ProjectilesHitPayload.STREAM_CODEC.decode(buf));
            assertFalse(buf.isReadable());
            buf.writeVarInt(HitDecal.LIMIT + 1);
            assertThrows(DecoderException.class, () -> HitDecal.readList(buf));
            HitDecal.writeList(buf, List.of(h, h));
            assertThrows(DecoderException.class, () -> HitDecal.readList(buf));
            buf.writeVarInt(Integer.MAX_VALUE);
            assertThrows(DecoderException.class, () -> ProjectilesHitPayload.STREAM_CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }
}
