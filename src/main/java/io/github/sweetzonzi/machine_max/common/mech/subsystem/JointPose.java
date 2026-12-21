package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.anim.KeyAnimData;
import cn.solarmoon.spark_core.animation.skeleton.JointAxis;
import cn.solarmoon.spark_core.animation.skeleton.JointDefinition;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonInstance;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonNode;
import com.jme3.bullet.joints.JointEnd;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.assembly.JointFrames;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.function.Function;

/** 物理线程复用的关节绑定。输入和输出数组按 Bullet 轴号排列，骨架坐标按变换顺序排列。 */
final class JointPose {
    final AdvancedConnector socket;
    final New6Dof joint;
    @Nullable final JointDriverSubsystem driver;
    final JointFrames frames;
    final float[] targets = new float[6];
    int targetAxes;
    int node;
    private final JointDefinition definition;
    private final Vector3f angles = new Vector3f();
    private final Vector3f offset = new Vector3f();
    private final float[] held = new float[6];
    private int heldAxes;

    JointPose(AdvancedConnector socket, @Nullable JointDriverSubsystem driver, New6Dof joint) {
        this.socket = socket;
        this.driver = driver;
        this.joint = joint;
        frames = new JointFrames(joint, driver == null ? joint.getRotationOrder() : driver.effectiveOrder(joint));
        var axes = new JointAxis[6];
        for (int i = 0; i < axes.length; i++) {
            int id = frames.axis(i);
            float lower = joint.get(MotorParam.LowerLimit, id);
            float upper = joint.get(MotorParam.UpperLimit, id);
            axes[i] = axis(id, lower, upper, driver != null && (driver.configuredAxes & (1 << id)) != 0);
        }
        definition = JointDefinition.of(axes);
    }

    static JointAxis axis(int id, float lower, float upper, boolean writable) {
        boolean rotation = id >= 3;
        var direction = new org.joml.Vector3f().setComponent(id % 3, rotation ? -1f : 1f);
        if (lower > upper) {
            lower = Float.NEGATIVE_INFINITY;
            upper = Float.POSITIVE_INFINITY;
        }
        return new JointAxis(direction, rotation, lower, upper, writable);
    }

    SkeletonNode bind(int index, int parent) {
        node = index;
        return new SkeletonNode("joint" + index, parent, definition, frames.a, frames.b);
    }

    void release() {
        heldAxes = 0;
    }

    /** 独立片段的正向运动学。未驱动轴取限位内的中性值，不带入当前物理偏转和 IK 保持量。 */
    void composeAnimation(Matrix4f transform, Function<String, KeyAnimData> pose, float[] axes) {
        var target = driver == null ? null : driver.sampleAnimation(joint, pose);
        for (int i = 0; i < 6; i++) {
            int id = frames.axis(i);
            var axis = definition.getAxes().get(i);
            float value = target != null && (driver.configuredAxes & (1 << id)) != 0
                    ? JointTargetSampler.servoTarget(target, id) : 0f;
            axes[id] = Math.clamp(value, axis.getLower(), axis.getUpper());
        }
        frames.compose(transform, true, axes, transform);
    }

    /** 动画每步重采样。纯 IK 轴取接管时的实际值，外力造成的偏转不能累积进下一步的目标。 */
    void sample(SkeletonInstance rig) {
        var pose = rig.getBasePose();
        var coordinates = pose.coordinates(node);
        var animation = driver == null ? null : driver.sampleAnimation(joint);
        targetAxes = animation == null ? 0 : driver.configuredAxes;
        if (driver != null) {
            var part = socket.subPart.part;
            var locator = part.modelController.getModel().getOrigin().getLocators().get(socket.attr.locatorName);
            rig.getIkWeights()[node] = part.animController.ikWeight(locator.getBone().getName());
        }
        boolean readAngles = false, readOffset = false;
        for (int i = 0; i < 6; i++) {
            int id = frames.axis(i);
            int bit = 1 << id;
            var axis = definition.getAxes().get(i);
            float value;
            if (axis.getLower() == axis.getUpper()) {
                value = axis.getLower();
            } else if ((targetAxes & bit) != 0) {
                value = JointTargetSampler.servoTarget(animation, id);
            } else if ((heldAxes & bit) != 0) {
                value = held[id];
            } else if (id < 3) {
                if (!readOffset) joint.getPivotOffset(offset);
                readOffset = true;
                value = offset.get(id);
            } else {
                if (!readAngles) readAngles();
                readAngles = true;
                value = angles.get(id - 3);
            }
            coordinates[i] = Math.clamp(value, axis.getLower(), axis.getUpper());
            held[id] = coordinates[i];
        }
        pose.compose(node);
    }

    private void readAngles() {
        if (joint.getRotationOrder() == frames.order) {
            joint.getAngles(angles);
        } else {
            // 接管首步的实际读数可能采用另一种旋转顺序。
            var a = joint.getBodyA().getPhysicsRotation(null)
                    .multLocal(joint.getFrameTransform(JointEnd.A, null).getRotation());
            var b = joint.getBodyB().getPhysicsRotation(null)
                    .multLocal(joint.getFrameTransform(JointEnd.B, null).getRotation());
            angles.set(JointTargetSampler.toEulerAngles(a.inverse().mult(b).toRotationMatrix(), frames.order)).negateLocal();
        }
    }

    void solveTarget(SkeletonInstance rig) {
        int contributed = rig.contributedAxes(node) & driver.configuredAxes;
        heldAxes = contributed & ~targetAxes;
        targetAxes |= contributed;
        // 只采样而跳过求解时，Spark 的结果姿态可能属于上一步。无 IK 贡献的节点直接取基础动画。
        float[] result = (contributed == 0 ? rig.getBasePose() : rig.getPose()).coordinates(node);
        for (int i = 0; i < 6; i++) targets[frames.axis(i)] = result[i];
    }
}
