package io.github.sweetzonzi.machine_max.probe;

import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.part.collision.SteppedTerrainFixture;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.*;
import io.github.sweetzonzi.machine_max.probe.PowertrainSolver1D.IceRwdPowertrain;
import jme3utilities.math.MyQuaternion;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.WheelId.*;
import static io.github.sweetzonzi.machine_max.probe.PowertrainSolver1D.ActuatorMode.*;
import static java.lang.Math.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 四轮滚动入场，地板与高台只作用于车轮。入口位置沿一物理步行进距离等分。
 * 平地定初值，带地形复测并迭代对齐入场速度和距离。每次试跑从起步至入场的带载时间一致。
 */
class AssistedStepSweepProbe {
    private static final Config CAR = Config.defaultCar();
    private static final float DT = CAR.dt(), THROTTLE = .35f, LIMIT = 2.5f;
    private static final int PRELOAD = 40, TIMEOUT = 600;
    private static final double RPM = 30 / PI;
    private static final int[] SPEEDS = {2, 4, 6, 8, 10, 12, 15, 18, 24, 30};
    private static final float[] HEIGHTS = {0, .0625f, .24f, .25f, .5f, .75f, 1f, 1.25f, 1.5f, 2f, 2.375f, 2.5f, 3f};

    enum Model { PLAN, E, PLAN_DIRECT, E_RIGID, F0, F25, F50 }

    static final class Drive {
        final IceRwdPowertrain plan;
        final ShaftGraphBoundaryProbe.Shaft shaft;
        final ReactionDrive reaction;
        final double ratio;
        double rpm, beforeReconcileRpm, net;

        Drive(Model model, StepSample s, int gear) {
            var mode = model == Model.PLAN_DIRECT ? DIRECT_IMPULSE : NO_LOAD_MOTOR_CAP;
            var baseline = IceRwdPowertrain.standard(CAR, mode).setGear(gear);
            ratio = baseline.totalRatio();
            double initial = axle(s) * ratio;
            rpm = initial * RPM;
            plan = model == Model.PLAN || model == Model.PLAN_DIRECT ? baseline.setEngineRpm((float) rpm) : null;
            shaft = new ShaftGraphBoundaryProbe.Shaft(DT, initial, s.wheel(RL).freeWheelInertia(),
                    s.wheel(RR).freeWheelInertia(), model == Model.E_RIGID ? 0 : 140, ratio);
            double fraction = switch (model) {
                case F0 -> 0;
                case F25 -> .25;
                case F50 -> .5;
                default -> -1;
            };
            reaction = fraction < 0 ? null
                    : new ReactionDrive(DT, ratio, s.wheel(RL).freeWheelInertia(), axle(s), fraction);
        }

        StepSample drive(FourWheelTorqueRig rig, StepSample s, float throttle) {
            if (plan != null) {
                var result = plan.solveStep(s, throttle, 0f, Float.NaN, 1, false);
                net = result.telemetry().engineTorqueNm();
                beforeReconcileRpm = plan.engineRpm();
                var post = rig.step(result.command());
                plan.reconcileAfterStep(post);
                rpm = plan.engineRpm();
                return post;
            }
            if (reaction != null) {
                net = IceRwdPowertrain.computeEngineTorque((float) reaction.omega, throttle);
                var post = rig.step(reaction.pre(net, axle(s)));
                reaction.post(axle(post));
                beforeReconcileRpm = rpm = reaction.omega * RPM;
                return post;
            }
            net = IceRwdPowertrain.computeEngineTorque((float) shaft.omega, throttle);
            var post = rig.step(shaft.pre(net, s.wheel(RL).rollingSpeedRadPerSec(), s.wheel(RR).rollingSpeedRadPerSec()));
            shaft.post(post.wheel(RL).rollingSpeedRadPerSec(), post.wheel(RR).rollingSpeedRadPerSec());
            beforeReconcileRpm = rpm = shaft.omega * RPM;
            return post;
        }

        static double axle(StepSample s) {
            return .5 * (s.wheel(RL).rollingSpeedRadPerSec() + s.wheel(RR).rollingSpeedRadPerSec());
        }
    }

    record Approach(float start, float speed, float frontTravel) {}

    /** 只负责场地、四轮初值和接触检查，允许各驱动方案从同一滚动状态独立启动。 */
    static class TerrainTrial implements AutoCloseable {
        final FourWheelTorqueRig r = new FourWheelTorqueRig(CAR);
        final SteppedTerrainFixture terrain;
        final long stepBodyId;
        StepSample s;
        int tick;

        TerrainTrial(float start, float z, float height) {
            r.chassis.addToIgnoreList(r.ground);
            if (height > 0) {
                // 高台从 z=0 延伸到 -200，整个观测区间都不会越过远端。
                var step = r.addStaticBox(new Vector3f(0, height * .5f, -100),
                        new Vector3f(40, height * .5f, 100), 0, 1, false);
                r.chassis.addToIgnoreList(step);
                stepBodyId = step.nativeId();
            } else stepBodyId = 0;
            r.chassis.setPhysicsLocation(r.chassis.getPhysicsLocation(null).addLocal(0, 0, z));
            for (var w : r.wheels) w.body.setPhysicsLocation(w.body.getPhysicsLocation(null).addLocal(0, 0, z));
            terrain = new SteppedTerrainFixture(r, height, LIMIT);
            r.terrainContact = terrain;
            for (int i = 0; i < 100; ++i) {
                terrain.prepare(tick++);
                r.step(StepCommand.coast());
                verifyNoChassisContact();
            }
            Vector3f v = new Vector3f(0, 0, -start);
            r.chassis.setLinearVelocity(v);
            for (var w : r.wheels) {
                w.body.setLinearVelocity(v);
                w.body.setAngularVelocity(w.rollingAxisWorld(new Vector3f()).mult(start / w.radius));
            }
            terrain.prepare(tick++);
            s = r.step(StepCommand.coast());
            verifyNoChassisContact();
        }

        final void verifyNoChassisContact() {
            long chassis = r.chassis.nativeId();
            for (long m : r.space.listManifoldIds()) {
                if (PersistentManifolds.countPoints(m) == 0) continue;
                if (PersistentManifolds.getBodyAId(m) == chassis || PersistentManifolds.getBodyBId(m) == chassis)
                    fail("chassis manifold at step " + tick);
            }
        }

        @Override
        public void close() {
            r.chassis.clearIgnoreList();
            r.close();
        }
    }

    static final class Trial extends TerrainTrial {
        final Drive drive;
        final float start, frontTravel;

        Trial(Model model, int gear, float start, float z, float height) {
            super(start, z, height);
            this.start = start;
            drive = new Drive(model, s, gear);
            for (int i = 0; i < PRELOAD; ++i) next(false);
            frontTravel = z - r.wheels[0].body.getPhysicsLocation(null).z;
        }

        void next(boolean coast) {
            next(coast, THROTTLE);
        }

        void next(boolean coast, float throttle) {
            terrain.prepare(tick++);
            s = coast ? r.step(StepCommand.coast()) : drive.drive(r, s, throttle);
            verifyNoChassisContact();
        }
    }

    static Approach calibrate(Model model, int speed, int gear) {
        float low = .05f, high = speed + 1f;
        Approach best = null;
        for (int i = 0; i < 16; i++) {
            float start = (low + high) * .5f;
            try (var t = new Trial(model, gear, start, 32, 0)) {
                float actual = t.s.forwardSpeedMps();
                if (best == null || abs(actual - speed) < abs(best.speed - speed))
                    best = new Approach(start, actual, t.frontTravel);
                if (abs(actual - speed) < .001f) break;
                if (actual < speed) low = start;
                else high = start;
            }
        }
        return best;
    }

    /** 高度场会在触及立面前影响车速。按实测速度差微调起步速度，同时抵消助跑距离的变化。 */
    static Trial approach(Approach a, Model model, int target, int gear, float h, float gap) {
        float start = a.start, z = a.frontTravel + CAR.wheelRadius() + gap;
        for (int i = 0; i < 18; ++i) {
            Trial t = new Trial(model, gear, start, z, h);
            float dv = target - t.s.forwardSpeedMps();
            float dz = gap + CAR.wheelRadius() - t.r.wheels[0].body.getPhysicsLocation(null).z;
            float tolerance = i < 4 ? .008f : .02f;
            if (abs(dv) < tolerance && abs(dz) < (i < 8 ? .0004f : .001f)) return t;
            t.close();
            if (abs(dv) < tolerance) dv = 0;
            float adjustment = i < 5 ? dv : .5f * dv;
            start += adjustment;
            z += dz + adjustment * (PRELOAD + 1) * DT;
        }
        throw new AssertionError("entry mismatch " + model + " at " + target + " h=" + h + " gap=" + gap);
    }

    private static final String HEADER = "model,target_mps,gear,height_m,phase,start_mps,entry_mps,front_gap_m,"
            + "pass,elapsed_s,min_vz_mps,end_vz_mps,peak_pitch_deg,min_rpm,peak_gap_rpm,peak_axle_kN,"
            + "front_top,rear_past,rear_s,rear_vz_mps,buried_m,air_s,peak_y_m,min_up,end_up,field,support,pad,wall,low_edge,raw";

    private static void measure(PrintWriter out, Approach a, Model model, int target, int gear, float h,
                                int phase, int phases, boolean coast) {
        float gap = (1 + (phase + .5f) / phases) * target * DT;
        try (var t = approach(a, model, target, gear, h, gap)) {
            var terrain = t.terrain;
            assertFalse(terrain.touchedRiser || terrain.walls > 0, "preload touched obstacle");
            float entry = t.s.forwardSpeedMps(), distance = t.r.wheels[0].body.getPhysicsLocation(null).z - CAR.wheelRadius();
            assertEquals(target, entry, .02f, model + " entry velocity");
            assertEquals(gap, distance, .002f, model + " entry offset");
            int fields = terrain.fields, supports = terrain.supports, raw = terrain.raw;
            boolean frontTop = false, rearPast = false;
            double rearSpeed = Double.NaN, rearTime = Double.NaN;
            float minUp = 1, up = 1;
            int stable = 0, steps = 0;
            double minSpeed = entry, speed = entry, pitch = 0, rpm = t.drive.rpm, mismatch = 0, peakAxle = 0;
            float buried = 0, peakY = 0;
            int airborne = 0, maxAir = 0;
            while (steps < TIMEOUT && stable < 5) {
                t.next(coast);
                steps++;
                var s = t.s;
                speed = -t.r.chassis.getLinearVelocity(null).z;
                minSpeed = min(minSpeed, speed);
                pitch = max(pitch, abs(s.pitchDeg()));
                if (!coast) {
                    rpm = min(rpm, t.drive.rpm);
                    mismatch = max(mismatch, abs(t.drive.rpm - Drive.axle(s) * t.drive.ratio * RPM));
                }
                float front = s.wheel(FL).normalForceN() + s.wheel(FR).normalForceN();
                float rear = s.wheel(RL).normalForceN() + s.wheel(RR).normalForceN();
                airborne = front + rear <= 0 ? airborne + 1 : 0;
                maxAir = max(airborne, maxAir);
                peakY = max(peakY, s.position().y);
                peakAxle = max(peakAxle, max(front, rear) * .001);
                boolean onFront = true, onRear = true, pastRear = true;
                for (var w : t.r.wheels) {
                    var p = w.body.getPhysicsLocation(null);
                    boolean past = p.z <= -w.radius;
                    float depth = h + w.radius - p.y;
                    if (past) buried = max(buried, depth);
                    if (w.id.steerable) onFront &= past && depth <= .055f;
                    else {
                        pastRear &= past;
                        onRear &= past && depth <= .055f;
                    }
                }
                frontTop |= onFront && front > 0;
                if (pastRear && !rearPast) {
                    rearPast = true;
                    rearSpeed = speed;
                    rearTime = steps * DT;
                }
                up = MyQuaternion.rotate(t.r.chassis.getPhysicsRotation(null), Vector3f.UNIT_Y, new Vector3f()).y;
                minUp = min(minUp, up);
                stable = onFront && onRear && up > .5f && front > 0 && rear > 0 && speed >= 0 ? stable + 1 : 0;
            }
            assertTrue(Double.isFinite(minSpeed + pitch + rpm + mismatch + peakAxle + buried + peakY + minUp));
            out.printf(Locale.ROOT, "%s,%d,%d,%.4f,%d,%.6f,%.6f,%.6f,%d,%.2f,%.4f,%.4f,%.3f,%.2f,%.2f,%.3f,"
                            + "%d,%d,%.2f,%.4f,%.4f,%.2f,%.4f,%.4f,%.4f,%d,%d,%d,%d,%d,%d%n",
                    model, target, gear, h, phase, t.start, entry, distance, stable == 5 ? 1 : 0, steps * DT,
                    minSpeed, speed, pitch, coast ? Double.NaN : rpm, coast ? Double.NaN : mismatch, peakAxle,
                    frontTop ? 1 : 0, rearPast ? 1 : 0,
                    rearTime, rearSpeed, buried, maxAir * DT, peakY, minUp, up,
                    terrain.fields - fields, terrain.supports - supports, terrain.pads, terrain.walls,
                    terrain.lowEdges, terrain.raw - raw);
            if (h == 0) assertEquals(5, stable, "flat control");
        }
    }

    @Test
    void compareStepHeights() throws IOException {
        sweep(false);
    }

    /** 同一入场状态下断开后桥，车轮自由滚动。排查台阶接触和悬架自身产生的离地与翻转。 */
    @Test
    void coastAfterEntry() throws IOException {
        sweep(true);
    }

    private static void sweep(boolean coast) throws IOException {
        NativeLibraryLoader.load();
        int phases = Integer.parseInt(System.getenv().getOrDefault("MM_CLIMB_PHASES", "2"));
        assertTrue(phases > 0);
        Path directory = Files.createDirectories(Path.of("build", "reports", "powertrain-review", "climb"));
        String prefix = coast ? "coast-" : "steps-";
        try (var out = new PrintWriter(Files.newBufferedWriter(directory.resolve(prefix + phases + ".csv")))) {
            out.println(HEADER);
            for (int speed : SPEEDS) {
                int gear = speed <= 18 ? 1 : 2;
                for (Model model : new Model[]{Model.PLAN, Model.E}) {
                    var approach = calibrate(model, speed, gear);
                    for (float h : HEIGHTS) {
                        for (int phase = 0; phase < phases; phase++)
                            measure(out, approach, model, speed, gear, h, phase, phases, coast);
                    }
                    assertFalse(out.checkError());
                    System.out.printf(Locale.ROOT, "%s %d m/s G%d, flat reference %.4f%n", model, speed, gear, approach.speed);
                }
            }
        }
    }
}
