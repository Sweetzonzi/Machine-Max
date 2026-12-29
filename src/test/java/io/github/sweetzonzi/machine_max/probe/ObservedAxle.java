package io.github.sweetzonzi.machine_max.probe;

import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.joints.JointEnd;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.*;
import io.github.sweetzonzi.machine_max.probe.PowertrainResponseProbe.Spin;

import static java.lang.Math.*;
import static org.junit.jupiter.api.Assertions.*;

/** 对照同一个步的三种读数。仅适用于台架的 A 车体、B 车轮、球轴心、无阻尼、每次单子步配置。 */
final class ObservedAxle implements AutoCloseable {
    private final FourWheelTorqueRig rig;
    private final New6Dof[] joints = new New6Dof[2];
    private final boolean split, tagged;
    private static native void arm(long left, long right, int mode, double[] data);
    private static native void finish(double[] data);
    private final float dt;

    ObservedAxle(FourWheelTorqueRig rig, boolean split, boolean tagged) {
        assertFalse(split && tagged);
        this.tagged = tagged;
        this.rig = rig;
        this.split = split;
        dt = rig.config.dt();
        assertTrue(rig.config.useTorqueImpulse());
        for (int k = 0; k < 2; ++k) {
            var w = rig.wheels[2 + k];
            var j = w.joint;
            if (split) {
                j.getRotationMotor(0).setMotorEnabled(false);
                j = new New6Dof(rig.chassis, w.body, j.getPivotA(null), j.getPivotB(null),
                        j.getRotationMatrix(JointEnd.A, null), j.getRotationMatrix(JointEnd.B, null),
                        j.getRotationOrder());
                for (int i = 0; i < 6; ++i) {
                    j.set(MotorParam.LowerLimit, i, 1);
                    j.set(MotorParam.UpperLimit, i, -1);
                }
                j.setCollisionBetweenLinkedBodies(false);
                rig.space.addJoint(j);
            }
            j.setFeedback(true);
            joints[k] = j;
        }
    }

    record Port(double direct, double raw, double drive, double brake, double reference,
                double hidden, double speedMid, double speedPost) {
        double error() {
            return drive + brake - reference;
        }
    }

    record Sample(StepSample post, Port left, Port right) {}

    /** 外力只进刚体和角动量校验，不进入驱动行读数。无行标记的混合关节组用 reference 做对照。 */
    Sample step(StepSample previous, StepCommand input, float outsideL, float outsideR) {
        return step(previous, input, outsideL, outsideR, 0, new double[10]);
    }

    Sample step(StepSample previous, StepCommand input, float outsideL, float outsideR, int mode, double[] data) {
        if (mode != 0) assertTrue(tagged);
        boolean register = mode >= 2;
        double[] before = new double[2];
        Spin[] spin = new Spin[2];
        float[] hidden = {outsideL, outsideR};
        float[] direct = input.driveTorques().clone();
        float[] brake = input.brakeTorques().clone();
        float[] limit = new float[2];
        for (int k = 0; k < 2; k++) {
            int i = k + 2;
            var w = rig.wheels[i];
            spin[k] = Spin.read(w);
            before[k] = w.rollingSpeed();
            if (hidden[k] != 0) w.body.applyTorque(spin[k].axis().mult(hidden[k]));
            float cap = input.driveSpeedCaps() == null ? Float.NaN : input.driveSpeedCaps()[i];
            if (register) {
                limit[k] = abs(direct[i]);
                direct[i] = 0;
            } else if (brake[i] > 0) {
                // 并踩工况中，独立行读制动，驱动用全额成对直施。
                if (!split) assertEquals(0f, direct[i]);
                limit[k] = brake[i];
                brake[i] = 0;
                cap = 0;
            } else if (Float.isFinite(cap) && abs(direct[i]) > 1e-5f) {
                direct[i] *= .5f;
                limit[k] = abs(direct[i]);
            }
            if (split) {
                var m = joints[k].getRotationMotor(0);
                m.setMotorEnabled(limit[k] > 0);
                if (limit[k] > 0) {
                    m.set(MotorParam.MaxMotorForce, limit[k]);
                    m.set(MotorParam.TargetVelocity, -cap);
                    rig.chassis.activate();
                    w.body.activate();
                }
            }
        }
        if (tagged) arm(joints[0].nativeId(), joints[1].nativeId(), mode, data);
        var post = rig.step(split ? new StepCommand(direct, brake, input.steerTargetsRad()) : input, register);
        double[] result = new double[5];
        if (tagged) {
            finish(result);
            int mask = (limit[0] > 0 ? 1 : 0) | (limit[1] > 0 ? 2 : 0);
            assertEquals(0, result[4], "native probe status");
            assertEquals(mask, result[2], "motor mask");
            if (mode > 0 && mask != 0) assertTrue(result[3] > 0, "no coupled iterations");
        }
        assertEquals(previous.step() + 1, post.step());
        long[] contacts = rig.space.listManifoldIds();
        for (long m : contacts) {
            long id = rig.chassis.nativeId();
            if (PersistentManifolds.countPoints(m) > 0)
                assertTrue(PersistentManifolds.getBodyAId(m) != id && PersistentManifolds.getBodyBId(m) != id);
        }
        Port[] samples = new Port[2];
        for (int k = 0; k < 2; ++k) {
            int i = k + 2;
            var w = rig.wheels[i];
            assertTrue(joints[k].isEnabled());
            double raw = tagged ? result[k] : joints[k].getAppliedImpulse();
            double measured = spin[k].delivered(contacts, hidden[k]) * dt;
            boolean braking = input.brakeTorques()[i] > 0;
            double fixed = direct[i] * dt;
            // 零行不消费可能残留的反馈。A 端拿到 +lambda，B 端拿到 -lambda。
            double motor = limit[k] > 0 ? -raw : 0;
            if (split || tagged) assertTrue(abs(motor) <= limit[k] * dt + 1e-5);
            double drive = split || tagged ? fixed + (braking ? 0 : motor) : braking ? 0 : measured;
            double speed = spin[k].axis().dot(w.body.getAngularVelocity(null)
                    .subtractLocal(rig.chassis.getAngularVelocity(null)));
            double mid = .5 * (before[k] + speed);
            double appliedBrake = braking ? (split || tagged ? motor : measured) : 0;
            samples[k] = new Port(fixed, raw, drive, appliedBrake, measured, hidden[k] * dt, mid, speed);
        }
        return new Sample(post, samples[0], samples[1]);
    }

    @Override
    public void close() {
        for (var j : joints) {
            if (split) rig.space.removeJoint(j);
            else j.setFeedback(false);
        }
    }
}
