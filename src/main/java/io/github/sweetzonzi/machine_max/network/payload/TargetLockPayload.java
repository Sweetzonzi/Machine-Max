package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITargetLockHost;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * 请求指定宿主锁定目标。地址只定位持锁子系统，获取能力和候选资格由服务端判定。
 *
 * @param subPartId 宿主所在子零件的运行时 ID
 * @param subsystemIndex 宿主在该子零件中的声明序号，从 0 起
 * @param targetIdentity 请求锁定的目标身份
 * @param onlyIfEmpty 自动获取时为真，服务端已有锁则丢弃迟到的请求
 */
public record TargetLockPayload(int subPartId, int subsystemIndex, TargetIdentity targetIdentity, boolean onlyIfEmpty)
        implements CustomPacketPayload {
    /** 指定目标的手动请求允许切换当前锁定。 */
    public TargetLockPayload(int subPartId, int subsystemIndex, TargetIdentity targetIdentity) {
        this(subPartId, subsystemIndex, targetIdentity, false);
    }

    public static final Type<TargetLockPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "target_lock"));

    public static final StreamCodec<RegistryFriendlyByteBuf, TargetLockPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, TargetLockPayload::subPartId,
            ByteBufCodecs.VAR_INT, TargetLockPayload::subsystemIndex,
            TargetIdentity.STREAM_CODEC, TargetLockPayload::targetIdentity,
            ByteBufCodecs.BOOL, TargetLockPayload::onlyIfEmpty,
            TargetLockPayload::new);

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * 服务端主线程将已授权的请求交给宿主，由其按当前获取源复核候选身份。
     *
     * @param payload 宿主地址和待锁定的目标身份
     * @param context 提供发包玩家的网络上下文
     */
    public static void handle(TargetLockPayload payload, IPayloadContext context) {
        ITargetLockHost host = controlledHost(context, payload.subPartId, payload.subsystemIndex);
        if (host != null) host.targetLock().lockTarget(payload.targetIdentity, payload.onlyIfEmpty);
    }

    /**
     * 锁定与清锁在服务端主线程共用同一寻址和授权规则。迟到的请求只允许送往包内指定的实例。
     *
     * @param context 提供发包玩家及所在世界的网络上下文
     * @param subPartId 宿主所在子零件的运行时 ID
     * @param subsystemIndex 该子零件中的子系统声明序号，从 0 起
     * @return 玩家有权操作的锁定宿主，地址无效、不可交互或权限不足时返回 {@code null}
     */
    @Nullable
    static ITargetLockHost controlledHost(IPayloadContext context, int subPartId, int subsystemIndex) {
        if (!(context.player() instanceof ServerPlayer player)
                || !(ObjectManager.getDestroyableObject(player.level(), subPartId) instanceof SubPart part)
                || !ObjectManager.canInteractWithObject(part)) return null;
        if (!(part.subsystemAt(subsystemIndex) instanceof ITargetLockHost host)) {
            MachineMax.LOGGER.debug("丢弃锁定操作，SubPart(id={}) 上序号 {} 未指向锁定宿主", subPartId, subsystemIndex);
            return null;
        }
        return host.isControlledBy(player) ? host : null;
    }
}
