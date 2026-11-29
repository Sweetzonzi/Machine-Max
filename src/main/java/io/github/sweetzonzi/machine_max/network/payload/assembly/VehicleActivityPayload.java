package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.UUID;

/**
 * 通知接收方挂入或摘除已登记的本地载具副本，不改变登记状态。
 *
 * @param dimension 副本所在的维度
 * @param vehicle 已登记载具的 UUID
 * @param active {@code true} 表示挂入，{@code false} 表示摘除
 */
public record VehicleActivityPayload(ResourceKey<Level> dimension, UUID vehicle, boolean active) implements CustomPacketPayload {
    public static final Type<VehicleActivityPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "vehicle_activity"));
    public static final StreamCodec<ByteBuf, VehicleActivityPayload> STREAM_CODEC = StreamCodec.composite(
            ResourceKey.streamCodec(Registries.DIMENSION), VehicleActivityPayload::dimension,
            UUIDUtil.STREAM_CODEC, VehicleActivityPayload::vehicle,
            ByteBufCodecs.BOOL, VehicleActivityPayload::active,
            VehicleActivityPayload::new);

    @Override
    public Type<VehicleActivityPayload> type() {
        return TYPE;
    }

    /**
     * 客户端主线程：仅当接收者位于载荷指定的维度时，请求本地副本摘挂。
     *
     * @param payload 服务端发出的摘挂通知
     * @param context 用于获取接收者当前世界的网络上下文
     */
    public static void handle(VehicleActivityPayload payload, IPayloadContext context) {
        Level level = context.player().level();
        if (level.dimension().equals(payload.dimension())) {
            ObjectManager.setClientVehicleActive(level, payload.vehicle(), payload.active());
        }
    }
}
