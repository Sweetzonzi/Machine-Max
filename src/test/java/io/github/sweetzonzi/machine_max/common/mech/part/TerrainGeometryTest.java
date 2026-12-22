package io.github.sweetzonzi.machine_max.common.mech.part;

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

    @Test
    void flatChassisBottomPlaneMatchesScalarMinYWithZeroExtrapolation() {
        var chassis = new CompoundCollisionShape(1);
        chassis.addChildShape(new BoxCollisionShape(2.5f, 0.25f, 0.9f), new Vector3f(0, 0, 0));
        var geometry = new TerrainGeometry(chassis, Map.of());
        Vector3f pos = new Vector3f(10f, 0.85f, -4f);
        var plane = geometry.bottomPlane(pos, Quaternion.IDENTITY, id -> true);

        assertTrue(plane.enabled());
        assertEquals(0.6f, plane.minY(), EPS);
        assertEquals(0.6f, plane.maxY(), EPS);
        // 平地零外推：无论前悬还是远处高墙列，参考底高都恒等于 bodyMinY。
        assertEquals(0.6f, plane.referenceY(10.5, -3.5), EPS);
        assertEquals(0.6f, plane.referenceY(20.5, -3.5), EPS);
        assertEquals(0.6f, plane.referenceY(0.5, -3.5), EPS);
    }

    @Test
    void tiltedChassisBottomPlaneRisesAtUphillFrontAndClampsDownhillRear() {
        // 5 m 长底盘（X 方向半长 2.5 m，底面相对质心 -0.5 m），绕 Z 轴抬头约 14.5°（sinθ ≈ 0.25）。
        var chassis = new CompoundCollisionShape(1);
        chassis.addChildShape(new BoxCollisionShape(2.5f, 0.5f, 0.9f), Vector3f.ZERO);
        var geometry = new TerrainGeometry(chassis, Map.of());
        float pitch = (float) Math.asin(0.25);
        Quaternion rot = tilt(pitch); // 绕 +Z 旋转使 +X 端抬高
        Vector3f pos = new Vector3f(2.0f, 1.1f, 0.5f);

        var plane = geometry.bottomPlane(pos, rot, id -> true);
        float scalarMin = geometry.minY(pos, rot, id -> true);
        assertTrue(plane.enabled());
        assertEquals(scalarMin, plane.minY(), EPS);
        assertTrue(plane.maxY() > plane.minY() + 1.0f);

        // +X 前悬前方（x = 5.0）触碰 +2 台阶：参考底高显著抬高至 1.2 m 以上，使 2.0 台阶落入 1.05 m 步高内。
        float frontRef = plane.referenceY(5.0, 0.5);
        assertTrue(frontRef > 1.2f && frontRef <= plane.maxY(), "前悬参考底高应随俯仰抬高，实际 " + frontRef);
        assertTrue(2.0f - frontRef <= 1.05f, "短平台连续阶梯 +2 台阶相对前悬应可爬");

        // -X 下坡车尾（x = -3.0）：夹紧到 bodyMinY，绝不向下外推。
        assertEquals(scalarMin, plane.referenceY(-3.0, 0.5), EPS);

        // 极远处（x = 100.0）：被上界封顶，避免大倾角无限外推。
        assertEquals(plane.maxY(), plane.referenceY(100.0, 0.5), EPS);
    }

    @Test
    void rotatedMassCenterStillYieldsFlatBottomPlaneWhenWorldLevel() {
        var chassis = new CompoundCollisionShape(1);
        chassis.addChildShape(new BoxCollisionShape(2.0f, 0.2f, 0.8f), new Vector3f(0, 0.5f, 0));
        Quaternion mcRot = tilt(-0.25f);
        chassis.correctAxes(new Transform(new Vector3f(0.1f, 0.5f, 0), mcRot));
        var geometry = new TerrainGeometry(chassis, Map.of(), mcRot);

        // 世界平放时刚体旋转等于 mcRot（将质心轴转回 start_bone 世界轴）。
        Vector3f pos = new Vector3f(0, 1.0f, 0);
        var plane = geometry.bottomPlane(pos, mcRot, id -> true);
        assertTrue(plane.enabled());
        assertEquals(plane.minY(), plane.maxY(), EPS);
        assertEquals(0.8f, plane.referenceY(10.5, 0.5), EPS);
    }

    @Test
    void flippedOrSidewaysChassisDisablesBottomPlane() {
        var chassis = new CompoundCollisionShape(1);
        chassis.addChildShape(new BoxCollisionShape(2.0f, 0.3f, 0.8f), Vector3f.ZERO);
        var geometry = new TerrainGeometry(chassis, Map.of());

        // 侧翻 85°（cos 85° ≈ 0.087 < 0.2）和完全倒扣 180° 均停用倾斜参考面。
        for (float angle : new float[]{(float) Math.toRadians(85), (float) Math.PI}) {
            var plane = geometry.bottomPlane(new Vector3f(0, 2f, 0), tilt(angle), id -> true);
            assertTrue(!plane.enabled());
            assertTrue(Float.isNaN(plane.referenceY(0.5, 0.5)));
        }
    }
}
