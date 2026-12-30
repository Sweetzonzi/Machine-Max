package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.SyncedDataSnapshot;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.syncher.SynchedEntityData.DataValue;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleRoiManager;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.*;

/** 载具挂入快照按子件提供有序位姿，维修增量按子件提供队首清理数。 */
public record VehicleAssemblySyncPayload(AssemblySync common, List<DataValue<?>> status,
                                         Map<Integer, List<HitDecal>> decals,
                                         Map<Integer, Integer> cleared) implements CustomPacketPayload {
    public static final Type<VehicleAssemblySyncPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "vehicle_assembly_sync"));

    public VehicleAssemblySyncPayload {
        if (!decals.isEmpty() && !cleared.isEmpty()) {
            throw new IllegalArgumentException("Vehicle decal snapshot and repair delta are mutually exclusive");
        }
        status = List.copyOf(status);
        decals = Map.copyOf(decals);
        cleared = Map.copyOf(cleared);
    }

    /** 服务端主线程采集挂入快照，显式包含空队列，不消费维修操作。
     * @param vehicle 挂入的载具
     * @return 按子件寻址的完整状态
     */
    public static VehicleAssemblySyncPayload snapshot(VehicleCore vehicle) {
        Map<Integer, List<HitDecal>> hits = new LinkedHashMap<>();
        for (var part : vehicle.partMap.values()) if (part.assembly == vehicle) {
            for (var sub : part.subParts.values()) if (!sub.isRemoved) hits.put(sub.getId(), sub.getHitDecals());
        }
        return new VehicleAssemblySyncPayload(AssemblySync.snapshot(vehicle),
                SyncedDataSnapshot.allValues(vehicle.getSyncedData()), hits, Map.of());
    }

    /** 服务端主线程优先发出本部件已结算的维修，保证随后的命中不被误清。
     * @param vehicle 所属载具
     * @param part 即将追加命中的部件
     */
    public static void flushRepairs(VehicleCore vehicle, RegularPart part) {
        var removed = part.drainClearedDecals();
        if (removed.isEmpty()) return;
        VehicleRoiManager.sendRuntime((ServerLevel) vehicle.level, vehicle, new VehicleAssemblySyncPayload(
                new AssemblySync(vehicle.uuid, List.of()), List.of(), Map.of(), removed));
    }

    /** 服务端主线程收集车况与尚未发出的维修操作。
     * @param vehicle 目标车辆
     * @return 本轮运行增量
     */
    public static VehicleAssemblySyncPayload collectChanges(VehicleCore vehicle) {
        var dirty = vehicle.getSyncedData().packDirty();
        Map<Integer, Integer> cleared = null;
        for (var part : vehicle.partMap.values()) {
            if (part.assembly != vehicle || part.rootSubPart.isRemoved) continue;
            var removals = part.drainClearedDecals();
            if (removals.isEmpty()) continue;
            if (cleared == null) cleared = new LinkedHashMap<>();
            cleared.putAll(removals);
        }
        return new VehicleAssemblySyncPayload(AssemblySync.collectChanges(vehicle), dirty == null ? List.of() : dirty,
                Map.of(), cleared == null ? Map.of() : cleared);
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, VehicleAssemblySyncPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull VehicleAssemblySyncPayload decode(RegistryFriendlyByteBuf buffer) {
            var common = AssemblySync.STREAM_CODEC.decode(buffer);
            var status = AssemblySync.readValues(buffer);
            int header = buffer.readVarInt();
            boolean snapshot = (header & 1) != 0;
            int count = header >>> 1;
            if (count > buffer.readableBytes() / 2 || snapshot && count > common.entries().size()) {
                throw new DecoderException("Invalid vehicle decal batch size");
            }
            if (count == 0) return new VehicleAssemblySyncPayload(common, status, Map.of(), Map.of());
            Map<Integer, List<HitDecal>> hits = new HashMap<>();
            Map<Integer, Integer> removed = new HashMap<>();
            for (int i = 0; i < count; i++) {
                int id = buffer.readVarInt();
                if (id < 0 || hits.containsKey(id) || removed.containsKey(id)) {
                    throw new DecoderException("Invalid decal id");
                }
                if (snapshot) {
                    hits.put(id, HitDecal.readList(buffer));
                } else {
                    int size = HitDecal.readCount(buffer);
                    if (size == 0) throw new DecoderException("Empty decal removal");
                    removed.put(id, size);
                }
            }
            return new VehicleAssemblySyncPayload(common, status, hits, removed);
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, VehicleAssemblySyncPayload payload) {
            AssemblySync.STREAM_CODEC.encode(buffer, payload.common);
            AssemblySync.writeValues(buffer, payload.status);
            if (!payload.decals.isEmpty()) {
                buffer.writeVarInt(payload.decals.size() << 1 | 1);
                payload.decals.forEach((root, hits) -> {
                    buffer.writeVarInt(root);
                    HitDecal.writeList(buffer, hits);
                });
            } else {
                buffer.writeVarInt(payload.cleared.size() << 1);
                payload.cleared.forEach((id, count) -> {
                    buffer.writeVarInt(id);
                    buffer.writeVarInt(count);
                });
            }
        }
    };

    @Override
    public @NotNull Type<VehicleAssemblySyncPayload> type() {
        return TYPE;
    }

    /** 客户端主线程逐子件应用挂入或维修。单独的出队通知不改变位姿基线。
     * @param payload 下行数据
     * @param context 客户端连接
     */
    public static void handle(VehicleAssemblySyncPayload payload, IPayloadContext context) {
        var level = context.player().level();
        var vehicle = ObjectManager.getVehicle(level, payload.common.assemblyId());
        boolean repairOnly = !payload.cleared.isEmpty() && payload.status.isEmpty()
                && !payload.common.repeatPose() && payload.common.entries().isEmpty();
        if (vehicle == null || vehicle.level != level || vehicle.isRemoved
                || !repairOnly && !payload.common.applyTo(vehicle, vehicle.getSyncedData(), payload.status)) {
            MachineMax.LOGGER.warn("丢弃成员或归属不匹配的载具同步批次 {}", payload.common.assemblyId());
            return;
        }
        payload.decals.forEach((id, hits) -> {
            var sub = resolve(vehicle, id);
            if (sub != null) sub.syncHitDecals(hits);
        });
        payload.cleared.forEach((id, count) -> {
            var sub = resolve(vehicle, id);
            if (sub != null) sub.removeHitDecals(count);
        });
    }

    /** 客户端主线程校验当前子件归属。
     * @param vehicle 本包目标
     * @param id 子件运行时编号
     * @return 匹配的子件，失配时为空
     */
    private static SubPart resolve(VehicleCore vehicle, int id) {
        return ObjectManager.getDestroyableObject(vehicle.level, id) instanceof SubPart sub && !sub.isRemoved
                && sub.part instanceof RegularPart part && part.subParts.get(sub.name) == sub && part.assembly == vehicle
                && vehicle.partMap.get(part.uuid) == part ? sub : null;
    }
}
