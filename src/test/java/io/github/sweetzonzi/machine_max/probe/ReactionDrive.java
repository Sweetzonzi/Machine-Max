package io.github.sweetzonzi.machine_max.probe;

import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.StepCommand;

/**
 * F 台架。固定挡、开式后桥、左右裸轮同惯量，全部动力学量折算到后桥。
 * 总角动量包含两只实轮。步末扣掉实轮已经拥有的角动量，就得到飞轮的份额。
 * 轴速差通过下一次实际交付的成对冲量修正，两个转子都不直接写速。
 */
final class ReactionDrive {
    private static final double ENGINE_INERTIA = .30;
    private final double dt, ratio, engine, wheels, fraction, capacity;
    private double momentum, source, startSpeed;
    double reaction, base, sync, delivered, omega;

    ReactionDrive(double dt, double ratio, double wheelInertia, double initialSpeed, double fraction) {
        if (!(dt > 0 && ratio > 0 && wheelInertia > 0 && fraction >= 0 && fraction <= 1))
            throw new IllegalArgumentException();
        this.dt = dt;
        this.ratio = ratio;
        this.fraction = fraction;
        engine = ENGINE_INERTIA * ratio * ratio;
        wheels = 2 * wheelInertia;
        capacity = 380 * ratio;
        momentum = (engine + wheels) * initialSpeed;
        omega = initialSpeed * ratio;
    }

    StepCommand pre(double net, double speed) {
        source = ratio * net;
        startSpeed = speed;
        // 已知负载下的共同加速度，轮侧承担裸轮加速和上步测得的阻力。
        double accel = (source - reaction) / (engine + wheels);
        double feed = reaction + wheels * accel;
        double reduced = engine * wheels / (engine + wheels);
        double correction = fraction * reduced * (omega / ratio - speed) / dt;
        base = (float) Math.clamp(feed, -capacity, capacity);
        float each = (float) (.5 * Math.clamp(feed + correction, -capacity, capacity));
        delivered = 2.0 * each;
        // 两支路共享一个离合容量。对比同精度的不修正指令，记录修正对实际交付的净贡献。
        sync = delivered - base;
        return new StepCommand(new float[]{0, 0, each, each}, new float[4], new float[4]);
    }

    void post(double speed) {
        // 正值阻碍车轮前进。载体俯仰等影响也会落入相对轮速的等效外力矩。
        reaction = delivered - wheels * (speed - startSpeed) / dt;
        momentum += dt * (source - reaction);
        omega = (momentum - wheels * speed) / engine * ratio;
    }
}
