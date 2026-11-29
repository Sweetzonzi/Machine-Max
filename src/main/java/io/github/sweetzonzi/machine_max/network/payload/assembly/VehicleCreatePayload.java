package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

public record VehicleCreatePayload(
        ResourceKey<Level> dimension,
        VehicleData vehicle
) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<VehicleCreatePayload> TYPE = new CustomPacketPayload.Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "vehicle_create_payload")
    );
    public static final StreamCodec<? super RegistryFriendlyByteBuf, VehicleCreatePayload> STREAM_CODEC = StreamCodec.composite(
            ResourceKey.streamCodec(Registries.DIMENSION),
            VehicleCreatePayload::dimension,
            VehicleData.STREAM_CODEC,
            VehicleCreatePayload::vehicle,
            VehicleCreatePayload::new
    );

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * 客户端主线程：在收到登记数据的维度登记载具副本，不挂入物理世界。
     *
     * @param payload 载具结构和所属维度
     * @param context 用于确认接收者当前世界的网络上下文
     */
    public static void handle(VehicleCreatePayload payload, IPayloadContext context) {
        if(payload.dimension == context.player().level().dimension()){
            ObjectManager.registerClientVehicle(context.player().level(), payload.vehicle);
        } else MachineMax.LOGGER.error("从错误的维度收到载具创建请求: {}", payload.dimension);
    }
}
