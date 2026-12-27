package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import cn.solarmoon.spark_core.physics.body.ManifoldPoint;
import com.jme3.bullet.CollisionConfiguration;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.SolverMode;
import com.jme3.bullet.StepFlag;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.SphereCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.bullet.util.NativeLibrary;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionHandler;
import io.github.sweetzonzi.machine_max.probe.NativeLibraryLoader;
import cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.github.sweetzonzi.machine_max.probe.ClimbLiftRig.DT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 连续地板上叠放台阶。只研究已允许攀爬、高度场未接管时的 Bullet 接触，
 * 不加载世界、角色控制器、悬挂或摩擦。球承担整个质量，恒定向上力模拟弹簧饱和。
 * 两种改写只在台阶底面分歧，底面法线由引擎自己产生。
 */
@EnabledOnOs(OS.WINDOWS)
class ClimbSlabContactTest {
    private static final float SMALL = 0.07525f;
    private static final LocalHeightField.ContactResult NO_FIELD =
            new LocalHeightField.ContactResult(Vector3f.ZERO, Vector3f.UNIT_Y, Float.NEGATIVE_INFINITY);

    @BeforeAll
    static void loadNative() {
        NativeLibraryLoader.load();
    }

    @ParameterizedTest
    @ValueSource(floats = {0.5f, 1f})
    void keepingTheUndersideNormalReversesTheLiftEvenWithWeightCompensation(float height) {
        for (float support : new float[]{0.5f, 1f}) {
            try (SlabRig rig = new SlabRig(SMALL, height, false)) {
                rig.cross(support);
                assertTrue(rig.reversed, "底面接触应把正在上升的小轮压回去");
                assertTrue(rig.opposingSteps > 0, "地板和台阶底面应同时对轮子施加相反冲量");
                assertTrue(rig.bottom() < height / 2);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(floats = {0.5f, 1f})
    void redirectingTheKnownStepUndersideKeepsTheWheelRising(float height) {
        try (SlabRig rig = new SlabRig(SMALL, height, true)) {
            rig.cross(0.5f);
            assertTrue(rig.sawUnderside, "对照组也必须遇到底面");
            assertFalse(rig.reversed);
            assertEquals(0, rig.opposingSteps);
            assertEquals(height, rig.bottom(), 0.005f);
        }
    }

    @Test
    void wheelEnteringAboveTheMidplaneReachesTheTopWithoutUndersideContact() {
        try (SlabRig rig = new SlabRig(0.3225f, 0.5f, false)) {
            rig.cross(0.5f);
            assertFalse(rig.sawUnderside);
            assertEquals(0.5f, rig.bottom(), 0.005f);
        }
    }

    private static final class SlabRig extends PhysicsSpace implements AutoCloseable {
        private final PhysicsRigidBody floor, slab, wheel;
        private final float radius;
        private final boolean redirectUnderside;
        private boolean sawUnderside, reversed;
        private int opposingSteps;

        SlabRig(float radius, float height, boolean redirectUnderside) {
            super(new Vector3f(-10, -10, -10), new Vector3f(10, 10, 10), BroadphaseType.DBVT,
                    NativeLibrary.countThreads(), new CollisionConfiguration(8192, 1));
            this.radius = radius;
            this.redirectUnderside = redirectUnderside;
            setGravity(new Vector3f(0, -9.81f, 0));
        // 使用与游戏中 PhysicsWorld 和 ObjectManager.loadVehicleData 相同的求解器参数。
            var solver = getSolverInfo();
            solver.setMode(SolverMode.SIMD | SolverMode.WarmStart | SolverMode.CacheFriendly
                    | SolverMode.CacheDirection | SolverMode.ArticulatedWarmStart | SolverMode.Interleave);
            solver.setGlobalCfm(1e-5f);
            solver.setNumIterations(50);
            solver.setSplitImpulseThreshold(-0.05f);
            floor = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(8, 0.5f, 2)), 0);
            floor.setPhysicsLocation(new Vector3f(0, -0.5f, 0));
            slab = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(3.5f, height / 2, 2)), 0);
            slab.setPhysicsLocation(new Vector3f(3.5f, height / 2, 0));
            wheel = new PhysicsRigidBody(new SphereCollisionShape(radius), 14f);
            wheel.setPhysicsLocation(new Vector3f(-radius - 0.015f, radius, 0));
            wheel.setFriction(0);
            wheel.setLinearVelocity(new Vector3f(5, 0, 0));
            wheel.setAngularVelocity(new Vector3f(0, 0, -5 / radius));
            addCollisionObject(floor);
            addCollisionObject(slab);
            addCollisionObject(wheel);
        }

        /**
         * 测试线程在物理步内处理台阶侵入点，记录轮面是否接触底面并写入抬升垫作用点。
         *
         * @param a 接触对的 A 侧
         * @param b 接触对的 B 侧
         * @param id 本次回调的原生接触点标识
         */
        @Override
        public void onContactProcessed(PhysicsCollisionObject a, PhysicsCollisionObject b, long id) {
            boolean wheelIsA = a.nativeId() == wheel.nativeId();
            if ((wheelIsA ? b : a).nativeId() != slab.nativeId()) return;
            float distance = ManifoldPoints.getDistance1(id);
            if (distance >= 0) return;
        // 按 CollisionHandler 的约定读取地形侧接触点。索引 0 表示 A，1 表示 B。
            ManifoldPoint terrainPoint = new ManifoldPoint(id, wheelIsA ? 1 : 0);
            Vector3f normal = terrainPoint.getNormalWorld(new Vector3f());
            sawUnderside |= normal.y <= -0.7f;
        // 对照组只在判定时取法线分量的绝对值，仍保留原生法线，以模拟未修正时的行为。
            if (!redirectUnderside) normal.y = Math.abs(normal.y);
            var response = CollisionHandler.applyGroundContact(id, wheelIsA, normal, NO_FIELD, true, false,
                    wheel.getPhysicsLocation(null), radius, wheel, getSolverInfo().contactErp() / DT);
            if (response != CollisionHandler.GroundResponse.PAD) return;
            Vector3f raw = new Vector3f();
            if (wheelIsA) ManifoldPoints.getPositionWorldOnA(id, raw);
            else ManifoldPoints.getPositionWorldOnB(id, raw);
            Vector3f point = wheel.getPhysicsLocation(null);
            point.y -= radius;
            point.addLocal(raw.subtractLocal(point).multLocal(0.3f));
            assertEquals(1f, terrainPoint.getNormalWorld(new Vector3f()).y, "改写后地形对轮子的法线应向上");
            ManifoldPoints.setPositionWorldOnA(id, point);
            ManifoldPoints.setPositionWorldOnB(id, point);
        }

        void cross(float support) {
            for (int i = 0; i < 120; i++) {
                float before = wheel.getLinearVelocity(null).y;
                boolean first = !sawUnderside;
                wheel.applyCentralForce(new Vector3f(0, support * wheel.getMass() * 9.81f, 0));
                update(DT, 0, StepFlag.contactProcessed);
                if (first && sawUnderside) {
                    float after = wheel.getLinearVelocity(null).y;
                    reversed = before > 0 && after < 0;
                }
                if (opposingImpulses()) opposingSteps++;
            }
        }

        private boolean opposingImpulses() {
            boolean floorUp = false, slabDown = false;
            Vector3f normal = new Vector3f();
            for (long manifold : listManifoldIds()) {
                long a = PersistentManifolds.getBodyAId(manifold);
                long b = PersistentManifolds.getBodyBId(manifold);
                boolean wheelIsA = a == wheel.nativeId();
                long other = wheelIsA ? b : a;
                for (int j = 0; j < PersistentManifolds.countPoints(manifold); j++) {
                    long id = PersistentManifolds.getPointId(manifold, j);
                    ManifoldPoints.getNormalWorldOnB(id, normal);
                    float up = normal.y * ManifoldPoints.getAppliedImpulse(id) * (wheelIsA ? 1 : -1);
                    floorUp |= other == floor.nativeId() && up > 0;
                    slabDown |= other == slab.nativeId() && up < 0;
                }
            }
            return floorUp && slabDown;
        }

        float bottom() {
            return wheel.getPhysicsLocation(null).y - radius;
        }

        @Override
        public void close() {
            removeCollisionObject(wheel);
            removeCollisionObject(slab);
            removeCollisionObject(floor);
            destroy();
        }
    }
}
