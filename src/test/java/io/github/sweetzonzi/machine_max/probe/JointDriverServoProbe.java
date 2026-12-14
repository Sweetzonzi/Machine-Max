package io.github.sweetzonzi.machine_max.probe;

import com.jme3.bullet.CollisionConfiguration;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 校准动画关节执行器的平动与转动伺服目标符号。 */
class JointDriverServoProbe {
    private static final float STEP = 0.01f;

    @BeforeAll
    static void loadNative() {
        NativeLibraryLoader.load();
    }

    @Test
    void positiveTranslationTargetMovesBodyBAlongPositiveJointAxis() {
        try (Rig rig = new Rig()) {
            rig.translationTarget(0, 0.25f);
            rig.step(200);

            assertEquals(0.25f, rig.bodyB.getPhysicsLocation(null).x, 0.02f);
        }
    }

    @Test
    void negativeRotationTargetProducesNegativeJointAngle() {
        try (Rig rig = new Rig()) {
            rig.rotationTarget(1, -0.35f);
            rig.step(200);

            assertEquals(-0.35f, rig.joint.getAngles(null).y, 0.02f);
        }
    }

    /** 两端都按连接器绕 Y 转半圈后，Bullet 的 YR 读数与 B 相对 A 的偏航角反号。 */
    @Test
    void connectorYawServoAndBodyRotationHaveOppositeSigns() {
        Matrix3f frame = new Quaternion().fromAngles(0f, (float) Math.PI, 0f).toRotationMatrix();
        for (float target : new float[]{-0.52f, 0.52f}) {
            try (Rig rig = new Rig(frame)) {
                rig.joint.set(MotorParam.LowerLimit, 4, -1f);
                rig.joint.set(MotorParam.UpperLimit, 4, 1f);
                rig.rotationTarget(1, target);
                rig.step(200);

                Vector3f forward = rig.bodyB.getPhysicsRotation(null).toRotationMatrix()
                        .mult(Vector3f.UNIT_Z, new Vector3f());
                assertEquals(target, rig.joint.getAngles(null).y, 0.001f);
                assertEquals(-target, Math.atan2(forward.x, forward.z), 0.001);
            }
        }
    }

    private static final class Rig implements AutoCloseable {
        private final PhysicsSpace space = new PhysicsSpace(
                new Vector3f(-10f, -10f, -10f), new Vector3f(10f, 10f, 10f),
                PhysicsSpace.BroadphaseType.DBVT, 1, new CollisionConfiguration(256, 1));
        private final PhysicsRigidBody bodyA = new PhysicsRigidBody(new BoxCollisionShape(0.2f), 0f);
        private final PhysicsRigidBody bodyB = new PhysicsRigidBody(new BoxCollisionShape(0.2f), 1f);
        private final New6Dof joint;

        private Rig() {
            this(Matrix3f.IDENTITY);
        }

        private Rig(Matrix3f frame) {
            space.setGravity(Vector3f.ZERO);
            space.addCollisionObject(bodyA);
            space.addCollisionObject(bodyB);
            joint = new New6Dof(bodyA, bodyB, Vector3f.ZERO, Vector3f.ZERO,
                    frame, frame, RotationOrder.XYZ);
            joint.setCollisionBetweenLinkedBodies(false);
            for (int axis = 0; axis < 6; axis++) {
                joint.set(MotorParam.LowerLimit, axis, 1f);
                joint.set(MotorParam.UpperLimit, axis, -1f);
            }
            space.addJoint(joint);
        }

        private void translationTarget(int axis, float target) {
            var motor = joint.getTranslationMotor();
            motor.setMotorEnabled(axis, true);
            motor.setServoEnabled(axis, true);
            Vector3f values = new Vector3f();
            values.set(axis, target);
            motor.set(MotorParam.ServoTarget, values);
            values.set(0f, 0f, 0f);
            values.set(axis, 2f);
            motor.set(MotorParam.TargetVelocity, values);
            values.set(0f, 0f, 0f);
            values.set(axis, 100f);
            motor.set(MotorParam.MaxMotorForce, values);
        }

        private void rotationTarget(int axis, float target) {
            var motor = joint.getRotationMotor(axis);
            motor.setMotorEnabled(true);
            motor.setServoEnabled(true);
            motor.set(MotorParam.ServoTarget, target);
            motor.set(MotorParam.TargetVelocity, 2f);
            motor.set(MotorParam.MaxMotorForce, 100f);
        }

        private void step(int count) {
            for (int tick = 0; tick < count; tick++) space.update(STEP, 0);
        }

        @Override
        public void close() {
            space.removeJoint(joint);
            space.removeCollisionObject(bodyB);
            space.removeCollisionObject(bodyA);
            space.destroy();
        }
    }
}
