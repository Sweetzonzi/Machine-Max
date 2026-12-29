package io.github.sweetzonzi.machine_max.probe;

import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.probe.AssistedStepSweepProbe.*;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.*;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static io.github.sweetzonzi.machine_max.probe.AssistedStepSweepProbe.*;
import static io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.WheelId.*;
import static java.lang.Math.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 100 Hz 下传动指令、轮端交付和飞轮的分步观测。平地扰动与同初态的恒油门轨迹相减。
 * 台阶从后轮接触高台开始计时，输出轴速差、角冲量和传动边界内的功。
 */
class PowertrainResponseProbe {
    private static final double RPM = 30 / PI, IE = .30, K = 8000;
    private static final float DT = Config.defaultCar().dt();
    private static final Path DIR = Path.of("build", "reports", "powertrain-review", "response");
    private enum Event { BASE, THROTTLE, RELEASE, TOW, PUSH, BRAKE, STEP, AIR }

    /** 保持总速比和输出端折算惯量一致，检查理想齿轮链两端对本步角冲量的响应。 */
    @Test
    void idealChainRespondsInOneSolve() {
        double ratio = 12.95, load = 1.96, equivalent = IE * ratio * ratio + load;
        for (int n = 1; n <= 6; ++n) {
            double q = pow(ratio, 1.0 / n);
            double[] inertia = new double[n + 1];
            var rows = new ShaftGraphReference.Row[n];
            inertia[0] = IE;
            for (int i = 1; i <= n; i++) {
                inertia[i] = load / n / pow(q, 2 * (n - i));
                var b = new double[n + 1];
                b[i - 1] = 1 / q;
                b[i] = -1;
                rows[i - 1] = ShaftGraphReference.Row.clutch(1e6, b);
            }
            var forward = new double[n + 1];
            var back = new double[n + 1];
            forward[0] = 50 * DT / inertia[0];
            back[n] = 500 * DT / inertia[n];
            var driven = ShaftGraphReference.solve(DT, inertia, forward, rows);
            var towed = ShaftGraphReference.solve(DT, inertia, back, rows);
            assertEquals(50 * DT * ratio / equivalent, driven.predicted()[n], 1e-7);
            assertEquals(500 * DT * ratio / equivalent, towed.predicted()[0], 1e-6);
        }
    }

    /**
     * 按求解时的球心与轴向，投影法向及双切向冲量的力矩。
     * 直施组由已知轮矩校验，两个自由前轮作为每一步的零轴矩对照。
     */
    record Spin(WheelAssembly wheel, Vector3f center, Vector3f axis, Vector3f free, float before, float inertia) {
        static Spin read(WheelAssembly w) {
            Vector3f axis = w.rollingAxisWorld(new Vector3f());
            // XZY 的转向、外倾两行可在滚动轴上投影。沿两行的公共垂向观测，隔开非驱动关节力矩。
            // New6Dof.getAxis 会重算变换，所有投影轴必须取自步前的同一姿态。
            Vector3f free = w.joint.getAxis(1, new Vector3f()).cross(w.joint.getAxis(2, new Vector3f()));
            free.divideLocal(free.dot(axis));
            return new Spin(w, w.body.getPhysicsLocation(null), axis, free,
                    free.dot(w.body.getAngularVelocity(null)), w.wheelAxisInertia());
        }

        double delivered(long[] manifolds, double external) {
            double contact = 0;
            long id = wheel.body.nativeId();
            var normal = new Vector3f();
            var tmp = new Vector3f();
            var pos = new Vector3f();
            for (long m : manifolds) {
                boolean a = PersistentManifolds.getBodyAId(m) == id;
                if (!a && PersistentManifolds.getBodyBId(m) != id) continue;
                for (int p = 0; p < PersistentManifolds.countPoints(m); ++p) {
                    long pt = PersistentManifolds.getPointId(m, p);
                    if (a) ManifoldPoints.getPositionWorldOnA(pt, pos);
                    else ManifoldPoints.getPositionWorldOnB(pt, pos);
                    ManifoldPoints.getNormalWorldOnB(pt, normal);
                    normal.multLocal(ManifoldPoints.getAppliedImpulse(pt));
                    ManifoldPoints.getLateralFrictionDir1(pt, tmp);
                    normal.addLocal(tmp.multLocal(ManifoldPoints.getAppliedImpulseLateral1(pt)));
                    ManifoldPoints.getLateralFrictionDir2(pt, tmp);
                    normal.addLocal(tmp.multLocal(ManifoldPoints.getAppliedImpulseLateral2(pt)));
                    contact += (a ? 1 : -1) * free.dot(pos.subtractLocal(center).crossLocal(normal.x, normal.y, normal.z));
                }
            }
            double after = free.dot(wheel.body.getAngularVelocity(null));
            return (inertia * (after - before) - contact) / DT - external;
        }
    }

    private static final String HEADER = "event,model,speed,height,phase,tick,rear_tick,net_Nm,cmd_Nm,actual_Nm,"
            + "rpm_pre,rpm_solve,rpm_post,wheel_rpm,gap_rpm,twist_rad,bal_Nm,work_J,front_err_Nm,"
            + "rear_load_N,rear_pad,rear_forward_N,clipped_Nm";

    private static void sample(PrintWriter out, Trial t, Event event, Model model, int speed, float height, int phase,
                               boolean compareReaction) {
        int[] rearTick = {-1};
        t.r.terrainContact = (w, a, other, pt) -> {
            if (!w.id.steerable && other.nativeId() != t.r.ground.nativeId() && rearTick[0] == -1)
                rearTick[0] = t.tick - 1;
            return t.terrain.apply(w, a, other, pt);
        };
        int initialTick = t.tick;
        Drive d = t.drive;
        int length = event == Event.STEP ? 400 : compareReaction ? 300 : 150;
        if (event == Event.AIR) {
            var up = new Vector3f(0, 3.5f, 0);
            t.r.chassis.setLinearVelocity(t.r.chassis.getLinearVelocity(null).add(up));
            for (var w : t.r.wheels) w.body.setLinearVelocity(w.body.getLinearVelocity(null).add(up));
        }
        for (int i = 0; i < length; i++) {
            boolean on = i < 50;
            float throttle = on && event == Event.THROTTLE ? .65f : on && event == Event.RELEASE ? 0 : .35f;
            float ext = i != 0 ? 0 : event == Event.PUSH ? 1500 : event == Event.BRAKE ? -1500 : 0;
            if (event == Event.TOW) t.r.setExternalChassisForceWorld(0, 0, on ? -9000 : 0);
            double rpm0 = d.rpm, theta0 = d.shaft.twist;
            StepSample prev = t.s;
            Spin[] spins = new Spin[4];
            for (var w : t.r.wheels) {
                var spin = Spin.read(w);
                spins[w.id.ordinal()] = spin;
                if (!w.id.steerable && ext != 0) w.body.applyTorque(spin.axis.mult(ext));
            }
            t.next(false, throttle);
            var s = t.s;
            long[] ids = t.r.space.listManifoldIds();
            double frontError = max(abs(spins[0].delivered(ids, 0)), abs(spins[1].delivered(ids, 0)));
            double actual = 0, command = 0, workOut = 0;
            for (WheelId id : new WheelId[]{RL, RR}) {
                double torque = spins[id.ordinal()].delivered(ids, ext);
                actual += torque;
                command += s.wheel(id).appliedDriveTorque();
                workOut += torque * DT * .5 * (prev.wheel(id).rollingSpeedRadPerSec() + s.wheel(id).rollingSpeedRadPerSec());
            }
            double reflected = Drive.axle(s) * d.ratio * RPM;
            double balance = IE * (d.rpm - rpm0) / (RPM * DT) + actual / d.ratio - d.net;
            double work = .5 * IE * (d.rpm * d.rpm - rpm0 * rpm0) / (RPM * RPM)
                    + .5 * K * (d.shaft.twist * d.shaft.twist - theta0 * theta0)
                    + workOut - d.net * DT * .5 * (d.rpm + rpm0) / RPM;
            var l = s.wheel(RL);
            var r = s.wheel(RR);
            int rear = rearTick[0] < 0 ? -1 : i - (rearTick[0] - initialTick);
            assertTrue(Double.isFinite(work + actual + balance + frontError + reflected));
            assertTrue(frontError < .5, "free front wheel torque reconstruction");
            if (model != Model.PLAN)
                assertEquals(command, actual, .5, "direct rear axle impulse reconstruction");
            out.printf(Locale.ROOT, "%s,%s,%d,%.3f,%d,%d,%d,%.5f,%.5f,%.5f,%.5f,%.5f,%.5f,%.5f,%.5f,"
                            + "%.7f,%.5f,%.5f,%.5f,%.3f,%d,%.3f,%.5f",
                    event, model, speed, height, phase, i, rear, d.net, command, actual, rpm0, d.beforeReconcileRpm,
                    d.rpm, reflected, d.rpm - reflected, d.shaft.twist, balance, work, frontError,
                    l.normalForceN() + r.normalForceN(), l.padActive() || r.padActive() ? 1 : 0,
                    l.normalForwardForceN() + r.normalForwardForceN(), command - actual);
            if (compareReaction) {
                double slip = .5 * ((rpm0 + d.rpm) / (RPM * d.ratio) - Drive.axle(prev) - Drive.axle(s));
                double input = d.net * DT * .5 * (d.rpm + rpm0) / RPM;
                var f = d.reaction;
                if (f != null) {
                    assertEquals(command, f.delivered, .001);
                    assertEquals(0, work + DT * f.delivered * slip, .1, "port work from mean slip");
                }
                out.printf(Locale.ROOT, ",%.6f,%.6f,%.6f,%.6f,%.6f", input,
                        f == null ? Double.NaN : f.reaction, f == null ? Double.NaN : f.base,
                        f == null ? Double.NaN : f.sync, f == null ? Double.NaN : -DT * f.sync * slip);
            }
            out.println();
            if (rear >= 99) break;
        }
    }

    @Test
    void pairedInputsAndTerrain() throws IOException {
        sweep(false, Model.PLAN, Model.E, Model.PLAN_DIRECT, Model.E_RIGID);
    }

    @Test
    void returnedReactionAndSlip() throws IOException {
        sweep(true, Model.PLAN, Model.E, Model.E_RIGID, Model.F0, Model.F25, Model.F50);
    }

    /** 等惯量开放差速的平均轮速模式下，F 全量修正和刚性 E 应当给出相同轮矩。 */
    @Test
    void fullRateMatchesRigidShaft() {
        double g = 12.95, inertia = .98, speed = 22;
        var f = new ReactionDrive(DT, g, inertia, speed, 1);
        var e = new ShaftGraphBoundaryProbe.Shaft(DT, speed * g, inertia, inertia, 0, g);
        boolean positiveLimit = false, negativeLimit = false;
        for (int i = 0; i < 300; i++) {
            double net = 80 * sin(i * .31);
            double split = 5 * cos(i * .17);
            f.pre(net, speed);
            e.pre(net, speed - split, speed + split);
            assertEquals(e.leftTorque + e.rightTorque, f.delivered, .002);
            positiveLimit |= f.delivered > 4920;
            negativeLimit |= f.delivered < -4920;
            speed = 22 + 2 * sin(i * .25) + (i == 60 ? 55 : i == 160 ? -55 : 0);
            split = 5 * cos((i + 1) * .17);
            f.post(speed);
            e.post(speed - split, speed + split);
            assertEquals(e.omega, f.omega, .0001);
        }
        assertTrue(positiveLimit && negativeLimit);
    }

    /** 用给定的双向外扭矩推进两只自由轮，核对反力、离合限矩和飞轮角动量。 */
    @Test
    void reactionAndMomentumClose() {
        double g = 12.95, inertia = .98;
        for (double fraction : new double[]{0, .25, .5, 1}) {
            double speed = 22, previous = 0;
            var f = new ReactionDrive(DT, g, inertia, speed, fraction);
            for (int i = 0; i < 200; i++) {
                double net = 70 * cos(i * .21);
                double external = i == 20 ? 3000 : i == 40 ? -3000 : 80 * sin(i * .3);
                double old = f.omega;
                f.pre(net, speed);
                assertEquals(previous, f.reaction, 1e-8);
                assertEquals(f.base + f.sync, f.delivered, 1e-8);
                assertTrue(abs(f.delivered) <= 380 * g + .001);
                if (fraction == 0) assertEquals(0, f.sync, 0);
                speed += DT * (f.delivered + external) / (2 * inertia);
                f.post(speed);
                previous = -external;
                assertEquals(previous, f.reaction, 1e-8);
                assertEquals(net - f.delivered / g, IE * (f.omega - old) / DT, 1e-8);
            }
        }
    }

    private static void sweep(boolean compareReaction, Model... models) throws IOException {
        Path dir = Files.createDirectories(compareReaction ? DIR.resolveSibling("reaction") : DIR);
        int n = Integer.parseInt(System.getenv().getOrDefault("MM_RESPONSE_PHASES", "2"));
        assertTrue(n > 0);
        try (var out = new PrintWriter(Files.newBufferedWriter(dir.resolve("response-" + n + ".csv")))) {
            out.println(HEADER + (compareReaction ? ",source_J,reaction_Nm,base_Nm,sync_Nm,sync_work_J" : ""));
            for (Model model : models) {
                for (int speed : new int[]{8, 2, 6, 12, 18}) {
                    var a = calibrate(model, speed, 1);
                    if (speed == 8) {
                        for (Event event : Event.values()) {
                            if (event == Event.STEP || (!compareReaction && event == Event.AIR)) continue;
                            try (var t = new Trial(model, 1, a.start(), 32, 0)) {
                                sample(out, t, event, model, speed, 0, 0, compareReaction);
                            }
                        }
                    }
                    for (float h : new float[]{.24f, .5f, 1f, 1.5f}) {
                        for (int phase = 0; phase < n; phase++) {
                            float gap = (1 + (phase + .5f) / n) * speed * DT;
                            try (var t = approach(a, model, speed, 1, h, gap)) {
                                assertFalse(t.terrain.touchedRiser);
                                sample(out, t, Event.STEP, model, speed, h, phase, compareReaction);
                            }
                        }
                    }
                    assertFalse(out.checkError());
                }
            }
        }
    }
}
