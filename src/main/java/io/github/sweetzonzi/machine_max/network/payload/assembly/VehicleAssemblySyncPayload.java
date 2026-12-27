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
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.*;

/** 载具独有段。按根子件定位普通部件，挂入时逐件给出当前值，维修时只传清理标识。 */
public record VehicleAssemblySyncPayload(AssemblySync common, List<DataValue<?>> status,
                                         Map<Integer, List<HitDecal>> decals,
                                         Map<Integer, List<UUID>> cleared) implements CustomPacketPayload {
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

    public static VehicleAssemblySyncPayload snapshot(VehicleCore vehicle) {
        Map<Integer, List<HitDecal>> hits = new LinkedHashMap<>();
        for (var part : vehicle.partMap.values()) {
            if (part.assembly == vehicle && !part.rootSubPart.isRemoved) {
                hits.put(part.rootSubPart.getId(), part.getHitDecals());
            }
        }
        return new VehicleAssemblySyncPayload(AssemblySync.snapshot(vehicle),
                SyncedDataSnapshot.allValues(vehicle.getSyncedData()), hits, Map.of());
    }

    public static VehicleAssemblySyncPayload collectChanges(VehicleCore vehicle) {
        var dirty = vehicle.getSyncedData().packDirty();
        Map<Integer, List<UUID>> cleared = null;
        for (var part : vehicle.partMap.values()) {
            if (part.assembly != vehicle || part.rootSubPart.isRemoved) continue;
            var ids = part.drainClearedDecals();
            if (ids.isEmpty()) continue;
            if (cleared == null) cleared = new LinkedHashMap<>();
            cleared.put(part.rootSubPart.getId(), List.copyOf(ids));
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
            Map<Integer, List<UUID>> removed = new HashMap<>();
            for (int i = 0; i < count; i++) {
                int root = buffer.readVarInt();
                if (root < 0 || hits.containsKey(root) || removed.containsKey(root)) {
                    throw new DecoderException("Invalid decal root");
                }
                if (snapshot) {
                    hits.put(root, HitDecal.readList(buffer));
                } else {
                    int size = HitDecal.readCount(buffer);
                    var ids = new LinkedHashSet<UUID>();
                    for (int j = 0; j < size; j++) {
                        if (!ids.add(buffer.readUUID())) throw new DecoderException("Duplicate decal ID");
                    }
                    removed.put(root, List.copyOf(ids));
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
                payload.cleared.forEach((root, ids) -> {
                    buffer.writeVarInt(root);
                    buffer.writeVarInt(ids.size());
                    ids.forEach(buffer::writeUUID);
                });
            }
        }
    };

    @Override
    public @NotNull Type<VehicleAssemblySyncPayload> type() {
        return TYPE;
    }

    public static void handle(VehicleAssemblySyncPayload payload, IPayloadContext context) {
        var level = context.player().level();
        var vehicle = ObjectManager.getVehicle(level, payload.common.assemblyId());
        if (vehicle == null || vehicle.level != level || vehicle.isRemoved
                || !payload.common.applyTo(vehicle, vehicle.getSyncedData(), payload.status)) {
            MachineMax.LOGGER.warn("丢弃成员或归属不匹配的载具同步批次 {}", payload.common.assemblyId());
            return;
        }
        payload.decals.forEach((id, hits) -> {
            var part = resolveRoot(vehicle, id);
            if (part != null) part.syncHitDecals(hits);
        });
        payload.cleared.forEach((id, ids) -> {
            var part = resolveRoot(vehicle, id);
            if (part != null) part.removeHitDecals(ids);
        });
    }

    /**
     * 客户端主线程按根子件校验当前归属，忽略过期的外观更新。
     * @param vehicle 本包目标。
     * @param id 根子件运行时标识。
     * @return 对应的普通部件，失配时返回 null。
     */
    private static RegularPart resolveRoot(VehicleCore vehicle, int id) {
        return ObjectManager.getDestroyableObject(vehicle.level, id) instanceof SubPart sub && !sub.isRemoved
                && sub.part instanceof RegularPart part && part.rootSubPart == sub && part.assembly == vehicle
                && vehicle.partMap.get(part.uuid) == part ? part : null;
    }
}
