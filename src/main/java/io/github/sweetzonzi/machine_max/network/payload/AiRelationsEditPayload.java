package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem.Settings;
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

/** 现场会话的提交、启停或关闭；一条消息只携带一种操作。 */
public record AiRelationsEditPayload(int containerId, UUID session, Optional<Settings> settings,
                                     Optional<Boolean> activation) implements CustomPacketPayload {
    public static final Type<AiRelationsEditPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "ai_relations_edit"));
    public static final StreamCodec<ByteBuf, AiRelationsEditPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, AiRelationsEditPayload::containerId,
            UUIDUtil.STREAM_CODEC, AiRelationsEditPayload::session,
            ByteBufCodecs.optional(Settings.STREAM_CODEC), AiRelationsEditPayload::settings,
            ByteBufCodecs.optional(ByteBufCodecs.BOOL), AiRelationsEditPayload::activation,
            AiRelationsEditPayload::new);

    @Override public Type<AiRelationsEditPayload> type() { return TYPE; }

    /** 无操作字段表示关闭，而不是应用默认值。 */
    public static AiRelationsEditPayload close(int containerId, UUID session) {
        return new AiRelationsEditPayload(containerId, session, Optional.empty(), Optional.empty());
    }

    /** 主线程处理提交；过期会话不会写入任何目标。 */
    public static void handle(AiRelationsEditPayload message, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        var current = player.containerMenu instanceof BasicAiRelationsMenu menu && menu.containerId == message.containerId
                && menu.session().equals(message.session) ? menu : null;
        if (message.settings.isPresent() && message.activation.isPresent()) return;
        if (message.settings.isEmpty() && message.activation.isEmpty()) {
            if (current != null) player.doCloseContainer();
            return;
        }
        var result = current == null ? BasicAiRelationsMenu.Result.CLOSED : message.settings.isPresent()
                ? current.submit(player, message.settings.orElseThrow())
                : current.setActivation(player, message.activation.orElseThrow());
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
