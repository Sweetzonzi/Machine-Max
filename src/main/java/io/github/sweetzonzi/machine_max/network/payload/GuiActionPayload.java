package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.control.AbstractGuiAction;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiActionType;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiSliderAction;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiToggleAction;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

/**
 * 设备面板上行请求与下行状态。脉冲只上行，开关和滑条回传服务端确认的目标值。
 *
 * @param subPartId      受控子系统所属子零件的全局 ID
 * @param subsystemIndex 受控子系统在该子零件声明序中的位置
 * @param actionIndex    GUI 动作索引
 * @param actionType     动作类型
 * @param value          开关用 0 或 1，滑条使用实际量程单位，脉冲填 0
 * @param request        本动作的客户端请求序号，接管快照与脉冲为 0
 */
public record GuiActionPayload(
        int subPartId,
        int subsystemIndex,
        int actionIndex,
        GuiActionType actionType,
        float value,
        int request
) implements CustomPacketPayload {
    /**
     * 主线程冻结动作值，避免异步编码读到后续点击的状态。
     *
     * @param host 动作所属控制宿主
     * @param index 集合内动作索引
     * @param action 对应动作实例
     * @param request 请求或回执序号，接管快照与脉冲为 0
     */
    public GuiActionPayload(AbstractControllableSubsystem host, int index, AbstractGuiAction action, int request) {
        this(host.getWeaponHostSubPartId(), host.getWeaponHostSubsystemIndex(), index, action.type(),
                action instanceof GuiToggleAction toggle ? (toggle.isActive() ? 1f : 0f)
                        : action instanceof GuiSliderAction slider ? slider.getValue() : 0f, request);
    }

    public static final CustomPacketPayload.Type<GuiActionPayload> TYPE = new CustomPacketPayload.Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "gui_action_payload"));
    public static final StreamCodec<FriendlyByteBuf, GuiActionPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull GuiActionPayload decode(FriendlyByteBuf buf) {
            int subPartId = buf.readVarInt();
            int subsystemIndex = buf.readVarInt();
            int actionIndex = buf.readVarInt();
            GuiActionType actionType = GuiActionType.STREAM_CODEC.decode(buf);
            float value = buf.readFloat();
            return new GuiActionPayload(subPartId, subsystemIndex, actionIndex, actionType, value, buf.readVarInt());
        }

        @Override
        public void encode(FriendlyByteBuf buffer, @NotNull GuiActionPayload payload) {
            buffer.writeVarInt(payload.subPartId());
            buffer.writeVarInt(payload.subsystemIndex());
            buffer.writeVarInt(payload.actionIndex());
            GuiActionType.STREAM_CODEC.encode(buffer, payload.actionType());
            buffer.writeFloat(payload.value());
            buffer.writeVarInt(payload.request());
        }
    };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * 服务端主线程校验当前操作者，仅向请求方返回设备目标值。
     *
     * @param payload 请求及目标值
     * @param context 发送玩家上下文
     */
    public static void serverHandler(GuiActionPayload payload, IPayloadContext context) {
        DestroyableObject object = ObjectManager.getDestroyableObject(context.player().level(), payload.subPartId);
        if (!ObjectManager.canInteractWithObject(object) || !(object instanceof SubPart part)) return;
        if (!(part.subsystemAt(payload.subsystemIndex) instanceof AbstractControllableSubsystem host)
                || !AbstractControllableSubsystem.isControlledBy(host, context.player())) return;
        host.executeGuiAction(payload.actionIndex, payload.actionType, payload.value);
        var actions = host.getControlGroupSet().getGuiActions();
        if (payload.actionIndex < 0 || payload.actionIndex >= actions.size()) return;
        var action = actions.get(payload.actionIndex);
        if (action.type() != GuiActionType.PULSE) {
            context.reply(new GuiActionPayload(host, payload.actionIndex, action, payload.request));
        }
    }

    /**
     * 客户端主线程只更新面板状态。设备信号由服务端投递。
     *
     * @param payload 服务端确认的目标值
     * @param context 接收玩家上下文
     */
    public static void clientHandler(GuiActionPayload payload, IPayloadContext context) {
        DestroyableObject object = ObjectManager.getDestroyableObject(context.player().level(), payload.subPartId);
        if (!(object instanceof SubPart part)
                || !(part.subsystemAt(payload.subsystemIndex) instanceof AbstractControllableSubsystem host)) return;
        var actions = host.getControlGroupSet().getGuiActions();
        if (payload.actionIndex < 0 || payload.actionIndex >= actions.size()) return;
        var action = actions.get(payload.actionIndex);
        if (action.type() == payload.actionType) action.acceptTarget(payload.request, payload.value);
    }
}
