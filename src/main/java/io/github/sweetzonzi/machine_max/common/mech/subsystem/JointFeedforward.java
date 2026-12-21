package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.bullet.joints.JointEnd;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.JointDriverAxisAttr;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import jme3utilities.math.MyQuaternion;

import java.util.Map;

/** 每台启用前馈的驱动器独占一份。物理线程复用轴向、力臂和合力的暂存空间。 */
final class JointFeedforward {
    private static final int LINEAR = 0b000111;
    private static final int ANGULAR = 0b111000;
    private final float[] limits = new float[6];
    private final Matrix3f basis = new Matrix3f();
    private final Transform frame = new Transform();
    private final Quaternion rotation = new Quaternion();
    private final Vector3f x = new Vector3f();
    private final Vector3f y = new Vector3f();
    private final Vector3f z = new Vector3f();
    private final Vector3f scratch = new Vector3f();
    private final Vector3f output = new Vector3f();

    /**
     * 安装线程按 Bullet 轴号保存上限，未声明轴为零。
     *
     * @param axes 已合并默认值的驱动轴
     */
    JointFeedforward(Map<Axis, JointDriverAxisAttr> axes) {
        axes.forEach((axis, config) -> limits[axis.getValue()] = config.maxFeedforward());
    }

    /**
     * 物理线程只对本步被接管且未锁定的轴施力。输入按 B 端计，均保持不变。
     *
     * @param joint 当前连接的双端关节
     * @param drivenAxes 本步由动画或 IK 接管且已排除锁定轴的前馈掩码
     * @param force B 端枢轴处的世界空间力（N）
     * @param torque B 端枢轴处的世界空间力矩（N·m）
     */
    void apply(New6Dof joint, int drivenAxes, Vector3f force, Vector3f torque) {
        if ((drivenAxes & LINEAR) != 0 && Vector3f.isValidVector(force) && force.lengthSquared() > 0f) {
            joint.calculatedBasisA(basis);
            output.zero();
            for (int i = 0; i < 3; i++) {
                scratch.set(basis.get(0, i), basis.get(1, i), basis.get(2, i));
                add(drivenAxes, i, scratch, force.dot(scratch));
            }
            if (output.lengthSquared() > 0f) applyForce(joint);
        }
        if ((drivenAxes & ANGULAR) == 0 || !Vector3f.isValidVector(torque) || torque.lengthSquared() == 0f) return;

        // Spring2 的三个旋转约束轴通常不正交。用倒易基求各行的力矩，避免点积投影重复计入斜轴。
        joint.getAxis(0, x);
        joint.getAxis(1, y);
        joint.getAxis(2, z);
        float det = x.dot(y.cross(z, scratch));
        if (!Float.isFinite(det) || Math.abs(det) < 1e-5f) return;
        output.zero();
        add(drivenAxes, 3, x, torque.dot(scratch) / det);
        add(drivenAxes, 4, y, torque.dot(z.cross(x, scratch)) / det);
        add(drivenAxes, 5, z, torque.dot(x.cross(y, scratch)) / det);
        if (output.lengthSquared() == 0f) return;
        if (joint.getBodyB().isDynamic()) joint.getBodyB().applyTorque(output);
        if (joint.getBodyA().isDynamic()) joint.getBodyA().applyTorque(output.negateLocal());
    }

    /**
     * 物理线程按轴限幅，累加到世界空间合力或合力矩。
     *
     * @param mask 本步允许前馈的轴位掩码
     * @param axis Bullet 自由度序号（0～5）
     * @param direction 世界空间单位轴
     * @param request 沿该轴的有符号力（N）或力矩（N·m）
     */
    private void add(int mask, int axis, Vector3f direction, float request) {
        float limit = limits[axis];
        if (limit == 0f || (mask & (1 << axis)) == 0 || !Float.isFinite(request)) return;
        float value = Math.clamp(request, -limit, limit);
        output.addLocal(direction.x * value, direction.y * value, direction.z * value);
    }

    /**
     * 物理线程将一对反向力作用在同一世界点。滑轨伸出时两端枢轴分离，分别在两枢轴施力会引入额外力偶。
     *
     * @param joint 以 B 端枢轴为作用点的双端关节
     */
    private void applyForce(New6Dof joint) {
        var a = joint.getBodyA();
        var b = joint.getBodyB();
        joint.getFrameTransform(JointEnd.B, frame);
        MyQuaternion.rotate(b.getPhysicsRotation(rotation), frame.getTranslation(), scratch);
        if (b.isDynamic()) b.applyForce(output, scratch);
        if (a.isDynamic()) {
            // 先求质心差，再叠加局部力臂，避免在大世界坐标上往返加减微小偏移。
            b.getPhysicsLocation(x).subtractLocal(a.getPhysicsLocation(y)).addLocal(scratch);
            a.applyForce(output.negateLocal(), x);
        }
    }
}
