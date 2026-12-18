package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

/** 请求座位锁定指定目标；服务端会按当前视点候选重新验证身份。 */
public record TargetLockPayload(TargetIdentity targetIdentity) implements CustomPacketPayload {
    public static final Type<TargetLockPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "target_lock"));

    public static final StreamCodec<RegistryFriendlyByteBuf, TargetLockPayload> STREAM_CODEC =
            TargetIdentity.STREAM_CODEC.map(TargetLockPayload::new, TargetLockPayload::targetIdentity);

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 主线程仅接受乘员当前控制且仍有效的座位发来的锁定请求；目标身份解析不到时忽略。 */
    public static void handle(TargetLockPayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }
        if (!(((IEntityMixin) player).machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat)) {
            return;
        }
        if (!seat.isTargetLockRequester(player)) return;
        Target target = payload.targetIdentity().resolve(player.level());
        if (target != null) seat.lockTarget(target);
    }
}
