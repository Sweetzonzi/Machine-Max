package io.github.sweetzonzi.machine_max.common.mech.vehicle;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.*;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Plane;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.probe.NativeLibraryLoader;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledOnOs(OS.WINDOWS)
class TerrainGeometryTest {
    private static final float EPS = 1e-5f;

    @BeforeAll
    static void loadNative() {
        NativeLibraryLoader.load();
    }

    @ParameterizedTest
    @ValueSource(floats = {0.07525f, 0.1075f, 0.215f, 0.3225f, 0.43f})
    void usesRotatedOffsetAfterMassCenterCorrection(float radius) {
        var shape = new CompoundCollisionShape(2);
        var ball = new SphereCollisionShape(radius);
        var pickup = new CylinderCollisionShape(new Vector3f(radius + 0.01f, radius, radius), 0);
        shape.addChildShape(ball, new Vector3f(0.5f, 1, 0.25f));
        shape.addChildShape(pickup, new Vector3f(0.5f, 1, 0.25f));
        shape.correctAxes(new Transform(new Vector3f(0.25f, 1, 0), Quaternion.IDENTITY));
        var geometry = new TerrainGeometry(shape, Map.of(ball.nativeId(), true, pickup.nativeId(), false));
        Vector3f pos = new Vector3f(2, 3, 4);
        for (float angle : new float[]{0, 0.01f, 1.5707964f, -1.5707964f}) {
            Quaternion rotation = new Quaternion(0, 0, (float) Math.sin(angle / 2), (float) Math.cos(angle / 2));
            Vector3f center = geometry.center(0, pos, rotation);
            assertEquals(2 + 0.25 * Math.cos(angle), center.x, EPS);
            assertEquals(3 + 0.25 * Math.sin(angle), center.y, EPS);
            assertEquals(4.25f, center.z, EPS);
            assertEquals(center.y - radius, geometry.minY(pos, rotation, id -> true), EPS);
        }
        assertEquals(new Vector3f(2, 3, 4), pos);
    }

    @Test
    void lowestActiveSurfaceWinsAcrossWheelsAndChassis() {
        var shape = new CompoundCollisionShape(3);
        var upper = new SphereCollisionShape(0.4f);
        var lower = new SphereCollisionShape(0.1f);
        shape.addChildShape(upper, new Vector3f(0, 0.5f, 0));
        shape.addChildShape(lower, new Vector3f(0, -0.5f, 0));
        var wheels = Map.of(upper.nativeId(), true, lower.nativeId(), true);
        var geometry = new TerrainGeometry(shape, wheels);
        assertEquals(-0.6f, geometry.minY(Vector3f.ZERO, Quaternion.IDENTITY, id -> true), EPS);
        assertEquals(0.1f, geometry.minY(Vector3f.ZERO, Quaternion.IDENTITY, id -> id == upper.nativeId()), EPS);
        var box = new BoxCollisionShape(1f);
        shape.addChildShape(box);
        var mixed = new TerrainGeometry(shape, wheels);
        assertEquals(-1f, mixed.minY(Vector3f.ZERO, Quaternion.IDENTITY, id -> true), EPS);
        assertEquals(-0.6f, mixed.minY(Vector3f.ZERO, Quaternion.IDENTITY, id -> id != box.nativeId()), EPS);
        assertEquals(-0.5f, mixed.center(1, Vector3f.ZERO, Quaternion.IDENTITY).y, EPS);
    }

    private static Quaternion tilt(float angle) {
        return new Quaternion(0, 0, (float) Math.sin(angle / 2), (float) Math.cos(angle / 2));
    }

    @Test
    void tiltedChassisMatchesBulletPlaneIncludingChildRotationAndGaps() {
        var chassis = new CompoundCollisionShape(3);
        chassis.addChildShape(new BoxCollisionShape(1.25f, 0.11f, 0.6f), new Vector3f(0, 0.1f, 0));
        chassis.addChildShape(new BoxCollisionShape(0.6f, 0.08f, 0.65f),
                new Vector3f(1.7f, 0.24f, 0), tilt(0.31f).toRotationMatrix());
        chassis.addChildShape(new BoxCollisionShape(0.2f, 0.17f, 0.25f), new Vector3f(-0.7f, -0.18f, 0));
        chassis.correctAxes(new Transform(new Vector3f(0.2f, 0.08f, 0), tilt(-0.1f)));
        compareWithBullet(chassis);
    }

    @Test
    void curvedChassisShapesMatchBulletPlane() {
        for (CollisionShape child : new CollisionShape[]{
                new CylinderCollisionShape(0.2f, 0.9f, 0),
                new CapsuleCollisionShape(0.2f, 0.9f, 0),
                new MultiSphere(0.2f)}) {
            var shape = new CompoundCollisionShape(2);
            shape.addChildShape(child, new Vector3f(0.3f, -0.5f, 0));
            shape.addChildShape(new BoxCollisionShape(0.1f), new Vector3f(0, 0.5f, 0));
            compareWithBullet(shape);
        }
    }

    private static void compareWithBullet(CompoundCollisionShape shape) {
        var geometry = new TerrainGeometry(shape, Map.of());
        var space = new PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT);
        try {
            var body = new PhysicsRigidBody(shape, 15);
            var floor = new PhysicsRigidBody(new PlaneCollisionShape(new Plane(Vector3f.UNIT_Y, 0)), 0);
            Vector3f pos = new Vector3f(4, 2, -3);
            body.setPhysicsLocation(pos);
            for (float angle : new float[]{0, 0.01f, -0.45f, 0.28f, 1.1f}) {
                Quaternion rotation = tilt(angle);
                body.setPhysicsRotation(rotation);
                float bottom = geometry.minY(pos, rotation, id -> true);
                // 平面放在预测最低点上方 2 cm，由 Bullet 独立求出实际最深接触。
                floor.setPhysicsLocation(new Vector3f(0, bottom + 0.02f, 0));
                float[] deepest = {Float.POSITIVE_INFINITY};
                int count = space.pairTest(body, floor, e -> deepest[0] = Math.min(deepest[0], e.getDistance1()));
                assertTrue(count > 0);
                assertEquals(-0.02f, deepest[0], EPS, shape.listChildren()[0].getShape() + " tilt=" + angle);
            }
        } finally {
            space.destroy();
        }
    }
}
