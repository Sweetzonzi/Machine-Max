package io.github.sweetzonzi.machine_max.common.mech.assembly;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bounding.BoundingBox;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3d;
import org.joml.Quaternionf;
import org.joml.Vector3d;

import java.util.function.Supplier;

/**
 * 装配体主线程按需合并刚体快照。结构绑定保留参考根与形状体积，同一批次的查询共享完整几何。
 * 结构变化使绑定失效，物理快照就绪只清空聚合结果。
 */
public final class AssemblyGeometry {
    /**
     * 整个装配体一次聚合的只读结果。参考根位姿与局部盒配对，允许在下一次聚合后继续读取。
     * 世界盒合并所有成员，地形盒另含浮力外延。位置与盒以格计，形状体积以格³计，包含重叠。
     */
    public record Sample(Vec3 referencePosition, Quaternionf referenceRotation, AABB localBounds,
                         AABB worldBounds, AABB terrainBounds, double shapeVolume) {
        public Sample {
            referenceRotation = new Quaternionf(referenceRotation);
        }

        /** 主线程读取参考根到世界的旋转副本，可由调用方修改。 */
        @Override
        public Quaternionf referenceRotation() {
            return new Quaternionf(referenceRotation);
        }
    }

    private final IPartAssembly owner;
    private final AssemblyTopology<?> topology;
    private final Supplier<SubPart> selectRoot;
    private SubPart root;
    private int expected;
    private double volume;
    private long generation;

    private Sample physical;
    private Accumulator physicsWork;

    AssemblyGeometry(IPartAssembly owner, AssemblyTopology<?> topology, Supplier<SubPart> selectRoot) {
        this.owner = owner;
        this.topology = topology;
        this.selectRoot = selectRoot;
    }

    /** 主线程在拓扑、形状或挂入状态变化时清空结构与几何，并断开客户端连续运动历史。 */
    public void invalidate() {
        root = null;
        physical = null;
        generation++;
    }

    /** 主线程读取本宿主的结构代次，仅用于判断连续效果是否跨越重绑定。 */
    public long generation() {
        return generation;
    }

    /** 主线程在首次需求时选根并汇总各安装实例。空结构或参考根不属于本结构时返回 false。 */
    private boolean bind() {
        if (root != null) return !root.isRemoved;
        var candidate = selectRoot.get();
        if (candidate == null || candidate.isRemoved) return false;
        expected = 0;
        volume = 0;
        for (var part : topology.installedParts()) {
            if (part.assembly != owner) continue;
            for (var sub : part.subParts.values()) {
                if (sub.isRemoved) continue;
                if (sub == candidate) root = sub;
                expected++;
                volume += sub.attr.getShapeVolume();
            }
        }
        return root != null;
    }

    /** 主线程在所属维度完成快照同步后清空物理结果，保留参考根、结构体积与效果连续性。 */
    public void invalidatePhysics() {
        physical = null;
    }

    /**
     * 主线程按需聚合各成员的刚体状态。离线布放和入世后的查询共用这套结果。
     * @return 整体几何，缺少参考根、成员状态不全或几何无效时为空
     */
    @Nullable Sample physics() {
        if (physical != null) return physical;
        if (!bind()) return null;
        var reference = root.body.getBodyStateOrNull();
        if (reference == null) return null;
        if (physicsWork == null) physicsWork = new Accumulator();
        physicsWork.start(reference.getAbsoluteLocation(), SparkMathKt.toQuaternionf(reference.getTransform().getRotation()));
        int count = 0;
        for (var part : topology.installedParts()) {
            if (part.assembly != owner) continue;
            for (var sub : part.subParts.values()) {
                if (sub.isRemoved) continue;
                var state = sub.body.getBodyStateOrNull();
                if (state == null) return null;
                double reach = sub.getBuoyancyHandler() == null ? 0 : sub.attr.getBuoyancyGeometry().reach();
                physicsWork.add(sub.attr.getLocalBounds(), state.getAbsoluteLocation(),
                        SparkMathKt.toQuaternionf(state.getTransform().getRotation()), state.getCachedBoundingBox(), reach);
                count++;
            }
        }
        if (count == expected) physical = physicsWork.finish(volume);
        return physical;
    }

    /** 主线程逐件合并参考根局部盒、刚体世界盒和浮力外延，复用各次查询的工作区。 */
    static final class Accumulator {
        private final Extrema local = new Extrema(), world = new Extrema(), buoyancy = new Extrema();
        private final Matrix3d inverse = new Matrix3d(), axes = new Matrix3d(), relative = new Matrix3d();
        private final Vector3d delta = new Vector3d();
        private final com.jme3.math.Vector3f cachedCenter = new com.jme3.math.Vector3f();
        private Vec3 origin;
        private Quaternionf rotation;

        /**
         * 主线程冻结本批基准并重置极值，允许关节收拢时缩小范围。
         * @param origin 参考根的世界质心（格）
         * @param rotation 根到世界的旋转副本
         */
        void start(Vec3 origin, Quaternionf rotation) {
            this.origin = origin;
            this.rotation = rotation.normalize();
            inverse.set(this.rotation).transpose();
            local.clear();
            world.clear();
            buoyancy.clear();
        }

        /**
         * 主线程先在世界系求双精度位置差，再用根逆旋转变换位移。子件朝向只作用于形状。
         * @param box 刚体质心系下的局部盒（格）
         * @param p 世界质心（格）
         * @param q 刚体到世界的旋转副本
         * @param bounds 同一刚体状态中的世界碰撞盒（格）
         * @param reach 独立浮力几何半径（格），零表示无外延
         */
        void add(AABB box, Vec3 p, Quaternionf q, BoundingBox bounds, double reach) {
            axes.set(q.normalize());
            inverse.transform(delta.set(p.x - origin.x, p.y - origin.y, p.z - origin.z));
            local.addBox(box, inverse.mul(axes, relative), delta.x, delta.y, delta.z);
            var center = bounds.getCenter(cachedCenter);
            world.add(center.x, center.y, center.z, bounds.getXExtent(), bounds.getYExtent(), bounds.getZExtent());
            if (reach > 0) buoyancy.add(p.x, p.y, p.z, reach, reach, reach);
        }

        /**
         * 主线程在批次结束时分配结果盒。
         * @param volume 本结构的形状体积（格³）
         * @return 只读快照，空批或非有限几何返回空
         */
        @Nullable Sample finish(double volume) {
            if (!local.valid() || !world.valid() || !Double.isFinite(volume)) return null;
            AABB collision = world.bounds();
            AABB terrain = buoyancy.valid() ? collision.minmax(buoyancy.bounds()) : collision;
            return new Sample(origin, rotation, local.bounds(), collision, terrain, volume);
        }
    }

    private static final class Extrema {
        private double minX, minY, minZ, maxX, maxY, maxZ;

        /** 主线程重置为空集。 */
        void clear() {
            minX = minY = minZ = Double.POSITIVE_INFINITY;
            maxX = maxY = maxZ = Double.NEGATIVE_INFINITY;
        }

        /** 主线程用旋转矩阵变换偏心盒中心，用逐元素绝对值矩阵变换半长。所有长度单位为格。 */
        void addBox(AABB box, Matrix3d r, double x, double y, double z) {
            double ex = box.getXsize() * 0.5, ey = box.getYsize() * 0.5, ez = box.getZsize() * 0.5;
            double bx = box.minX + ex, by = box.minY + ey, bz = box.minZ + ez;
            add(x + r.m00 * bx + r.m10 * by + r.m20 * bz,
                    y + r.m01 * bx + r.m11 * by + r.m21 * bz,
                    z + r.m02 * bx + r.m12 * by + r.m22 * bz,
                    Math.abs(r.m00) * ex + Math.abs(r.m10) * ey + Math.abs(r.m20) * ez,
                    Math.abs(r.m01) * ex + Math.abs(r.m11) * ey + Math.abs(r.m21) * ez,
                    Math.abs(r.m02) * ex + Math.abs(r.m12) * ey + Math.abs(r.m22) * ez);
        }

        /** 主线程按三轴中心和非负半长（格）扩张范围。 */
        void add(double x, double y, double z, double ex, double ey, double ez) {
            minX = Math.min(minX, x - ex);
            minY = Math.min(minY, y - ey);
            minZ = Math.min(minZ, z - ez);
            maxX = Math.max(maxX, x + ex);
            maxY = Math.max(maxY, y + ey);
            maxZ = Math.max(maxZ, z + ez);
        }

        /** 主线程检查六个极值是否已由有限样本填充。 */
        boolean valid() {
            return Double.isFinite(minX) && Double.isFinite(minY) && Double.isFinite(minZ)
                    && Double.isFinite(maxX) && Double.isFinite(maxY) && Double.isFinite(maxZ);
        }

        /** 主线程生成不可变范围（格）。 */
        AABB bounds() {
            return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
        }
    }
}
