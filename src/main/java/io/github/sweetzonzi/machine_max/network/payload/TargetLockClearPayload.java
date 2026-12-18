package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

/** 请求清除乘员当前控制座位的目标锁定。 */
public record TargetLockClearPayload() implements CustomPacketPayload {
    public static final Type<TargetLockClearPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "target_lock_clear"));
    public static final TargetLockClearPayload INSTANCE = new TargetLockClearPayload();
    public static final StreamCodec<RegistryFriendlyByteBuf, TargetLockClearPayload> STREAM_CODEC =
            StreamCodec.unit(INSTANCE);

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 主线程只清除乘员当前控制且仍有效的座位的锁定状态。 */
    public static void handle(TargetLockClearPayload ignored, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }
        if (!(((IEntityMixin) player).machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat)) {
            return;
        }
        if (!seat.isTargetLockRequester(player)) return;
        seat.clearTargetLock();
    }
}
