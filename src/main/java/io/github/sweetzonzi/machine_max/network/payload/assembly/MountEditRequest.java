package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.item.prop.DrillItem;
import io.github.sweetzonzi.machine_max.common.item.prop.DrillSnap;
import io.github.sweetzonzi.machine_max.common.item.prop.PuttyItem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** 空名称表示钻孔。吸附请求额外携带网格设置和预览点，填孔仍只按完整名称定位。 */
public record MountEditRequest(int host, String name, DrillSnap snap, Vec3 expected) implements CustomPacketPayload {
    /** 填孔和自由打孔不需要预览坐标。 */
    public MountEditRequest(int host, String name) {
        this(host, name, DrillSnap.DEFAULT, Vec3.ZERO);
    }
    public static final Type<MountEditRequest> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "mount_edit_request"));
    public static final StreamCodec<FriendlyByteBuf, MountEditRequest> STREAM_CODEC = StreamCodec.of(
            (buf, msg) -> {
                buf.writeVarInt(msg.host).writeUtf(msg.name, 64);
                if (!msg.name.isEmpty()) return;
                buf.writeEnum(msg.snap.mode());
                if (msg.snap.mode() == DrillSnap.Mode.FREE) return;
                buf.writeEnum(msg.snap.step());
                buf.writeVec3(msg.expected);
            }, buf -> {
                int host = buf.readVarInt();
                String name = buf.readUtf(64);
                if (!name.isEmpty()) return new MountEditRequest(host, name);
                var mode = buf.readEnum(DrillSnap.Mode.class);
                if (mode == DrillSnap.Mode.FREE) return new MountEditRequest(host, name);
                return new MountEditRequest(host, name, new DrillSnap(mode, buf.readEnum(DrillSnap.Step.class)), buf.readVec3());
            });

    @Override public Type<MountEditRequest> type() { return TYPE; }

    /** 请求必须与当前主手工具相符，副手物品不参与匹配。 */
    public boolean matches(Item mainHand) {
        return name.isEmpty() ? mainHand instanceof DrillItem : mainHand instanceof PuttyItem;
    }

    /** 服务端主线程复核主手与冷却，拒绝切换工具后的旧请求。 */
    public static void handle(MountEditRequest msg, IPayloadContext context) {
        var player = context.player();
        var item = player.getMainHandItem().getItem();
        if (player.isSpectator() || !msg.matches(item) || player.getCooldowns().isOnCooldown(item)) return;
        if (item instanceof DrillItem drill) drill.drill(player, msg);
        else if (item instanceof PuttyItem putty) putty.fill(player, msg.host, msg.name);
    }
}
