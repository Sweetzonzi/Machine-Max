package io.github.sweetzonzi.machine_max.common.mech.assembly;

import com.jme3.bullet.CollisionConfiguration;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.bullet.util.NativeLibrary;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Quatd;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.probe.NativeLibraryLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 裸 Bullet 台架。在冲量交付前后直接取速度，采样区间没有求解、重力和外部接触。 */
class AssemblyDynamicsTest {
    private final List<PhysicsRigidBody> bodies = new ArrayList<>();
    private final AssemblyDynamics group = new AssemblyDynamics();
    private PhysicsSpace space;

    /** 裸物理台架按装配序收录动态刚体，返回整机平移资格。 */
    private boolean prepare(PhysicsSpace world, double seconds, List<PhysicsRigidBody> installed) {
        group.close();
        if (!group.begin(world, seconds)) return false;
        installed.forEach(group::include);
        return group.canTranslate();
    }

    @BeforeAll
    static void loadNative() {
        NativeLibraryLoader.load();
    }

    @BeforeEach
    void createSpace() {
        space = new PhysicsSpace(new Vector3f(-1000, -1000, -1000), new Vector3f(1000, 1000, 1000),
                PhysicsSpace.BroadphaseType.DBVT, NativeLibrary.countThreads(), new CollisionConfiguration(8192, 1));
        space.setGravity(Vector3f.ZERO);
    }

    @AfterEach
    void detach() {
        group.close();
        for (var body : bodies) if (body.isInWorld()) space.removeCollisionObject(body);
    }

    /** 在无外力环境准备一个主惯量已知的成员。 */
    private PhysicsRigidBody add(float mass, Vec3d position, Quatd q, Vector3f inverse) {
        var body = new PhysicsRigidBody(new BoxCollisionShape(.2f), mass);
        body.setDamping(0, 0);
        body.setInverseInertiaLocal(inverse);
        body.setPhysicsRotationDp(q);
        body.setPhysicsLocationDp(position);
        space.addCollisionObject(body);
        bodies.add(body);
        return body;
    }

    private PhysicsRigidBody add(float mass, double x) {
        return add(mass, new Vec3d(x, 0, 0), new Quatd(), new Vector3f(1, 1, 1));
    }

    @Test
    void unequalMassPreservesRelativeVelocityAndRejectsExpiredGroups() {
        var left = add(1, -1);
        var right = add(3, 1);
        left.setLinearVelocity(new Vector3f(2, 0, 0));
        assertTrue(prepare(space, .02, bodies));
        assertEquals(4, group.mass());
        var center = new Vec3d(-1, 0, 0);
        group.centerOffset(center, center);
        assertEquals(1.5, center.x, 1e-12);
        assertTrue(group.applyImpulse(new Vector3f(0, 0, 8), Vector3f.ZERO));
        assertEquals(2, left.getLinearVelocity(null).x);
        for (var body : bodies) {
            assertEquals(2, body.getLinearVelocity(null).z, 1e-6);
            assertEquals(0, body.getAngularVelocity(null).length(), 1e-6);
        }
        group.close();
        assertFalse(group.applyImpulse(Vector3f.UNIT_Z, Vector3f.ZERO));
        assertEquals(2, right.getLinearVelocity(null).z, 1e-6);
    }

    @Test
    void forceAndOffsetImpulseAgreeWithoutDoubleIntegration() {
        checkPair(false, false);
        group.close();
        detach();
        bodies.clear();
        checkPair(true, false);
    }

    @Test
    void pureCoupleHasNoNetTranslation() {
        checkPair(false, true);
    }

    private void checkPair(boolean wrench, boolean couple) {
        var left = add(1, -1);
        var right = add(1, 1);
        space.update(.001f, 0);
        assertTrue(prepare(space, .02, bodies));
        var force = new Vector3f(0, 0, couple ? 0 : wrench ? 200 : 4);
        var torque = new Vector3f(0, wrench ? -200 : -4, 0);
        assertTrue(wrench ? group.applyWrench(force, torque) : group.applyImpulse(force, torque));
        assertEquals(couple ? -1 : 1, left.getLinearVelocity(null).z, 1e-5);
        assertEquals(couple ? 1 : 3, right.getLinearVelocity(null).z, 1e-5);
        assertEquals(-1, left.getAngularVelocity(null).y, 1e-5);
        assertEquals(-1, right.getAngularVelocity(null).y, 1e-5);
        assertEquals(wrench ? -200 : -4, torque.y);
    }

    @Test
    void invalidGroupOrInputNeverChangesOnlyTheFirstMember() {
        assertFalse(prepare(space, .01, List.of()));
        var left = add(1, -1);
        var right = add(1, 1);
        assertFalse(prepare(null, .01, bodies));
        assertFalse(prepare(space, Double.NaN, bodies));
        right.setLinearFactor(new Vector3f(1, 0, 1));
        assertFalse(prepare(space, .02, bodies));
        assertFalse(group.applyImpulse(Vector3f.UNIT_Z, Vector3f.ZERO));
        right.setLinearFactor(new Vector3f(1, 1, 1));
        right.setAngularFactor(new Vector3f(1, 0, 1));
        assertTrue(prepare(space, .02, bodies));
        assertFalse(group.canRotate());
        assertFalse(group.applyImpulse(Vector3f.UNIT_Z, Vector3f.UNIT_Y));
        assertFalse(group.applyImpulse(new Vector3f(0, Float.NaN, 0), Vector3f.ZERO));
        assertFalse(group.applyWrench(Vector3f.ZERO, new Vector3f(Float.POSITIVE_INFINITY, 0, 0)));
        assertTrue(group.applyImpulse(Vector3f.ZERO, Vector3f.ZERO));
        assertEquals(0, left.getLinearVelocity(null).length());
        assertTrue(group.applyImpulse(new Vector3f(0, 0, 2), Vector3f.ZERO));
        assertEquals(1, right.getLinearVelocity(null).z);
        space.removeCollisionObject(right);
        assertFalse(group.applyImpulse(Vector3f.UNIT_Z, Vector3f.ZERO));
        assertEquals(1, left.getLinearVelocity(null).z);
    }

    @Test
    void singleBodyIntegratesConstantAndHalfPower() {
        var body = add(100, 0);
        for (int i = 0; i < 10; i++) {
            assertTrue(prepare(space, .02, bodies));
            assertTrue(group.applyWrench(new Vector3f(0, 0, 1000), Vector3f.ZERO));
        }
        assertEquals(2, body.getLinearVelocity(null).z, 1e-5);
        assertTrue(group.applyWrench(new Vector3f(0, 0, 500), Vector3f.ZERO));
        assertEquals(2.1, body.getLinearVelocity(null).z, 1e-5);
    }

    /** 独立地在主轴系中用逐轴乘法求自转角动量，避免用被测张量作判据。 */
    private static Vec3d momentum(Quatd rotation, Vec3d omega, Vec3d inertia) {
        return rotation.mult(rotation.inverse().mult(omega).multLocal(inertia));
    }

    @Test
    void asymmetricWorldTensorConservesMomentumInDoublePrecision() {
        var q = new Quatd().fromAngles(.37, -.51, .28);
        var r = new Vec3d(1.5, -.25, .75);
        var tensor = new AssemblyInertia();
        assertTrue(tensor.setPrincipal(q, .5, 2, 4));
        var total = new AssemblyInertia();
        total.addShifted(tensor, 1, r);
        total.addShifted(tensor, 3, r.clone().multLocal(-1d / 3));
        assertTrue(total.invert());
        var required = new Vec3d(3.4, -2, .5);
        var omega = new Vec3d();
        total.multiply(required.x, required.y, required.z, omega);
        var impulse = new Vec3d(1, 4, -3);
        var net = new Vec3d();
        var moment = new Vec3d();
        for (int m : new int[]{1, 3}) {
            var offset = m == 1 ? r : r.clone().multLocal(-1d / 3);
            var linear = impulse.clone().multLocal(.25).addLocal(omega.cross(offset)).multLocal(m);
            net.addLocal(linear);
            moment.addLocal(offset.cross(linear)).addLocal(momentum(q, omega, new Vec3d(.5, 2, 4)));
        }
        checkResidual("math", net, moment, impulse, required, 1e-9);
    }

    @Test
    void offAxisBulletImpulsesAgreeAtSharedAnchorAndLargeCoordinates() {
        for (int shift : new int[]{0, 25_000_000}) {
            var q1 = new Quatd().fromAngles(.2, -.3, .65);
            var q2 = new Quatd().fromAngles(-.8, .1, .12);
            var one = add(1, new Vec3d(shift + 1.5, -.75, .375), q1, new Vector3f(2, .5f, .25f));
            var two = add(3, new Vec3d(shift - .5, .25, -.125), q2, new Vector3f(.5f, 1, 2));
            space.update(.001f, 0);
            assertTrue(prepare(space, .01, bodies));
            var ref = new Vec3d(shift, 0, 0);
            var diff = new Vec3d();
            group.centerOffset(ref, diff);
            assertEquals(0, diff.length(), 1e-9);
            var impulse = new Vector3f(5, 2, -3);
            var torque = new Vector3f(-2, 1, 5);
            assertTrue(group.applyImpulse(impulse, torque));
            Vec3d j = new Vec3d(), l = new Vec3d(), anchorVelocity = null;
            for (var body : List.of(one, two)) {
                var r = body.getPhysicsLocationDp(null).subtract(ref);
                var v = body.getLinearVelocityDp(null);
                var w = body.getAngularVelocityDp(null);
                var anchor = v.add(w.cross(new Vec3d(.125, .5, .375).subtract(r)));
                if (anchorVelocity == null) anchorVelocity = anchor;
                else assertEquals(0, anchor.subtract(anchorVelocity).length(), 1e-4);
                var p = v.multLocal(body.getMass());
                j.addLocal(p);
                l.addLocal(r.cross(p)).addLocal(momentum(body.getPhysicsRotationDp(null), w,
                        body == one ? new Vec3d(.5, 2, 4) : new Vec3d(2, 1, .5)));
            }
            checkResidual("bullet-" + shift, j, l, new Vec3d().set(impulse), new Vec3d().set(torque), 1e-4);
            detach();
            bodies.clear();
        }
    }

    private static void checkResidual(String label, Vec3d j, Vec3d l, Vec3d targetJ, Vec3d targetL, double epsilon) {
        double linear = j.subtract(targetJ).length();
        double angular = l.subtract(targetL).length();
        System.out.println(label + " |dJ|=" + linear + " |dL|=" + angular);
        assertTrue(linear <= epsilon * Math.max(1, targetJ.length()));
        assertTrue(angular <= epsilon * Math.max(1, targetL.length()));
    }

    /** 物理线程校验非主轴上的角速度增量、任意轴长和本步资格。 */
    @Test
    void axialInertiaMatchesAngularImpulseResponse() {
        var first = add(2, -1);
        var second = add(1, 2);
        var axis = new Vector3f(1, 2, 0).divideLocal((float) Math.sqrt(5));
        assertTrue(prepare(space, .01, bodies));
        // 主惯量为 (2, 8, 8)，沿正交轴混合方向施力时取逆张量的投影。
        assertEquals(8, group.effectiveInertia(Vector3f.UNIT_Y), 1e-6);
        double inertia = group.effectiveInertia(axis);
        assertEquals(5, inertia, 1e-6);
        assertEquals(inertia, group.effectiveInertia(axis.mult(-7)), 1e-6);
        assertEquals(0, group.effectiveInertia(Vector3f.ZERO));
        assertTrue(group.applyImpulse(Vector3f.ZERO, axis.mult((float) inertia)));
        assertEquals(1, first.getAngularVelocity(null).dot(axis), 1e-6);
        assertEquals(1, second.getAngularVelocity(null).dot(axis), 1e-6);
        second.setAngularFactor(Vector3f.ZERO);
        assertTrue(prepare(space, .01, bodies));
        assertEquals(0, group.effectiveInertia(axis));
        group.close();
        assertEquals(0, group.effectiveInertia(axis));
    }
}
