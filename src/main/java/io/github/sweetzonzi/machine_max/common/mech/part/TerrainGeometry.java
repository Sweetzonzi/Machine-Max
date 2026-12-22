package io.github.sweetzonzi.machine_max.common.mech.part;

import com.jme3.bullet.collision.shapes.*;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import jme3utilities.math.MyQuaternion;

import java.util.Map;
import java.util.function.LongPredicate;

/**
 * 缓存复合碰撞形状中参与地形接触的子形状几何。
 * <p>缓存建立在复合形状完成质心换基之后，并保留 Bullet 子形状 ID，以便接触回调按原索引查找几何。</p>
 * <p>本类由物理线程读取，构造后不再修改。</p>
 */
final class TerrainGeometry {
    @FunctionalInterface
    private interface Extent {
        /**
         * 计算子形状沿给定方向从局部原点向下的支撑投影长度。
         *
         * @param up 世界上方向在子形状局部坐标中的单位向量
         * @return 从子形状局部原点到最低支撑点的距离，单位为米
         */
        float down(Vector3f up);
    }

    /**
     * 记录一个地形接触子形状及其局部几何。
     *
     * @param id Bullet 子形状的原生标识
     * @param offset 子形状质心换基后的局部偏移，单位为米
     * @param rotation 子形状相对复合形状的局部旋转
     * @param extent 支撑投影函数；不支持的形状类型为 {@code null}
     * @param wheel 该子形状是否为轮面球形接触体
     */
    private record Surface(long id, Vector3f offset, Quaternion rotation, Extent extent, boolean wheel) {}

    /** 翻车／倒扣／侧装保护阈值：世界朝上分量低于此值时停用倾斜参考面，退回原始 Bullet 碰撞。 */
    static final float MIN_UP_Y = 0.2f;
    /** 上坡端允许的额外抬升封顶（米），用于补偿方块中心相对前悬末端的半格偏移。 */
    static final float MAX_EXTRA_RISE = 0.5f;

    /**
     * 描述单个物理步内零件的连续倾斜参考底面。
     * <p>查询点只取方块列水平中心 {@code (bx + 0.5, bz + 0.5)}，不读取接触点 Y，
     * 保证同一物理步内同一方块上的多条接触得到一致的可爬判定。</p>
     *
     * @param posX      刚体质心世界 X（米）
     * @param posY      刚体质心世界 Y（米）
     * @param posZ      刚体质心世界 Z（米）
     * @param upX       零件世界朝上单位向量 X
     * @param upY       零件世界朝上单位向量 Y
     * @param upZ       零件世界朝上单位向量 Z
     * @param localMinY 零件沿自身局部朝上轴的最低底面偏移（米）
     * @param minY      当前姿态下允许参考底高的下界（世界 Y，米；锁死下坡端不向下外推）
     * @param maxY      当前姿态下允许参考底高的上界（世界 Y，米；平地时等于 {@code minY}）
     * @param enabled   参考面是否有效；翻车或无激活地形形状时为 {@code false}
     */
    record BottomPlane(float posX, float posY, float posZ,
                       float upX, float upY, float upZ,
                       float localMinY, float minY, float maxY,
                       boolean enabled) {
        static final BottomPlane DISABLED = new BottomPlane(0f, 0f, 0f, 0f, 1f, 0f, 0f, Float.NaN, Float.NaN, false);

        /**
         * 构造水平标量参考面，供平地退化、扩展形状回退或非辅助轮面刚体使用。
         *
         * @param bottomY 标量参考底高（世界 Y，米）；非有限时返回 {@link #DISABLED}
         * @return 水平参考面；{@code bottomY} 非有限时返回 {@link #DISABLED}
         */
        static BottomPlane flat(float bottomY) {
            if (!Float.isFinite(bottomY)) return DISABLED;
            return new BottomPlane(0f, bottomY, 0f, 0f, 1f, 0f, 0f, bottomY, bottomY, true);
        }

        /**
         * 查询指定水平世界位置处的连续参考底高。
         *
         * @param worldX 查询点世界 X（通常取 {@code bx + 0.5}）
         * @param worldZ 查询点世界 Z（通常取 {@code bz + 0.5}）
         * @return 夹紧在 {@code [minY, maxY]} 内的参考底高（米）；参考面停用时返回 {@link Float#NaN}
         */
        float referenceY(double worldX, double worldZ) {
            if (!enabled) return Float.NaN;
            if (minY == maxY) return minY;
            double planeY = posY + (localMinY - upX * (worldX - posX) - upZ * (worldZ - posZ)) / upY;
            if (!Double.isFinite(planeY)) return Float.NaN;
            return Math.clamp((float) planeY, minY, maxY);
        }
    }

    private final Surface[] surfaces;
    /** 模型默认朝上轴换基到刚体质心局部空间后的单位向量。 */
    private final Vector3f localUp;
    private final Vector3f bodyUp = new Vector3f();
    private final Vector3f childUp = new Vector3f();
    private final Vector3f worldUp = new Vector3f();
    private final Vector3f slopeLocal = new Vector3f();
    private final Vector3f slopeDir = new Vector3f();
    private final Vector3f childLocalUp = new Vector3f();
    private final Vector3f childSlopeDown = new Vector3f();

    /**
     * 从已完成质心换基的复合碰撞形状建立地形几何缓存（质心无旋转时使用）。
     *
     * @param shape       零件刚体使用的复合碰撞形状
     * @param wheelShapes 以子形状原生 ID 为键的轮面分类表；值为 {@code true} 表示轮面，
     *                    值为 {@code false} 表示不参与地形接触的辅助形状
     */
    TerrainGeometry(CompoundCollisionShape shape, Map<Long, Boolean> wheelShapes) {
        this(shape, wheelShapes, Quaternion.IDENTITY);
    }

    /**
     * 从已完成质心换基的复合碰撞形状与质心旋转建立地形几何缓存。
     *
     * @param shape              零件刚体使用的复合碰撞形状
     * @param wheelShapes        以子形状原生 ID 为键的轮面分类表；值为 {@code true} 表示轮面，
     *                           值为 {@code false} 表示不参与地形接触的辅助形状
     * @param massCenterRotation 质心相对 {@code start_bone} 的局部旋转；用于还原零件设计态的朝上轴
     */
    TerrainGeometry(CompoundCollisionShape shape, Map<Long, Boolean> wheelShapes, Quaternion massCenterRotation) {
        var children = shape.listChildren();
        surfaces = new Surface[children.length];
        for (int i = 0; i < children.length; i++) {
            var child = children[i];
            long id = child.getShape().nativeId();
            Boolean wheel = wheelShapes.get(id);
            if (Boolean.FALSE.equals(wheel)) continue; // 拾取圆柱不参与地形接触
            surfaces[i] = new Surface(id, child.copyOffset(null), child.copyRotation(null),
                    extent(child.getShape()), Boolean.TRUE.equals(wheel));
        }
        Quaternion mcRot = massCenterRotation == null ? Quaternion.IDENTITY : massCenterRotation;
        this.localUp = MyQuaternion.rotateInverse(mcRot, Vector3f.UNIT_Y, new Vector3f()).normalize();
    }

    /**
     * 为支持的碰撞形状建立支撑投影函数。
     * <p>形状尺寸由属性构建流程给出，已经包含变体缩放。</p>
     *
     * @param shape 待缓存的 Bullet 碰撞形状
     * @return 可计算支撑投影的函数；扩展形状不受支持时返回 {@code null}
     */
    private static Extent extent(CollisionShape shape) {
        if (shape instanceof BoxCollisionShape box) {
            Vector3f half = box.getHalfExtents(null);
            return up -> Math.abs(up.x) * half.x + Math.abs(up.y) * half.y + Math.abs(up.z) * half.z;
        }
        if (shape instanceof SphereCollisionShape ball) {
            float radius = ball.getRadius();
            return up -> radius;
        }
        if (shape instanceof MultiSphere ball && ball.countSpheres() == 1) {
            float radius = ball.getRadius(0);
            Vector3f center = ball.copyCenter(0, null);
            return up -> radius - up.dot(center);
        }
        if (shape instanceof CapsuleCollisionShape capsule) {
            int axis = capsule.getAxis();
            float half = capsule.getHeight() / 2f;
            float radius = capsule.getRadius();
            return up -> half * Math.abs(up.get(axis)) + radius;
        }
        if (shape instanceof CylinderCollisionShape cylinder) {
            int axis = cylinder.getAxis();
            Vector3f half = cylinder.getHalfExtents(null);
            // Bullet 的圆柱先按 margin 内缩，最后沿支撑方向补回圆角。
            float margin = cylinder.getMargin();
            float length = half.get(axis) - margin;
            float radius = half.get(axis == 0 ? 1 : 0) - margin;
            return up -> {
                float axial = Math.abs(up.get(axis));
                return axial * length + (float) Math.sqrt(Math.max(0f, 1f - axial * axial)) * radius + margin;
            };
        }
        return null;
    }

    /**
     * 计算当前姿态下所有激活地形子形状的最低世界高度。
     * <p>逐个投影子形状可忽略复合包围盒内没有碰撞体的空隙。若遇到不支持的激活形状，返回 {@link Float#NaN}，
     * 由调用方改用通用形状查询。</p>
     * <p>调用线程：物理线程。</p>
     *
     * @param position 复合刚体的位置，单位为米
     * @param rotation 复合刚体的世界旋转
     * @param active 判断子形状 ID 当前是否激活的函数
     * @return 当前最低地形支撑高度，单位为米；没有激活的地形形状时返回正无穷，不支持的形状返回 NaN
     */
    float minY(Vector3f position, Quaternion rotation, LongPredicate active) {
        MyQuaternion.rotateInverse(rotation, Vector3f.UNIT_Y, bodyUp);
        float bottom = Float.POSITIVE_INFINITY;
        for (Surface s : surfaces) {
            if (s == null || !active.test(s.id)) continue;
            if (s.extent == null) return Float.NaN; // 扩展形状回退到通用探测
            MyQuaternion.rotateInverse(s.rotation, bodyUp, childUp);
            bottom = Math.min(bottom, bodyUp.dot(s.offset) - s.extent.down(childUp));
        }
        return position.y + bottom;
    }

    /**
     * 计算当前姿态下基于部件自身倾斜底面的连续参考底高平面（方案 A）。
     * <p>当世界朝上分量低于 {@link #MIN_UP_Y}（翻车／倒扣／侧装）或无激活地形形状时，
     * 返回 {@link BottomPlane#DISABLED}；遇到不支持的扩展形状时返回 {@code null}，由调用方退回通用标量最低点。</p>
     * <p>调用线程：物理线程。</p>
     *
     * @param position 复合刚体的世界位置，单位为米
     * @param rotation 复合刚体的世界旋转
     * @param active   判断子形状 ID 当前是否激活的函数
     * @return 连续倾斜参考底面；不支持的扩展形状返回 {@code null}；翻车或无有效形状返回 {@link BottomPlane#DISABLED}
     */
    BottomPlane bottomPlane(Vector3f position, Quaternion rotation, LongPredicate active) {
        MyQuaternion.rotate(rotation, localUp, worldUp);
        if (!Float.isFinite(worldUp.y) || worldUp.y < MIN_UP_Y) {
            return BottomPlane.DISABLED;
        }
        MyQuaternion.rotateInverse(rotation, Vector3f.UNIT_Y, bodyUp);

        // 将世界朝上轴分解为沿 localUp 分量与垂直于 localUp 的上坡方向分量。
        float upDot = bodyUp.dot(localUp);
        slopeLocal.set(
                bodyUp.x - upDot * localUp.x,
                bodyUp.y - upDot * localUp.y,
                bodyUp.z - upDot * localUp.z);
        float slopeMag = slopeLocal.length();
        boolean tilted = slopeMag > 1e-6f;
        if (tilted) {
            slopeDir.set(slopeLocal).divideLocal(slopeMag);
        }

        float worldBottom = Float.POSITIVE_INFINITY;
        float localBottom = Float.POSITIVE_INFINITY;
        float maxSlopeReach = Float.NEGATIVE_INFINITY;
        boolean anyActive = false;

        for (Surface s : surfaces) {
            if (s == null || !active.test(s.id)) continue;
            if (s.extent == null) return null; // 扩展形状交由调用方回退到通用标量探测
            anyActive = true;

            MyQuaternion.rotateInverse(s.rotation, bodyUp, childUp);
            worldBottom = Math.min(worldBottom, bodyUp.dot(s.offset) - s.extent.down(childUp));

            MyQuaternion.rotateInverse(s.rotation, localUp, childLocalUp);
            localBottom = Math.min(localBottom, localUp.dot(s.offset) - s.extent.down(childLocalUp));

            if (tilted) {
                // 沿 +slopeDir 的最大投影等价于对 -slopeDir 取向下支撑长度。
                MyQuaternion.rotateInverse(s.rotation, slopeDir, childSlopeDown).negateLocal();
                maxSlopeReach = Math.max(maxSlopeReach, slopeDir.dot(s.offset) + s.extent.down(childSlopeDown));
            }
        }

        if (!anyActive || !Float.isFinite(worldBottom) || !Float.isFinite(localBottom)) {
            return BottomPlane.DISABLED;
        }

        float bodyMinY = position.y + worldBottom;
        if (!tilted) {
            return BottomPlane.flat(bodyMinY);
        }

        float highEndY = Math.max(bodyMinY, position.y + worldUp.y * localBottom + slopeMag * maxSlopeReach);
        float extra = Math.min(MAX_EXTRA_RISE, (highEndY - bodyMinY) * 0.5f);
        float maxY = highEndY + extra;
        return new BottomPlane(
                position.x, position.y, position.z,
                worldUp.x, worldUp.y, worldUp.z,
                localBottom, bodyMinY, maxY, true);
    }

    /**
     * 查询指定子形状在当前姿态下用于地形接触的参考中心。
     * <p>轮面使用偏移后的子球球心，其他形状以及位于质心上的轮面沿用刚体位置。</p>
     * <p>调用线程：物理线程。</p>
     *
     * @param index Bullet 子形状索引
     * @param position 复合刚体的位置，单位为米
     * @param rotation 复合刚体的世界旋转
     * @return 轮面球心或刚体中心的世界坐标；返回的向量可能与 {@code position} 为同一实例
     */
    Vector3f center(int index, Vector3f position, Quaternion rotation) {
        Surface s = surfaces[index];
        if (s == null || !s.wheel || s.offset.lengthSquared() == 0f) return position;
        return MyQuaternion.rotate(rotation, s.offset, null).addLocal(position);
    }
}
