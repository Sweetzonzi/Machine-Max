package io.github.sweetzonzi.machine_max.probe;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.PhysicsTickListener;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.control.OpenDifferential;
import io.github.sweetzonzi.machine_max.common.control.PDController;
import io.github.sweetzonzi.machine_max.common.control.RotationalMotorControl;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.*;
import io.github.sweetzonzi.machine_max.probe.PowertrainSolver1D.ActuatorMode;
import io.github.sweetzonzi.machine_max.probe.PowertrainSolver1D.IceRwdPowertrain;
import io.github.sweetzonzi.machine_max.probe.ShaftGraphReference.Row;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Map;

import static io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.WheelId.*;
import static io.github.sweetzonzi.machine_max.probe.ShaftGraphReference.solve;
import static java.lang.Math.*;
import static org.junit.jupiter.api.Assertions.*;

/** 同一四轮刚体、滚动初值、发动机外特性与一挡速比。按行打印观测，数值不作产品阈值。 */
class ShaftGraphBoundaryProbe {
    private static final double IE = .30, G = 3.50 * 3.70, LIMIT = 380, RPM = 30 / PI;
    private static final double K = 8000, C = 140;
    private static final WheelId[] DRIVEN = {RL, RR};
    private enum Model { MECH, PLAN, PLAN_DIRECT, E, E_DAMPED, E_RIGID }
    private enum Scene { FLAT, STEP, WHEELS, AIR, COAST, TOW, PULL, OVERRUN, RELEASE }

    private static double spin(StepSample s, int i) {
        return s.wheel(DRIVEN[i]).rollingSpeedRadPerSec();
    }

    private static double carrier(StepSample s) {
        return .5 * (spin(s, 0) + spin(s, 1));
    }

    private static StepCommand direct(float l, float r) {
        return new StepCommand(new float[]{0, 0, l, r}, new float[4], new float[4]);
    }

    /** E 的动态边界只有两个有符号转速和两个有符号扭矩，裸轮惯量仅在绑定时读一次。 */
    static final class Shaft {
        final double[] inertia;
        final double h, damping, ratio;
        double omega, twist;
        double lastLeft, lastRight, extLeft, extRight;
        float leftTorque, rightTorque;

        Shaft(double dt, double initial, double il, double ir, double damping) {
            this(dt, initial, il, ir, damping, G);
        }

        Shaft(double dt, double initial, double il, double ir, double damping, double ratio) {
            this.ratio = ratio;
            this.damping = damping;
            h = dt;
            omega = initial;
            inertia = new double[]{IE, il, ir};
        }

        StepCommand pre(double net, double left, double right) {
            lastLeft = left;
            lastRight = right;
            Row shaft = damping == 0 ? Row.clutch(LIMIT * abs(ratio), 1 / ratio, -.5, -.5)
                    : new Row(new double[]{1 / ratio, -.5, -.5}, K, damping, twist, LIMIT * abs(ratio));
            double freeEngine = omega + net * h / IE;
            var result = solve(h, inertia, new double[]{freeEngine, left + extLeft, right + extRight}, shaft);
            twist = shaft.nextTwist(h, result.rowImpulse()[0]);
            leftTorque = (float) (result.nodeImpulse()[1] / h);
            rightTorque = (float) (result.nodeImpulse()[2] / h);
            omega = freeEngine - (leftTorque + rightTorque) * h / (ratio * IE);
            return direct(leftTorque, rightTorque);
        }

        void post(double left, double right) {
            extLeft = left - lastLeft - h * leftTorque / inertia[1];
            extRight = right - lastRight - h * rightTorque / inertia[2];
        }
    }

    /**
     * 复现前进挡、常啮合、开放差速的 MechPower 主要公式和正序注册时的两级 Post 缓存。
     * 用同一探针曲线和惯量隔离传力算法。省略真实内容包、信号、电网和控制器。
     * 通过 Bullet 求解前回调设置双边马达，使台架的纯冲量分支与限速分支保持独立。
     */
    private static final class Legacy implements PhysicsTickListener {
        final FourWheelTorqueRig rig;
        final PDController coupling;
        final float[] budget = new float[2], target = new float[2];
        final double h;
        double omega, feedback, intermediate, prevWheel;
        int calls;

        Legacy(FourWheelTorqueRig rig, double initial) {
            this.rig = rig;
            omega = feedback = intermediate = prevWheel = initial;
            h = rig.config.dt();
            coupling = new PDController(1.5 * IE, .5 * IE, h);
            rig.space.addTickListener(this);
        }

        void post(StepSample s) {
            feedback = intermediate;
            intermediate = prevWheel;
            prevWheel = G * carrier(s);
        }

        StepCommand pre(double net, StepSample s) {
            double diff = omega - feedback;
            double couple = abs(diff) < 5 ? Math.clamp(coupling.step(0, diff * diff / 10), -61.25, 61.25) : 0;
            omega += h * (net - couple) / IE;
            omega = (float) (.95 * Math.clamp(omega, 450 / RPM, 7350 / RPM) + .05 * feedback);
            var outputs = OpenDifferential.distribute((float) ((net + couple) * omega), (float) (omega / 3.5),
                    Map.of("L", 3.7f, "R", 3.7f), Map.of("L", (float) spin(s, 0), "R", (float) spin(s, 1)));
            for (int i = 0; i < 2; i++) {
                var output = outputs.get(i == 0 ? "L" : "R");
                float t = output == null ? 0 : output.power() / max(abs(output.speed()), .25f);
                budget[i] = abs(t);
                target[i] = t > 0 ? RotationalMotorControl.driveTarget(output.speed(), t,
                        rig.wheels[i + 2].jointProjectedInverseInertia(), (float) h) : 0;
            }
            return StepCommand.coast();
        }

        @Override
        public void prePhysicsTick(PhysicsSpace space, float dt) {
            calls++;
            for (int i = 0; i < 2; i++) {
                var wheel = rig.wheels[i + 2];
                var motor = wheel.joint.getRotationMotor(0);
                motor.setServoEnabled(false);
                motor.setMotorEnabled(true);
                motor.set(MotorParam.TargetVelocity, -target[i]);
                motor.set(MotorParam.MaxMotorForce, budget[i]);
                wheel.body.activate();
            }
            rig.chassis.activate();
        }

        @Override
        public void physicsTick(PhysicsSpace space, float dt) {}
    }

    private static final class Metrics {
        int airborne, landing = -1, pads, lastOutside = -1;
        boolean chassisHit;
        double peakGap, peakSpinJump, peakJump, errorSum, lastTorque, peakTwist;
        double rpmAtEndOfForce, vAtEndOfForce, atLanding, endV, distance, meanTorque;
        double minTorque = Double.POSITIVE_INFINITY;
        boolean cleared;

        @Override
        public String toString() {
            return String.format(Locale.ROOT,
                    "v1.5=%5.2f rpm1.5=%5.0f vEnd=%5.2f z=%5.2f gap=%6.1f dW=%5.2f dT=%6.1f " +
                    "Tmin=%7.1f Tmean=%7.1f err=%5.2f land=%3d landGap=%6.1f air=%2d pad=%2d twist=%5.1f settle=%d",
                    vAtEndOfForce, rpmAtEndOfForce, endV, distance, peakGap, peakSpinJump, peakJump,
                    minTorque, meanTorque, errorSum, landing, atLanding, airborne, pads, peakTwist, landing < 0 || lastOutside == 249 ? -1 : max(0, lastOutside + 1 - landing));
        }
    }

    private static StepSample rollingStart(FourWheelTorqueRig r, float speed) {
        r.settle(100);
        Vector3f linear = new Vector3f(0, 0, -speed);
        r.chassis.setLinearVelocity(linear);
        for (var wheel : r.wheels) {
            wheel.body.setLinearVelocity(linear);
            wheel.body.setAngularVelocity(wheel.rollingAxisWorld(new Vector3f()).mult(speed / wheel.radius));
        }
        return r.step(StepCommand.coast());
    }

    // 仅供遥测。球形轮绕轴转动量变化减去已观测的接触切向矩，含投影和关节误差。
    private static double observed(StepSample s, int i) {
        var w = s.wheel(DRIVEN[i]);
        return w.appliedDriveTorque() + w.wheelTorqueResidualNm();
    }

    private static boolean hitsBox(FourWheelTorqueRig rig, long box) {
        long car = rig.chassis.nativeId();
        for (long m : rig.space.listManifoldIds()) {
            long a = PersistentManifolds.getBodyAId(m), b = PersistentManifolds.getBodyBId(m);
            if (!(a == car && b == box || a == box && b == car)) continue;
            for (int j = 0; j < PersistentManifolds.countPoints(m); j++)
                if (ManifoldPoints.getAppliedImpulse(PersistentManifolds.getPointId(m, j)) > 0) return true;
        }
        return false;
    }

    private static Metrics run(Scene scene, Model model, int offsetMm, boolean trace) {
        Config cfg = Config.defaultCar();
        double h = cfg.dt();
        Metrics m = new Metrics();
        try (var r = new FourWheelTorqueRig(cfg)) {
            StepSample s = rollingStart(r, 6);
            double startZ = s.position().z;
            double near = 2.10 + offsetMm * .001;
            long boxId = 0;
            boolean stair = scene == Scene.STEP || scene == Scene.WHEELS;
            if (stair) {
                r.setClimbLiftPadEnabled(true);
                var box = r.addStaticBox(new Vector3f(0, .12f, (float) (startZ - near - 1)),
                        new Vector3f(4, .12f, 1), 0, 1, true);
                boxId = box.nativeId();
                if (scene == Scene.WHEELS) r.chassis.addToIgnoreList(box);
            }
            double omega = G * carrier(s);
            Legacy legacy = model == Model.MECH ? new Legacy(r, omega) : null;
            var ref = IceRwdPowertrain.standard(cfg, model == Model.PLAN_DIRECT
                    ? ActuatorMode.DIRECT_IMPULSE : ActuatorMode.NO_LOAD_MOTOR_CAP)
                    .setGear(1).setEngineRpm((float) (omega * RPM));
            Shaft shaft = new Shaft(h, omega, s.wheel(RL).freeWheelInertia(), s.wheel(RR).freeWheelInertia(),
                    model == Model.E_RIGID ? 0 : model == Model.E_DAMPED ? 4 * C : C);
            int steps = 250;
            for (int i = 0; i < steps; ++i) {
                boolean forceOn = i >= 50 && i < 150;
                float throttle = switch (scene) {
                    case AIR -> .55f;
                    case COAST, TOW -> 0f;
                    case RELEASE -> i < 50 ? .35f : 0f;
                    default -> .35f;
                };
                if (scene == Scene.AIR && i == 50) {
                    Vector3f up = new Vector3f(0, 3.5f, 0);
                    r.chassis.setLinearVelocity(r.chassis.getLinearVelocity(null).add(up));
                    for (var wheel : r.wheels)
                        wheel.body.setLinearVelocity(wheel.body.getLinearVelocity(null).add(up));
                }
                if (scene == Scene.TOW || scene == Scene.PULL || scene == Scene.OVERRUN)
                    r.setExternalChassisForceWorld(0, 0, forceOn ? (scene == Scene.OVERRUN ? -9000 : -4500) : 0);

                StepSample prev = s;
                double oldOmega = omega;
                float net = IceRwdPowertrain.computeEngineTorque((float) omega, throttle);
                StepCommand cmd = switch (model) {
                    case MECH -> legacy.pre(net, prev);
                    case PLAN, PLAN_DIRECT -> ref.solveStep(prev, throttle, 0, Float.NaN, 1, false).command();
                    case E, E_DAMPED, E_RIGID -> shaft.pre(net, spin(prev, 0), spin(prev, 1));
                };
                s = r.step(cmd);
                switch (model) {
                    case MECH -> {
                        legacy.post(s);
                        omega = legacy.omega;
                    }
                    case PLAN, PLAN_DIRECT -> {
                        ref.reconcileAfterStep(s);
                        omega = ref.engineRpm() / IceRwdPowertrain.RAD_PER_SEC_TO_RPM;
                    }
                    case E, E_DAMPED, E_RIGID -> {
                        shaft.post(spin(s, 0), spin(s, 1));
                        omega = shaft.omega;
                    }
                }
                double gap = abs(omega - G * carrier(s)) * RPM;
                double torque = .5 * (observed(s, 0) + observed(s, 1));
                double error = IE * (omega - oldOmega) / h + 2 * torque / G - net;
                assertTrue(Double.isFinite(gap + torque + error));
                if (s.wheels().values().stream().anyMatch(WheelSample::padActive)) m.pads++;
                if (scene == Scene.AIR && i >= 50 && m.landing < 0) {
                    if (s.wheel(RL).normalForceN() + s.wheel(RR).normalForceN() < 1) m.airborne++;
                    else if (m.airborne >= 10) {
                        m.landing = i;
                        m.atLanding = gap;
                    }
                }
                if (m.landing >= 0 && gap >= 100) m.lastOutside = i;
                if (stair && !m.chassisHit && hitsBox(r, boxId)) m.chassisHit = true;
                if (i == 149) {
                    m.rpmAtEndOfForce = omega * RPM;
                    m.vAtEndOfForce = s.forwardSpeedMps();
                }
                if (forceOn) m.meanTorque += torque / 100;
                if (i >= (stair ? 1 : 50)) {
                    m.peakGap = max(m.peakGap, gap);
                    m.peakSpinJump = max(m.peakSpinJump, abs(carrier(s) - carrier(prev)));
                    m.peakJump = max(m.peakJump, abs(torque - m.lastTorque));
                    m.minTorque = min(m.minTorque, torque);
                    m.peakTwist = max(m.peakTwist, abs(shaft.twist) * 180 / PI);
                }
                m.lastTorque = torque;
                m.errorSum += abs(error) / steps;
                if (trace)
                    System.out.printf(Locale.ROOT,
                            "trace %s %s %3d v=%.2f e=%.1f w=%.1f t=%.1f gap=%.1f err=%.2f ext=%.2f%n",
                            scene, model, i, s.forwardSpeedMps(), omega * RPM, carrier(s) * RPM * G,
                            torque, gap, error, shaft.extLeft);
            }
            if (legacy != null) {
                assertEquals(steps, legacy.calls);
                r.space.removeTickListener(legacy);
            }
            m.distance = startZ - s.position().z;
            m.endV = s.forwardSpeedMps();
            m.cleared = m.distance > near + 2 + cfg.chassisHalfExtents().z;
            return m;
        }
    }

    @Test
    void compareBoundaries() {
        NativeLibraryLoader.load();
        for (var scene : Scene.values()) {
            for (var model : Model.values()) {
                Metrics m = run(scene, model, 0, "1".equals(System.getenv("MM_SHAFT_TRACE")));
                System.out.printf(Locale.ROOT, "%-8s %-11s %s%n", scene, model, m);
                if (scene == Scene.AIR) assertTrue(m.landing > 50, "missing landing");
            }
        }
    }

    @Test
    void stepPhaseSweep() {
        NativeLibraryLoader.load();
        for (Scene scene : new Scene[]{Scene.STEP, Scene.WHEELS}) {
            for (var model : Model.values()) sweep(scene, model);
        }
    }

    private static void sweep(Scene scene, Model model) {
        int passed = 0, pads = 0, chassisHits = 0, hitsAndStops = 0;
        var pattern = new StringBuilder();
        for (int mm = 0; mm < 60; mm += 2) {
            Metrics m = run(scene, model, mm, false);
            if (m.chassisHit) chassisHits++;
            if (m.chassisHit && !m.cleared) hitsAndStops++;
            if (m.cleared) passed++;
            if (m.pads > 0) pads++;
            pattern.append(m.cleared ? '1' : '0');
        }
        System.out.printf(Locale.ROOT, "phase %s %-11s pass=%2d/30 pads=%2d/30 hits=%d blockedHits=%d %s%n",
                scene, model, passed, pads, chassisHits, hitsAndStops, pattern);
    }

    @Test
    void singleRowMatchesClosedFormWithBothFlowDirections() {
        double h = .01, il = .98, ir = .87, twist = .033;
        double[] inertia = {IE, il, ir};
        for (double ratio : new double[]{G, -G}) {
            Row r = new Row(new double[]{1 / ratio, -.5, -.5}, K, C, twist, LIMIT * abs(ratio));
            for (double left : new double[]{-200, 21, 60, 310}) {
                double[] v = {210, left, 17};
                double a = 1 / (IE * ratio * ratio) + .25 * (1 / il + 1 / ir);
                double slip = v[0] / ratio - .5 * (left + v[2]);
                double t = (K * twist + (C + K * h) * slip) / (1 + h * a * (C + K * h));
                double p = h * Math.clamp(t, -r.capacity(), r.capacity());
                var result = solve(h, inertia, v, r);
                assertArrayEquals(new double[]{-p / ratio, p / 2, p / 2}, result.nodeImpulse(), 1e-10);
                assertEquals(twist + (p - h * K * twist) / (C + h * K), r.nextTwist(h, p), 1e-12);
            }
        }
    }

    @Test
    void twoSourcesAndLimitedSlipRespectCapsAndRowOrder() {
        // 两个源通过各自的离合和齿比驱动同一差速器壳，左右轮间另有有限锁止容量。
        double[] inertia = {.30, .08, 1, 1.3};
        double[] free = {340, 120, 35, 4};
        Row a = Row.clutch(160, 1, 0, -6, -6);
        Row b = Row.clutch(80, 0, 1, -4, -4);
        Row lsd = Row.clutch(60, 0, 0, 1, -1);
        var result = solve(.01, inertia, free, a, b, lsd);
        var p = result.rowImpulse();
        assertEquals(1.6, p[0], 1e-10);
        assertEquals(-.8, p[1], 1e-10);
        assertEquals(.6, p[2], 1e-10);
        double half = 6 * p[0] + 4 * p[1];
        assertArrayEquals(new double[]{-p[0], -p[1], half - p[2], half + p[2]},
                result.nodeImpulse(), 1e-10);
        for (var rows : new Row[][]{{lsd, b, a}, {a, lsd, b}, {b, a, lsd}, {b, lsd, a}, {lsd, a, b}})
            assertArrayEquals(result.nodeImpulse(), solve(.01, inertia, free, rows).nodeImpulse(), 1e-10);
        var isolated = solve(.01, inertia, free, a, lsd);
        assertEquals(0, isolated.nodeImpulse()[1]);
        assertEquals(free[1], isolated.predicted()[1]);
    }

    @Test
    void dualFlowReturnsTorqueToBothSourcesInOneStep() {
        // 归一化双流，主路/10，转向路/4。左侧负载扰动能在同一次求解影响右侧。
        double[] inertia = {.3, .1, 1, 1};
        double[] free = {200, 20, 0, 25};
        Row left = Row.clutch(5000, .1, -.25, -1, 0);
        Row right = Row.clutch(5000, .1, .25, 0, -1);
        var result = solve(.01, inertia, free, left, right);
        double[] x = result.predicted(), p = result.rowImpulse();
        assertEquals(x[0] / 10 - x[1] / 4, x[2], 1e-10);
        assertEquals(x[0] / 10 + x[1] / 4, x[3], 1e-10);
        assertArrayEquals(new double[]{-.1 * (p[0] + p[1]), .25 * (p[0] - p[1]), p[0], p[1]},
                result.nodeImpulse(), 1e-10);
        assertTrue(abs(p[1]) > 1e-6);
        double work = 0;
        for (int i = 0; i < x.length; i++) work += x[i] * result.nodeImpulse()[i];
        assertEquals(0, work, 1e-9);
    }

    @Test
    void freeRotorsWithElasticShaftDissipateEnergy() {
        double h = .01;
        double[] inertia = {.30, .245, .245}, v = {0, 90, 90};
        double theta = 0;
        for (int i = 0; i < 250; ++i) {
            Row r = new Row(new double[]{1 / G, -.5, -.5}, K, C, theta, LIMIT * G);
            var result = solve(h, inertia, v, r);
            double next = r.nextTwist(h, result.rowImpulse()[0]);
            double delta = .5 * K * (next * next - theta * theta);
            for (int j = 0; j < v.length; ++j)
                delta += .5 * inertia[j] * (pow(result.predicted()[j], 2) - v[j] * v[j]);
            assertTrue(delta <= 1e-8);
            v = result.predicted();
            theta = next;
        }
    }
}
