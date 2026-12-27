package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.util.geometry.ConvexHull2D;
import io.github.sweetzonzi.machine_max.util.geometry.Vec2;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * 凸子形状或连续承载带在一个顶高上的不可变投影。顶点为 1/256 m 定点世界 XZ，包围盒单位 m。
 * 物理线程冻结单步轮廓，主线程仅在同一来源内合并相邻轮廓。
 */
record ScrapeFace(List<Vec2> points, double minX, double maxX, double minZ, double maxZ) {
    private static final int Q = ContactPatchMesh.UNITS_PER_METER;
    private static final int MAX_VERTICES = 64;

    /**
     * 主线程取首尾轮心之间的履带接地矩形，两端各延伸半个等效接地长度。
     * 单轮承重时用主动轮轴的水平垂线确定方向。
     *
     * @param x 前缘接地点世界 X，单位 m
     * @param z 前缘接地点世界 Z，单位 m
     * @param rearX 后缘接地点世界 X，单位 m
     * @param rearZ 后缘接地点世界 Z，单位 m
     * @param tx 履带纵向水平单位向量 X 分量
     * @param tz 履带纵向水平单位向量 Z 分量
     * @param width 接地全宽，单位 m，范围 (0, 2]
     * @return 量化后的承载面，退化或超出单面跨度上限时为 null
     */
    static ScrapeFace belt(double x, double z, double rearX, double rearZ, double tx, double tz, float width) {
        double length = Math.hypot(x - rearX, z - rearZ);
        if (length > 1. / Q) {
            tx = (x - rearX) / length;
            tz = (z - rearZ) / length;
        }
        double dx = tx * RutTrail.FOOTPRINT * .5, dz = tz * RutTrail.FOOTPRINT * .5;
        double wx = -tz * width * .5, wz = tx * width * .5;
        return of(ConvexHull2D.hull(List.of(
                fixed(x + dx + wx, z + dz + wz), fixed(x + dx - wx, z + dz - wz),
                fixed(rearX - dx - wx, rearZ - dz - wz), fixed(rearX - dx + wx, rearZ - dz + wz))));
    }

    /**
     * 主线程将水平世界坐标对齐到雕刻指令精度。
     *
     * @param x 世界 X，单位 m
     * @param z 世界 Z，单位 m
     * @return 以 1/256 m 为单位的 XZ 坐标
     */
    private static Vec2 fixed(double x, double z) {
        return new Vec2(Math.round(x * Q), Math.round(z * Q));
    }

    /**
     * 物理线程或主线程核验凸包跨度，密集轮廓取周向子集，保留的弦完全落在凸包内。
     * @param hull 逆时针且不含共线点的定点轮廓
     * @return 可提交的投影，退化或超出库单面跨度时为 null
     */
    static ScrapeFace of(List<Vec2> hull) {
        if (hull.size() < 3) return null;
        double x0 = Double.POSITIVE_INFINITY, z0 = x0, x1 = -x0, z1 = -x0;
        for (var p : hull) {
            x0 = Math.min(x0, p.x());
            z0 = Math.min(z0, p.y());
            x1 = Math.max(x1, p.x());
            z1 = Math.max(z1, p.y());
        }
        if (x1 - x0 > 8 * Q || z1 - z0 > 8 * Q) return null;
        if (hull.size() > MAX_VERTICES) {
            var reduced = new ArrayList<Vec2>(MAX_VERTICES);
            for (int i = 0; i < MAX_VERTICES; i++) reduced.add(hull.get(i * hull.size() / MAX_VERTICES));
            hull = reduced;
        }
        return new ScrapeFace(List.copyOf(hull), x0 / Q, x1 / Q, z0 / Q, z1 / Q);
    }

    /**
     * 物理线程取横向投影宽度作为摩擦功分摊尺度。原地旋转时取短边。
     * @param velocity 刚体质心世界速度，单位 m/s
     * @return 横向接触宽度，单位 m
     */
    float width(Vector3f velocity) {
        double speed = Math.hypot(velocity.x, velocity.z);
        if (speed < .01) return (float) Math.min(maxX - minX, maxZ - minZ);
        double lo = Double.POSITIVE_INFINITY, hi = -lo;
        for (var p : points) {
            double d = (p.x() - minX * Q) * velocity.z - (p.y() - minZ * Q) * velocity.x;
            lo = Math.min(lo, d);
            hi = Math.max(hi, d);
        }
        return (float) ((hi - lo) / (Q * speed));
    }

    /**
     * 主线程合并同一来源相邻子步的投影，允许顶点数量和顺序随姿态改变。
     * @param other 终点投影
     * @return 含两端的扫掠面，超出单面跨度限制时为 null
     */
    ScrapeFace sweep(ScrapeFace other) {
        if (equals(other)) return this;
        var both = new ArrayList<>(points);
        both.addAll(other.points);
        return of(ConvexHull2D.hull(both));
    }

    /**
     * 主线程判断轮廓是否只发生平移。只有轮廓一致的共线移动允许合段。
     * @param other 另一物理子步的轮廓
     * @return 顶点相对首点坐标完全相同时为真
     */
    boolean translated(ScrapeFace other) {
        if (points.size() != other.points.size()) return false;
        var delta = other.points.getFirst().sub(points.getFirst());
        for (int i = 1; i < points.size(); i++) {
            if (!other.points.get(i).sub(points.get(i)).equals(delta)) return false;
        }
        return true;
    }

    /**
     * 主线程按凸多边形和方格的分离轴筛除包围盒空角。
     * @param pos 候选地表方块
     * @return 水平投影可能相交时为真
     */
    boolean covers(BlockPos pos) {
        double x = pos.getX(), z = pos.getZ();
        if (x >= maxX || x + 1 <= minX || z >= maxZ || z + 1 <= minZ) return false;
        var a = points.getLast();
        for (var b : points) {
            double dx = b.x() - a.x(), dz = b.y() - a.y();
            double px = (x + (dz < 0 ? 1 : 0)) * Q, pz = (z + (dx > 0 ? 1 : 0)) * Q;
            if (dx * (pz - a.y()) <= dz * (px - a.x())) return false;
            a = b;
        }
        return true;
    }

    /**
     * 主线程生成 VoxelCarve 的同高世界坐标环。
     * @param top16 地表顶高，单位 1/16 m
     * @return 未重复首点的凸多边形
     */
    List<Vec3> vertices(int top16) {
        return points.stream().map(p -> new Vec3(p.x() / Q, top16 / 16., p.y() / Q)).toList();
    }
}
