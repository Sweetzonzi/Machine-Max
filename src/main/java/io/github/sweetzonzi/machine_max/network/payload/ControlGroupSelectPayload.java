package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.control.IWeaponControlHost;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

/**
 * 切组只指定索引，动作与设备目标值由两端各自的控制组集合持有。
 *
 * @param subPartId 子零件全局 ID
 * @param subsystemIndex 子系统声明序号
 * @param activeIndex 子组索引，-1 表示只使用基础组
 */
public record ControlGroupSelectPayload(int subPartId, int subsystemIndex, int activeIndex)
        implements CustomPacketPayload {
    public static final Type<ControlGroupSelectPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "control_group_select"));
    public static final StreamCodec<ByteBuf, ControlGroupSelectPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, ControlGroupSelectPayload::subPartId,
            ByteBufCodecs.VAR_INT, ControlGroupSelectPayload::subsystemIndex,
            ByteBufCodecs.VAR_INT, ControlGroupSelectPayload::activeIndex,
            ControlGroupSelectPayload::new);

    @Override
    public @NotNull Type<ControlGroupSelectPayload> type() {
        return TYPE;
    }

    /**
     * 服务端主线程仅接受当前操作者对有效子组的切换。
     *
     * @param payload 切组请求
     * @param context 发送玩家上下文
     */
    public static void serverHandler(ControlGroupSelectPayload payload, IPayloadContext context) {
        var object = ObjectManager.getDestroyableObject(context.player().level(), payload.subPartId);
        if (!ObjectManager.canInteractWithObject(object) || !(object instanceof SubPart part)) return;
        if (!(part.subsystemAt(payload.subsystemIndex) instanceof IWeaponControlHost host)
                || !host.isWeaponControlAuthorized(context.player())) return;
        var current = host.getControlGroupSet();
        var selected = current.withActiveIndex(payload.activeIndex);
        if (selected != current) host.setControlGroupSet(selected);
    }
}
