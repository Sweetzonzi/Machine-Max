package io.github.sweetzonzi.machine_max.probe;

import com.jme3.bullet.RotaryGraph;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.energy.ShaftReduction;
import io.github.sweetzonzi.machine_max.probe.AssistedStepSweepProbe.TerrainTrial;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.StepCommand;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.WheelId.*;
import static java.lang.Math.*;
import static org.junit.jupiter.api.Assertions.*;

/** 真实四轮刚体与单级方块地形。只通过 Spark 的图端口驱动，滚动关节电机关闭。 */
class RotaryTerrainTest {
    private static final double G = 8, INERTIA = .30, CAPACITY = 380;
    private static final int STEPS = 320, EVENT = 20, LONG_RUN = 600;

    private enum Event { NONE, PUSH, PULL, JUMP, REBIND }

    private record Trace(double[] engine, double[] left, double[] right, double[] impulse,
                         double maxBalanceError, double maxLockedSlip, int saturated,
                         int airSteps, int landing, int fields, int pads, int walls, double peakRise) {}

    private record Binding(RotaryGraph graph, RotaryGraph.Port engine, RotaryGraph.Port left,
                           RotaryGraph.Port right, RotaryGraph.Row clutch, ShaftReduction reduction, int stages) {}

    /** 等总速比串联传动，末级为开差，有限矩主离合位于首轴前。 */
    private static ShaftReduction chain(int stages) {
        double[][] a = new double[stages + 1][3 + stages];
        for (int i = 0; i < stages; i++) {
            a[i][3 + i] = 1;
            if (i + 1 < stages) a[i][4 + i] = -1;
            else a[i][1] = a[i][2] = -.5 * G;
        }
        a[stages][0] = 1;
        a[stages][3] = -1;
        return new ShaftReduction(3, stages, stages, a);
    }

    /** 求解器冻结本步的雅可比。步后重新查询关节会使用积分后的姿态，必须保存步前轴向。 */
    private static void checkWriteback(New6Dof joint, Vector3f axis, double solved) {
        var a = joint.getBodyA().getAngularVelocityDp(null);
        var b = joint.getBodyB().getAngularVelocityDp(null);
        double x = b.x - a.x, y = b.y - a.y, z = b.z - a.z;
        double speed = axis.x * x + axis.y * y + axis.z * z;
        // getAxis 返回 float，投影误差由相对角速度的模和轴向舍入共同决定。
        assertEquals(solved, speed, 1e-7 * max(1, sqrt(x*x + y*y + z*z)));
    }

    /** 在物理步边界安装等价接线。保持飞轮、安装体、真实关节和控制时序。 */
    private static Binding bind(FourWheelTorqueRig r, RotaryGraph.Rotor flywheel, int stages, RotaryGraph old) {
        var c = chain(stages);
        assertEquals(1, c.rowCount());
        assertEquals(0, c.rigidCount());
        var b = new RotaryGraph.Builder();
        var e = b.absoluteRotor(flywheel, r.chassis);
        var a = b.axle(r.wheels[RL.ordinal()].joint, 0, 1);
        var d = b.axle(r.wheels[RR.ordinal()].joint, 0, 1);
        var clutch = b.clutch(e.times(c.coefficient(0, 0)), a.times(c.coefficient(0, 1)), d.times(c.coefficient(0, 2)));
        double momentum = flywheel.momentum();
        var g = old == null ? b.attach(r.space) : RotaryGraph.replace(r.space, new RotaryGraph[]{old}, b)[0];
        if (old != null) assertEquals(RotaryGraph.Status.DETACHED, old.status());
        assertEquals(momentum, flywheel.momentum());
        return new Binding(g, e, a, d, clutch, c, stages);
    }

    private static Trace run(int stages, float speed, float height, Event event) {
        int count = speed == 18 && height == 1.5f ? LONG_RUN : STEPS;
        double[] engine = new double[count], left = new double[count], right = new double[count];
        double[] impulse = new double[count];
        double balance = 0, lockedSlip = 0;
        int saturated = 0, airSteps = 0, landing = -1;
        try (var t = new TerrainTrial(speed, 2.0f + .35f * speed, height)) {
            var r = t.r;
            var l = r.wheels[RL.ordinal()];
            var w = r.wheels[RR.ordinal()];
            double initialY = t.s.position().y, peakRise = 0;
            double start = .5 * G * (l.rollingSpeed() + w.rollingSpeed());
            var flywheel = new RotaryGraph.Rotor(INERTIA, start);
            var binding = bind(r, flywheel, stages, null);
            try {
                for (int i = 0; i < count; i++) {
                    if (event == Event.REBIND && i == EVENT + 10) {
                        assertTrue(airSteps > 0 && landing < 0);
                        binding = bind(r, flywheel, 32, binding.graph);
                    }
                    if (event == Event.REBIND && i == landing + 1 && landing >= 0)
                        binding = bind(r, flywheel, 1, binding.graph);
                    var g = binding.graph;
                    var e = binding.engine;
                    var a = binding.left;
                    var d = binding.right;
                    var clutch = binding.clutch;
                    var c = binding.reduction;
                    t.terrain.prepare(t.tick++);
                    double before = flywheel.momentum();
                    double torque = i < EVENT ? 0 : 90;
                    g.torque(e, torque);
                    g.capacity(clutch, c.capacity(0, CAPACITY));
                    // 注入时图的输入已给定。只有 Bullet 知道左轮受到了外部角冲量。
                    if (i == EVENT) {
                        if (event == Event.PUSH || event == Event.PULL)
                            l.body.applyTorqueImpulse(l.rollingAxisWorld(new Vector3f())
                                    .mult(event == Event.PUSH ? 3f : -3f));
                        if (event == Event.JUMP || event == Event.REBIND)
                            r.chassis.applyCentralImpulse(new Vector3f(0, 2600, 0));
                    }
                    Vector3f leftAxis = l.rollingAxisWorld(new Vector3f());
                    Vector3f rightAxis = w.rollingAxisWorld(new Vector3f());
                    t.s = r.step(StepCommand.coast());
                    t.verifyNoChassisContact();
                    peakRise = max(peakRise, t.s.position().y - initialY);
                    assertEquals(RotaryGraph.Status.SOLVED, g.status(), "step " + i);
                    assertEquals(.01, g.dt(), 1e-8);
                    engine[i] = g.omega(e);
                    assertEquals(flywheel.absoluteOmega(), engine[i]);
                    left[i] = g.omega(a);
                    right[i] = g.omega(d);
                    checkWriteback(l.joint, leftAxis, left[i]);
                    checkWriteback(w.joint, rightAxis, right[i]);
                    impulse[i] = g.impulse(a);
                    double p = g.multiplier(clutch);
                    double limit = CAPACITY * g.dt();
                    // p 为源轴向下游交付的冲量。图对各端施加 -Cᵀp。
                    balance = max(balance, abs(flywheel.momentum() - before - torque * g.dt() + p));
                    assertEquals(-p, g.impulse(e), 1e-10);
                    assertEquals(.5 * G * p, impulse[i], 1e-10);
                    assertEquals(impulse[i], g.impulse(d), 1e-10);
                    assertEquals(p, c.impulse(binding.stages - 1, new double[]{p}), 1e-10);
                    double axle = c.speed(0, new double[]{engine[i], left[i], right[i]});
                    assertEquals(engine[i] - axle, g.slip(clutch), 1e-10);
                    assertTrue(abs(p) <= limit + 1e-9);
                    if (abs(p) < limit - 1e-7) lockedSlip = max(lockedSlip, abs(g.slip(clutch)));
                    else {
                        saturated++;
                        assertTrue(p * g.slip(clutch) >= -1e-8, "friction produced positive power");
                    }
                    if (i >= EVENT && t.s.wheel(RL).contactPoints() == 0 && t.s.wheel(RR).contactPoints() == 0)
                        airSteps++;
                    if (airSteps > 0 && landing < 0 && t.s.wheel(RL).normalForceN() + t.s.wheel(RR).normalForceN() > 10)
                        landing = i;
                }
            } finally {
                binding.graph.close();
            }
            assertTrue(balance < 1e-9, "momentum error " + balance);
            assertTrue(lockedSlip < 1e-8, "locked slip " + lockedSlip);
            if (height > 0) assertTrue(t.terrain.touchedRiser, "no step contact");
            return new Trace(engine, left, right, impulse, balance, lockedSlip, saturated,
                    airSteps, landing, t.terrain.fields, t.terrain.pads, t.terrain.walls, peakRise);
        }
    }

    private static double maxDiff(double[] a, double[] b) {
        double diff = 0;
        for (int i = 0; i < a.length; ++i) diff = max(diff, abs(a[i] - b[i]));
        return diff;
    }

    private static Trace compare(float speed, float height, Event event) {
        var s = run(1, speed, height, event);
        var t = run(32, speed, height, event);
        double omega = max(maxDiff(s.engine, t.engine), max(maxDiff(s.left, t.left), maxDiff(s.right, t.right)));
        double impulse = maxDiff(s.impulse, t.impulse);
        System.out.printf(Locale.ROOT,
                "%s %.1fm/s %.2fm | 1 vs 32: dw=%.3g dp=%.3g balance=%.3g slip=%.3g limit=%d " +
                        "air=%d landed=%d field/pad/wall=%d/%d/%d%n",
                event, speed, height, omega, impulse, s.maxBalanceError, s.maxLockedSlip, s.saturated,
                s.airSteps, s.landing, s.fields, s.pads, s.walls);
        assertEquals(0, omega, 1e-8);
        assertEquals(0, impulse, 1e-8);
        return t;
    }

    @Test
    void assistedTerrainWithFreeChassis() {
        int assisted = 0, walls = 0;
        for (float v : new float[]{4, 10, 18}) {
            for (float h : new float[]{.0625f, .25f, .5f, 1f, 1.5f, 3f}) {
                var t = compare(v, h, Event.NONE);
                assisted += t.pads;
                walls += t.walls;
                if (v == 18 && h == 1.5f) {
                    assertTrue(t.landing > EVENT);
                    compareCoast(t, v, h, true);
                    compareCoast(t, v, h, false);
                }
            }
        }
        assertTrue(assisted > 0);
        assertTrue(walls > 0);
    }

    /** 两组空载滑行均无动力图。对照组从滚动初值开始，直接使用 Bullet 原始接触。 */
    private static void compareCoast(Trace driven, float speed, float height, boolean assisted) {
        try (var t = new TerrainTrial(speed, 2.0f + .35f * speed, height)) {
            if (!assisted) t.r.terrainContact = null;
            double initialY = t.s.position().y, peakRise = 0;
            int airSteps = 0, landing = -1;
            boolean touchedStep = false;
            for (int i = 0; i < LONG_RUN; ++i) {
                if (assisted) t.terrain.prepare(t.tick++);
                t.s = t.r.step(StepCommand.coast());
                t.verifyNoChassisContact();
                if (!touchedStep) {
                    for (long m : t.r.space.listManifoldIds()) {
                        if (PersistentManifolds.countPoints(m) == 0) continue;
                        if (PersistentManifolds.getBodyAId(m) == t.stepBodyId
                                || PersistentManifolds.getBodyBId(m) == t.stepBodyId) touchedStep = true;
                    }
                }
                peakRise = max(peakRise, t.s.position().y - initialY);
                if (i >= EVENT && t.s.wheel(RL).contactPoints() == 0 && t.s.wheel(RR).contactPoints() == 0)
                    airSteps++;
                if (airSteps > 0 && landing < 0 && t.s.wheel(RL).normalForceN() + t.s.wheel(RR).normalForceN() > 10)
                    landing = i;
            }
            System.out.printf(Locale.ROOT,
                    "18 m/s 1.5 m driven/coast(assist=%b): peak rise %.4f/%.4f m, rear airborne steps %d/%d, landing %d/%d%n",
                    assisted, driven.peakRise, peakRise, driven.airSteps, airSteps, driven.landing, landing);
            assertTrue(touchedStep);
            if (assisted) assertTrue(t.terrain.touchedRiser);
            assertTrue(Double.isFinite(peakRise) && Double.isFinite(driven.peakRise));
        }
    }

    @Test
    void theFirstAffectedSubstepIsTheInjectionStep() {
        var base = compare(10, 0, Event.NONE);
        assertTrue(base.impulse[EVENT] > base.impulse[EVENT-1] + .1);
        for (Event e : new Event[]{Event.PUSH, Event.PULL}) {
            var t = compare(10, 0, e);
            for (int i = 0; i < EVENT; i++) assertEquals(base.engine[i], t.engine[i], 1e-9);
            double dw = t.engine[EVENT] - base.engine[EVENT];
            double dp = t.impulse[EVENT] - base.impulse[EVENT];
            double tail = 0;
            for (int i = EVENT + 20; i < STEPS; ++i)
                tail = max(tail, abs(t.impulse[i] - base.impulse[i]));
            System.out.printf(Locale.ROOT, "%s step=%d dw=%.8f rad/s dp=%.8f Nms tail=%.6g Nms%n",
                    e, EVENT, dw, dp, tail);
            assertTrue(e == Event.PUSH ? dw > 1e-4 && dp < -1e-4 : dw < -1e-4 && dp > 1e-4);
            assertTrue(tail < .05 * abs(dp), "persistent torque oscillation after pulse");
        }
    }

    @Test
    void freeSpinAndLanding() {
        var t = compare(10, 0, Event.JUMP);
        assertTrue(t.airSteps > 5);
        assertTrue(t.landing > EVENT);
        var swapped = run(1, 10, 0, Event.REBIND);
        assertEquals(t.landing, swapped.landing);
        assertArrayEquals(t.engine, swapped.engine, 1e-8);
        assertArrayEquals(t.left, swapped.left, 1e-8);
        assertArrayEquals(t.right, swapped.right, 1e-8);
        assertArrayEquals(t.impulse, swapped.impulse, 1e-8);
    }
}
