package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.SyncedDataSnapshot;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.syncher.SynchedEntityData.DataValue;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public record VehicleAssemblySyncPayload(AssemblySync common, List<DataValue<?>> status) implements CustomPacketPayload {
    public static final Type<VehicleAssemblySyncPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "vehicle_assembly_sync"));

    public VehicleAssemblySyncPayload {
        status = List.copyOf(status);
    }

    public static VehicleAssemblySyncPayload snapshot(VehicleCore vehicle) {
        return new VehicleAssemblySyncPayload(AssemblySync.snapshot(vehicle),
                SyncedDataSnapshot.allValues(vehicle.getSyncedData()));
    }

    public static VehicleAssemblySyncPayload collectChanges(VehicleCore vehicle) {
        var dirty = vehicle.getSyncedData().packDirty();
        return new VehicleAssemblySyncPayload(AssemblySync.collectChanges(vehicle), dirty == null ? List.of() : dirty);
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, VehicleAssemblySyncPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull VehicleAssemblySyncPayload decode(RegistryFriendlyByteBuf buffer) {
            return new VehicleAssemblySyncPayload(AssemblySync.STREAM_CODEC.decode(buffer), AssemblySync.readValues(buffer));
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, VehicleAssemblySyncPayload payload) {
            AssemblySync.STREAM_CODEC.encode(buffer, payload.common);
            AssemblySync.writeValues(buffer, payload.status);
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
        }
    }
}
