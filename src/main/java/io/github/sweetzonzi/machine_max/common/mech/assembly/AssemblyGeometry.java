package io.github.sweetzonzi.machine_max.common.mech.assembly;

import cn.solarmoon.spark_core.physics.body.PhysicsBodyState;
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
 * 单个装配体的主线程几何。结构绑定共享，物理和呈现分别维护采样进度。
 * 拓扑修改直接丢弃绑定，因此同数量换件与分合车也会中断正在进行的采集。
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

    private Sample physical, presented;
    private Accumulator physicsWork, presentationWork;
    private boolean collecting;
    private int received;

    AssemblyGeometry(IPartAssembly owner, AssemblyTopology<?> topology, Supplier<SubPart> selectRoot) {
        this.owner = owner;
        this.topology = topology;
        this.selectRoot = selectRoot;
    }

    /** 主线程在拓扑、形状或挂入状态变化时断开两个批次和客户端连续运动历史。 */
    public void invalidate() {
        root = null;
        physical = null;
        cancelPresentation();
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

    /** 主线程在离线布放位置变化或所属维度完成快照同步后清空物理结果，保留结构和呈现数据。 */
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

    /** 客户端主线程在本刻对象结算前开启一次按需采集。 */
    public void beginPresentation() {
        cancelPresentation();
        collecting = bind();
    }

    /** 客户端主线程判断本批是否需要子件贡献，未订阅时跳过位姿读取。 */
    public boolean collecting() {
        return collecting;
    }

    /**
     * 客户端主线程随对象管理器的单次遍历贡献一个子件。首次贡献冻结根位姿，根可最后到达。
     * @param sub 属于本宿主的存活子件
     * @param state 剔除盒使用的单件快照，缺失或与呈现右端不符时按当前位姿求世界盒
     */
    public void contribute(SubPart sub, @Nullable PhysicsBodyState state) {
        if (!collecting || sub.part.assembly != owner) return;
        if (received++ == 0) {
            if (presentationWork == null) presentationWork = new Accumulator();
            presentationWork.start(root.getPresentationPosition(), root.getPresentationRotation());
        }
        var position = sub.getPresentationPosition();
        var rotation = sub.getPresentationRotation();
        BoundingBox bounds = null;
        if (state != null) {
            var pose = state.getTransform();
            var p = pose.getTranslation();
            if (position.x == p.x && position.y == p.y && position.z == p.z
                    && rotation.equals(SparkMathKt.toQuaternionf(pose.getRotation()))) {
                bounds = state.getCachedBoundingBox();
            }
        }
        presentationWork.add(sub.attr.getLocalBounds(), position, rotation, bounds, 0);
    }

    /** 客户端主线程在全部对象结算完毕后发布完整批次。零贡献、缺件或结构中断时无结果。 */
    public void finishPresentation() {
        presented = collecting && received == expected ? presentationWork.finish(volume) : null;
        collecting = false;
    }

    /** 客户端主线程在无需求、离场或结构变化时释放当批结果。 */
    public void cancelPresentation() {
        collecting = false;
        received = 0;
        presented = null;
    }

    /** 客户端主线程只读本批已发布结果，未完成时为空。 */
    @Nullable Sample presentation() {
        return presented;
    }

    /** 主线程逐件合并参考根局部盒、世界盒和浮力外延。每个采样通道复用自己的工作区。 */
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
         * @param bounds 同姿态的世界快照盒，呈现与快照错开时为空
         * @param reach 独立浮力几何半径（格），零表示无外延
         */
        void add(AABB box, Vec3 p, Quaternionf q, @Nullable BoundingBox bounds, double reach) {
            axes.set(q.normalize());
            inverse.transform(delta.set(p.x - origin.x, p.y - origin.y, p.z - origin.z));
            local.addBox(box, inverse.mul(axes, relative), delta.x, delta.y, delta.z);
            if (bounds == null) {
                world.addBox(box, axes, p.x, p.y, p.z);
            } else {
                var center = bounds.getCenter(cachedCenter);
                world.add(center.x, center.y, center.z, bounds.getXExtent(), bounds.getYExtent(), bounds.getZExtent());
            }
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
