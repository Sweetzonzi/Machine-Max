package io.github.sweetzonzi.machine_max.network.payload.projectile;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileSurfaceHit;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileSurfaceHit.Kind;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

/**
 * 主线程按观察者合批的表面扰动，命中时的方块状态随包发送。
 * 每条占 16 字节和两个 VarInt，坐标保留格内偏移以支持远离原点的战斗。
 *
 * @param dimension 发生接触的维度
 * @param hits 按接触顺序排列的表面事件，每包至多 128 条
 */
public record ProjectileSurfacePayload(ResourceKey<Level> dimension, List<ProjectileSurfaceHit> hits)
        implements CustomPacketPayload {
    public static final Type<ProjectileSurfacePayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "projectile_surface"));
    public static final StreamCodec<FriendlyByteBuf, ProjectileSurfacePayload> STREAM_CODEC =
            StreamCodec.of(ProjectileSurfacePayload::encode, ProjectileSurfacePayload::decode);

    private static final int LIMIT = 128;
    private static final int RANGE = 128;
    private static final Kind[] KINDS = Kind.values();

    public ProjectileSurfacePayload {
        hits = List.copyOf(hits);
    }

    /**
     * 注册和收发时读取双端共用的载荷标识。
     *
     * @return 表面事件载荷类型
     */
    @Override
    public Type<ProjectileSurfacePayload> type() {
        return TYPE;
    }

    /**
     * 网络线程写入维度和有界事件列表。法线、档位、事件占同一字节，缩放按百分数编码。
     *
     * @param buf 输出缓冲
     * @param payload 主线程筛选的表面事件，超过条目上限时拒绝编码
     */
    private static void encode(FriendlyByteBuf buf, ProjectileSurfacePayload payload) {
        if (payload.hits.size() > LIMIT) throw new EncoderException("Too many projectile surface hits");
        buf.writeByte(payload.hits.size());
        buf.writeResourceKey(payload.dimension);
        for (var hit : payload.hits) {
            Vec3 p = hit.point();
            BlockPos cell = BlockPos.containing(p);
            buf.writeBlockPos(cell);
            buf.writeByte((int) Math.round((p.x - cell.getX()) * 255));
            buf.writeByte((int) Math.round((p.y - cell.getY()) * 255));
            buf.writeByte((int) Math.round((p.z - cell.getZ()) * 255));
            Vec3 d = hit.direction();
            buf.writeByte((int) Math.round(d.x * 127));
            buf.writeByte((int) Math.round(d.y * 127));
            buf.writeByte((int) Math.round(d.z * 127));
            int face = Direction.getNearest(hit.normal()).get3DDataValue();
            buf.writeByte(face << 4 | hit.tier() << 2 | hit.kind().ordinal());
            buf.writeByte(Math.round(hit.scale() * 100));
            buf.writeVarInt(Block.getId(hit.state()));
            buf.writeVarInt(hit.projectileId());
        }
    }

    /**
     * 网络线程在分配列表前检查长度，解出六轴法线、单位速度和接触时材质。
     *
     * @param buf 载荷输入缓冲
     * @return 当前维度的一批事件，条数、法线、档位或状态编号越界时拒绝解码
     */
    private static ProjectileSurfacePayload decode(FriendlyByteBuf buf) {
        int count = buf.readUnsignedByte();
        if (count > LIMIT) throw new DecoderException("Too many projectile surface hits");
        var dimension = buf.readResourceKey(Registries.DIMENSION);
        var hits = new ArrayList<ProjectileSurfaceHit>(count);
        for (int i = 0; i < count; i++) {
            BlockPos cell = buf.readBlockPos();
            var p = new Vec3(cell.getX() + buf.readUnsignedByte() / 255.0, cell.getY() + buf.readUnsignedByte() / 255.0,
                    cell.getZ() + buf.readUnsignedByte() / 255.0);
            var d = new Vec3(buf.readByte(), buf.readByte(), buf.readByte()).normalize();
            int flags = buf.readUnsignedByte();
            int face = flags >>> 4, tier = (flags >>> 2) & 3;
            float scale = buf.readUnsignedByte() / 100f;
            var state = Block.BLOCK_STATE_REGISTRY.byId(buf.readVarInt());
            if (face >= 6 || tier > 2 || state == null) throw new DecoderException("Invalid projectile surface hit");
            var normal = Vec3.atLowerCornerOf(Direction.from3DDataValue(face).getNormal());
            hits.add(new ProjectileSurfaceHit(p, normal, d, state, KINDS[flags & 3], tier, scale, buf.readVarInt()));
        }
        return new ProjectileSurfacePayload(dimension, hits);
    }

    /**
     * 双端主线程校验量化范围、轴向和粒子参数，覆盖直接传递 Java 对象的本地连接。
     *
     * @param hit 单次接触
     * @return 坐标可由 BlockPos 表示且参数可安全用于表现时为真
     */
    public static boolean valid(ProjectileSurfaceHit hit) {
        Vec3 p = hit.point(), n = hit.normal();
        return Math.abs(p.x) <= 30_000_000 && Math.abs(p.z) <= 30_000_000 && p.y >= -2048 && p.y < 2048
                && n.lengthSqr() == 1 && Math.abs(n.x) + Math.abs(n.y) + Math.abs(n.z) == 1
                && Math.abs(hit.direction().lengthSqr() - 1) < 1e-5
                && hit.tier() >= 0 && hit.tier() <= 2 && hit.scale() >= 0.75f && hit.scale() <= 1.30f
                && hit.projectileId() >= 0 && !hit.state().isAir();
    }

    /**
     * 服务端主线程按同维度玩家筛出 128 格内的接触。每人独立截断，空批次不发包。
     *
     * @param level 发生接触的世界
     * @param hits 本轮待广播的有序表面事件
     */
    public static void broadcast(ServerLevel level, List<ProjectileSurfaceHit> hits) {
        if (hits.isEmpty()) return;
        for (var player : level.players()) {
            var nearby = new ArrayList<ProjectileSurfaceHit>();
            for (var hit : hits) {
                if (player.distanceToSqr(hit.point()) > RANGE * RANGE || !valid(hit)) continue;
                nearby.add(hit);
                if (nearby.size() == LIMIT) break;
            }
            if (!nearby.isEmpty()) {
                PacketDistributor.sendToPlayer(player, new ProjectileSurfacePayload(level.dimension(), nearby));
            }
        }
    }
}
