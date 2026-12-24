package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

/**
 * 运行期武器激活选择同步包（双向）。
 *
 * <p>客户端松开快切键时上行提交第二层激活子集与可选切弹指令（不重传 {@link ControlGroupSetEditPayload}）；
 * 服务端按第一层候选权限校验落态并执行切弹，随后向请求玩家回发权威选态，确保双端 HUD 与视点一致。</p>
 *
 * @param subPartId      受控子系统所属子零件全局 ID
 * @param subsystemIndex 受控子系统声明序序号
 * @param snapshot       运行期武器激活选择与切弹快照
 */
public record WeaponSelectionPayload(
        int subPartId,
        int subsystemIndex,
        ActiveWeaponSelection.WireSnapshot snapshot
) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<WeaponSelectionPayload> TYPE = new CustomPacketPayload.Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "weapon_selection_payload")
    );

    public static final StreamCodec<FriendlyByteBuf, WeaponSelectionPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull WeaponSelectionPayload decode(@NotNull FriendlyByteBuf buf) {
            int subPartId = buf.readVarInt();
            int subsystemIndex = buf.readVarInt();
            ActiveWeaponSelection.WireSnapshot snapshot = ActiveWeaponSelection.WireSnapshot.STREAM_CODEC.decode(buf);
            return new WeaponSelectionPayload(subPartId, subsystemIndex, snapshot);
        }

        @Override
        public void encode(@NotNull FriendlyByteBuf buf, @NotNull WeaponSelectionPayload payload) {
            buf.writeVarInt(payload.subPartId());
            buf.writeVarInt(payload.subsystemIndex());
            ActiveWeaponSelection.WireSnapshot.STREAM_CODEC.encode(buf, payload.snapshot());
        }
    };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void serverHandler(final WeaponSelectionPayload payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            DestroyableObject object = ObjectManager.getDestroyableObject(player.level(), payload.subPartId());
            if (!ObjectManager.canInteractWithObject(object)) return;
            if (!(object instanceof SubPart subPart)) return;
            AbstractSubsystem subsystem = subPart.subsystemAt(payload.subsystemIndex());
            if (!(subsystem instanceof AbstractControllableSubsystem controllable)) return;
            if (!AbstractControllableSubsystem.isControlledBy(controllable, player)) return;

            controllable.applyWeaponSelection(payload.snapshot(), true);
            ActiveWeaponSelection.WireSnapshot authoritative = controllable.captureWeaponSelection();
            PacketDistributor.sendToPlayer(player, new WeaponSelectionPayload(
                    payload.subPartId(), payload.subsystemIndex(), authoritative
            ));
        });
    }

    public static void clientHandler(final WeaponSelectionPayload payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() == null) return;
            DestroyableObject object = ObjectManager.getDestroyableObject(context.player().level(), payload.subPartId());
            if (!(object instanceof SubPart subPart)) return;
            AbstractSubsystem subsystem = subPart.subsystemAt(payload.subsystemIndex());
            if (subsystem instanceof AbstractControllableSubsystem controllable) {
                controllable.applyWeaponSelection(payload.snapshot(), false);
            }
        });
    }
}
