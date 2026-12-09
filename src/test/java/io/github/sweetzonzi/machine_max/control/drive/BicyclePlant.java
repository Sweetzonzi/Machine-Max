package io.github.sweetzonzi.machine_max.control.drive;

import io.github.sweetzonzi.machine_max.common.control.drive.DriveCommand;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import net.minecraft.world.phys.Vec3;

/**
 * P0 台架的简化动力学模型：后轴运动学自行车加转向执行器与行驶阻力。
 *
 * <p>只含控制律需要面对的四个环节：转向几何（{@code κ = u / R_base(v)}，慢车受几何下限、
 * 快车受侧向附着限制，与跟踪器共用同一份 {@link SpeedEnvelope} 的实现）、转向执行器（按斜坡逼近指令）、
 * 纵向（油门给动力、制动给制动力，再减阻力）与采样（控制器 20 Hz，积分 10 ms 子步）。</p>
 *
 * <p>纵向只建模前进方向：车速夹在 0 以上，倒车驱动（{@code throttle < 0}）不建模。
 * 台架的工况都不要求倒车，跟踪器也不产生负油门——P3 的倒车动作属实机验收。</p>
 *
 * <p>低附着工况换一份侧向加速度更低的包络构造本模型，跟踪器仍用标定值：
 * 车比标定滑，是打滑与崎岖地形的最低成本近似。</p>
 *
 * <p>线程：单线程使用，非线程安全。</p>
 */
final class BicyclePlant {

    /** 积分子步（s），与“主线程 20 tps、物理 100 Hz”对齐。 */
    private static final double SUBSTEP = 0.01;

    /** 归一化转向的执行器速率（1/s）。 */
    private static final double STEER_RATE = 2.5;

    /** 满油门对应的纵向加速度（m/s²）。 */
    private static final double ACCELERATION = 4.0;

    /** 满制动对应的纵向减速度（m/s²）。 */
    private static final double BRAKING = 6.4;

    /** 滚动阻力（m/s²）。 */
    private static final double ROLLING_RESISTANCE = 0.2;

    /** 与车速成正比的阻力系数（1/s）。 */
    private static final double DRAG = 0.08;

    private final SpeedEnvelope envelope;

    private double x;
    private double z;
    private double heading;
    private double speed;
    private double steer;

    /**
     * 以给定位姿与车速放置车辆。
     *
     * @param envelope 本模型自己的包络，决定它能实现的转向半径
     * @param x 后轴中心的 X 坐标（格）
     * @param z 后轴中心的 Z 坐标（格）
     * @param heading 航向（rad），从 +X 轴转向 +Z 轴为正
     * @param speed 车速（m/s），非负
     */
    BicyclePlant(SpeedEnvelope envelope, double x, double z, double heading, double speed) {
        this.envelope = envelope;
        this.x = x;
        this.z = z;
        this.heading = heading;
        this.speed = speed;
        this.steer = 0.0;
    }

    /**
     * 保持一条指令经过一个控制周期。
     *
     * @param command 本拍驾驶输入
     * @param period 控制周期（s），须为正数且是 {@value #SUBSTEP} 的整数倍
     */
    void advance(DriveCommand command, double period) {
        int steps = Math.max(1, (int) Math.round(period / SUBSTEP));
        double h = period / steps;
        for (int i = 0; i < steps; i++) {
            step(command, h);
        }
    }

    private void step(DriveCommand command, double h) {
        double steerDelta = Math.max(-STEER_RATE * h, Math.min(STEER_RATE * h, command.steer() - steer));
        steer += steerDelta;
        double pedal = command.throttle();
        // 油门只取正半轴给动力，制动单独加：跟踪器拆这两轴时不变量保证二者不同时非零
        double acceleration = Math.max(pedal, 0.0) * ACCELERATION
                - command.brake() * BRAKING
                - ROLLING_RESISTANCE
                - DRAG * speed;
        speed = Math.max(0.0, speed + acceleration * h);
        double curvature = steer / envelope.radiusAtSpeed(speed);
        double headingDelta = speed * curvature * h;
        double midHeading = heading + headingDelta * 0.5;
        x += speed * Math.cos(midHeading) * h;
        z += speed * Math.sin(midHeading) * h;
        heading += headingDelta;
    }

    /**
     * 后轴中心的世界坐标，{@code y} 恒为 0。
     *
     * @return 位置（格）
     */
    Vec3 position() {
        return new Vec3(x, 0.0, z);
    }

    /**
     * 车体航向。
     *
     * @return 航向（rad）
     */
    double heading() {
        return heading;
    }

    /**
     * 当前车速。
     *
     * @return 车速（m/s）
     */
    double speed() {
        return speed;
    }
}
