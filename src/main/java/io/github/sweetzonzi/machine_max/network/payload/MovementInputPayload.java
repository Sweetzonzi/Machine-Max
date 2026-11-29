package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

/**
 * 载具移动控制信号数据包，包含六向输入信号和冲突输入信号(TODO:视角朝向)
 *
 * @param subPartId      子零件全局ID
 * @param subsystemIndex 受控子系统在该子零件声明序中的位置
 * @param input          六向输入信号
 * @param inputConflict  输入冲突信号
 */
public record MovementInputPayload(
        int subPartId,
        int subsystemIndex,
        byte[] input,
        byte[] inputConflict) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<MovementInputPayload> TYPE = new CustomPacketPayload.Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "move_input_payload"));
    public static final StreamCodec<FriendlyByteBuf, MovementInputPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull MovementInputPayload decode(FriendlyByteBuf buf) {
            int subPartId = buf.readVarInt();
            int subsystemIndex = buf.readVarInt();
            byte[] input = buf.readByteArray();
            byte[] inputConflict = buf.readByteArray();
            return new MovementInputPayload(subPartId, subsystemIndex, input, inputConflict);
        }

        @Override
        public void encode(FriendlyByteBuf buffer, @NotNull MovementInputPayload payload) {
            buffer.writeVarInt(payload.subPartId());
            buffer.writeVarInt(payload.subsystemIndex());
            buffer.writeByteArray(payload.input());
            buffer.writeByteArray(payload.inputConflict());
        }
    };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void clientHandler(final MovementInputPayload payload, final IPayloadContext context) {
        DestroyableObject object = ObjectManager.getDestroyableObject(context.player().level(), payload.subPartId());
        if (object instanceof SubPart subPart) {
            handler(subPart, payload);
        }
    }

    public static void serverHandler(final MovementInputPayload payload, final IPayloadContext context) {
        Player player = context.player();
        DestroyableObject object = ObjectManager.getDestroyableObject(player.level(), payload.subPartId());
        if (!ObjectManager.canInteractWithObject(object)) return;
        if (!(object instanceof SubPart subPart)) return;
        if (!(subPart.subsystemAt(payload.subsystemIndex()) instanceof AbstractControllableSubsystem subSystem)) {
            MachineMax.LOGGER.warn("收到移动输入但 SubPart(id={}) 上没有序号为 {} 的子系统",
                    payload.subPartId(), payload.subsystemIndex());
            return;
        }
        // 来源校验必须在广播之前：否则换座后到达的旧座位油门会被整包广播回所有客户端重放，
        // 并且把旧座位刚清掉的移动信号写回去（信号保持到下一次写入才被覆盖）
        if (!AbstractControllableSubsystem.isControlledBy(subSystem, player)) return;
        subSystem.setMoveInputSignal(payload.input(), payload.inputConflict());
        PacketDistributor.sendToPlayersInDimension((ServerLevel) player.level(), payload);
    }

    public static boolean handler(SubPart subPart, final MovementInputPayload payload) {
        if (subPart.subsystemAt(payload.subsystemIndex()) instanceof AbstractControllableSubsystem subSystem) {
            subSystem.setMoveInputSignal(payload.input(), payload.inputConflict());
            return true;
        } else {
            MachineMax.LOGGER.warn("收到移动输入但 SubPart(id={}) 上没有序号为 {} 的子系统",
                    payload.subPartId(), payload.subsystemIndex());
            return false;
        }
    }
}
