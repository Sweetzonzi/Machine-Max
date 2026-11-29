package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

public record ClientRequestVehicleDataPayload(
        ResourceKey<Level> dimension
) implements CustomPacketPayload {
    public static final Type<ClientRequestVehicleDataPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "client_request_level_vehicle_data_payload")
    );
    public static final StreamCodec<ByteBuf, ClientRequestVehicleDataPayload> STREAM_CODEC = StreamCodec.composite(
            ResourceKey.streamCodec(Registries.DIMENSION),
            ClientRequestVehicleDataPayload::dimension,
            ClientRequestVehicleDataPayload::new
    );

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * 服务端主线程：校验请求维度，再向玩家发送该维度的载具登记数据和活跃载具的运行状态。
     *
     * @param payload 换维后发起的载具数据请求
     * @param context 用于确认请求者及其当前维度的网络上下文
     */
    public static void handle(ClientRequestVehicleDataPayload payload, IPayloadContext context) {
        if (context.player() instanceof ServerPlayer player && payload.dimension.equals(player.level().dimension())) {
            ObjectManager.sendLevelVehicles(player);
        } else
            MachineMax.LOGGER.error("玩家{}客户端请求的维度{}与玩家所在维度{}不一致:", context.player().getName(), payload.dimension, context.player().level().dimension().location());
    }
}
