package io.github.sweetzonzi.machine_max.probe;

import com.jme3.bullet.util.NativeLibrary;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.probe.AssistedStepSweepProbe.Model;
import io.github.sweetzonzi.machine_max.probe.AssistedStepSweepProbe.Trial;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.*;
import io.github.sweetzonzi.machine_max.probe.ObservedAxle.Port;
import io.github.sweetzonzi.machine_max.probe.ShaftGraphReference.Row;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

import static io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.WheelId.*;
import static io.github.sweetzonzi.machine_max.probe.GraphImpulseSettlement.solve;
import static io.github.sweetzonzi.machine_max.probe.ShaftGraphReference.Row.clutch;
import static java.lang.Math.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 运行 gradlew --offline axleImpulseProbe。专用进程的 Constraint 类允许负反馈。
 * 整条 1D 图在每个真实 Bullet 子步后结算，记录执行器分歧、源轴收支与转速约束误差。
 */
public final class AxleImpulseProbe {
    private static final boolean NATIVE = Boolean.getBoolean("mm.axle.rows");
    private static final boolean DIRECT = Boolean.getBoolean("mm.axle.direct");
    private static final Path DIR = Path.of("build", "reports", "powertrain-review",
            DIRECT ? "impulse-direct" : NATIVE ? "impulse-native" : "impulse");
    private static final float H = Config.defaultCar().dt();
    private static final double RPM = PowertrainSolver1D.IceRwdPowertrain.RAD_PER_SEC_TO_RPM;
    private static final double EPS = 1e-3; // N·m·s，角动量校验与开差等矩判定共用
    private enum Delivery { ORIGINAL, SPLIT_CLAMP, SPLIT_POST, PAIRED, TAG_CLAMP, TAG_POST, GROUP_CAP, GROUP_FULL }
    private enum Coupling { LOCAL_CAP, CAP, DIRECT, JOINT }
    private enum Event { FLAT, LIFT, TOW, STEP_HALF, STEP_ONE, TOW_BASE }

    public static void main(String[] args) throws IOException {
        if (DIRECT && !NATIVE) throw new IllegalArgumentException("Direct solve requires native axle rows");
        NativeLibraryLoader.load();
        if (!NativeLibrary.isDoublePrecision()) throw new IllegalStateException("Double-precision Bullet required");
        System.out.println("Libbulletjme " + NativeLibrary.versionNumber() + " double=true direct=" + DIRECT);
        Files.createDirectories(DIR);
        if (!DIRECT) try (var sensors = writer("sensor")) {
            sensors.println("split,tagged,k,wheel,command,cap,braking,direct,raw,drive,brake,reference,hidden,post");
            checkSensor(sensors, false, false);
            checkSensor(sensors, true, false);
            if (NATIVE) checkSensor(sensors, false, true);
            if (sensors.checkError()) throw new IOException("sensor.csv");
        }
        try (var open = writer("open"); var merge = writer("merge")) {
            open.println("mode,event,start,iters,k,loadL,loadR,airL,omegaL,omegaR,cmdL,cmdR,yL,yR,err,feasible,"
                    + "source_Nm,source_rpm,gap_rpm,defect_Nm,work_J,diff_J,cap_excess,hidden,pad,limited");
            for (var mode : Delivery.values()) {
                if (DIRECT && mode != Delivery.GROUP_FULL) continue;
                if (!NATIVE && tagged(mode)) continue;
                for (var event : Event.values()) {
                    if (event == Event.TOW_BASE) openAxle(open, mode, event, 10, 50);
                    else for (int start : new int[]{6, 10, 14}) openAxle(open, mode, event, start, 50);
                }
                if (mode == Delivery.GROUP_FULL)
                    for (int n : new int[]{20, 100, 200}) openAxle(open, mode, Event.STEP_ONE, 10, n);
            }
            merge.println("mode,event,iters,k,limitB,yL,yR,main,turn,pA,pB,omegaA,omegaB,omegaC,omegaS,"
                    + "law_defect,work_J,err,momentum_defect,clutch_J,port_J");
            for (var mode : Coupling.values()) {
                if (DIRECT && mode != Coupling.JOINT) continue;
                if (!NATIVE && mode == Coupling.JOINT) continue;
                for (var event : Event.values()) if (event != Event.TOW_BASE) coupled(merge, event, mode, 50);
                if (mode == Coupling.JOINT)
                    for (int n : new int[]{20, 100, 200}) coupled(merge, Event.STEP_ONE, mode, n);
            }
            if (open.checkError() || merge.checkError()) throw new IOException("CSV");
        }
        System.out.println("Axle impulse probe passed. " + DIR.toAbsolutePath());
    }

    private static PrintWriter writer(String name) throws IOException {
        return new PrintWriter(Files.newBufferedWriter(DIR.resolve(name + ".csv")));
    }

    private static boolean tagged(Delivery mode) {
        return mode == Delivery.TAG_POST || mode == Delivery.TAG_CLAMP
                || mode == Delivery.GROUP_CAP || mode == Delivery.GROUP_FULL;
    }

    private static void checkSensor(PrintWriter out, boolean split, boolean tagged) {
        int interior = 0, negative = 0, mismatch = 0;
        try (var rig = new FourWheelTorqueRig(Config.defaultCar()); var obs = new ObservedAxle(rig, split, tagged)) {
            rig.chassis.addToIgnoreList(rig.ground);
            var prev = rig.settle(100);
            for (int k = 0; k < 480; ++k) {
                int phase = k % 80;
                float torque = phase >= 60 ? 0 : phase >= 30 ? -1200 : 1200;
                float cap = phase == 0 ? 20 : phase < 12 ? 2 : phase < 30 ? 18 : phase < 50 ? -6 : -1;
                float brake = phase >= 66 && phase < 76 ? 650 : 0;
                if (split && brake != 0 && phase >= 71) torque = 210;
                float external = k % 5 == 0 ? (k % 2 == 0 ? 350 : -350) : 0;
                var cmd = new StepCommand(new float[]{0, 0, torque, torque}, new float[]{0, 0, cap, cap},
                        new float[]{0, 0, brake, brake}, StepCommand.ackermannTargets(k < 100 ? Float.NaN : 14, rig.config));
                var sample = obs.step(prev, cmd, external, -external);
                prev = sample.post();
                for (var p : new Port[]{sample.left(), sample.right()}) {
                    out.printf(Locale.ROOT, "%b,%b,%d,%s,%g,%g,%g,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f%n",
                            split, tagged, k, p == sample.left() ? RL : RR, torque * H, cap, brake, p.direct(), p.raw(),
                            p.drive(), p.brake(), p.reference(), p.hidden(), p.speedPost());
                    if (brake == 0 && torque != 0 && abs(p.raw()) < abs(p.direct()) - .01) ++interior;
                    if (p.raw() < -.01) ++negative;
                    if (abs(p.direct() - p.raw() - p.reference()) > EPS) ++mismatch;
                    if (split || tagged) {
                        assertEquals(0, p.error(), EPS);
                        if (brake == 0 && torque != 0)
                            assertTrue(p.drive() / (torque * H) >= -1e-6 && p.drive() / (torque * H) <= 1.000001);
                    }
                }
            }
            rig.chassis.clearIgnoreList();
        }
        if (split || tagged) {
            assertEquals(0, mismatch);
            assertTrue(interior > 20 && negative > 100);
        } else assertTrue(mismatch > 400);
    }

    private static Trial setup(Event event, int start) {
        float h = event == Event.STEP_HALF ? .5f : event == Event.STEP_ONE ? 1 : 0;
        return new Trial(Model.PLAN, 1, start, 6 + start * .4f, h);
    }

    private static float prepare(Trial t, Event event, int k) {
        if (event == Event.LIFT && k == 15)
            t.r.chassis.applyImpulse(new Vector3f(0, 650, 0), new Vector3f(-.85f, 0, 1.3f));
        if (event == Event.TOW || event == Event.TOW_BASE) t.r.setExternalChassisForceWorld(0, 0, k >= 15 && k < 100 ? -9000 : 0);
        t.terrain.prepare(t.tick++);
        return event == Event.TOW ? switch (k) {
            case 30 -> 1500;
            case 80 -> -1500;
            default -> 0;
        } : 0;
    }

    private static void openAxle(PrintWriter out, Delivery mode, Event event, int start, int iterations) {
        int airborne = 0, landed = 0, infeasible = 0;
        boolean tagged = tagged(mode);
        boolean split = !tagged && mode != Delivery.ORIGINAL;
        try (var t = setup(event, start); var obs = new ObservedAxle(t.r, split, tagged)) {
            t.r.space.getSolverInfo().setNumIterations(iterations);
            var plan = t.drive.plan;
            float directOmega = plan.engineRadPerSec();
            double ratio = plan.totalRatio(), inertia = plan.engineInertia;
            var open = clutch(plan.maxClutchTorque, 1, -.5 * ratio, -.5 * ratio);
            for (int k = 0; k < 200; ++k) {
                float ext = prepare(t, event, k);
                float throttle = (event == Event.TOW || event == Event.TOW_BASE) && k >= 15 && k < 100 ? 0 : k < 15 ? .35f : .65f;
                // 与旧记录保持相同的 rpm 舍入。直接组只沿用源特性和真实飞轮惯量。
                double before = (DIRECT ? directOmega * (float) RPM : plan.engineRpm()) / RPM;
                var prediction = DIRECT ? null : plan.solveStep(t.s, throttle, 0, Float.NaN, 1, false);
                var cmd = DIRECT ? null : prediction.command();
                double net = DIRECT ? PowertrainSolver1D.IceRwdPowertrain.computeEngineTorque(directOmega, throttle)
                        : prediction.telemetry().engineTorqueNm();
                var actuate = mode == Delivery.PAIRED
                        ? new StepCommand(cmd.driveTorques(), null, cmd.brakeTorques(), cmd.steerTargetsRad()) : cmd;
                double free = before + net * H / inertia;
                int group = mode == Delivery.GROUP_FULL ? 2 : mode == Delivery.GROUP_CAP ? 1 : 0;
                double[] block = new double[10];
                block[0] = free / ratio;
                block[1] = 2 / (ratio * ratio * inertia);
                if (group == 1) block[2] = .5f * cmd.driveTorques()[2] * H;
                if (group == 2) {
                    float max = (float) (.5 * ratio * plan.maxClutchTorque);
                    actuate = new StepCommand(new float[]{0, 0, max, max}, new float[4], new float[4]);
                }
                var sample = obs.step(t.s, actuate, ext, 0, group, block);
                t.s = sample.post();
                var l = sample.left();
                var r = sample.right();
                double error = max(abs(l.error()), abs(r.error()));
                if (split || tagged) assertEquals(0, error, EPS);
                double yL = l.drive(), yR = r.drive();
                boolean possible = abs(yL - yR) <= EPS;
                double bound = .5 * ratio * plan.maxClutchTorque * H;
                assertTrue(abs(.5 * (yL + yR)) <= bound + EPS, "observed=" + (yL + yR) * .5 + " bound=" + bound);
                double common = Math.clamp(.5 * (yL + yR), -bound, bound);
                // SPLIT_POST 与 TAG_POST 按共模更新源轴，差模另计。联立组要求实交本身等矩。
                var settled = solve(H, new double[]{inertia}, new double[]{free},
                        new double[]{common, common}, open).orElseThrow();
                if (!possible) {
                    infeasible++;
                    assertTrue(solve(H, new double[]{inertia}, new double[]{free},
                            new double[]{yL, yR}, open).isEmpty());
                }
                if (DIRECT) directOmega = (float) settled.omega()[0];
                else if ((tagged && mode != Delivery.TAG_CLAMP) || mode == Delivery.SPLIT_POST || mode == Delivery.PAIRED)
                    plan.commitMeasuredOmega(settled.omega()[0]);
                else plan.reconcileAfterStep(t.s);
                double omega = (DIRECT ? directOmega * (float) RPM : plan.engineRpm()) / RPM;
                double defect = inertia * (omega - before) / H + (yL + yR) / (H * ratio) - net;
                double work = .5 * inertia * (omega * omega - before * before)
                        - H * net * .5 * (omega + before) + yL * l.speedMid() + yR * r.speedMid();
                double extra = .5 * (yL - yR) * (l.speedMid() - r.speedMid());
                double excess = DIRECT ? Double.NaN : 0;
                if (!DIRECT) for (int side = 2; side <= 3; side++) {
                    double cap = cmd.driveSpeedCaps()[side];
                    if (Double.isFinite(cap)) excess = max(excess,
                            signum(cmd.driveTorques()[side]) * ((side == 2 ? l : r).speedPost() - cap));
                }
                var wl = t.s.wheel(RL);
                var wr = t.s.wheel(RR);
                boolean air = wl.contactPoints() == 0 && wr.normalForceN() > 100
                        && t.r.wheels[2].body.getPhysicsLocation(null).y > t.r.config.wheelRadius() + .01;
                if (air) ++airborne;
                if (airborne > 0 && wl.normalForceN() > 100) landed++;
                double gap = omega - ratio * .5 * (wl.rollingSpeedRadPerSec() + wr.rollingSpeedRadPerSec());
                boolean limited = abs(common) >= bound - EPS;
                if (mode == Delivery.GROUP_FULL && limited && iterations == 50)
                    assertTrue(common * gap >= 0);
                if (mode == Delivery.GROUP_FULL && iterations == 50) {
                    assertEquals(0, defect, .01);
                    if (event == Event.LIFT || event == Event.TOW) assertTrue(abs(gap * RPM) < 20);
                }
                out.printf(Locale.ROOT, "%s,%s,%d,%d,%d,%.3f,%.3f,%b,%.7f,%.7f,%.7f,%.7f,%.8f,%.8f,%.9f,"
                                + "%b,%.6f,%.5f,%.5f,%.7f,%.8f,%.8f,%.6f,%.4f,%b,%b%n",
                        mode, event, start, iterations, k, wl.normalForceN(), wr.normalForceN(), air,
                        wl.rollingSpeedRadPerSec(), wr.rollingSpeedRadPerSec(), DIRECT ? Double.NaN : cmd.driveTorques()[2] * H,
                        DIRECT ? Double.NaN : cmd.driveTorques()[3] * H, yL, yR, error, possible, net, omega * RPM, gap * RPM, defect,
                        work, extra, excess, ext * H, wl.padActive() || wr.padActive(), limited);
            }
            if (event == Event.LIFT) assertTrue(airborne >= 3 && landed > 0, "air=" + airborne + " land=" + landed);
            if (mode == Delivery.PAIRED || mode == Delivery.GROUP_FULL || mode == Delivery.GROUP_CAP)
                assertEquals(0, infeasible);
            if (mode == Delivery.GROUP_FULL && !DIRECT)
                assertThrows(IllegalStateException.class, () -> plan.commitMeasuredOmega(0));
            if (event == Event.STEP_ONE || event == Event.STEP_HALF) assertTrue(t.terrain.touchedRiser);
        }
    }

    // 两台动力源 A、B 经离合汇合到有惯量主轴 C，转向轴 S 正负叠加到两个物理端。
    private static void coupled(PrintWriter out, Event event, Coupling mode, int iterations) {
        try (var t = setup(event, 10); var obs = new ObservedAxle(t.r, !NATIVE, NATIVE)) {
            t.r.space.getSolverInfo().setNumIterations(iterations);
            double l0 = t.s.wheel(RL).rollingSpeedRadPerSec(), r0 = t.s.wheel(RR).rollingSpeedRadPerSec();
            double[] w = {4 * (l0 + r0), 6 * (l0 + r0), 4 * (l0 + r0), 2 * (r0 - l0)};
            double[] inertia = {.30, .12, .05, .14};
            double[] predictorMass = DIRECT ? null : new double[]{inertia[0], inertia[1], inertia[2], inertia[3],
                    t.s.wheel(RL).freeWheelInertia(), t.s.wheel(RR).freeWheelInertia(), t.r.config.totalMass()};
            int recovered = 0, saturated = 0;
            double lowTurn = 0, highTurn = 0;
            for (int k = 0; k < 200; ++k) {
                float ext = prepare(t, event, k);
                int capB = k < 50 || k >= 140 ? 125 : k < 95 ? 15 : 0;
                double[] net = {k < 140 ? 90 : -40, k < 95 ? 55 : k < 140 ? -10 : -45, 0,
                        k < 25 || k >= 150 ? 0 : k < 85 ? 170 : -170};
                Row[] rows = {
                        clutch(380, 1, 0, -1, 0, 0, 0), clutch(capB, 0, 1, -1.5, 0, 0, 0),
                        clutch(Double.POSITIVE_INFINITY, 0, 0, .125, -.25, -1, 0),
                        clutch(Double.POSITIVE_INFINITY, 0, 0, .125, .25, 0, -1)
                };
                double[] free = w.clone();
                for (int i = 0; i < 4; ++i) free[i] += net[i] * H / inertia[i];
                float[] torque = new float[4], cap = new float[4];
                if (!DIRECT) {
                    // 前向约束含两条接地预测行。用实测轮载给定上限，共用一维车速，忽略偏航。
                    Row[] pre = new Row[6];
                    double[] v = Arrays.copyOf(free, 7);
                    for (int i = 0; i < 4; ++i)
                        pre[i] = clutch(rows[i].capacity(), Arrays.copyOf(rows[i].b(), 7));
                    v[6] = t.s.forwardSpeedMps();
                    for (int i = 4; i <= 5; ++i) {
                        var wheel = t.s.wheel(i == 4 ? RL : RR);
                        v[i] = wheel.rollingSpeedRadPerSec();
                        double[] b = new double[7];
                        b[i] = t.r.config.wheelRadius();
                        b[6] = -1;
                        pre[i] = clutch(Math.clamp(wheel.normalForceN(), 0, 5000), b);
                    }
                    var predicted = ShaftGraphReference.solve(H, predictorMass, v, pre);
                    // 对照组 LOCAL_CAP 只用汇合轴自身的自由速度。CAP 保留两台源及离合，求整图零输出状态。
                    var noLoad = mode == Coupling.LOCAL_CAP ? free
                            : solve(H, inertia, free, new double[2], rows).orElseThrow().omega();
                    for (int i = 2; i <= 3; ++i) {
                        torque[i] = (float) (predicted.rowImpulse()[i] / H);
                        double sync = noLoad[2] / 8 + (i == 2 ? -1 : 1) * noLoad[3] / 4;
                        double locked = predicted.predicted()[i + 2];
                        cap[i] = (float) (torque[i] > 0 ? max(sync, locked) : min(sync, locked));
                    }
                }
                double[] block = {free[0], free[1], free[2], free[3], inertia[0], inertia[1], inertia[2], inertia[3],
                        H * rows[0].capacity(), H * rows[1].capacity()};
                if (mode == Coupling.JOINT) torque[2] = torque[3] = 1e6f;
                boolean capped = mode == Coupling.CAP || mode == Coupling.LOCAL_CAP;
                var cmd = new StepCommand(torque, capped ? cap : null, new float[4], new float[4]);
                var sample = obs.step(t.s, cmd, ext, 0, mode == Coupling.JOINT ? 3 : 0, block);
                t.s = sample.post();
                var l = sample.left();
                var r = sample.right();
                double err = max(abs(l.error()), abs(r.error()));
                assertEquals(0, err, EPS);
                double[] y = {l.drive(), r.drive()};
                var result = solve(H, inertia, free, y, rows).orElseThrow();
                assertTrue(result.pathsIdentifiable());
                double[] next = result.omega(), p = result.impulses();
                double main = (y[0] + y[1]) / 8, turn = (y[1] - y[0]) / 4;
                double[] debit = {p[0], p[1], main - p[0] - 1.5 * p[1], turn};
                double shaft = 0, defect = 0;
                for (int i = 0; i < 4; ++i) {
                    defect = max(defect, abs(inertia[i] * (next[i] - w[i]) + debit[i] - H * net[i]));
                    shaft += .5 * (next[i] + w[i]) * (inertia[i] * (next[i] - w[i]) - H * net[i]);
                }
                assertEquals(0, defect, 1e-8);
                if (capB == 0) assertEquals(0, p[1], 1e-8);
                if (capB == 15 && abs(p[1]) > .14999) saturated++;
                if (p[0] * (next[0] + w[0]) < 0 || p[1] * (next[1] + w[1]) < 0) recovered++;
                lowTurn = min(lowTurn, turn);
                highTurn = max(highTurn, turn);
                double clutch = .5 * (p[0] * (w[0] + next[0] - w[2] - next[2])
                        + p[1] * (w[1] + next[1] - 1.5 * (w[2] + next[2])));
                double port = y[0] * l.speedMid() + y[1] * r.speedMid();
                double mismatch = result.slipDefect(H, new double[]{t.s.wheel(RL).rollingSpeedRadPerSec(),
                        t.s.wheel(RR).rollingSpeedRadPerSec()}, rows);
                if (mode == Coupling.JOINT && iterations == 50) {
                    assertTrue(mismatch < .5);
                    assertTrue(clutch >= -1e-6);
                }
                out.printf(Locale.ROOT, "%s,%s,%d,%d,%d,%.8f,%.8f,%.8f,%.8f,%.8f,%.8f,%.7f,%.7f,%.7f,%.7f,"
                                + "%.7f,%.8f,%.9f,%.4g,%.7f,%.7f%n",
                        mode, event, iterations, k, capB, y[0], y[1], main, turn, p[0], p[1], next[0], next[1], next[2], next[3],
                        mismatch, shaft + port, err, defect, clutch, port);
                w = next;
            }
            assertTrue(recovered > 0 && saturated > 0 && lowTurn < -.1 && highTurn > .1,
                    "backdrive=" + recovered + " limited=" + saturated + " range=" + lowTurn + ".." + highTurn);
        }
    }
}
