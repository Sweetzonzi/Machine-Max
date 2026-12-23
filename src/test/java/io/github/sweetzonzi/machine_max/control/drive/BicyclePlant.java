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
 * <p>纵向同时建模前进与倒车，并与车控的无人驾驶输入契约对齐：{@code |speed| >= 0.5} 时反向油门被裁为 0，
 * 制动与滚动阻力始终与运动方向相反且不把车速反向拖过零。前进且非负油门时数值与 P0 单向模型完全一致。</p>
 *
 * <p>低附着工况换一份侧向加速度更低的包络构造本模型，跟踪器仍用标定值：
 * 车比标定滑，是打滑与崎岖地形的最低成本近似。</p>
 *
 * <p>线程：单线程使用，非线程安全。</p>
 */
public final class BicyclePlant {

    /** 反向油门裁剪门限（m/s），与车控 {@code ShiftDirection} 的无人驾驶契约一致。 */
    private static final double REVERSE_CLIP_SPEED = 0.5;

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
    public BicyclePlant(SpeedEnvelope envelope, double x, double z, double heading, double speed) {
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
    public void advance(DriveCommand command, double period) {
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
        if ((speed >= REVERSE_CLIP_SPEED && pedal < 0.0) || (speed <= -REVERSE_CLIP_SPEED && pedal > 0.0)) {
            pedal = 0.0;
        }
        double driveAccel = pedal * ACCELERATION;
        double resistAccel = command.brake() * BRAKING + ROLLING_RESISTANCE;
        if (speed > 0.0) {
            double next = speed + (driveAccel - resistAccel - DRAG * speed) * h;
            speed = pedal < 0.0 ? next : Math.max(0.0, next);
        } else if (speed < 0.0) {
            double next = speed + (driveAccel + resistAccel - DRAG * speed) * h;
            speed = pedal > 0.0 ? next : Math.min(0.0, next);
        } else {
            if (Math.abs(driveAccel) <= resistAccel) {
                speed = 0.0;
            } else {
                speed = (driveAccel - Math.signum(driveAccel) * resistAccel) * h;
            }
        }
        double curvature = steer / envelope.radiusAtSpeed(Math.abs(speed));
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
    public Vec3 position() {
        return new Vec3(x, 0.0, z);
    }

    /**
     * 车体航向。
     *
     * @return 航向（rad）
     */
    public double heading() {
        return heading;
    }

    /**
     * 当前车速（前进为正，倒车为负）。
     *
     * @return 车速（m/s）
     */
    public double speed() {
        return speed;
    }
}
