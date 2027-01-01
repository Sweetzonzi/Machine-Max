package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.level.WorldSnapshot;
import com.jme3.bullet.collision.PhysicsRayTestResult;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ray.EntityRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.PlatformRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHitResolver;
import io.github.sweetzonzi.machine_max.common.mech.ray.SubPartRayHit;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControl;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControl.Hit;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;

/** 一次客户端预测只读同一个物理快照，逐段复用查询容器和最近的已加载区块。 */
final class FireControlScene implements FireControl.Scene {
    // VoxelShape 和物理射线都可能排除恰好落在段末的接触。微延长查询，按真实长度过滤并还原比例。
    private static final double END_SCALE = 1.000001;
    private final SubPart source;
    private final Entity observer;
    private final @Nullable Target target;
    private final Level level;
    private final @Nullable WorldSnapshot snapshot;
    private final ArrayList<PhysicsRayTestResult> hits = new ArrayList<>(8);
    private final Vec3d rayFrom = new Vec3d();
    private final Vec3d rayTo = new Vec3d();
    private @Nullable LevelChunk chunk;
    private Vec3 from, to;

    /**
     * 客户端主线程为一次预测取得物理快照，查询期间不操作物理世界。
     *
     * @param source 参考管所在的子零件，排除同一装配体及乘员
     * @param observer 操作座椅的本地实体
     * @param target 有效锁定目标，未计算提前量时为空
     */
    FireControlScene(SubPart source, Entity observer, @Nullable Target target) {
        this.source = source;
        this.observer = observer;
        this.target = target;
        this.level = observer.level();
        var physics = SparkLevel.getPhysicsLevelOrNull(level);
        snapshot = physics == null ? null : physics.getWorld().getWorldSnapshot();
    }

    /**
     * 主线程按实际弹道的一个积分步查询地形、载具和实体的首次接触。
     * 同段内分开记录锁定对象和外部障碍，唯有目标自身几何可以穿过以求共同深度。
     *
     * @param from 线段起点的世界坐标，单位为格
     * @param to 线段终点的世界坐标，单位为格，包含终点命中
     * @return 各自最近的 0 到 1 段内比例，缺项用正无穷，无接触返回空，缺少场景数据返回 {@link Hit#UNKNOWN}
     */
    @Override
    public @Nullable Hit trace(Vec3 from, Vec3 to) {
        if (snapshot == null) return Hit.UNKNOWN;
        double lengthSqr = from.distanceToSqr(to);
        if (!(lengthSqr > 0) || !Double.isFinite(lengthSqr)) return Hit.UNKNOWN;
        this.from = from;
        this.to = to;
        Hit terrain = BlockGetter.traverseBlocks(from, to, this, FireControlScene::clipBlock, ignored -> null);
        if (terrain == Hit.UNKNOWN) return Hit.UNKNOWN;

        Vec3 end = from.lerp(to, END_SCALE);
        double terrainScale = terrain == null ? END_SCALE : Math.min(END_SCALE, terrain.obstacleFraction());
        PlatformRayHit platformHit = PlatformRayHit.clip(level, from, from.lerp(to, terrainScale), false);
        if (platformHit != null) {
            double platformFraction = platformHit.fraction() * terrainScale;
            if (platformFraction <= 1 + 1e-7) {
                double clamped = Math.min(1, platformFraction);
                if (terrain == null || clamped < terrain.obstacleFraction()) {
                    terrain = new Hit(clamped, Double.POSITIVE_INFINITY);
                }
            }
        }
        rayFrom.set(from.x, from.y, from.z);
        rayTo.set(end.x, end.y, end.z);
        hits.clear();
        try {
            snapshot.rayTestDp(rayFrom, rayTo, hits);
        } catch (RuntimeException e) {
            MachineMax.LOGGER.debug("火控预测无法查询物理快照: {}", e.getMessage());
            return Hit.UNKNOWN;
        }
        if (hits.isEmpty()) return terrain;

        double obstacle = terrain == null ? Double.POSITIVE_INFINITY : terrain.obstacleFraction();
        double selected = Double.POSITIVE_INFINITY;
        for (var hit : RayHitResolver.resolve(hits, from, end, null)) {
            double fraction = hit.fraction() * END_SCALE;
            if (fraction > 1 + 1e-7) continue;
            fraction = Math.min(1, fraction);
            boolean locked;
            if (hit instanceof SubPartRayHit partHit) {
                var part = partHit.subPart();
                if (part.isRemoved || ownPart(part)) continue;
                locked = target != null && (target == partHit.hitBox() || target == part.part.assembly);
            } else if (hit instanceof EntityRayHit entityHit) {
                var entity = entityHit.entity();
                if (entity == observer || entity.level() != level || entity.isRemoved() || entity.isSpectator()
                        || !entity.canBeHitByProjectile()) continue;
                var rider = ((IEntityMixin) entity).machine_Max$getControllingSubsystem();
                if (rider != null && ownPart(rider.getSubPart())) continue;
                locked = target == entity;
            } else continue;
            if (locked) selected = Math.min(selected, fraction);
            else obstacle = Math.min(obstacle, fraction);
        }
        return obstacle <= 1 || selected <= 1 ? new Hit(obstacle, selected) : null;
    }

    /**
     * 主线程过滤参考管所在部件与装配体，独立部件也能识别自身。
     *
     * @param part 物理命中的子零件或乘员座位所属子零件
     * @return 命中位于发射平台上时为真
     */
    private boolean ownPart(SubPart part) {
        return part.part == source.part || (source.part.assembly != null && part.part.assembly == source.part.assembly);
    }

    /**
     * 主线程沿线段逐格检查已加载区块，遇到未知区块即停止，不请求地形加载。
     *
     * @param pos 原版格遍历器当前检查的方块位置，仅在本次调用内使用
     * @return 首个碰撞形状命中，无接触返回空，区块未加载返回 {@link Hit#UNKNOWN}
     */
    private @Nullable Hit clipBlock(BlockPos pos) {
        int x = pos.getX() >> 4, z = pos.getZ() >> 4;
        if (chunk == null || chunk.getPos().x != x || chunk.getPos().z != z) {
            // ClientLevel.hasChunk 总是为真，getChunkNow 才能区分已加载区块和空占位。
            chunk = level.getChunkSource().getChunkNow(x, z);
            if (chunk == null) return Hit.UNKNOWN;
        }
        var state = chunk.getBlockState(pos);
        if (state.isAir()) return null;
        return clipShape(state.getCollisionShape(level, pos), pos, from, to);
    }

    /**
     * 主线程计算地形线段的首次接触。延长端点只服务于求交，实际线段外的接触被过滤。
     *
     * @param shape 方块局部坐标中的碰撞形状
     * @param pos 形状所属方块的世界格坐标
     * @param from 世界空间中的起点，单位为格
     * @param to 世界空间中的终点，单位为格，与起点不重合
     * @return 实际接触的 0 到 1 段内比例，无命中返回空
     */
    static @Nullable Hit clipShape(VoxelShape shape, BlockPos pos, Vec3 from, Vec3 to) {
        if (shape.isEmpty()) return null;
        Vec3 end = from.lerp(to, END_SCALE);
        var contact = shape.clip(from, end, pos);
        if (contact == null) return null;
        // 原版用线段的千分之一处判断起点是否在形状内。贴墙时精确求入口，起点已在墙内则取零。
        if (contact.isInside()) {
            contact = AABB.clip(shape.toAabbs(), from, end, pos);
            if (contact == null) return new Hit(0, Double.POSITIVE_INFINITY);
        }
        double fraction = Math.sqrt(contact.getLocation().distanceToSqr(from) / from.distanceToSqr(to));
        return fraction <= 1 + 1e-9 ? new Hit(Math.min(fraction, 1), Double.POSITIVE_INFINITY) : null;
    }
}
