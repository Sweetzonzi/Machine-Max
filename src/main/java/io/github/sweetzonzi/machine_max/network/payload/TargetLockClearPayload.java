package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITargetLockHost;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

/**
 * 请求清除指定宿主持有的目标锁定。
 *
 * @param subPartId 宿主所在子零件的运行时 ID
 * @param subsystemIndex 宿主在该子零件中的声明序号，从 0 起
 */
public record TargetLockClearPayload(int subPartId, int subsystemIndex) implements CustomPacketPayload {
    public static final Type<TargetLockClearPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "target_lock_clear"));
    public static final StreamCodec<RegistryFriendlyByteBuf, TargetLockClearPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, TargetLockClearPayload::subPartId,
            ByteBufCodecs.VAR_INT, TargetLockClearPayload::subsystemIndex,
            TargetLockClearPayload::new);

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * 服务端主线程只检查操作权，允许玩家在当前来源缺乏获取能力时主动清锁。
     *
     * @param payload 待清锁的宿主地址
     * @param context 提供发包玩家的网络上下文
     */
    public static void handle(TargetLockClearPayload payload, IPayloadContext context) {
        ITargetLockHost host = TargetLockPayload.controlledHost(context, payload.subPartId, payload.subsystemIndex);
        if (host != null) host.targetLock().clear();
    }
}
