package io.github.sweetzonzi.machine_max.common.mech.projectile;

import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkManager;
import cn.solarmoon.spark_core.physics.terrain.SectionFluidIndex;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.phys.Vec3;

/** 物理线程沿实际飞行线段找水面交点。只读 Spark 区段快照，空区段整段跳过。 */
public final class ProjectileWaterCrossings {
    /** 近水平横过水柱侧缘时，只有贴近液面的两层微体素可以带起水花。 */
    private static final double SKIM_DEPTH = 2.0 / SectionFluidIndex.Q;

    private ProjectileWaterCrossings() {}

    /** 物理线程同步接收按飞行顺序排列的入水与出水点。 */
    @FunctionalInterface
    public interface Visitor {
        /**
         * 物理线程收到一次露出水面的穿越。水柱侧缘的浅擦点沿竖直方向对齐到水面。
         *
         * @param point 水面世界坐标，格
         * @param entering true 表示入水，false 表示出水
         */
        void cross(Vec3 point, boolean entering);
    }

    /**
     * 物理线程从起点开区间追踪到终点闭区间，避免相邻物理步重复报告公共端点。
     * 按区段和方块边界分段，分别检测格内水平液面与相邻格的干湿变化。
     * 只要流体连续，区段边界、同列水源与流水间的分界都不会触发水花。
     *
     * @param physics 当前物理世界
     * @param start 本段起点，世界坐标，格
     * @param end 本段实际到达的位置，世界坐标，格
     * @param visitor 按飞行顺序调用的水面接收器，无交点时不调用
     */
    public static void trace(PhysicsLevel physics, Vec3 start, Vec3 end, Visitor visitor) {
        double dx = end.x - start.x, dy = end.y - start.y, dz = end.z - start.z;
        if (!Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)
                || (dx == 0 && dy == 0 && dz == 0)) return;
        PhysicsChunkManager terrain = physics.getTerrainManager();
        SectionFluidIndex index = null;
        int cx = Integer.MIN_VALUE, cy = 0, cz = 0;
        float[] height = null;
        int lastId = -1, lastX = 0, lastZ = 0;
        double lastTop = 0;
        double t = 0;
        while (t <= 1) {
            int x = cell(start.x, dx, t), y = cell(start.y, dy, t), z = cell(start.z, dz, t);
            if (cx != x >> 4 || cy != y >> 4 || cz != z >> 4) {
                cx = x >> 4;
                cy = y >> 4;
                cz = z >> 4;
                var section = terrain.getSectionByCoords(cx, cz, cy);
                index = section == null ? null : section.getFluidIndex();
            }

            // 干层可一次走到本层或区段边界。含液层内的列需逐列核对水位差。
            boolean fluidLayer = index != null && (index.getLayerMask() & (1 << (y & 15))) != 0;
            int mask = fluidLayer ? 0 : 15;
            double next = Math.min(boundary(start.y, dy, y, index == null ? 15 : 0),
                    Math.min(boundary(start.x, dx, x, mask), boundary(start.z, dz, z, mask)));
            if (!(next > t)) return;

            int id = -1;
            double top = Double.NEGATIVE_INFINITY;
            if (fluidLayer) {
                if (height == null) height = new float[1];
                id = index.sampleLocal(x & 15, y & 15, z & 15, cy << 4, y, height);
                if (id >= 0) {
                    top = height[0];
                    // 当前区段的截断高度可能位于水柱内部，上方区段即使暂未加载也不能在此喷溅。
                    if ((y & 15) == 15 && index.reachesTop(SectionFluidIndex.colIndexOf(x & 15, z & 15))) {
                        top = Double.POSITIVE_INFINITY;
                    }
                }
            }

            // 取 t 沿飞行方向一侧的干湿状态。恰在格边上的交点统一由边界分支处理。
            double plane = dy == 0 ? Double.POSITIVE_INFINITY : (top - start.y) / dy;
            boolean wet = id >= 0 && (dy < 0 ? plane <= t : dy > 0 ? plane > t : start.y < top);
            // 纯竖直换层只接受从上方入水或向上出水，排除极浅流水的底面。
            if (t > 0 && wet != (lastId >= 0) && (x != lastX || z != lastZ || wet == (dy < 0))) {
                emit(terrain, start.lerp(end, t), wet, wet ? id : lastId, wet ? top : lastTop,
                        wet ? x : lastX, wet ? z : lastZ, visitor);
            }
            if (id >= 0 && plane > t && plane < next && plane <= 1) {
                wet = !wet;
                emit(terrain, start.lerp(end, plane), wet, id, top, x, z, visitor);
            }
            lastId = wet ? id : -1;
            lastX = x;
            lastZ = z;
            lastTop = top;
            t = next;
        }
    }

    /**
     * 物理线程选取参数点沿运动方向紧邻的单元。用边界参数核对插值舍入，兼容负方向整格起点。
     *
     * @param origin 起点轴坐标，格
     * @param delta 该轴有符号位移，格
     * @param t 本段参数，范围 0 到 1
     * @return 进入的单元坐标，轴向静止时按向下取整归属
     */
    private static int cell(double origin, double delta, double t) {
        int cell = (int) Math.floor(Math.fma(delta, t, origin));
        if (delta > 0 && (cell + 1.0 - origin) / delta <= t) return cell + 1;
        if (delta < 0 && (cell - origin) / delta <= t) return cell - 1;
        return cell;
    }

    /**
     * 物理线程计算前方的方块或区段边界。
     *
     * @param origin 起点轴坐标，格
     * @param delta 该轴有符号位移，格
     * @param cell 当前单元的世界坐标
     * @param mask 低位掩码，0 逐格推进，15 跳过区段
     * @return 边界的线段参数，与边界平行时返回正无穷
     */
    private static double boundary(double origin, double delta, int cell, int mask) {
        if (delta == 0) return Double.POSITIVE_INFINITY;
        double face = delta > 0 ? (cell | mask) + 1.0 : (cell & ~mask);
        return (face - origin) / delta;
    }

    /**
     * 物理线程只报告接近自由水面的交点。液体类型在本次查询内解析，避免跨资源重载持有运行时编号。
     *
     * @param terrain 区段快照管理器
     * @param point 弹道交点，世界坐标，格
     * @param entering 是否入水
     * @param id 交点湿侧的流体编号
     * @param top 湿侧液面高度，世界坐标，格
     * @param x 湿侧方块 X
     * @param z 湿侧方块 Z
     * @param visitor 水面接收器
     */
    private static void emit(PhysicsChunkManager terrain, Vec3 point, boolean entering, int id,
                             double top, int x, int z, Visitor visitor) {
        if (top - point.y > SKIM_DEPTH) return;
        var fluid = BuiltInRegistries.FLUID.byId(id);
        if (fluid == null || !fluid.defaultFluidState().is(FluidTags.WATER)) return;
        int above = (int) Math.ceil(top);
        if (terrain.getBlockSnapshotAt(new BlockPos(x, above, z)) != null
                || terrain.isSubmerged(x + 0.5, above, z + 0.5)) return;
        visitor.cross(new Vec3(point.x, top, point.z), entering);
    }
}
