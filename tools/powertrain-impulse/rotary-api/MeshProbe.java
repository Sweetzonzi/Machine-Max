package lab;

import com.jme3.math.Vector3f;

import static lab.Demo.near;

/** 双精度台架。源转子 0.30、两轮各 1、壳体 100 kg·m²，全部绕同一轴线。 */
final class MeshProbe {
    private enum Placement { NONE, INPUT, OUTPUT }

    /**
     * 在台架物理线程从静止施加 100 N·m，检查附加惯量位于齿轮两侧时的响应。
     * 解析对照用轴向总角动量为零消去可动壳体的自旋，两轮对称且没有接地。
     *
     * @param ratio 输入转速与输出转速之比，非零
     * @param side 附加转子的安装位置，NONE 表示纯代数传动
     * @return 10 ms 后飞轮相对壳体的角速度，单位 rad/s
     */
    private static double inertia(double ratio, Placement side) {
        try (var r = new Demo.Rig()) {
            var b = RotaryGraph.builder(r.housing);
            var e = b.rotor(.30, 1, 0, 0);
            var l = b.axle(r.leftJoint, 0, 1);
            var w = b.axle(r.rightJoint, 0, 1);
            double j = side == Placement.NONE ? 0 : .05;
            double f = side == Placement.OUTPUT ? 1 / ratio : 1;
            if (j == 0) {
                b.rigid(e.times(1), l.times(-ratio / 2), w.times(-ratio / 2));
            } else {
                var shaft = b.rotor(j, 1, 0, 0);
                b.rigid(e.times(1), shaft.times(-1 / f));
                b.rigid(shaft.times(1), l.times(-ratio * f / 2), w.times(-ratio * f / 2));
            }
            try (var g = b.attach(r.space)) {
                g.torque(e, 100);
                g.submit();
                r.space.update(Demo.H, 0, 0);
                g.read();
                double sum = .30 + 2 / ratio + j * f;
                double effective = .30 + 2 / (ratio * ratio) + j * f * f - sum * sum / (102.30 + j);
                near(g.omega(e), 100 * g.dt() / effective, 1e-6);
                near(g.omega(e), ratio * g.omega(l), 1e-8);
                return g.omega(e);
            }
        }
    }

    /**
     * 在台架物理线程检验一段有损齿轮串联理想开差。外力直接施加在左轮，图只知道源矩。
     * 首步计入壳体反力和两轮的绝对动能，用冲量乘首末平均相对速度独立核算各项功。
     *
     * @param ratio 有符号总速比，非零
     * @param eta 两个功率方向共用的效率，取值 (0,1]
     * @param torque 施加给源的扭矩，单位 N·m
     * @param kick 提交后给左轮的额外角冲量，单位 N·m·s
     * @param capacity 离合上限，单位 N·m，零表示断开
     */
    private static void mesh(double ratio, double eta, double torque, float kick, double capacity) {
        try (var r = new Demo.Rig()) {
            var b = RotaryGraph.builder(r.housing);
            var e = b.rotor(.30, 1, 0, 0);
            var l = b.axle(r.leftJoint, 0, 1);
            var w = b.axle(r.rightJoint, 0, 1);
            var drive = b.gearedClutch(eta, e.times(1), l.times(-ratio / 2), w.times(-ratio / 2));
            try (var g = b.attach(r.space)) {
                g.torque(e, torque);
                g.capacity(drive, capacity);
                g.submit();
                r.leftWheel.applyTorqueImpulse(new Vector3f(kick, 0, 0));
                r.space.update(Demo.H, 0, 0);
                g.read();
                double p = g.multiplier(drive), q = (g.impulse(l) + g.impulse(w)) / ratio;
                double v0 = ratio * kick / 2, v1 = ratio * (g.omega(l) + g.omega(w)) / 2;
                double loss = (p - q) * (v0 + v1) / 2;
                double clutchWork = p * (g.slip(drive) - v0) / 2;
                double hub = r.bodySpeed(), spin = g.omega(e) + hub;
                double left = g.omega(l) + hub, right = g.omega(w) + hub;
                double kinetic = (.30 * spin * spin + 100 * hub * hub + left * left + right * right) / 2;
                double sourceWork = torque * g.dt() * g.omega(e) / 2;
                double balance = kick * kick / 2 + sourceWork - kinetic - loss - clutchWork;
                near(balance, 0, 1e-6);
                near(.30 * spin + 100 * hub + left + right, kick, 2e-6);
                near(g.impulse(l), g.impulse(w), 1e-10);
                near(g.impulse(e), -p, 1e-10);
                if (loss < -1e-9 || clutchWork < -1e-9) throw new AssertionError("Negative dissipation");
                if (capacity == 0) {
                    near(p, 0, 1e-10);
                    near(q, 0, 1e-10);
                } else if (kick == 0) {
                    if (!(p * v1 > 0)) throw new AssertionError("Expected drive");
                    near(q / p, eta, 1e-9);
                    if (capacity == 3) near(p, capacity * g.dt(), 1e-9);
                } else {
                    if (!(p * v1 < 0)) throw new AssertionError("Expected backdrive");
                    near(p / q, eta, 1e-9);
                }
                System.out.printf("mesh G=%5.1f eta=%.2f T=%4.0f kick=%4.1f cap=%3.0f p=% .7f q=% .7f "
                                + "meshHeat=%.8f clutchSync=%.8f balance=% .2g J%n",
                        ratio, eta, torque, kick, capacity, p, q, loss, clutchWork, balance);
                if (kick == 0 && capacity == 380) {
                    // 反向大扭矩使齿轮在一步内换向。保守近似在这个子步放弃齿面损耗。
                    g.torque(e, -3 * torque);
                    g.capacity(drive, capacity);
                    g.submit();
                    r.space.update(Demo.H, 0, 0);
                    g.read();
                    if (!(v1 * g.omega(e) < 0)) throw new AssertionError("Expected reversal");
                    near(g.slip(drive), 0, 1e-8);
                    near(g.multiplier(drive), (g.impulse(l) + g.impulse(w)) / ratio, 1e-9);
                }
            }
        }
    }

    /**
     * 在台架物理线程使差速器壳停转，公共齿轮承载，同时检查两侧功率相消的情况。
     *
     * @param speed 左轮相对壳体的初始角速度，单位 rad/s，右轮取反
     */
    private static void stationaryCarrier(float speed) {
        try (var r = new Demo.Rig()) {
            var b = RotaryGraph.builder(r.housing);
            var e = b.rotor(.30, 1, 0, 0);
            var l = b.axle(r.leftJoint, 0, 1);
            var w = b.axle(r.rightJoint, 0, 1);
            var drive = b.gearedClutch(.95, e.times(1), l.times(-2), w.times(-2));
            try (var g = b.attach(r.space)) {
                r.leftWheel.setAngularVelocity(new Vector3f(speed, 0, 0));
                r.rightWheel.setAngularVelocity(new Vector3f(-speed, 0, 0));
                g.torque(e, 100);
                g.capacity(drive, 380);
                g.submit();
                // 97 N·m 折算到每侧为 194 N·m，静止解位于齿面摩擦允许的区间内。
                r.leftWheel.applyTorque(new Vector3f(-194, 0, 0));
                r.rightWheel.applyTorque(new Vector3f(-194, 0, 0));
                r.housing.applyTorque(new Vector3f(388, 0, 0));
                r.space.update(Demo.H, 0, 0);
                g.read();
                near(g.omega(e), 0, 1e-7);
                near(g.omega(l), speed, 1e-7);
                near(g.omega(w), -speed, 1e-7);
                near(g.multiplier(drive), 100 * g.dt(), 1e-7);
                near(g.impulse(l), 194 * g.dt(), 1e-7);
                near(g.impulse(w), g.impulse(l), 1e-10);
                System.out.printf("stationary carrier: L=% .5f R=% .5f rad/s, works=% .6f / % .6f J%n",
                        g.omega(l), g.omega(w), g.impulse(l) * g.omega(l), g.impulse(w) * g.omega(w));
            }
        }
    }

    /**
     * 在台架物理线程运行。速比取自双轮示例及两款内容包，台架质量和几何保持一致。
     */
    static void verify() {
        stationaryCarrier(0);
        stationaryCarrier(2);
        for (double ratio : new double[] {4, 8, 51.81}) {
            System.out.printf("rotor G=%5.2f no shaft=%.8f input=%.8f output=%.8f rad/s%n",
                    ratio, inertia(ratio, Placement.NONE), inertia(ratio, Placement.INPUT),
                    inertia(ratio, Placement.OUTPUT));
        }
        for (double ratio : new double[] {4, -4}) {
            for (double eta : new double[] {1, .95}) {
                mesh(ratio, eta, 100, 0, 380);
                mesh(ratio, eta, -100, 0, 380);
                mesh(ratio, eta, 0, 2, 380);
                mesh(ratio, eta, 0, -2, 380);
            }
            mesh(ratio, .95, 100, 0, 3);
            mesh(ratio, .95, 0, 2, 0);
        }
    }
}
