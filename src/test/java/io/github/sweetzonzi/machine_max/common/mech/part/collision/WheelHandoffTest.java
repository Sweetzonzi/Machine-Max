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
import cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField.ContactResult;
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

    /**
     * 在测试线程的 Bullet 流形中验证低棱的浅压移交和分离支撑。
     * 正距离必须抵扣接近速度，负距离必须保留真实支撑，法向冲量须穿过轮心。
     */
    @Test
    void lowEdgeKeepsSignedSupportDistanceAndUsesRadialSlopeNormal() {
        try (var rig = new Rig(1f + R - 0.002f, 1f, Vector3f.UNIT_Y)) {
            rig.wheel.setLinearVelocity(new Vector3f(0, 0, -40));
            var raw = new Vector3f(0, 0.923f, 0.385f).normalize();
            var slope = new Vector3f(0, 1f, 0.009f).normalize();
            var c = rig.wheel.getPhysicsLocation(null);
            var point = c.subtract(slope.mult(R));
            assertTrue(rig.pairTest(rig.wheel, rig.box, e -> {
                long id = e.nativeId();
                for (boolean wheelIsA : new boolean[]{true, false}) {
                    for (float d : new float[]{-0.031f, -0.005f, 0f, 0.01f}) {
                        float depth = d < -0.01f ? 0.002f : -0.032f;
                        var sample = new ContactResult(point.add(0, depth * slope.y, 0), slope, depth);
                        ManifoldPoints.setDistance1(id, d);
                        ManifoldPoints.setNormalWorldOnB(id, wheelIsA ? raw : raw.negate());
                        var response = CollisionHandler.applyGroundContact(id, wheelIsA, raw, sample,
                                true, true, c, R, rig.wheel, rig.getSolverInfo().contactErp() / DT);
                        assertEquals(HEIGHT_FIELD, response);
                        assertEquals(d, e.getDistance1(), 1e-6f);
                        assertEquals(wheelIsA ? slope : slope.negate(), e.getNormalWorldOnB(null));
                        assertEquals(point, e.getPositionWorldOnA(null));
                        assertEquals(point, e.getPositionWorldOnB(null));
                    }
                }
            }) > 0);
        }
    }

    /**
     * 在测试线程确认真实台阶和高度场缺样处保留方块棱的预测碰撞。
     */
    @Test
    void separatedStepWithoutLowEdgeOrUsableFieldKeepsRealNormal() {
        try (var rig = new Rig(1f + R - 0.002f, 1f, Vector3f.UNIT_Y)) {
            var raw = new Vector3f(0.6f, 0.8f, 0);
            assertTrue(rig.pairTest(rig.wheel, rig.box, e -> {
                long id = e.nativeId();
                for (boolean lowEdge : new boolean[]{true, false}) {
                    var sample = new ContactResult(Vector3f.ZERO, Vector3f.UNIT_Y,
                            lowEdge ? Float.NEGATIVE_INFINITY : -0.01f);
                    ManifoldPoints.setDistance1(id, 0.01f);
                    ManifoldPoints.setNormalWorldOnB(id, raw);
                    var response = CollisionHandler.applyGroundContact(id, true, raw, sample, true, lowEdge,
                            rig.wheel.getPhysicsLocation(null), R, rig.wheel, rig.getSolverInfo().contactErp() / DT);
                    assertEquals(ORIGINAL, response);
                    assertEquals(raw, e.getNormalWorldOnB(null));
                    assertEquals(0.01f, e.getDistance1(), 1e-6f);
                }
            }) > 0);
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

        /**
         * 测试线程把接触作为台阶立面处理，观察有无攀爬辅助时的分派。
         *
         * @param id 本次回调的原生接触点标识
         * @param wheelIsA 车轮是否为 A 侧
         * @param sample 以米为单位的高度场样本
         * @param assist 是否启用攀爬辅助
         * @param center 轮心的世界坐标（米）
         * @return 实际写入该接触点的处理路径
         */
        CollisionHandler.GroundResponse apply(long id, boolean wheelIsA, ContactResult sample,
                                               boolean assist, Vector3f center) {
            return CollisionHandler.applyGroundContact(id, wheelIsA, Vector3f.UNIT_X, sample, assist, false,
                    center, R, wheel, getSolverInfo().contactErp() / DT);
        }

        /**
         * 测试线程在物理步内按固定顶面样本处理车轮与大平板的接触。
         *
         * @param a 接触对的 A 侧
         * @param b 接触对的 B 侧
         * @param id 本次回调的原生接触点标识
         */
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
            response = CollisionHandler.applyGroundContact(id, wheelIsA, raw, sample, true, false,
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
