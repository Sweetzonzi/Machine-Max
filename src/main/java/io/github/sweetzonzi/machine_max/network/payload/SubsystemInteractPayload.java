package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.InteractBox;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

/**
 * 交互区交互包（双向）。<br>
 * 以 {@code (子零件 ID, 交互区名)} 定位：交互区活表 {@code InteractBoxes} 继承 {@code ConcurrentHashMap}
 * （物理宿主需要并发写），自身没有迭代序，序号只能从 JSON 键位推出；这是右键低频包，不值得为此引入
 * 一条「键位必须两端一致」的依赖，因此保持名字寻址。
 */
@RequiredArgsConstructor
@Accessors(chain=true)
@Data
public class SubsystemInteractPayload implements CustomPacketPayload {
    Integer executingPlayerId = null;
    final int subPartId;
    final String interactBoxName;
    public static final Type<SubsystemInteractPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "subsystem_interact_payload")
    );
    public static final StreamCodec<FriendlyByteBuf, SubsystemInteractPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull SubsystemInteractPayload decode(FriendlyByteBuf buffer) {
            return new SubsystemInteractPayload(buffer.readInt(), buffer.readUtf())
                    .setExecutingPlayerId(buffer.readBoolean() ? null : buffer.readInt());
        }

        @Override
        public void encode(FriendlyByteBuf buffer, @NotNull SubsystemInteractPayload value) {
            buffer.writeInt(value.subPartId);
            buffer.writeUtf(value.interactBoxName);
            boolean playerIdIsNull = value.getExecutingPlayerId() == null;
            buffer.writeBoolean(playerIdIsNull);
            if (!playerIdIsNull) buffer.writeInt(value.getExecutingPlayerId());
        }
    };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    //将其他玩家的输入同步至本机，以在客户端模拟其他玩家的操作
    public static void clientHandler(final SubsystemInteractPayload payload, final IPayloadContext context) {
        handle(payload, context);
    }

    /**
     * 服务端交互入口，由 handle 在主线程复核并仅转发已执行的请求。
     * @param payload 玩家请求
     * @param context 网络上下文
     */
    public static void serverHandler(final SubsystemInteractPayload payload, final IPayloadContext context) {
        if (payload.getExecutingPlayerId() != null) return;
        handle(payload, context);
    }

    public static void handle(SubsystemInteractPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> handleOnMainThread(payload, context));
    }

    private static void handleOnMainThread(SubsystemInteractPayload payload, IPayloadContext context) {
        Level level = context.player().level();
        String envStr = level.isClientSide() ? "客户端" : "服务端";
        final Player executingPlayer;
        if (payload.getExecutingPlayerId() == null) {
            //为空，说明是服务端在调用接收
            executingPlayer = context.player();
        } else if (level.getEntity(payload.getExecutingPlayerId()) instanceof Player ep) {
            executingPlayer = ep;
        } else {
            executingPlayer = null;
        }
        if (executingPlayer == null) {
            MachineMax.LOGGER.warn("实体id 为 {} 的触发者在该{}未被发现, handle发送终止", payload.getExecutingPlayerId(), envStr);
            return;
        }


        DestroyableObject object = ObjectManager.getDestroyableObject(level, payload.getSubPartId());
        if (!level.isClientSide() && !ObjectManager.canInteractWithObject(object)) return;
        if (object instanceof SubPart subPart) {
            InteractBox interactBox = subPart.interactBoxes.get(payload.getInteractBoxName());
            if (interactBox == null) {
                MachineMax.LOGGER.error("SubPart(id={})中未找到交互框{}，无法互动。", payload.getSubPartId(), payload.getInteractBoxName());
                return;
            }
            // 以处理当刻的交互区状态为准，不套用客户端先前的提示。
            if (!interactBox.canInteract()) return;
            interactBox.interact(executingPlayer);
            if (level instanceof ServerLevel serverLevel) {
                PacketDistributor.sendToPlayersInDimension(serverLevel,
                        payload.setExecutingPlayerId(context.player().getId()));
            }
        } else
            MachineMax.LOGGER.error("维度{}中不存在SubPart(id={})，无法互动。",
                    level.dimension().location(), payload.getSubPartId());
    }
}
