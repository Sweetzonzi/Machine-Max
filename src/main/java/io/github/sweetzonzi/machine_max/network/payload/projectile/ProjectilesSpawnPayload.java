package io.github.sweetzonzi.machine_max.network.payload.projectile;

import io.github.sweetzonzi.machine_max.client.render.gui.replay.HitReplayHud;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileManager;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.ArrayList;
import java.util.List;

/**
 * 批量投射物生成网络包（服务端→客户端）。
 * <p>
 * 将一帧内同一发射器产生的多发投射物合并为一个包广播，减少网络帧头开销。
 * <p>
 * 不携带 {@code maxLifetime}——客户端从 {@link ProjectileType} 本地读取。
 * <p>
 * <b>调用线程：</b>主线程（由 {@link ProjectileManager#flushProjectileEntities()} 调用）。
 *
 * @see ProjectileManager#flushProjectileEntities()
 */
public record ProjectilesSpawnPayload(
        List<SpawnEntry> entries
) implements CustomPacketPayload {

    public static final Type<ProjectilesSpawnPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "projectiles_spawn"));

    /**
     * 单个投射物生成条目。
     *
     * @param objId    DestroyableObject ID
     * @param typeId   弹种短编号
     * @param posX     世界坐标 X
     * @param posY     世界坐标 Y
     * @param posZ     世界坐标 Z
     * @param velX     初速 X (m/s)
     * @param velY     初速 Y (m/s)
     * @param velZ     初速 Z (m/s)
     * @param stability 出膛时的有符号稳定距离，mm
     */
    public record SpawnEntry(int objId, int typeId, double posX, double posY, double posZ,
                             float velX, float velY, float velZ, float stability) {
        public SpawnEntry {
            if (typeId <= 0 || !Double.isFinite(posX) || !Double.isFinite(posY) || !Double.isFinite(posZ)
                    || !Float.isFinite(velX) || !Float.isFinite(velY) || !Float.isFinite(velZ)
                    || !Float.isFinite(stability)) throw new IllegalArgumentException("弹丸初态无效");
        }

        /** @return 客户端回放使用的资源名 */
        public ResourceLocation typeKey() { return ProjectileTablePayload.key(typeId); }

        private boolean sameOrigin(SpawnEntry other) {
            return Double.compare(posX, other.posX) == 0 && Double.compare(posY, other.posY) == 0
                    && Double.compare(posZ, other.posZ) == 0;
        }
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, ProjectilesSpawnPayload> STREAM_CODEC =
            StreamCodec.of(ProjectilesSpawnPayload::write, ProjectilesSpawnPayload::read);

    /** 仅连续、逐位相同的世界坐标可以共享，不能让散布和出生顺序发生变化。 */
    private static void write(RegistryFriendlyByteBuf buf, ProjectilesSpawnPayload payload) {
        var list = payload.entries;
        int size = list.size();
        boolean runs = false, shared = size > 1;
        for (int i = 1; i < size; ++i) {
            runs |= list.get(i).sameOrigin(list.get(i - 1));
            shared &= Float.compare(list.get(i).stability, list.getFirst().stability) == 0;
        }
        buf.writeVarInt(size << 2 | (runs ? 1 : 0) | (shared ? 2 : 0));
        if (shared) buf.writeFloat(list.getFirst().stability);
        for (int start = 0; start < size;) {
            var head = list.get(start);
            int end = start + 1;
            if (runs) {
                while (end < size && head.sameOrigin(list.get(end))) end++;
                buf.writeVarInt(end - start);
            }
            buf.writeDouble(head.posX).writeDouble(head.posY).writeDouble(head.posZ);
            while (start < end) {
                var shot = list.get(start++);
                buf.writeVarInt(shot.objId);
                buf.writeVarInt(shot.typeId);
                buf.writeFloat(shot.velX).writeFloat(shot.velY).writeFloat(shot.velZ);
                if (!shared) buf.writeFloat(shot.stability);
            }
        }
    }

    private static ProjectilesSpawnPayload read(RegistryFriendlyByteBuf buf) {
        int header = buf.readVarInt(), size = header >>> 2;
        if (size > buf.readableBytes() / 14) throw new IllegalArgumentException("弹丸数超过剩余字节");
        boolean runs = (header & 1) != 0, shared = (header & 2) != 0;
        float stability = shared ? buf.readFloat() : 0;
        List<SpawnEntry> entries = new ArrayList<>(size);
        while (entries.size() < size) {
            int count = runs ? buf.readVarInt() : 1;
            if (count <= 0 || count > size - entries.size()) throw new IllegalArgumentException("弹丸位置段越界");
            double x = buf.readDouble(), y = buf.readDouble(), z = buf.readDouble();
            for (int i = 0; i < count; ++i)
                entries.add(new SpawnEntry(buf.readVarInt(), buf.readVarInt(), x, y, z,
                        buf.readFloat(), buf.readFloat(), buf.readFloat(), shared ? stability : buf.readFloat()));
        }
        return new ProjectilesSpawnPayload(entries);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * 服务端广播：向维度内所有玩家发送一批投射物生成包。
     * <p>
     * <b>调用线程：</b>主线程（{@link ProjectileManager#flushProjectileEntities()} 内部调用）。
     * <p>
     * 调用方直接传入物理线程冻结的 {@link SpawnEntry} 列表，
     * 确保初速和炮口位置是创建时刻的快照，而非物理积分后的当前值。
     *
     * @param level   服务端维度
     * @param entries 本批生成条目（已从创建快照转换）
     */
    public static void broadcast(ServerLevel level, List<SpawnEntry> entries) {
        PacketDistributor.sendToPlayersInDimension(level,
                new ProjectilesSpawnPayload(entries));
    }

    /**
     * 客户端处理：逐条构造本地投射物实例并注册到 SoA。
     * <p>
     * <b>调用线程：</b>主线程（NeoForge 网络处理器）。
     */
    public static void handle(final ProjectilesSpawnPayload payload, final IPayloadContext context) {
        Level level = context.player().level();
        for (SpawnEntry entry : payload.entries)
            if (!(ProjectileType.get(level, entry.typeKey()) instanceof BallisticProjectileType))
                throw new IllegalArgumentException("未加载弹种 " + entry.typeId);
        for (SpawnEntry entry : payload.entries) {
            var type = (BallisticProjectileType) ProjectileType.get(level, entry.typeKey());
            var pos = new Vector3f((float) entry.posX, (float) entry.posY, (float) entry.posZ);
            var vel = new Vector3f(entry.velX, entry.velY, entry.velZ);
            type.createWithId(level, pos, vel, entry.objId).setRemainingStableDistance(entry.stability);
            HitReplayHud.INSTANCE.spawn(entry);
        }
        io.github.sweetzonzi.machine_max.client.network.ClientSubPartHits.spawned(level);
    }
}
