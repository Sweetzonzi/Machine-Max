package io.github.sweetzonzi.machine_max.common.mech.ray;

import cn.solarmoon.spark_core.physics.platform.MovingPlatforms;
import cn.solarmoon.spark_core.physics.platform.PlatformHit;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.function.Predicate;

/**
 * 命中移动平台（Create 装置、Sable 子世界或 Valkyrien Skies 船体）方块的射线解析结果。
 *
 * <p>平台方块与原版静态地形独立成类：平台的 {@link PlatformHit#getLocalPos()} 是局部坐标
 * （Create 装置的 {@link PlatformHit#getStoragePos()} 为 {@code null}，不能传给
 * {@code Level#getBlockState} 或 {@code Level#setBlock}），且外法线可任意倾斜，无法压缩为六轴
 * {@link net.minecraft.core.Direction}。消费方通过 {@link #hit()} 直接读取方块状态、平台位姿快照与表面速度。</p>
 *
 * <p>线程：主线程。内部调用 {@link MovingPlatforms#clip} / {@link MovingPlatforms#clipBefore} 读取逻辑世界。</p>
 *
 * @param fraction 沿射线的命中比例，范围 {@code [0, 1]}
 * @param hit      Spark-Core 返回的原始平台命中，含世界坐标、世界单位法线、方块状态与平台快照
 */
public record PlatformRayHit(double fraction, PlatformHit hit) implements RayHit {

    public PlatformRayHit {
        Objects.requireNonNull(hit, "hit");
    }

    /**
     * 世界坐标命中点，直接委托 {@link PlatformHit#getLocation()}。
     *
     * @return 世界坐标命中点（格）
     */
    @Override
    public Vec3 point() {
        return hit.getLocation();
    }

    /**
     * 指向平台外侧的世界单位法线，允许倾斜，直接委托 {@link PlatformHit#getNormal()}。
     *
     * @return 世界单位法线
     */
    @Override
    public Vec3 normal() {
        return hit.getNormal();
    }

    /**
     * 主线程沿 {@code from → to} 只检测移动平台碰撞形状，并排除落在终点容差内的命中。
     *
     * @param level 查询所在维度
     * @param from  射线起点（世界坐标，格）
     * @param to    射线终点（世界坐标，格）
     * @return 最近的平台命中；未安装平台模组、未命中、落在终点容差内或输入无效时返回 null
     */
    @Nullable
    public static PlatformRayHit clip(Level level, Vec3 from, Vec3 to) {
        return clip(level, from, to, state -> false, true);
    }

    /**
     * 主线程沿 {@code from → to} 只检测移动平台碰撞形状。
     *
     * @param level           查询所在维度
     * @param from            射线起点（世界坐标，格）
     * @param to              射线终点（世界坐标，格）
     * @param excludeEndpoint 为 true 时跳过距离终点不足 {@link BlockRayHit#ENDPOINT_TOLERANCE_SQR} 的命中
     * @return 最近的平台命中；未命中或输入无效时返回 null
     */
    @Nullable
    public static PlatformRayHit clip(Level level, Vec3 from, Vec3 to, boolean excludeEndpoint) {
        return clip(level, from, to, state -> false, excludeEndpoint);
    }

    /**
     * 主线程沿 {@code from → to} 只检测移动平台碰撞形状，支持按方块状态跳过。
     *
     * @param level           查询所在维度
     * @param from            射线起点（世界坐标，格）
     * @param to              射线终点（世界坐标，格）
     * @param ignore          返回 true 时跳过该平台方块并继续检测
     * @param excludeEndpoint 为 true 时跳过距离终点不足 {@link BlockRayHit#ENDPOINT_TOLERANCE_SQR} 的命中
     * @return 最近的平台命中；未命中或输入无效时返回 null
     */
    @Nullable
    public static PlatformRayHit clip(Level level, Vec3 from, Vec3 to,
                                      Predicate<BlockState> ignore, boolean excludeEndpoint) {
        if (from == null || to == null) return null;
        double lengthSqr = from.distanceToSqr(to);
        if (!(lengthSqr > 0.0) || !Double.isFinite(lengthSqr)) return null;
        PlatformHit platformHit = MovingPlatforms.clip(level, from, to, ignore);
        return fromPlatformHit(platformHit, from, lengthSqr, excludeEndpoint);
    }

    /**
     * 主线程沿 {@code from → to} 同时检测原版静态方块与移动平台，返回更近的一条命中。
     *
     * <p>使用 {@link ClipContext.Block#COLLIDER}、{@link ClipContext.Fluid#NONE} 并排除终点容差内的命中，
     * 与 {@link BlockRayHit#clip} 口径一致，适用于视线遮挡、目标拾取与 {@link RayQueryContext#withTerrain()}。</p>
     *
     * @param level  查询所在维度
     * @param source 发起查询的实体，用于提供原版碰撞上下文；为 null 时使用空上下文
     * @param from   射线起点（世界坐标，格）
     * @param to     射线终点（世界坐标，格）
     * @return 更近的 {@link BlockRayHit} 或 {@link PlatformRayHit}；未命中或输入无效时返回 null
     */
    @Nullable
    public static RayHit clipTerrain(Level level, @Nullable Entity source, Vec3 from, Vec3 to) {
        return clipTerrain(level, source, from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, true);
    }

    /**
     * 主线程沿 {@code from → to} 同时检测原版方块与移动平台，返回更近的一条命中。
     *
     * <p>先执行原版 {@code Level#clip}，再通过 {@link MovingPlatforms#clipBefore} 只在更近范围内检查平台。
     * 未安装平台模组时 {@code clipBefore} 直接返回 {@code null}，不产生额外遍历开销；共面容差由 Spark 统一处理。</p>
     *
     * @param level           查询所在维度
     * @param source          发起查询的实体，用于提供原版碰撞上下文；为 null 时使用空上下文
     * @param from            射线起点（世界坐标，格）
     * @param to              射线终点（世界坐标，格）
     * @param blockMode       原版地形方块形状模式（如 {@link ClipContext.Block#COLLIDER} 或 {@link ClipContext.Block#VISUAL}）
     * @param fluidMode       原版地形流体检测模式
     * @param excludeEndpoint 为 true 时排除落在终点容差内的命中（遮挡查询用）；为 false 时保留任意命中（落点、相机、光束、冲刷用）
     * @return 更近的 {@link BlockRayHit} 或 {@link PlatformRayHit}；未命中或输入无效时返回 null
     */
    @Nullable
    public static RayHit clipTerrain(Level level, @Nullable Entity source, Vec3 from, Vec3 to,
                                     ClipContext.Block blockMode, ClipContext.Fluid fluidMode,
                                     boolean excludeEndpoint) {
        if (from == null || to == null) return null;
        double lengthSqr = from.distanceToSqr(to);
        if (!(lengthSqr > 0.0) || !Double.isFinite(lengthSqr)) return null;
        CollisionContext collisionContext = source == null ? CollisionContext.empty() : CollisionContext.of(source);
        BlockHitResult worldHit = level.clip(new ClipContext(from, to, blockMode, fluidMode, collisionContext));
        PlatformHit platformHit = MovingPlatforms.clipBefore(level, from, worldHit);
        if (platformHit != null) {
            return fromPlatformHit(platformHit, from, lengthSqr, excludeEndpoint);
        }
        return BlockRayHit.fromHitResult(worldHit, from, lengthSqr, excludeEndpoint);
    }

    /**
     * 将 Spark-Core 的 {@link PlatformHit} 换算为 {@link PlatformRayHit}。
     *
     * @param platformHit     Spark 返回的平台命中，可为 null
     * @param from            射线起点（世界坐标，格）
     * @param lengthSqr       射线总长度平方（格²），须大于 0 且有限
     * @param excludeEndpoint 为 true 时跳过距离终点不足 {@link BlockRayHit#ENDPOINT_TOLERANCE_SQR} 的命中
     * @return 有效平台射线命中；输入为空或被终点容差排除时返回 null
     */
    @Nullable
    static PlatformRayHit fromPlatformHit(@Nullable PlatformHit platformHit, Vec3 from,
                                          double lengthSqr, boolean excludeEndpoint) {
        if (platformHit == null) return null;
        Vec3 point = platformHit.getLocation();
        double hitSqr = point.distanceToSqr(from);
        if (!Double.isFinite(hitSqr)) return null;
        if (excludeEndpoint && !(hitSqr < lengthSqr - BlockRayHit.ENDPOINT_TOLERANCE_SQR)) return null;
        double fraction = Math.min(1.0, Math.sqrt(hitSqr / lengthSqr));
        return new PlatformRayHit(fraction, platformHit);
    }
}
