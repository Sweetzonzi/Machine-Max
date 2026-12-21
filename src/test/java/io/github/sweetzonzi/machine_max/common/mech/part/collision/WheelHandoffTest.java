package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.StepFlag;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.SphereCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionHandler;
import io.github.sweetzonzi.machine_max.probe.NativeLibraryLoader;
import io.github.sweetzonzi.machine_max.util.terrain.LocalHeightField.ContactResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionHandler.GroundResponse.*;
import static io.github.sweetzonzi.machine_max.probe.ClimbLiftRig.DT;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证轮面接触从高度场约束交给攀爬辅助的条件与冲量作用点。
 * <p>测试使用单轮和静态方块顶面，并为每个物理步提供指定的局部高度场样本。</p>
 */
@EnabledOnOs(OS.WINDOWS)
class WheelHandoffTest {
    private static final float R = 0.07525f;
    private static final Vector3f SLOPE = new Vector3f(0.358968f, 0.928715f, 0.092902f);

    @BeforeAll
    static void loadNative() {
        NativeLibraryLoader.load();
    }

    @Test
    void restingWheelRisesPastTheErodedSurface() {
        try (var rig = new Rig(0.7f + R - 0.002f, 0.7f, Vector3f.UNIT_Y)) {
            rig.step();
            assertEquals(SUPPORT, rig.response);
            for (int i = 1; i < 300; i++) rig.step();
            assertEquals(1f, rig.wheel.getPhysicsLocation(null).y - R, 0.001f);
        }
    }

    @Test
    void sameShallowDepthKeepsFastApproachOnTheSlope() {
        // 07 整格第 1334 步，将轮心上移到 9.9 mm 侵入处。
        float height = 0.558292f;
        float y = height + (R - 0.0099f) * SLOPE.y;
        try (var rig = new Rig(y, height, SLOPE)) {
            rig.wheel.setLinearVelocity(new Vector3f(-0.25f, 0, 0));
            rig.step();
            assertEquals(SUPPORT, rig.response);
            assertTrue(rig.wheel.getLinearVelocity(null).y > 0.8f);
        }
        try (var rig = new Rig(y, height, SLOPE)) {
            rig.wheel.setLinearVelocity(new Vector3f(-6.361759f, 0.979111f, 0.313842f));
            rig.wheel.setAngularVelocity(new Vector3f(3.425747f, -0.000618f, 81.948318f));
            rig.step();
            assertEquals(HEIGHT_FIELD, rig.response);
            assertTrue(rig.wheel.getLinearVelocity(null).y > 2f, "迎坡产生的抬升应超过竖直垫高");
        }
    }

    @Test
    void deeplyBuriedSpinningWheelReceivesAnUpwardImpulseThroughItsCenter() {
        // 07 半砖第 1162 步。采样点高于轮心约 22 cm，若把冲量施加在那里，自转会使接触分离。
        var n = new Vector3f(0.165805f, 0.984404f, -0.058797f);
        try (var rig = new Rig(0.383937f, 0.606404f, n)) {
            rig.wheel.setLinearVelocity(new Vector3f(-7.862544f, 0.410126f, -0.084843f));
            rig.wheel.setAngularVelocity(new Vector3f(0.336592f, -0.000201f, -42.180939f));
            rig.step();
            assertEquals(HEIGHT_FIELD, rig.response);
            assertTrue(rig.wheel.getLinearVelocity(null).y > 2f);
            assertEquals(-42.180939f, rig.wheel.getAngularVelocity(null).z, 0.001f);
        }
    }

    @Test
    void onlyRotationAboutAnOffsetCenterContributesToApproachSpeed() {
        try (var rig = new Rig(0.6f, 0.55f, SLOPE)) {
            rig.wheel.setAngularVelocity(new Vector3f(0, 0, 60));
            assertTrue(rig.pairTest(rig.wheel, rig.box, e -> {
                long id = e.nativeId();
                var c = rig.wheel.getPhysicsLocation(null);
                var shallow = new ContactResult(new Vector3f(0, 0.55f, 0), SLOPE, 0.009f);
                ManifoldPoints.setDistance1(id, -0.02f);
                assertEquals(PAD, rig.apply(id, true, shallow, true, c));
                // 偏心 5 cm，角速度使球心沿 -X 以 3 m/s 迎坡，质心速度仍为零。
                assertEquals(HEIGHT_FIELD, rig.apply(id, true, shallow, true, c.add(0, 0.05f, 0)));
                assertEquals(PAD, rig.apply(id, true, shallow, true, c.add(0, -0.05f, 0)));
            }) > 0);
        }
    }

    @Test
    void ordinaryFlatContactDoesNotAcquireTheFullLiftDepth() {
        try (var rig = new Rig(1f + R - 0.002f, 1f, Vector3f.UNIT_Y)) {
            rig.step();
            assertTrue(Math.abs(rig.wheel.getLinearVelocity(null).y) < 0.1f);
        }
    }

    @Test
    void onlyPenetratingAssistedWheelsBelowOneCentimeterCanSwitchToPad() {
        try (var rig = new Rig(0.6f, 0.55f, SLOPE)) {
            assertTrue(rig.pairTest(rig.wheel, rig.box, e -> {
                long id = e.nativeId();
                Vector3f c = rig.wheel.getPhysicsLocation(null);
                for (boolean wheelIsA : new boolean[]{true, false}) {
                    var shallow = new ContactResult(new Vector3f(0, 0.55f, 0), SLOPE, 0.0099f);
                    var boundary = new ContactResult(shallow.contact(), SLOPE, 0.01f);
                    ManifoldPoints.setDistance1(id, -0.02f);
                    assertEquals(PAD, rig.apply(id, wheelIsA, shallow, true, c));
                    assertEquals(wheelIsA ? 1f : -1f, e.getNormalWorldOnB(null).y);
                    assertEquals(HEIGHT_FIELD, rig.apply(id, wheelIsA, boundary, true, c));
                    assertEquals(wheelIsA ? SLOPE : SLOPE.negate(), e.getNormalWorldOnB(null));
                    Vector3f point = c.subtract(SLOPE.mult(R));
                    assertEquals(point, e.getPositionWorldOnA(null));
                    assertEquals(point, e.getPositionWorldOnB(null));
                    assertEquals(HEIGHT_FIELD, rig.apply(id, wheelIsA, shallow, false, c));
                    ManifoldPoints.setDistance1(id, 0.001f);
                    assertEquals(HEIGHT_FIELD, rig.apply(id, wheelIsA, shallow, true, c));
                }
            }) > 0);
        }
    }

    private static final class Rig extends PhysicsSpace implements AutoCloseable {
        final PhysicsRigidBody box = new PhysicsRigidBody(new BoxCollisionShape(4f, 0.5f, 4f), 0f);
        final PhysicsRigidBody wheel = new PhysicsRigidBody(new SphereCollisionShape(R), 14f);
        final float height;
        final Vector3f normal;
        CollisionHandler.GroundResponse response;

        Rig(float y, float height, Vector3f normal) {
            super(BroadphaseType.DBVT);
            this.height = height;
            this.normal = normal;
            setGravity(new Vector3f(0, -9.81f, 0));
            getSolverInfo().setGlobalCfm(1e-5f);
            getSolverInfo().setNumIterations(50);
            getSolverInfo().setSplitImpulseThreshold(-0.05f);
            box.setPhysicsLocation(new Vector3f(0, 0.5f, 0));
            wheel.setPhysicsLocation(new Vector3f(0, y, 0));
            wheel.setFriction(0f);
            wheel.setSleepingThresholds(0f, 0f);
            addCollisionObject(box);
            addCollisionObject(wheel);
        }

        CollisionHandler.GroundResponse apply(long id, boolean wheelIsA, ContactResult sample,
                                               boolean assist, Vector3f center) {
            return CollisionHandler.applyGroundContact(id, wheelIsA, Vector3f.UNIT_X, sample, assist,
                    center, R, wheel, getSolverInfo().contactErp() / DT);
        }

        @Override
        public void onContactProcessed(PhysicsCollisionObject a, PhysicsCollisionObject b, long id) {
            boolean wheelIsA = a.nativeId() == wheel.nativeId();
            var raw = new Vector3f();
            ManifoldPoints.getNormalWorldOnB(id, raw);
            if (!wheelIsA) raw.negateLocal();
            var c = wheel.getPhysicsLocation(null);
            var p = c.subtract(normal.mult(R));
            p.y = height;
            var sample = new ContactResult(p, normal, R - (c.y - height) / normal.y);
            response = CollisionHandler.applyGroundContact(id, wheelIsA, raw, sample, true,
                    c, R, wheel, getSolverInfo().contactErp() / DT);
        }

        void step() {
            wheel.applyCentralForce(new Vector3f(0, 0.5f * wheel.getMass() * 9.81f, 0));
            update(DT, 0, StepFlag.contactProcessed);
        }

        @Override
        public void close() {
            removeCollisionObject(wheel);
            removeCollisionObject(box);
            destroy();
        }
    }
}
