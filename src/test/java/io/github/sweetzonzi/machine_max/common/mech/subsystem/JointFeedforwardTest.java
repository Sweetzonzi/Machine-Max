package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.JointDriverAxisAttr;
import io.github.sweetzonzi.machine_max.probe.NativeLibraryLoader;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** 在真实 Bullet 关节上读取求解前的力与力矩，避免借助电机运动间接推断前馈。 */
class JointFeedforwardTest {
    @BeforeAll
    static void loadNative() {
        NativeLibraryLoader.load();
    }

    private static JointDriverAxisAttr limit(float value) {
        return new JointDriverAxisAttr(1f, 30f, true, Optional.empty(), Optional.empty(), value);
    }

    private static New6Dof joint(Vector3f pivotB, Matrix3f basis) {
        var a = new PhysicsRigidBody(new BoxCollisionShape(.1f), 5f);
        var b = new PhysicsRigidBody(new BoxCollisionShape(.1f), 3f);
        var joint = new New6Dof(a, b, Vector3f.ZERO, pivotB, basis, basis, RotationOrder.XYZ);
        for (int i = 0; i < 6; i++) {
            joint.set(MotorParam.LowerLimit, i, -1f);
            joint.set(MotorParam.UpperLimit, i, 1f);
        }
        return joint;
    }

    private static void check(Vector3f expected, Vector3f actual) {
        assertEquals(0f, expected.distance(actual), 1e-5f, () -> expected + " / " + actual);
    }

    @Test
    void rotatedSliderAppliesActionAndReactionAtOnePoint() {
        var basis = new Quaternion().fromAngleNormalAxis((float) (Math.PI / 2), Vector3f.UNIT_Z).toRotationMatrix();
        var joint = joint(Vector3f.UNIT_Z, basis);
        joint.getBodyB().setPhysicsLocation(Vector3f.UNIT_X);
        var drive = new JointFeedforward(Map.of(Axis.X, limit(3), Axis.YR, limit(2)));
        var force = new Vector3f(13, -8, 7);
        var torque = new Vector3f(5, 10, 3);
        drive.apply(joint, 0b111111, force, torque);
        check(new Vector3f(0, -3, 0), joint.getBodyB().totalAppliedForce(null));
        check(new Vector3f(0, 3, 0), joint.getBodyA().totalAppliedForce(null));
        // B 的力臂为 Z，A 的力臂为 X + Z，另叠加绕世界 X 的 2 N·m 力矩。
        check(new Vector3f(5, 0, 0), joint.getBodyB().totalAppliedTorque(null));
        check(new Vector3f(-5, 0, 3), joint.getBodyA().totalAppliedTorque(null));
        check(new Vector3f(13, -8, 7), force);
        check(new Vector3f(5, 10, 3), torque);
    }

    @Test
    void obliqueBulletAxesAreDecomposedBeforeClamping() {
        var joint = joint(Vector3f.ZERO, Matrix3f.IDENTITY);
        joint.getBodyB().setPhysicsRotation(new Quaternion().fromAngles(.2f, .7f, -.3f));
        var drive = new JointFeedforward(Map.of(Axis.XR, limit(2), Axis.YR, limit(1), Axis.ZR, limit(4)));
        var x = joint.getAxis(0, null);
        var y = joint.getAxis(1, null);
        var z = joint.getAxis(2, null);
        assertTrue(Math.abs(x.dot(z)) > .1f);
        var torque = x.mult(12).addLocal(y.mult(-3)).addLocal(z.mult(.5f));
        drive.apply(joint, 0b111000, Vector3f.ZERO, torque);
        var expected = x.mult(2).subtractLocal(y).addLocal(z.mult(.5f));
        check(expected, joint.getBodyB().totalAppliedTorque(null));
        check(expected.negate(), joint.getBodyA().totalAppliedTorque(null));
        joint.getBodyA().clearForces();
        joint.getBodyB().clearForces();
        drive.apply(joint, 1 << 5, Vector3f.ZERO, torque);
        check(z.mult(.5f), joint.getBodyB().totalAppliedTorque(null));
    }

    @Test
    void uncontrolledAndZeroLimitAxesCannotApplyLoads() {
        var joint = joint(Vector3f.ZERO, Matrix3f.IDENTITY);
        var drive = new JointFeedforward(Map.of(Axis.X, limit(0), Axis.Y, limit(4), Axis.XR, limit(3)));
        drive.apply(joint, 0b110101, new Vector3f(10, -5, 2), new Vector3f(4, 7, 1));
        check(Vector3f.ZERO, joint.getBodyB().totalAppliedForce(null));
        check(Vector3f.ZERO, joint.getBodyB().totalAppliedTorque(null));
        drive.apply(joint, 0b111111, new Vector3f(1, Float.NaN, 2), Vector3f.ZERO);
        check(Vector3f.ZERO, joint.getBodyB().totalAppliedForce(null));
    }
}
