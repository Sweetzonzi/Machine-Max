package io.github.sweetzonzi.machine_max.control;

import io.github.sweetzonzi.machine_max.probe.NativeLibraryLoader;
import com.jme3.bullet.CollisionConfiguration;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.bullet.util.NativeLibrary;
import com.jme3.math.*;
import io.github.sweetzonzi.machine_max.common.control.aim.JointAimGeometry;
import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.control.aim.AimGeometrySnapshot;
import io.github.sweetzonzi.machine_max.common.control.aim.AimAxisLimit;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import jme3utilities.math.MyMath;
import jme3utilities.math.MyQuaternion;
import cn.solarmoon.spark_core.util.SparkMathKt;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 用项目内嵌 native 核对关节轴符号及持久伺服目标的追赶行为。 */
class JointAimGeometryTest {

    @BeforeAll
    static void loadNative() {
        NativeLibraryLoader.load();
    }

    @Test
    void jointAnglesUseSemanticPitchAndNegativeSemanticYaw() {
        PhysicsRigidBody hull = new PhysicsRigidBody(new BoxCollisionShape(.1f), 10);
        PhysicsRigidBody turret = new PhysicsRigidBody(new BoxCollisionShape(.1f), 10);
        PhysicsRigidBody barrel = new PhysicsRigidBody(new BoxCollisionShape(.1f), 10);
        Quaternion flip = new Quaternion().fromAngles(0, (float) Math.PI, 0);
        Quaternion yaw = new Quaternion().fromAngles(0, -.4f, 0);
        Quaternion pitch = new Quaternion().fromAngles(.2f, 0, 0);
        turret.setPhysicsRotation(yaw);
        barrel.setPhysicsRotation(yaw.mult(pitch));
        New6Dof y = new New6Dof(turret, hull, Vector3f.ZERO, Vector3f.ZERO,
                flip.toRotationMatrix(), flip.toRotationMatrix(), RotationOrder.YXZ);
        New6Dof p = new New6Dof(turret, barrel, Vector3f.ZERO, Vector3f.ZERO,
                flip.toRotationMatrix(), flip.toRotationMatrix(), RotationOrder.YXZ);
        assertEquals(-.4f, y.getAngles(null).y, 1e-5);
        assertEquals(.2f, p.getAngles(null).x, 1e-5);
        New6Dof both = new New6Dof(barrel, hull, Vector3f.ZERO, Vector3f.ZERO,
                flip.toRotationMatrix(), flip.toRotationMatrix(), RotationOrder.YXZ);
        assertEquals(-.2f, both.getAngles(null).x, 1e-5);
        assertEquals(-.4f, both.getAngles(null).y, 1e-5);
    }

    @Test
    void mountedWorldTargetsMatchBulletForSplitAndIntegratedAxes() {
        Quaternion flip = new Quaternion().fromAngles(0, (float) Math.PI, 0);
        Transform turretFrame = new Transform(Vector3f.ZERO, flip);
        for (Quaternion mount : new Quaternion[]{Quaternion.IDENTITY,
                new Quaternion().fromAngles(0, 0, (float) Math.toRadians(-50)),
                new Quaternion().fromAngles(0, 0, (float) Math.PI),
                new Quaternion().fromAngles(.45f, -.62f, .83f)}) {
            PhysicsRigidBody hull = body(), turret = body(), barrel = body();
            Transform base = new Transform(new Vector3f(2, -3, 5), new Quaternion().fromAngles(.23f, .6f, -.31f));
            Transform socket = new Transform(new Vector3f(1, .4f, -2), mount);
            Transform pivot = MyMath.combine(socket, base, null);
            Quaternion yaw = pivot.getRotation().mult(new Quaternion().fromAngles(0, -.42f, 0));
            Quaternion aim = yaw.mult(new Quaternion().fromAngles(.27f, 0, 0));
            hull.setPhysicsTransform(base);
            turret.setPhysicsTransform(new Transform(pivot.getTranslation(), yaw));
            barrel.setPhysicsTransform(new Transform(pivot.getTranslation(), aim));
            Transform support = new Transform(socket.getTranslation(), mount.mult(flip));
            New6Dof y = joint(turret, hull, turretFrame, support);
            New6Dof p = joint(turret, barrel, turretFrame, turretFrame);
            New6Dof both = joint(barrel, hull, turretFrame, support);
            // 以炮管当前物理前向生成目标，独立读回 Bullet 两种结构的原生角。
            Vec3 target = SparkMathKt.toVec3(MyMath.transform(barrel.getTransform(null),
                    new Vector3f(0, 0, -20), null));
            assertEquals(y.getAngles(null).y, JointAimGeometry.servoTarget(y, true, false, target, 0).y, 1e-5);
            assertEquals(p.getAngles(null).x, JointAimGeometry.servoTarget(p, false, true, target, 0).x, 1e-5);
            Vector3f command = JointAimGeometry.servoTarget(both, true, true, target, 0);
            assertEquals(both.getAngles(null).y, command.y, 1e-5);
            assertEquals(both.getAngles(null).x, command.x, 1e-5);
            // 目标改为安装零位的正前方，排除把当前从动体姿态当成零位的实现。
            Vec3 neutral = SparkMathKt.toVec3(MyMath.transform(pivot, new Vector3f(0, 0, -10), null));
            assertEquals(0, JointAimGeometry.servoTarget(both, true, true, neutral, 0).length(), 1e-5);
        }
    }

    @Test
    void predictionMovesTheOffsetPivotWithTheSupportingBodyOnEitherEnd() {
        Quaternion flip = new Quaternion().fromAngles(0, (float) Math.PI, 0);
        Transform socket = new Transform(new Vector3f(1.5f, -.8f, .2f), new Quaternion().fromAngles(-.3f, .4f, -.9f));
        Transform frame = new Transform(socket.getTranslation(), socket.getRotation().mult(flip));
        Transform other = new Transform(Vector3f.ZERO, flip);
        PhysicsRigidBody base = body(), driven = body();
        Transform start = new Transform(new Vector3f(3, -1, 4), new Quaternion().fromAngles(.3f, -.4f, .13f));
        base.setPhysicsTransform(start);
        base.setLinearVelocity(new Vector3f(2, -1, 3));
        base.setAngularVelocity(new Vector3f(0, 2, 0));
        float dt = .05f;
        Transform end = new Transform(start.getTranslation().add(.1f, -.05f, .15f),
                new Quaternion().fromAngles(0, .1f, 0).mult(start.getRotation()));
        Vec3 target = SparkMathKt.toVec3(MyMath.transform(MyMath.combine(socket, end, null),
                new Vector3f(0, 0, -3), null));
        New6Dof both = joint(driven, base, other, frame);
        New6Dof pitch = joint(base, driven, frame, other);
        assertTrue(JointAimGeometry.servoTarget(both, true, true, target, 0).length() > .01);
        assertEquals(0, JointAimGeometry.servoTarget(both, true, true, target, dt).length(), 1e-5);
        assertEquals(0, JointAimGeometry.servoTarget(pitch, false, true, target, dt).x, 1e-5);
        assertEquals(start.getTranslation(), base.getPhysicsLocation(null));
    }

    @Test
    void undefinedAxisKeepsItsMeasuredAngle() {
        PhysicsRigidBody hull = body(), gun = body();
        Quaternion mount = new Quaternion().fromAngles(.2f, -.5f, .7f);
        Quaternion flip = new Quaternion().fromAngles(0, (float) Math.PI, 0);
        gun.setPhysicsRotation(mount.mult(new Quaternion().fromAngles(0, .54f, 0))
                .mult(new Quaternion().fromAngles(-.25f, 0, 0)));
        New6Dof both = joint(gun, hull, new Transform(Vector3f.ZERO, flip),
                new Transform(Vector3f.ZERO, mount.mult(flip)));
        Vector3f actual = both.getAngles(null);
        Vector3f coincident = JointAimGeometry.servoTarget(both, true, true, Vec3.ZERO, 0);
        assertEquals(actual.x, coincident.x, 1e-5);
        assertEquals(actual.y, coincident.y, 1e-5);
        Vec3 above = SparkMathKt.toVec3(MyQuaternion.rotate(mount, Vector3f.UNIT_Y, null));
        Vector3f vertical = JointAimGeometry.servoTarget(both, true, true, above, 0);
        assertEquals(-Math.PI / 2, vertical.x, 1e-5);
        assertEquals(actual.y, vertical.y, 1e-5);
    }

    @Test
    void sampledGeometryReconstructsTheActualOpticFromBothNativeMechanisms() {
        for (boolean integrated : new boolean[]{false, true}) {
            PhysicsRigidBody hull = body();
            PhysicsRigidBody turret = body();
            PhysicsRigidBody barrel = integrated ? turret : body();
            Transform root = new Transform(new Vector3f(10, 2, -4), new Quaternion().fromAngles(.1f, .6f, -.2f));
            Quaternion flip = new Quaternion().fromAngles(0, (float) Math.PI, 0);
            Transform yawA = new Transform(new Vector3f(.1f, .3f, .2f), flip);
            Transform yawB = new Transform(new Vector3f(-.2f, .5f, -.1f), flip);
            Transform pitchA = new Transform(new Vector3f(.2f, .6f, -.7f), flip);
            Transform pitchB = new Transform(new Vector3f(-.1f, .2f, .1f), flip);
            Transform turretWorld = MyMath.combine(yawB, root, null);
            turretWorld = MyMath.combine(new Transform(Vector3f.ZERO,
                    new Quaternion().fromAngleNormalAxis(-.4f, Vector3f.UNIT_Y)), turretWorld, null);
            if (integrated) {
                turretWorld = MyMath.combine(new Transform(Vector3f.ZERO,
                        new Quaternion().fromAngleNormalAxis(-.2f, Vector3f.UNIT_X)), turretWorld, null);
            }
            turretWorld = MyMath.combine(yawA.invert(), turretWorld, null);
            hull.setPhysicsTransform(root);
            turret.setPhysicsTransform(turretWorld);
            if (!integrated) {
                Transform barrelWorld = MyMath.combine(pitchA, turretWorld, null);
                barrelWorld = MyMath.combine(new Transform(Vector3f.ZERO,
                        new Quaternion().fromAngleNormalAxis(-.2f, Vector3f.UNIT_X)), barrelWorld, null);
                barrel.setPhysicsTransform(MyMath.combine(pitchB.invert(), barrelWorld, null));
            }
            New6Dof yaw = joint(turret, hull, yawA, yawB);
            New6Dof pitch = integrated ? yaw : joint(turret, barrel, pitchA, pitchB);
            Transform optic = MyMath.combine(new Transform(new Vector3f(.3f, .2f, -1.4f),
                    new Quaternion().fromAngles(.03f, -.02f, .04f)), barrel.getTransform(null), null);
            var sample = JointAimGeometry.sample(yaw, pitch, optic);
            assertEquals(.2f, sample.actualAngles().x, 1e-5);
            assertEquals(.4f, sample.actualAngles().y, 1e-5);
            AimPose rebuilt = sample.forward(sample.actualAngles());
            AimPose actual = new AimPose(SparkMathKt.toVec3(optic.getTranslation()), optic.getRotation());
            assertTrue(rebuilt.position().distanceTo(actual.position()) < 1e-4);
            assertTrue(rebuilt.forward().distanceTo(actual.forward()) < 1e-5);
        }
    }

    @Test
    void realServosContinueChasingAStoredTargetWithoutNewInput() {
        for (boolean integrated : new boolean[]{false, true}) {
            PhysicsSpace space = new PhysicsSpace(new Vector3f(-100, -100, -100), new Vector3f(100, 100, 100),
                    PhysicsSpace.BroadphaseType.DBVT, NativeLibrary.countThreads(), new CollisionConfiguration(8192, 1));
            space.setGravity(Vector3f.ZERO);
            PhysicsRigidBody hull = new PhysicsRigidBody(new BoxCollisionShape(.1f), 0);
            hull.setContactResponse(false);
            PhysicsRigidBody turret = body();
            PhysicsRigidBody barrel = integrated ? turret : body();
            space.addCollisionObject(hull);
            space.addCollisionObject(turret);
            if (!integrated) {
                space.addCollisionObject(barrel);
            }
            Quaternion flip = new Quaternion().fromAngles(0, (float) Math.PI, 0);
            Transform frame = new Transform(Vector3f.ZERO, flip);
            New6Dof y = joint(turret, hull, frame, frame);
            New6Dof p = integrated ? y : joint(turret, barrel, frame, frame);
            for (New6Dof j : integrated ? java.util.List.of(y) : java.util.List.of(y, p)) {
                for (int i = 3; i < 6; i++) {
                    j.set(MotorParam.LowerLimit, i, 0);
                    j.set(MotorParam.UpperLimit, i, 0);
                }
                j.setCollisionBetweenLinkedBodies(false);
                space.addJoint(j);
            }
            y.set(MotorParam.LowerLimit, 4, 1);
            y.set(MotorParam.UpperLimit, 4, -1);
            p.set(MotorParam.LowerLimit, 3, -1);
            p.set(MotorParam.UpperLimit, 3, 1);
            // 目标只写一次，后续只推进物理，验证伺服不会依赖重复鼠标输入。
            Vec2 desired = new Vec2(.2f, .4f);
            Vector3f servo = new Vector3f(integrated ? -desired.x : desired.x, -desired.y, 0);
            for (int axis : new int[]{0, 1}) {
                var motor = (axis == 0 ? p : y).getRotationMotor(axis);
                motor.setMotorEnabled(true);
                motor.setServoEnabled(true);
                motor.set(MotorParam.ServoTarget, axis == 0 ? servo.x : servo.y);
                motor.set(MotorParam.TargetVelocity, .5f);
                motor.set(MotorParam.MaxMotorForce, 1);
            }
            for (int i = 0; i < 400; i++) {
                space.update(.01f, 0);
            }
            Vec2 actual = new Vec2(p.getAngles(null).x * (integrated ? -1 : 1), -y.getAngles(null).y);
            assertEquals(desired.x, actual.x, .01, "俯仰 integrated=" + integrated);
            assertEquals(desired.y, actual.y, .01, "偏航 integrated=" + integrated);

            // 快速持续输入超过硬件转速时，60°累计余量应保持同向追赶，并跨过整圈。
            turret.setEnableSleep(false);
            barrel.setEnableSleep(false);
            y.getRotationMotor(1).set(MotorParam.TargetVelocity, (float) Math.toRadians(90));
            var input = new AimTargetState(AimTargetState.Mode.RELATIVE, Vec3.ZERO, actual);
            double previousYaw = actual.y;
            double travelled = 0;
            for (int tick = 0; tick < 160; tick++) {
                Vec2 measured = new Vec2(p.getAngles(null).x * (integrated ? -1 : 1), -y.getAngles(null).y);
                var sample = new AimGeometrySnapshot(AimPose.IDENTITY, new Transform(), new Vector3f(0, -1, 0),
                        new Transform(), Vector3f.UNIT_X, new Transform(),
                        AimAxisLimit.CONTINUOUS, AimAxisLimit.CONTINUOUS, measured);
                input.applyMouse(AimPose.IDENTITY, sample, new Vec2(0, (float) Math.toRadians(10)));
                y.getRotationMotor(1).set(MotorParam.ServoTarget,
                        (float) Math.IEEEremainder(-input.getRelativeAim().y, 2 * Math.PI));
                for (int step = 0; step < 5; step++) {
                    space.update(.01f, 0);
                }
                double currentYaw = -y.getAngles(null).y;
                double progress = Math.IEEEremainder(currentYaw - previousYaw, 2 * Math.PI);
                assertTrue(progress > -1e-4, "同向输入不能因跨周或领先而反转，integrated=" + integrated);
                travelled += progress;
                previousYaw = currentYaw;
            }
            assertTrue(travelled > 2 * Math.PI, "累计偏差限幅不能限制炮塔连续回转");
            space.removeJoint(y);
            if (!integrated) {
                space.removeJoint(p);
            }
            space.removeCollisionObject(hull);
            space.removeCollisionObject(turret);
            if (!integrated) {
                space.removeCollisionObject(barrel);
            }
        }
    }

    private static PhysicsRigidBody body() {
        PhysicsRigidBody body = new PhysicsRigidBody(new BoxCollisionShape(.1f), 10);
        body.setContactResponse(false);
        return body;
    }

    private static New6Dof joint(PhysicsRigidBody a, PhysicsRigidBody b, Transform fa, Transform fb) {
        return new New6Dof(a, b, fa.getTranslation(), fb.getTranslation(), fa.getRotation().toRotationMatrix(),
                fb.getRotation().toRotationMatrix(), RotationOrder.YXZ);
    }

}
