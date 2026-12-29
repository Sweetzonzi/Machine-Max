package io.github.sweetzonzi.machine_max.network.payload.projectile;

import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.client.input.CameraShakeController;
import io.github.sweetzonzi.machine_max.client.render.gui.replay.HitReplayHud;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.util.NonFiniteDiagnostics;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 投射物批量命中同步包（服务端→客户端）。
 * <p>
 * 将一次主线程收集周期内物理线程产生的
 * 命中事件按条数和字节预算分包广播。与 {@link ProjectilesSpawnPayload} 配合，
 * 保证"创建包先到、命中包后到"的严格顺序，消除近距目标穿透 bug。
 * <p>
 * 每条命中包含弹痕存在位，弹径由接收端按弹丸编号查表。
 * <p>
 * <b>调用线程：</b>主线程（由 {@link ProjectileManager#flushPendingHitSyncs()} 调用）。
 *
 * @see ProjectileManager#flushPendingHitSyncs()
 */
public record ProjectilesHitPayload(
        List<HitEntry> entries
) implements CustomPacketPayload {

    private static final int MAX_BATCH = 4096;
    // 下行自定义载荷按 1 MiB 控制，保留包头、类型和计数空间。
    private static final int BATCH_BYTES = (1 << 20) - 64;

    /** 直接命中的可选段，点和方向已变换到参考子件的刚体局部空间。 */
    public record Decal(UUID id, int target, Vec3 point, Vec3 incoming, PenetrationResult result,
                        String hitBoxKey, @Nullable UUID evicted) {
        /**
         * 网络编码线程写入一次接触的局部几何、命中箱名和可选淘汰标识。
         *
         * @param buf 当前命中批次的目标缓冲区
         */
        private void write(RegistryFriendlyByteBuf buf) {
            buf.writeUUID(id);
            buf.writeVarInt(target);
            buf.writeVector3f(point.toVector3f());
            buf.writeVector3f(incoming.toVector3f());
            buf.writeEnum(result);
            buf.writeUtf(hitBoxKey, HitDecal.NAME_LIMIT);
            buf.writeBoolean(evicted != null);
            if (evicted != null) buf.writeUUID(evicted);
        }

        /**
         * 网络解码线程读取一次接触，局部几何在客户端主线程追加到部件时核验。
         *
         * @param buf 当前命中批次的源缓冲区
         * @return 具有有界命中箱名的接触记录
         */
        private static Decal read(RegistryFriendlyByteBuf buf) {
            return new Decal(buf.readUUID(), buf.readVarInt(), new Vec3(buf.readVector3f()),
                    new Vec3(buf.readVector3f()), buf.readEnum(PenetrationResult.class),
                    HitDecal.readHitBoxKey(buf), buf.readBoolean() ? buf.readUUID() : null);
        }

        /**
         * 客户端主线程先处理淘汰，再按仍可查询的弹种还原口径。缺失的接触由挂入快照补齐。
         * @param level 客户端当前维度。
         * @param pm 该维度的弹丸管理器，可为空。
         * @param index 当前弹丸下标，负数表示本地缺失。
         */
        private void apply(Level level, @Nullable ProjectileManager pm, int index) {
            if (!(ObjectManager.getDestroyableObject(level, target) instanceof SubPart sub) || sub.isRemoved
                    || !(sub.part instanceof RegularPart part) || !(part.assembly instanceof VehicleCore vehicle)
                    || vehicle.isRemoved || vehicle.partMap.get(part.uuid) != part || part.subParts.get(sub.name) != sub) return;
            if (evicted != null) part.removeHitDecals(List.of(evicted));
            if (pm == null || index < 0) return;
            var type = pm.getProjectileTypeByIndex(index);
            if (type != null) part.addHitDecal(new HitDecal(id, sub.name, point, incoming, type.getCaliber(), result, hitBoxKey));
        }
    }

    /**
     * 单次命中条目。
     * <p>
     * {@code hitBlockPos} 标识地形命中，空值表示可以进入子零件或实体命中回放。
     * 方块与水面表现由 {@link ProjectileSurfacePayload} 独立分发。
     * 存活弹丸同时携带校正位置的有符号稳定距离和已结算的前方装甲路程，两者单位均为毫米。
     * 地形穿透条目的 travel 是从入口沿射线走到校正点的实距，单位为米。
     */
    public record HitEntry(
            int objId,
            double hitX, double hitY, double hitZ,
            double normalX, double normalY, double normalZ,
            boolean destroyed,
            double newVelX, double newVelY, double newVelZ,
            @Nullable Long hitBlockPos, float stability, float covered, float travel,
            @Nullable Decal decal
    ) {
        /** 无装甲接触的基础命中和弹道校正。 */
        public HitEntry(int objId, double hitX, double hitY, double hitZ,
                        double normalX, double normalY, double normalZ, boolean destroyed,
                        double newVelX, double newVelY, double newVelZ, @Nullable Long hitBlockPos,
                        float stability, float covered, float travel) {
            this(objId, hitX, hitY, hitZ, normalX, normalY, normalZ, destroyed,
                    newVelX, newVelY, newVelZ, hitBlockPos, stability, covered, travel, null);
        }

        /** 命中几何与速度必须可安全写入 float32 弹道数组。 */
        public boolean isFinite() {
            return Float.isFinite(stability) && Float.isFinite(covered) && covered >= 0
                    && Float.isFinite(travel) && travel >= 0
                    && Float.isFinite((float) hitX) && Float.isFinite((float) hitY) && Float.isFinite((float) hitZ)
                    && Float.isFinite((float) normalX) && Float.isFinite((float) normalY) && Float.isFinite((float) normalZ)
                    && Float.isFinite((float) newVelX) && Float.isFinite((float) newVelY) && Float.isFinite((float) newVelZ);
        }
    }

    public static final Type<ProjectilesHitPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "projectiles_hit"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ProjectilesHitPayload> STREAM_CODEC =
            new StreamCodec<>() {
                @Override
                public @NotNull ProjectilesHitPayload decode(RegistryFriendlyByteBuf buf) {
                    int count = buf.readVarInt();
                    if (count < 0 || count > MAX_BATCH || count > buf.readableBytes() / 76) {
                        throw new DecoderException("Invalid hit batch size " + count);
                    }
                    List<HitEntry> entries = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        int id = buf.readVarInt();
                        double x = buf.readDouble(), y = buf.readDouble(), z = buf.readDouble();
                        double nx = buf.readDouble(), ny = buf.readDouble(), nz = buf.readDouble();
                        boolean destroyed = buf.readBoolean();
                        double vx = buf.readDouble(), vy = buf.readDouble(), vz = buf.readDouble();
                        Long block = buf.readBoolean() ? buf.readLong() : null;
                        entries.add(new HitEntry(id, x, y, z, nx, ny, nz, destroyed, vx, vy, vz, block,
                                destroyed ? 0 : buf.readFloat(), destroyed ? 0 : buf.readFloat(),
                                destroyed || block == null ? 0 : buf.readFloat(), buf.readBoolean() ? Decal.read(buf) : null));
                    }
                    return new ProjectilesHitPayload(entries);
                }

                @Override
                public void encode(@NotNull RegistryFriendlyByteBuf buf, ProjectilesHitPayload pkt) {
                    if (batchEnd(pkt.entries, 0) != pkt.entries.size()) {
                        throw new IllegalArgumentException("Oversized projectile hit batch");
                    }
                    buf.writeVarInt(pkt.entries.size());
                    for (HitEntry e : pkt.entries) {
                        buf.writeVarInt(e.objId);
                        buf.writeDouble(e.hitX);
                        buf.writeDouble(e.hitY);
                        buf.writeDouble(e.hitZ);
                        buf.writeDouble(e.normalX);
                        buf.writeDouble(e.normalY);
                        buf.writeDouble(e.normalZ);
                        buf.writeBoolean(e.destroyed);
                        buf.writeDouble(e.newVelX);
                        buf.writeDouble(e.newVelY);
                        buf.writeDouble(e.newVelZ);
                        buf.writeBoolean(e.hitBlockPos != null);
                        if (e.hitBlockPos != null) buf.writeLong(e.hitBlockPos);
                        if (!e.destroyed) {
                            buf.writeFloat(e.stability);
                            buf.writeFloat(e.covered);
                            if (e.hitBlockPos != null) buf.writeFloat(e.travel);
                        }
                        buf.writeBoolean(e.decal != null);
                        if (e.decal != null) e.decal.write(buf);
                    }
                }
            };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * 服务端广播：将命中条目列表批量发送到维度内所有玩家。
     * <p>
     * <b>调用线程：</b>仅主线程（由 {@link ProjectileManager#flushPendingHitSyncs()} 调用）。
     *
     * @param serverLevel 服务端维度
     * @param entries     命中条目列表（已从物理线程缓冲的 PendingHitSync 转换而来）
     */
    public static void broadcast(ServerLevel serverLevel, List<HitEntry> entries) {
        for (int start = 0; start < entries.size(); ) {
            int end = batchEnd(entries, start);
            PacketDistributor.sendToPlayersInDimension(serverLevel, new ProjectilesHitPayload(entries.subList(start, end)));
            start = end;
        }
    }

    /**
     * 主线程在广播前按顺序切分变长条目。基础段最多 100 字节，弹痕段最多 65 字节加命中箱名。
     * 每个 UTF-16 代码单元至多编码为三个 UTF-8 字节，预估长度无需创建临时缓冲。
     *
     * @param entries 待发送的有序命中列表
     * @param start 首条未发送条目的下标
     * @return 满足条目数和字节预算的区间右端点，不含该项
     */
    static int batchEnd(List<HitEntry> entries, int start) {
        int bytes = 0;
        int end = start;
        while (end < entries.size() && end - start < MAX_BATCH) {
            Decal mark = entries.get(end).decal;
            if (mark != null && !HitDecal.validHitBoxKey(mark.hitBoxKey)) {
                throw new IllegalArgumentException("Invalid decal hit box key");
            }
            bytes += 100 + (mark == null ? 0 : 65 + 3 * mark.hitBoxKey.length());
            if (bytes > BATCH_BYTES) break;
            end++;
        }
        return end;
    }

    /**
     * 客户端主线程校正弹道位置和存活状态，向命中回放和镜头控制器转发对应事件。
     *
     * @param payload 本轮弹道校正事件
     * @param context 接收端上下文
     */
    public static void handle(final ProjectilesHitPayload payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            Level level = context.player().level();
            ProjectileManager pm = ObjectManager.levelProjectileManagers.get(level);

            for (HitEntry e : payload.entries) {
                if (!e.isFinite()) {
                    NonFiniteDiagnostics.reportOnce("projectile-hit-payload/" + e.objId,
                            () -> NonFiniteDiagnostics.world(level) + " rejectedHit=" + e);
                    continue;
                }
                // 命中反馈使用接触点，外推从结算完本段的位置开始。
                int idx = pm == null ? -1 : pm.findIndexByObjId(e.objId);
                if (e.decal != null) e.decal.apply(level, pm, idx);
                if (pm == null) continue;
                if (level.isClientSide() && e.hitBlockPos == null) {
                    HitReplayHud.INSTANCE.impact(e, idx < 0 ? Vec3.ZERO
                            : new Vec3(pm.velX[idx], pm.velY[idx], pm.velZ[idx]));
                }
                if (idx >= 0) {
                    double speed = e.travel > 0 ? Math.sqrt(e.newVelX * e.newVelX
                            + e.newVelY * e.newVelY + e.newVelZ * e.newVelZ) : 0;
                    double dt = speed > 0 ? e.travel / speed : 0;
                    pm.posX[idx] = (float) (e.hitX + dt * e.newVelX);
                    pm.posY[idx] = (float) (e.hitY + dt * e.newVelY);
                    pm.posZ[idx] = (float) (e.hitZ + dt * e.newVelZ);
                    pm.skipExtrapolate[idx] = true;
                    if (e.destroyed) {
                        pm.alive[idx] = false;
                        // 标记客户端投射物对象为已命中，确保 MMProjectileEntity.isAlive() 返回 false
                        DestroyableObject obj = pm.getProjectile(e.objId);
                        if (obj instanceof BallisticProjectile proj) {
                            proj.markHit();
                        }
                    } else {
                        if (pm.getProjectile(e.objId) instanceof BallisticProjectile projectile) {
                            projectile.setRemainingStableDistance(e.stability);
                            projectile.setCoveredDistance(e.covered);
                        }
                        pm.velX[idx] = (float) e.newVelX;
                        pm.velY[idx] = (float) e.newVelY;
                        pm.velZ[idx] = (float) e.newVelZ;
                    }
                }

                // ===== 镜头抖动 + 失色压制（System A + C） =====
                // 复用已有 idx（SoA 索引），无需二次查找
                if (idx >= 0) {
                    CameraShakeController.onProjectileHit(e, context.player(), pm, idx);
                }
            }
        });
    }
}
