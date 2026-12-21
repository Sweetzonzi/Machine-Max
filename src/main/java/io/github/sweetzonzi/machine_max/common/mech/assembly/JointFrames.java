package io.github.sweetzonzi.machine_max.common.mech.assembly;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.joints.JointEnd;
import com.jme3.bullet.joints.New6Dof;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * 两个刚体质心系中的安装帧。物理线程绑定时读取一次，换关节或改变旋转顺序后重新绑定。
 * IK 与正向运动学共享轴序。轴的目标、限位和被动轴取值由调用方决定。
 */
public final class JointFrames {
    public final Matrix4fc a;
    public final Matrix4fc b;
    public final RotationOrder order;
    private final Matrix4fc inverseA;
    private final Matrix4fc inverseB;
    private final int[] axes;

    public JointFrames(New6Dof joint, RotationOrder order) {
        this(SparkMathKt.toMatrix4f(joint.getFrameTransform(JointEnd.A, null)),
                SparkMathKt.toMatrix4f(joint.getFrameTransform(JointEnd.B, null)), order);
    }

    public JointFrames(Matrix4fc a, Matrix4fc b, RotationOrder order) {
        this.a = new Matrix4f(a);
        this.b = new Matrix4f(b);
        this.order = order;
        inverseA = a.invertAffine(new Matrix4f());
        inverseB = b.invertAffine(new Matrix4f());
        // Bullet 按给定顺序分解逆相对旋转。复原 B 在 A 中的姿态时倒序、反号。
        String rotation = order.name();
        axes = new int[]{0, 1, 2, 3 + rotation.charAt(2) - 'X',
                3 + rotation.charAt(1) - 'X', 3 + rotation.charAt(0) - 'X'};
    }

    /** 从骨架的变换顺序映射到 Bullet 轴号。 */
    public int axis(int slot) { return axes[slot]; }

    /**
     * 给定父刚体姿态和按 Bullet 轴号排列的六个坐标（米、弧度），写出子刚体姿态。
     * 正向为 parent · A · relative · B⁻¹，反向对 relative 先逆旋转再逆平移。
     */
    public Matrix4f compose(Matrix4fc parent, boolean fromA, float[] coordinates, Matrix4f child) {
        parent.mul(fromA ? a : b, child);
        if (fromA) child.translate(coordinates[0], coordinates[1], coordinates[2]);
        for (int i = 0; i < 3; i++) {
            int id = axes[fromA ? 3 + i : 5 - i];
            float angle = fromA ? -coordinates[id] : coordinates[id];
            switch (id) {
                case 3 -> child.rotateX(angle);
                case 4 -> child.rotateY(angle);
                case 5 -> child.rotateZ(angle);
            }
        }
        if (!fromA) child.translate(-coordinates[0], -coordinates[1], -coordinates[2]);
        return child.mul(fromA ? inverseB : inverseA);
    }
}
