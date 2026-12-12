package io.github.sweetzonzi.machine_max.network.payload.assembly;

import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.item.prop.WeldingTorchItem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.SimpleConnector;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import net.minecraft.world.phys.Vec3;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.CustomConnectorData;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** 单次结构编辑；完整度走 ConnectorSyncPayload，后加入者从有序的 SubPartData 恢复。 */
public record MountEditPayload(int host, boolean create, CustomConnectorData hole) implements CustomPacketPayload {
    public static final Type<MountEditPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "mount_edit"));
    public static final StreamCodec<FriendlyByteBuf, MountEditPayload> STREAM_CODEC = StreamCodec.of(
            (buf, msg) -> {
                buf.writeVarInt(msg.host);
                buf.writeBoolean(msg.create);
                CustomConnectorData.STREAM_CODEC.encode(buf, msg.hole);
            }, buf -> new MountEditPayload(buf.readVarInt(), buf.readBoolean(), CustomConnectorData.STREAM_CODEC.decode(buf)));

    @Override public Type<MountEditPayload> type() { return TYPE; }

    /** 客户端主线程按收包顺序应用结构编辑，重复快照不改变序号。 */
    public static void handle(MountEditPayload msg, IPayloadContext context) {
        if (!(ObjectManager.getDestroyableObject(context.player().level(), msg.host) instanceof SubPart host)) return;
        if (!msg.create) host.fillCustomConnector(msg.hole.name());
        else if (host.getConnector(msg.hole.name()) == null) {
            var point = host.addCustomConnector(msg.hole);
            point.addToLevel();
            if (host.level.isClientSide()) playDrillSparks(host, point);
        }
    }

    /** 仅在客户端首次应用新增孔位时播放一次，按实际连接轴还原向外的表面法线。 */
    private static void playDrillSparks(SubPart host, SimpleConnector point) {
        var body = host.transform;
        var offset = point.offsetFromMassCenter;
        var origin = body.getTranslation();
        var rotation = SparkMathKt.toQuaternionf(body.getRotation());
        var delta = rotation.transform(SparkMathKt.toVector3f(offset.getTranslation()));
        var position = new Vec3(origin.x, origin.y, origin.z).add(delta.x, delta.y, delta.z);
        var axis = SparkMathKt.toVector3f(Axis.axisToVector(point.attr.getDirection()));
        rotation.mul(SparkMathKt.toQuaternionf(offset.getRotation())).transform(axis);
        WeldingTorchItem.spawnToolSparks(host.level, position, new Vec3(axis));
    }
}
