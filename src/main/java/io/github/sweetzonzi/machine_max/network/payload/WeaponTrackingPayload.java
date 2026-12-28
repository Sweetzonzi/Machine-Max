package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.control.IWeaponControlHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITargetLockHost;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

/**
 * 请求切换指定宿主的武器跟踪许可。由服务端逐次翻转，连续按键不依赖上一份下行。
 *
 * @param subPartId 宿主所在子零件的运行时 ID
 * @param subsystemIndex 宿主在该子零件中的声明序号，从 0 起
 */
public record WeaponTrackingPayload(int subPartId, int subsystemIndex) implements CustomPacketPayload {
    public static final Type<WeaponTrackingPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "weapon_tracking"));
    public static final StreamCodec<RegistryFriendlyByteBuf, WeaponTrackingPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, WeaponTrackingPayload::subPartId,
            ByteBufCodecs.VAR_INT, WeaponTrackingPayload::subsystemIndex,
            WeaponTrackingPayload::new);

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * 服务端主线程核对持锁和武器操作权，切换结果由宿主同步给观察者。
     *
     * @param payload 武器宿主地址
     * @param context 提供发包玩家的网络上下文
     */
    public static void handle(WeaponTrackingPayload payload, IPayloadContext context) {
        ITargetLockHost host = TargetLockPayload.controlledHost(context, payload.subPartId, payload.subsystemIndex);
        if (host instanceof IWeaponControlHost weapons && weapons.isWeaponControlAuthorized(context.player())) {
            weapons.setWeaponTrackingEnabled(!weapons.isWeaponTrackingEnabled());
            context.player().displayClientMessage(CommonComponents.optionStatus(
                    MMLanguageRegistry.KEY_GENERAL_WEAPON_TRACKING.translated(), weapons.isWeaponTrackingEnabled()), true);
        }
    }
}
