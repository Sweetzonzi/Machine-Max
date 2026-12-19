package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.Map;
import java.util.UUID;

public record PartRemovePayload(
        UUID vehicleUUID,
        UUID partUUID,
        Map<UUID, UUID> spiltVehicles
) implements CustomPacketPayload {
    public static final Type<PartRemovePayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "part_remove_payload")
    );
    public static final StreamCodec<FriendlyByteBuf, PartRemovePayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull PartRemovePayload decode(@NotNull FriendlyByteBuf buffer) {
            UUID vehicleUUID = buffer.readUUID();
            UUID partUUID = buffer.readUUID();
            Map<UUID, UUID> splitVehicles = buffer.readMap(UUIDUtil.STREAM_CODEC, UUIDUtil.STREAM_CODEC);
            return new PartRemovePayload(vehicleUUID, partUUID, splitVehicles);
        }

        @Override
        public void encode(@NotNull FriendlyByteBuf buffer, @NotNull PartRemovePayload value) {
            buffer.writeUUID(value.vehicleUUID);
            buffer.writeUUID(value.partUUID);
            buffer.writeMap(value.spiltVehicles, UUIDUtil.STREAM_CODEC, UUIDUtil.STREAM_CODEC);
        }
    };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * 客户端主线程在后续运行包到达前完成拆件和分裂登记。
     *
     * @param payload 拆件身份与分裂结果
     * @param context 接收方的世界上下文
     */
    public static void handle(PartRemovePayload payload, IPayloadContext context) {
        VehicleCore vehicle = ObjectManager.getVehicle(context.player().level(), payload.vehicleUUID);
        if (vehicle == null || !ObjectManager.isVehicleRegistered(vehicle)) {
            MachineMax.LOGGER.warn("拆件通知找不到已登记载具 {}，部件 {}", payload.vehicleUUID, payload.partUUID);
            return;
        }
        vehicle.removePart(payload.partUUID, payload.spiltVehicles);
    }
}
