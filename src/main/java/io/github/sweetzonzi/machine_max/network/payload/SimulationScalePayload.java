package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/**
 * 登录时在载具数据前下发服务端已生效的尺度。配置文件可在运行时被编辑，
 * 后加入的客户端也必须使用本次启动时冻结的值。
 * @param scale 服务端会话尺度
 */
public record SimulationScalePayload(SimulationScale scale) implements CustomPacketPayload {
    public static final Type<SimulationScalePayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "simulation_scale"));
    public static final StreamCodec<ByteBuf, SimulationScalePayload> STREAM_CODEC =
            ByteBufCodecs.FLOAT.map(value -> new SimulationScalePayload(new SimulationScale(value)),
                    payload -> payload.scale.compression());

    @Override
    public @NotNull Type<SimulationScalePayload> type() {
        return TYPE;
    }
}
