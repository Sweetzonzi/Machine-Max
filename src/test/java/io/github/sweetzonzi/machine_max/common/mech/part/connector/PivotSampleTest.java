package io.github.sweetzonzi.machine_max.common.mech.part.connector;

import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.probe.NativeLibraryLoader;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PivotSampleTest {
    @BeforeAll
    static void loadNative() {
        NativeLibraryLoader.load();
    }

    @Test
    void readsEachRequestedVectorOnceAndReturnsDegrees() {
        var joint = new CountingJoint();
        var sample = new PivotSample();
        assertEquals(2f, sample.read(joint, 1, false, 0));
        assertEquals(3f, sample.read(joint, 2, false, 0));
        assertEquals(1, joint.offsetReads);
        assertEquals(0, joint.angleReads);
        assertEquals(90f, sample.read(joint, 0, true, 0), 1e-5f);
        assertEquals(-45f, sample.read(joint, 2, true, 0), 1e-5f);
        assertEquals(1, joint.angleReads);
        assertEquals(1f, sample.read(joint, 0, false, 0));
        assertEquals(1, joint.offsetReads);
    }

    @Test
    void refreshesAfterTickChangeAndJointReplacement() {
        var sample = new PivotSample();
        var joint = new CountingJoint();
        sample.read(joint, 0, false, 10);
        sample.read(joint, 0, true, 10);
        assertEquals(2f, sample.read(joint, 0, false, 11));
        assertEquals(1, joint.angleReads);
        sample.read(joint, 1, true, 11);
        assertEquals(2, joint.angleReads);

        var replacement = new CountingJoint();
        assertEquals(1f, sample.read(replacement, 0, false, 11));
        sample.read(replacement, 1, true, 11);
        assertEquals(1, replacement.angleReads);
    }

    /** 关节身份由 Bullet 提供，覆盖两个读取方法以统计调用次数。 */
    private static final class CountingJoint extends New6Dof {
        int offsetReads;
        int angleReads;

        CountingJoint() {
            super(new PhysicsRigidBody(new BoxCollisionShape(0.5f), 1f),
                    new PhysicsRigidBody(new BoxCollisionShape(0.5f), 1f),
                    Vector3f.ZERO, Vector3f.ZERO, Matrix3f.IDENTITY, Matrix3f.IDENTITY, RotationOrder.XYZ);
        }

        @Override
        public Vector3f getPivotOffset(Vector3f store) {
            return store.set(++offsetReads, 2f, 3f);
        }

        @Override
        public Vector3f getAngles(Vector3f store) {
            angleReads++;
            return store.set((float) Math.PI / 2, 0, (float) -Math.PI / 4);
        }
    }
}
