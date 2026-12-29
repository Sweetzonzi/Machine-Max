package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.math.Vector3f;
import org.jetbrains.annotations.Nullable;

/** 轮驱与履带共用的关节读数。每个驱动器独占一套物理线程临时向量。 */
final class RollingAxis {
    private final Vector3f axis = new Vector3f();
    private final Vector3f hub = new Vector3f();
    private final Vector3f wheel = new Vector3f();

    /**
     * 物理线程按轮轴约定选择旋转顺序，将滚动轴交给动力图。保留转向和悬架设置。
     * @param joint 本步捕获的滚动关节
     */
    static void prepare(New6Dof joint) {
        if (joint.getRotationOrder() != RotationOrder.XZY) joint.setRotationOrder(RotationOrder.XZY);
        joint.getRotationMotor(0).setMotorEnabled(false);
    }

    /**
     * 物理线程将两端相对角速度投影到滚动轴，只读取本次捕获的关节。
     * @param joint 当前滚动关节，脱开时可为空
     * @return 轮端相对于轮毂的有符号角速度，单位 rad/s，脱开时为零
     */
    float speed(@Nullable New6Dof joint) {
        if (joint == null) return 0;
        joint.getAxis(0, axis);
        if (joint.getBodyA().isDynamic()) joint.getBodyA().getAngularVelocity(hub);
        else hub.zero();
        if (joint.getBodyB().isDynamic()) joint.getBodyB().getAngularVelocity(wheel);
        else wheel.zero();
        return axis.dot(wheel.subtractLocal(hub));
    }

    /**
     * 物理线程复用读数缓冲区采样轮端转角。
     * @param joint 本步捕获的转向关节
     * @return 关节 Y 轴转角，单位 rad
     */
    float steeringAngle(New6Dof joint) {
        return joint.getAngles(axis).y;
    }
}
