package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleInterest;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleRoiManager;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.List;
import java.util.UUID;

/**
 * 客户端提交完整的视觉候选集合，空集合表示撤回。申请只控制运行状态下发。
 *
 * @param dimension 观察者当前维度
 * @param vehicles 按优先级排列的载具身份
 */
public record VehicleInterestPayload(ResourceKey<Level> dimension, List<UUID> vehicles) implements CustomPacketPayload {
    public static final Type<VehicleInterestPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "vehicle_interest"));
    public static final StreamCodec<ByteBuf, VehicleInterestPayload> STREAM_CODEC = StreamCodec.composite(
            ResourceKey.streamCodec(Registries.DIMENSION), VehicleInterestPayload::dimension,
            UUIDUtil.STREAM_CODEC.apply(ByteBufCodecs.list(VehicleInterest.MAX_REQUESTS)), VehicleInterestPayload::vehicles,
            VehicleInterestPayload::new);

    public VehicleInterestPayload {
        vehicles = List.copyOf(vehicles);
    }

    @Override
    public Type<VehicleInterestPayload> type() {
        return TYPE;
    }

    /**
     * 服务端主线程只接受当前玩家在本维度的申请。
     *
     * @param payload 本轮视觉候选
     * @param context 绑定实际发包者的连接上下文
     */
    public static void handle(VehicleInterestPayload payload, IPayloadContext context) {
        if (context.player() instanceof ServerPlayer player && player.level().dimension().equals(payload.dimension)) {
            VehicleRoiManager.request(player, payload.vehicles);
        }
    }
}
