package io.github.sweetzonzi.machine_max.common.mech.target;

import com.jme3.bullet.CollisionConfiguration;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.probe.NativeLibraryLoader;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TargetSampleTest {
    @Test
    void physicsPointFollowsRotationInsideABatchAndRejectsDetachedBody() {
        NativeLibraryLoader.load();
        var space = new PhysicsSpace(new Vector3f(-100, -100, -100), new Vector3f(100, 100, 100),
                PhysicsSpace.BroadphaseType.DBVT, 1, new CollisionConfiguration(256, 1));
        var body = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(1, 1, 1)), 10);
        var out = new TargetSample();
        var local = new Vector3f(2, 0, 0);
        try {
            assertFalse(out.rigid(body, local));
            space.addCollisionObject(body);
            space.setGravity(Vector3f.ZERO);
            body.setPhysicsLocationDp(new Vec3d(8.123456789, 0, 0));
            body.setAngularVelocity(Vector3f.UNIT_Y);
            out.beginBatch(1);
            assertTrue(out.rigid(body, local));
            assertEquals(10.123456789, out.x, 1e-9);
            assertEquals(-2, out.vz, 1e-6);
            space.update(.01f, 0);
            assertTrue(out.rigid(body, local));
            assertTrue(out.z < 0 && out.vx < 0);
            space.removeCollisionObject(body);
            assertFalse(out.rigid(body, local));
        } finally {
            if (body.isInWorld()) space.removeCollisionObject(body);
            space.destroy();
        }
    }

    @Test
    void positionAndVelocityHaveIndependentValidity() {
        var out = new TargetSample();
        assertTrue(out.entity(new AABB(-3, 2, 5, 7, 4, 9), new Vec3(.25, 0, -.5)));
        assertEquals(2, out.x);
        assertEquals(3, out.y);
        assertEquals(7, out.z);
        assertTrue(out.velocityKnown);
        assertEquals(5, out.vx);
        assertEquals(-10, out.vz);
        assertTrue(out.set(1, 2, 3, 9, Double.NaN, 7));
        assertFalse(out.velocityKnown);
        assertEquals(0, out.vx);
        assertEquals(0, out.vz);
        assertFalse(out.set(Double.POSITIVE_INFINITY, 1, 2, 3, 4, 5));
        assertThrows(IllegalArgumentException.class, () -> new PositionTarget(new Vec3(0, 1, Double.NaN)));
        var fixed = new PositionTarget(new Vec3(1234567.0001, -2, 5));
        assertTrue(fixed.samplePhysics(out));
        assertTrue(out.velocityKnown);
        assertEquals(0, out.vx);
        assertEquals(fixed.position().x, out.x);
        assertFalse(fixed.isLockable());
    }

    @Test
    void twoPointsOnTheSameTurretHaveOppositeTangentialVelocities() {
        var out = new TargetSample();
        var origin = new Transform();
        var end = new Transform().setTranslation(new Vector3f(10, 0, 0));
        var linear = new org.joml.Vector3f();
        var spin = new org.joml.Vector3f(0, 1, 0);
        for (int x : new int[]{-2, 2}) {
            assertTrue(out.presented(origin, end, .5f, new Vector3f(x, 0, 0), linear, spin));
            assertEquals(5 + x, out.x);
            assertEquals(-x, out.vz);
            assertEquals(0, out.vx);
        }
        end.getRotation().fromAngleNormalAxis((float) Math.PI / 2, Vector3f.UNIT_Y);
        linear.set(5, 0, 0);
        assertTrue(out.presented(origin, end, 1, new Vector3f(2, 0, 0), linear, spin));
        assertEquals(-2, out.z, 1e-5);
        assertEquals(3, out.vx, 1e-5);
        assertEquals(0, out.vz, 1e-5);
    }
}
