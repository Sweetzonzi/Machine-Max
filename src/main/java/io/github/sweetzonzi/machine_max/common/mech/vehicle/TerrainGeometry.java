package io.github.sweetzonzi.machine_max.common.mech.vehicle;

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

    private final Surface[] surfaces;
    private final Vector3f bodyUp = new Vector3f();
    private final Vector3f childUp = new Vector3f();

    /**
     * 从已完成质心换基的复合碰撞形状建立地形几何缓存。
     *
     * @param shape 零件刚体使用的复合碰撞形状
     * @param wheelShapes 以子形状原生 ID 为键的轮面分类表；值为 {@code true} 表示轮面，
     *                    值为 {@code false} 表示不参与地形接触的辅助形状
     */
    TerrainGeometry(CompoundCollisionShape shape, Map<Long, Boolean> wheelShapes) {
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
