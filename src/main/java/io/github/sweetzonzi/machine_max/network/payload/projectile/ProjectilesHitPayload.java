package io.github.sweetzonzi.machine_max.network.payload.projectile;

import io.github.sweetzonzi.machine_max.client.input.CameraShakeController;
import io.github.sweetzonzi.machine_max.client.render.gui.replay.HitReplayHud;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileManager;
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

/**
 * 投射物批量命中同步包（服务端→客户端）。
 * <p>
 * 将一次主线程收集周期内物理线程产生的
 * 所有命中事件合并为一个包广播。与 {@link ProjectilesSpawnPayload} 配合，
 * 保证"创建包先到、命中包后到"的严格顺序，消除近距目标穿透 bug。
 * <p>
 * 子件接触由子件命中批次独立处理。
 * <p>
 * <b>调用线程：</b>主线程（由 {@link ProjectileManager#flushPendingHitSyncs()} 调用）。
 *
 * @see ProjectileManager#flushPendingHitSyncs()
 */
public record ProjectilesHitPayload(
        List<HitEntry> entries
) implements CustomPacketPayload {

    private static final int MAX_BATCH = 4096;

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
            @Nullable Long hitBlockPos, float stability, float covered, float travel
    ) {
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
                    if (count < 0 || count > MAX_BATCH || count > buf.readableBytes() / 75) {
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
                                destroyed || block == null ? 0 : buf.readFloat()));
                    }
                    return new ProjectilesHitPayload(entries);
                }

                @Override
                public void encode(@NotNull RegistryFriendlyByteBuf buf, ProjectilesHitPayload pkt) {
                    // 最长条目为 99 字节。4,096 条加包头也小于 1 MiB，材质与贴花不进入弹道包。
                    if (pkt.entries.size() > MAX_BATCH) throw new IllegalArgumentException("Oversized projectile hit batch");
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
        for (int start = 0; start < entries.size(); start += MAX_BATCH) {
            var batch = entries.subList(start, Math.min(start + MAX_BATCH, entries.size()));
            PacketDistributor.sendToPlayersInDimension(serverLevel, new ProjectilesHitPayload(batch));
        }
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
