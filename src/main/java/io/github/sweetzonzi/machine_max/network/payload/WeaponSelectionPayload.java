package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection;
import io.github.sweetzonzi.machine_max.common.mech.control.IWeaponControlHost;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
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
 * <p>松开快切键时提交四槽激活集合，附带本次改动的弹链、射击模式和射速请求。
 * 服务端按候选池确定激活集合，校验各站权限后回发激活集合。模式和射速档由武器站同步给所有跟踪者。</p>
 *
 * @param subPartId      受控子系统所属子零件全局 ID
 * @param subsystemIndex 受控子系统声明序号
 * @param snapshot       运行期武器激活选择与按站请求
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
            if (!(subsystem instanceof IWeaponControlHost host)) return;
            if (!host.isWeaponControlAuthorized(player)) return;

            host.applyWeaponSelection(payload.snapshot(), true);
            ActiveWeaponSelection.WireSnapshot authoritative = host.captureWeaponSelection();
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
            if (subsystem instanceof IWeaponControlHost host) {
                host.applyWeaponSelection(payload.snapshot(), false);
            }
        });
    }
}
