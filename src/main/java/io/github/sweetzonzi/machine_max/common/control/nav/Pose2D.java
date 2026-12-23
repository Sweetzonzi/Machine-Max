package io.github.sweetzonzi.machine_max.common.control.nav;

import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath;

/**
 * 平面位姿：控制点坐标与车头航向。
 *
 * <p>口径与 {@link ReferencePath} 保持一致：{@code heading = 0} 指向 +X，向 +Z 转动为正，
 * 构造时统一归一化到 {@code (-π, π]}。本类同时提供定曲率原语的前向/倒车解析推进，
 * 作为规划器、解析曲线与单测共用的一份运动学真值。</p>
 *
 * <p>线程：不可变值类型，任意线程可读。</p>
 *
 * @param x 控制点世界 X 坐标（格）
 * @param z 控制点世界 Z 坐标（格）
 * @param heading 车头航向（rad），归一化到 {@code (-π, π]}
 */
public record Pose2D(double x, double z, double heading) {

    /** 直线段判定容差（1/m），与 {@link ReferencePath} 一致。 */
    private static final double STRAIGHT_EPSILON = 1.0e-9;

    /**
     * 校验坐标与航向均为有限数，并将航向归一化到 {@code (-π, π]}。
     *
     * @throws IllegalArgumentException 任一分量非有限
     */
    public Pose2D {
        if (!Double.isFinite(x) || !Double.isFinite(z) || !Double.isFinite(heading)) {
            throw new IllegalArgumentException(
                    "位姿分量必须是有限数：x = " + x + ", z = " + z + ", heading = " + heading);
        }
        heading = ReferencePath.wrapAngle(heading);
    }

    /**
     * 到指定平面点的欧氏距离。
     *
     * @param targetX 目标 X 坐标（格）
     * @param targetZ 目标 Z 坐标（格）
     * @return 水平距离（格）
     */
    public double distanceTo(double targetX, double targetZ) {
        return Math.hypot(targetX - x, targetZ - z);
    }

    /**
     * 到另一位姿的水平距离。
     *
     * @param other 目标位姿
     * @return 水平距离（格）
     */
    public double distanceTo(Pose2D other) {
        return distanceTo(other.x, other.z);
    }

    /**
     * 到目标航向的最小有符号夹角。
     *
     * @param targetHeading 目标航向（rad）
     * @return 落在 {@code (-π, π]} 的有符号角差（rad）
     */
    public double headingDeltaTo(double targetHeading) {
        return ReferencePath.wrapAngle(targetHeading - heading);
    }

    /**
     * 从本位姿沿定曲率原语推进给定弧长，得到终点位姿。
     *
     * <p>{@code curvature} 恒为转向曲率（正值为右打方向盘），{@code length} 恒为非负弧长；
     * 前进时车沿车头方向走、航向按 {@code +curvature · length} 变化，
     * 倒车时车沿车尾方向走、航向按 {@code -curvature · length} 变化，
     * 与 {@link ReferencePath.Builder} 的几何积分公式逐项一致。</p>
     *
     * @param curvature 转向曲率（1/m），正值为右打
     * @param length 推进弧长（m），须为有限非负数
     * @param reverse 是否为倒车推进
     * @return 推进后的位姿
     */
    public Pose2D advance(double curvature, double length, boolean reverse) {
        if (!Double.isFinite(curvature) || !Double.isFinite(length) || length < 0.0) {
            throw new IllegalArgumentException(
                    "原语参数非法：curvature = " + curvature + ", length = " + length);
        }
        if (length == 0.0) {
            return this;
        }
        double direction = reverse ? -1.0 : 1.0;
        if (Math.abs(curvature) < STRAIGHT_EPSILON) {
            return new Pose2D(
                    x + direction * length * Math.cos(heading),
                    z + direction * length * Math.sin(heading),
                    heading);
        }
        double radius = 1.0 / curvature;
        double centerX = x - radius * Math.sin(heading);
        double centerZ = z + radius * Math.cos(heading);
        double nextHeading = heading + direction * curvature * length;
        return new Pose2D(
                centerX + radius * Math.sin(nextHeading),
                centerZ - radius * Math.cos(nextHeading),
                nextHeading);
    }
}
