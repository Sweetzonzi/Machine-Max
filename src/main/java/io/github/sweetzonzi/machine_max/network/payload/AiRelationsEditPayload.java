package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicAiSubsystemAttr.AiOrient;
import io.github.sweetzonzi.machine_max.common.menu.BasicAiRelationsMenu;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.Optional;
import java.util.UUID;

/** 服务端仅向当前会话绑定的目标提交整表；未携带规则表示取消。 */
public record AiRelationsEditPayload(int containerId, UUID session, Optional<AiOrient> rules) implements CustomPacketPayload {
    public static final Type<AiRelationsEditPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "ai_relations_edit"));
    public static final StreamCodec<ByteBuf, AiRelationsEditPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, AiRelationsEditPayload::containerId,
            UUIDUtil.STREAM_CODEC, AiRelationsEditPayload::session,
            ByteBufCodecs.optional(AiOrient.STREAM_CODEC), AiRelationsEditPayload::rules,
            AiRelationsEditPayload::new);

    @Override public Type<AiRelationsEditPayload> type() { return TYPE; }

    /** 取消与提交 {@link AiOrient#EMPTY} 恢复默认是不同的操作。 */
    public static AiRelationsEditPayload close(int containerId, UUID session) {
        return new AiRelationsEditPayload(containerId, session, Optional.empty());
    }

    /** 主线程处理提交；过期会话不会写入任何目标。 */
    public static void handle(AiRelationsEditPayload message, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        var current = player.containerMenu instanceof BasicAiRelationsMenu menu && menu.containerId == message.containerId
                && menu.session().equals(message.session) ? menu : null;
        if (message.rules.isEmpty()) {
            if (current != null) player.doCloseContainer();
            return;
        }
        var result = current != null ? current.submit(player, message.rules.orElseThrow()) : BasicAiRelationsMenu.Result.CLOSED;
        context.reply(new Ack(message.containerId, message.session, result));
    }

    public record Ack(int containerId, UUID session, BasicAiRelationsMenu.Result result) implements CustomPacketPayload {
        public static final Type<Ack> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "ai_relations_ack"));
        public static final StreamCodec<FriendlyByteBuf, Ack> STREAM_CODEC = StreamCodec.of(
                (buf, message) -> {
                    buf.writeVarInt(message.containerId);
                    buf.writeUUID(message.session);
                    buf.writeEnum(message.result);
                }, buf -> new Ack(buf.readVarInt(), buf.readUUID(), buf.readEnum(BasicAiRelationsMenu.Result.class)));

        @Override public Type<Ack> type() { return TYPE; }

        /** 客户端主线程忽略旧菜单的回执。 */
        public static void handle(Ack message, IPayloadContext context) {
            if (context.player().containerMenu instanceof BasicAiRelationsMenu menu && menu.containerId == message.containerId
                    && menu.session().equals(message.session)) menu.receiveResult(message.result);
        }
    }
}
