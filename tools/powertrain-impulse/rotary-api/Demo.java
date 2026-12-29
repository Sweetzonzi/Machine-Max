package lab;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.SolverMode;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.SphereCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.bullet.util.NativeLibrary;
import com.jme3.math.Matrix3f;
import com.jme3.math.Vector3f;

import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class Demo {
    static final float H = 0.01f;
    static final double G = 4;
    static void near(double x, double ref, double tol) {
        if (!(Math.abs(x - ref) <= tol))
            throw new AssertionError(x + " vs " + ref);
    }
    static void reject(Runnable r) {
        try {
            r.run();
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError("Expected rejection");
    }
    static final class Rig implements AutoCloseable {
        final PhysicsSpace space = new PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT);
        final PhysicsRigidBody housing =
                new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(.5f, .5f, .5f)), 600);
        final PhysicsRigidBody leftWheel = new PhysicsRigidBody(new SphereCollisionShape(.5f), 10);
        final PhysicsRigidBody rightWheel = new PhysicsRigidBody(new SphereCollisionShape(.5f), 10);
        final New6Dof leftJoint, rightJoint;
        Rig() {
            space.setGravity(new Vector3f());
            space.getSolverInfo().setNumIterations(50);
            space.getSolverInfo().setMode(SolverMode.SIMD | SolverMode.WarmStart | SolverMode.CacheFriendly
                    | SolverMode.CacheDirection | SolverMode.ArticulatedWarmStart | SolverMode.Interleave);
            space.addCollisionObject(housing);
            leftJoint = wheel(leftWheel, -1);
            rightJoint = wheel(rightWheel, 1);
        }
        New6Dof wheel(PhysicsRigidBody wheel, float x) {
            Vector3f where = new Vector3f(x, 0, 0);
            wheel.setPhysicsLocation(where);
            wheel.setFriction(1);
            space.addCollisionObject(wheel);
            New6Dof joint = new New6Dof(
                    housing, wheel, where, new Vector3f(), new Matrix3f(), new Matrix3f(), RotationOrder.XZY);
            for (int i = 0; i < 6; ++i) {
                joint.set(MotorParam.LowerLimit, i, i == 3 ? 1 : 0);
                joint.set(MotorParam.UpperLimit, i, i == 3 ? -1 : 0);
            }
            joint.getRotationMotor(0).setMotorEnabled(false);
            joint.setCollisionBetweenLinkedBodies(false);
            space.addJoint(joint);
            return joint;
        }
        double bodySpeed() { return housing.getAngularVelocity(null).x; }
        public void close() { space.destroy(); }
    }
    static void neutral() {
        try (var r = new Rig()) {
            var b = RotaryGraph.builder(r.housing);
            var engine = b.rotor(.30, 1, 0, 0);
            var left = b.axle(r.leftJoint, 0, +1);
            var right = b.axle(r.rightJoint, 0, +1);
            var clutch = b.clutch(engine.times(1), left.times(-G / 2), right.times(-G / 2));
            try (var g = b.attach(r.space)) {
                g.torque(engine, 100);
                g.capacity(clutch, 0);
                g.submit();
                reject(g::submit);
                r.space.update(H, 0, 0);
                g.read();
                near(g.impulse(left), 0, 1e-12);
                near(r.bodySpeed(), -100 * H / 100, 1e-7);
                near(.30 * (g.omega(engine) + r.bodySpeed()), 100 * H, 1e-6);
                System.out.printf("neutral: rotor impulse=%.8f, housing=%.8f, drive=%.8f Nms%n",
                        .30 * (g.omega(engine) + r.bodySpeed()), 100 * r.bodySpeed(), g.impulse(left));
                reject(g::read);
                g.capacity(clutch, 3);
                g.submit();
                r.space.update(H, 0, 0);
                g.read();
                near(g.multiplier(clutch), 3 * g.dt(), 1e-10);
                near(g.impulse(left), G / 2 * 3 * g.dt(), 1e-10);
                near(g.impulse(right), g.impulse(left), 1e-12);
                if (!(g.slip(clutch) > 0))
                    throw new AssertionError();
                System.out.printf(
                        "slipping: p=%.8f Nms, gap=%.6f rad/s%n", g.multiplier(clutch), g.slip(clutch));
            }
        }
    }
    static void openDiff() {
        try (var r = new Rig()) {
            var b = RotaryGraph.builder(r.housing);
            var engine = b.rotor(.30, 1, 0, 0);
            var left = b.axle(r.leftJoint, 0, +1);
            var right = b.axle(r.rightJoint, 0, +1);
            var clutch = b.clutch(engine.times(1), left.times(-G / 2), right.times(-G / 2));
            try (var g = b.attach(r.space)) {
                g.torque(engine, 0);
                g.capacity(clutch, 380);
                g.submit();
                // Hidden input: no report to the graph, just an impulse to a rigid body.
                r.leftWheel.applyTorqueImpulse(new Vector3f(2, 0, 0));
                r.space.update(H, 0, 0);
                g.read();
                double p = -G / (1 / .30 + G * G / 2 + (G - 1) * (G - 1) / 100);
                near(g.multiplier(clutch), p, 1e-6);
                near(g.slip(clutch), 0, 1e-8);
                near(g.impulse(left), G / 2 * p, 1e-6);
                near(g.impulse(left), g.impulse(right), 1e-12);
                near(g.omega(left) - g.omega(right), 2, 1e-6);
                near(g.omega(engine) + r.bodySpeed(), -p / .30, 1e-6);
                double angularMomentum = .30 * (g.omega(engine) + r.bodySpeed()) + 100 * r.bodySpeed()
                        + r.leftWheel.getAngularVelocity(null).x + r.rightWheel.getAngularVelocity(null).x;
                near(angularMomentum, 2, 2e-6);
                System.out.printf("backdrive at step 1: L=%.7f R=%.7f Nms, wheel speeds %.7f / %.7f, engine "
                                  + "%.7f rad/s, angular momentum %.7f Nms%n",
                        g.impulse(left), g.impulse(right), g.omega(left), g.omega(right), g.omega(engine),
                        angularMomentum);
            }
        }
    }
    static void dualFlow() {
        try (var r = new Rig()) {
            var b = RotaryGraph.builder(r.housing);
            var main = b.rotor(.30, 1, 0, 0);
            var assist = b.rotor(.12, 1, 0, 0);
            var carrier = b.rotor(.05, 1, 0, 0);
            var steering = b.rotor(.14, 1, 0, 0);
            var left = b.axle(r.leftJoint, 0, 1);
            var right = b.axle(r.rightJoint, 0, 1);
            var clutchA = b.clutch(main.times(1), carrier.times(-1));
            var clutchB = b.clutch(assist.times(1), carrier.times(-1.5));
            var mixL = b.rigid(carrier.times(.125), steering.times(-.25), left.times(-1));
            var mixR = b.rigid(carrier.times(.125), steering.times(+.25), right.times(-1));
            try (var g = b.attach(r.space)) {
                for (int k = 0; k < 100; ++k) {
                    double cap = k < 50 ? 15 : 0;
                    g.torque(main, 90);
                    g.torque(assist, 55);
                    g.torque(steering, 40);
                    g.capacity(clutchA, 380);
                    g.capacity(clutchB, cap);
                    g.submit();
                    r.space.update(H, 0, 0);
                    g.read();
                    near(g.slip(mixL), 0, 1e-7);
                    near(g.slip(mixR), 0, 1e-7);
                    near(g.impulse(carrier),
                            g.multiplier(clutchA) + 1.5 * g.multiplier(clutchB)
                                    - .125 * (g.impulse(left) + g.impulse(right)),
                            1e-8);
                    near(g.impulse(steering), .25 * (g.impulse(left) - g.impulse(right)), 1e-8);
                    if (Math.abs(g.multiplier(clutchB)) > cap * g.dt() + 1e-9)
                        throw new AssertionError("Capacity");
                    if (k == 0 || k == 50)
                        System.out.printf(
                                "dual step %d: A=%.8f B=%.8f L=%.8f R=%.8f Nms, slip %.3g/%.3g rad/s%n",
                                k + 1, g.multiplier(clutchA), g.multiplier(clutchB), g.impulse(left),
                                g.impulse(right), g.slip(mixL), g.slip(mixR));
                }
            }
        }
    }
    /**
     * 在台架物理线程用单侧接地验证同一子步内的反拖，左右轮均无主动源矩。
     *
     * @param mu 平台摩擦系数，非负
     * @param iterations Bullet 速度迭代次数，正整数
     * @param eta 开差上游齿轮的双向啮合效率，取值 (0, 1]
     * @return 飞轮相对壳体的步末角速度，单位 rad/s
     */
    static double oneWheel(float mu, int iterations, double eta) {
        try (var r = new Rig()) {
            r.space.getSolverInfo().setNumIterations(iterations);
            var pad = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(.4f, .5f, 2)), 0);
            pad.setPhysicsLocation(new Vector3f(-1, -1, 0));
            pad.setFriction(mu);
            r.space.addCollisionObject(pad);
            for (var body : new PhysicsRigidBody[] {r.housing, r.leftWheel, r.rightWheel})
                body.setLinearVelocity(new Vector3f(0, -1, 2));
            try (var drive = new RearDrive(r.space, r.housing, r.leftJoint, r.rightJoint, G, eta)) {
                drive.command(0, 380);
                r.space.update(H, 0, 0);
                near(drive.samples(), 1, 0);
                int count = 0;
                for (long m : r.space.listManifoldIds()) {
                    int points = PersistentManifolds.countPoints(m);
                    if (points == 0)
                        continue;
                    long a = PersistentManifolds.getBodyAId(m), b = PersistentManifolds.getBodyBId(m);
                    long l = r.leftWheel.nativeId(), p = pad.nativeId();
                    if (!((a == l && b == p) || (a == p && b == l)))
                        throw new AssertionError("Unexpected bodies " + a + "/" + b + ", left=" + l
                                + " pad=" + p + " right=" + r.rightWheel.nativeId()
                                + " housing=" + r.housing.nativeId());
                    count += points;
                }
                if (count == 0)
                    throw new AssertionError("Missing left contact");
                near(drive.leftImpulse(), drive.rightImpulse(), 1e-10);
                if (mu == 0)
                    near(drive.engineRadPerSec(), 0, 1e-7);
                if (mu == 1 && iterations == 50) {
                    double received = .30 * (drive.engineRadPerSec() + r.bodySpeed());
                    double sent = -(drive.leftImpulse() + drive.rightImpulse()) / G;
                    if (!(sent > 0)) throw new AssertionError("Expected backdrive");
                    near(received / sent, eta, 1e-6);
                }
                System.out.printf("left contact only: mu=%.1f eta=%.2f iters=%d points=%d, engine=%.8f, "
                                  + "slip=%.8f rad/s, drive L=%.8f R=%.8f Nms%n",
                        mu, eta, drive.iterations(), count, drive.engineRadPerSec(), drive.slipRadPerSec(),
                        drive.leftImpulse(), drive.rightImpulse());
                return drive.engineRadPerSec();
            }
        }
    }
    static void lifecycle() {
        try (var r = new Rig()) {
            var b = RotaryGraph.builder(r.housing);
            var engine = b.rotor(.30, 1, 0, 0);
            var left = b.axle(r.leftJoint, 0, +1);
            var row = b.clutch(engine.times(1), left.times(-2));
            var motor = r.leftJoint.getRotationMotor(0);
            motor.setMotorEnabled(true);
            reject(() -> b.attach(r.space));
            motor.setMotorEnabled(false);
            try (var g = b.attach(r.space)) {
                reject(() -> g.capacity(row, -1));
                g.torque(engine, 100);
                g.capacity(row, 2);
                g.submit();
                r.space.update(.005f, 0, 0);
                g.read();
                near(g.multiplier(row), .01, 1e-8);
                g.submit();
                r.space.update(H, 0, 0);
                g.read();
                near(g.impulse(left), 0, 1e-12);
            }
            try (var drive = new RearDrive(r.space, r.housing, r.leftJoint, r.rightJoint, G)) {
                drive.command(0, 0);
                r.space.update(H, 0, 0);
                near(drive.samples(), 1, 0);
            }
            var alias = RotaryGraph.builder(r.housing);
            var spin = alias.rotor(.3, 1, 0, 0);
            var wheel = alias.axle(r.rightJoint, 0, 1);
            alias.rigid(spin.times(1), wheel.times(-2));
            alias.rigid(wheel.times(1), spin.times(-.5));
            reject(() -> alias.attach(r.space));
            System.out.println(
                    "motor conflict, 5 ms bounds, input reset, detach/reattach, redundant path: PASS");
        }
    }
    public static void main(String[] args) {
        Locale.setDefault(Locale.ROOT);
        Logger.getLogger("").setLevel(Level.WARNING);
        System.load(args[0]);
        if (!NativeLibrary.isDoublePrecision())
            throw new AssertionError("Dp required");
        neutral();
        openDiff();
        dualFlow();
        lifecycle();
        for (double eta : new double[] {1, .95}) {
            oneWheel(0, 50, eta);
            near(oneWheel(1, 1, eta), 0, 1e-7); // 图排在接触迭代前
            if (!(Math.abs(oneWheel(1, 2, eta)) > 0.1))
                throw new AssertionError("No response in second sweep");
            if (!(Math.abs(oneWheel(1, 50, eta)) > 0.1))
                throw new AssertionError("No contact backdrive");
        }
        MeshProbe.verify();
        System.out.println("PASS");
    }
}
