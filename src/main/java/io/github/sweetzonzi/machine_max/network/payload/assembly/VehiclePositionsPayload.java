package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.List;
import java.util.UUID;

/**
 * 未跟踪载具的绝对坐标批次。仅供观察判定，不能推进位姿插值或驱动物理。
 *
 * @param dimension 坐标所属维度
 * @param positions 本轮变化或刚退出跟踪的载具坐标
 */
public record VehiclePositionsPayload(ResourceKey<Level> dimension, List<Position> positions) implements CustomPacketPayload {
    public static final int MAX_ENTRIES = 512;

    /** 三轴均量化为四分之一格，整数精度覆盖世界边界和高空飞行。 */
    public record Position(UUID vehicle, int x, int y, int z) {
        public static final StreamCodec<ByteBuf, Position> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, Position::vehicle, ByteBufCodecs.INT, Position::x,
                ByteBufCodecs.INT, Position::y, ByteBufCodecs.INT, Position::z, Position::new);

        /**
         * 服务端主线程采样整车中心。
         *
         * @param vehicle 已登记的载具身份
         * @param center 权威中心，格
         */
        public Position(UUID vehicle, Vec3 center) {
            this(vehicle, (int) Math.round(center.x * 4), (int) Math.round(center.y * 4), (int) Math.round(center.z * 4));
        }

        /** @return 客户端主线程用于视锥判定的世界坐标，格 */
        public Vec3 center() {
            return new Vec3(x * .25, y * .25, z * .25);
        }
    }

    public static final Type<VehiclePositionsPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "vehicle_positions"));
    public static final StreamCodec<ByteBuf, VehiclePositionsPayload> STREAM_CODEC = StreamCodec.composite(
            ResourceKey.streamCodec(Registries.DIMENSION), VehiclePositionsPayload::dimension,
            Position.CODEC.apply(ByteBufCodecs.list(MAX_ENTRIES)), VehiclePositionsPayload::positions,
            VehiclePositionsPayload::new);

    public VehiclePositionsPayload {
        positions = List.copyOf(positions);
    }

    @Override
    public Type<VehiclePositionsPayload> type() {
        return TYPE;
    }

    /**
     * 客户端主线程只更新当前世界已登记的载具。
     *
     * @param payload 坐标批次
     * @param context 接收方上下文
     */
    public static void handle(VehiclePositionsPayload payload, IPayloadContext context) {
        Level level = context.player().level();
        if (!level.dimension().equals(payload.dimension)) return;
        for (Position position : payload.positions) {
            var vehicle = ObjectManager.getVehicle(level, position.vehicle);
            if (vehicle != null && ObjectManager.isVehicleRegistered(vehicle)) vehicle.setRoiCenter(position.center());
        }
    }
}
