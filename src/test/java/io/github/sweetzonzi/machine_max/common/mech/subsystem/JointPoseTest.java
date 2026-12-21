package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.skeleton.JointAxis;
import cn.solarmoon.spark_core.animation.skeleton.JointDefinition;
import cn.solarmoon.spark_core.animation.skeleton.Skeleton;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonNode;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonPose;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.RotationOrder;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.assembly.JointFrames;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JointPoseTest {
    @Test
    void sampledAxesRebuildTheSamePoseBetweenRotatedFrames() {
        var a = new Matrix4f().translation(1, 2, -3).rotateX(.25f);
        var b = new Matrix4f().translation(.3f, -.2f, .7f).rotateY(-.5f);
        var movement = new Transform(new Vector3f(.2f, -.15f, .4f), new Quaternion().fromAngles(.4f, .6f, -.3f));
        var expected = new Matrix4f(a).mul(SparkMathKt.toMatrix4f(movement)).mul(new Matrix4f(b).invertAffine());
        var axes = new Axis[]{Axis.X, Axis.Y, Axis.Z, Axis.XR, Axis.YR, Axis.ZR};
        for (var order : RotationOrder.values()) {
            var sample = JointTargetSampler.sample(new Transform(), movement, Quaternion.IDENTITY, order);
            var frames = new JointFrames(a, b, order);
            var definitions = new JointAxis[6];
            for (int i = 0; i < 6; i++) definitions[i] = JointPose.axis(frames.axis(i), 1, -1, true);
            var pose = new SkeletonPose(new Skeleton(List.of(
                    new SkeletonNode("child", -1, JointDefinition.of(definitions), a, b))));
            var coordinates = new float[6];
            for (int i = 0; i < 6; i++) coordinates[i] = JointTargetSampler.servoTarget(sample, axes[i]);
            for (int i = 0; i < 6; i++) pose.coordinates(0)[i] = coordinates[frames.axis(i)];
            pose.compose(0);
            pose.fk();
            assertTrue(expected.equals(pose.global(0), 1e-5f), order.name());
            var parent = new Matrix4f().translation(-1, 4, 6).rotateZ(.65f);
            var child = frames.compose(parent, true, coordinates, new Matrix4f());
            assertTrue(new Matrix4f(parent).mul(expected).equals(child, 1e-5f), order.name());
            assertTrue(parent.equals(frames.compose(child, false, coordinates, new Matrix4f()), 1e-5f), order.name());
        }
    }

    @Test
    void lockedAndPassiveAxesCannotBeWritten() {
        var locked = JointPose.axis(4, .4f, .4f, true);
        assertEquals(.4f, locked.getReference());
        assertFalse(locked.getWritable());
        assertFalse(JointPose.axis(3, -1, 1, false).getWritable());
        var free = JointPose.axis(0, 1, -1, true);
        assertTrue(free.getWritable());
        assertEquals(Float.NEGATIVE_INFINITY, free.getLower());
        assertEquals(Float.POSITIVE_INFINITY, free.getUpper());
    }
}
