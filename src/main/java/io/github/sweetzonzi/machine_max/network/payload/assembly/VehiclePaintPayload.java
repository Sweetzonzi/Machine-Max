package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.menu.VehiclePaintMenu;
import io.github.sweetzonzi.machine_max.common.menu.VehiclePaintMenu.Edit;
import io.github.sweetzonzi.machine_max.common.menu.VehiclePaintMenu.Result;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.List;
import java.util.UUID;

/**
 * 客户端提交涂装变化或关闭编辑器。服务端只从玩家当前菜单取得目标载具。
 * @param container 开屏时分配的容器编号
 * @param session 本次开屏的会话标识，防止容器编号复用后误收过期请求
 * @param edits 待提交的部件变化，最多 {@link VehiclePaintMenu#MAX_EDITS} 件，空列表表示关闭
 */
public record VehiclePaintPayload(int container, UUID session, List<Edit> edits) implements CustomPacketPayload {
    public static final Type<VehiclePaintPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(
            MachineMax.MOD_ID, "vehicle_paint"));
    private static final StreamCodec<FriendlyByteBuf, Edit> EDIT = StreamCodec.of((buf, edit) -> {
        buf.writeUUID(edit.part());
        buf.writeUtf(edit.base(), 128);
        buf.writeUtf(edit.paint(), 128);
    }, buf -> new Edit(buf.readUUID(), buf.readUtf(128), buf.readUtf(128)));
    // 解码时限制列表长度，进入主线程后再检查实例归属、键名与重复项。
    private static final StreamCodec<FriendlyByteBuf, List<Edit>> EDITS =
            EDIT.apply(ByteBufCodecs.list(VehiclePaintMenu.MAX_EDITS));
    public static final StreamCodec<FriendlyByteBuf, VehiclePaintPayload> STREAM_CODEC = StreamCodec.of(
            (buf, value) -> {
                buf.writeVarInt(value.container);
                buf.writeUUID(value.session);
                EDITS.encode(buf, value.edits);
            }, buf -> new VehiclePaintPayload(buf.readVarInt(), buf.readUUID(), EDITS.decode(buf)));

    /**
     * 网络线程识别本载荷。
     * @return 注册该载荷的消息类型
     */
    @Override public Type<VehiclePaintPayload> type() { return TYPE; }

    /**
     * 服务端主线程忽略过期会话，防止容器编号重用时关闭或修改另一辆车。
     * @param request 编辑请求
     * @param context 发包者与回复通道
     */
    public static void handle(VehiclePaintPayload request, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)
                || !(player.containerMenu instanceof VehiclePaintMenu menu)
                || menu.containerId != request.container || !menu.session.equals(request.session)) return;
        if (request.edits.isEmpty()) {
            player.doCloseContainer();
            return;
        }
        context.reply(new Ack(request.container, request.session, menu.submit(player, request.edits)));
    }

    /**
     * 仅交给提交者的菜单回执。实车配色由 {@link PartPaintPayload} 同步给同维度玩家。
     * @param container 请求所属的容器编号
     * @param session 请求携带的会话标识
     * @param result 服务端对整批修改的处理结果
     */
    public record Ack(int container, UUID session, Result result) implements CustomPacketPayload {
        public static final Type<Ack> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(
                MachineMax.MOD_ID, "vehicle_paint_ack"));
        public static final StreamCodec<FriendlyByteBuf, Ack> STREAM_CODEC = StreamCodec.of((buf, value) -> {
            buf.writeVarInt(value.container);
            buf.writeUUID(value.session);
            buf.writeEnum(value.result);
        }, buf -> new Ack(buf.readVarInt(), buf.readUUID(), buf.readEnum(Result.class)));

        /**
         * 网络线程识别本载荷。
         * @return 注册该载荷的消息类型
         */
        @Override public Type<Ack> type() { return TYPE; }

        /**
         * 客户端主线程向当前菜单交付结果。
         * @param ack 服务端回执
         * @param context 接收者上下文
         */
        public static void handle(Ack ack, IPayloadContext context) {
            if (context.player().containerMenu instanceof VehiclePaintMenu menu
                    && menu.containerId == ack.container && menu.session.equals(ack.session)) menu.receive(ack.result);
        }
    }
}
