package io.github.sweetzonzi.machine_max.common.control.drive;

/**
 * 组装好的跟踪参数：两个驾驶余量来自 AI 行为配置，其余常数来自 {@link TrackingDefaults}。
 *
 * <p>跟踪器只吃这一份容器，自己不读配置也不查注册表。内容包作者只碰前两个分量；
 * 后七项由 {@link #defaults(double, double)} 填成代码常量，调试命令可以在不改内容包的前提下覆盖它们。</p>
 *
 * @param corneringMargin 过弯只使用这一比例的可用侧向加速度，取值范围 (0, 1]，越小越保守
 * @param brakingMargin 规划制动按名义减速度的这一比例，取值范围 (0, 1]，越小越早刹
 * @param responseTime 横向闭环时间常数（s），须为有限正数
 * @param damping 横向闭环阻尼比，须为有限正数
 * @param counterSteer 横摆角速度阻尼权重，无量纲，须为有限非负数
 * @param steerTrimRate 横向误差对转向偏置的积分速率（1/s），须为有限非负数
 * @param previewTime 前馈预览时间（s），须为有限非负数
 * @param speedKp 车速误差比例增益（归一化油门 / (m/s)），须为有限正数
 * @param speedKi 车速误差积分增益（归一化油门 / (m/s·s)），须为有限非负数
 */
public record TrackingTuning(
        double corneringMargin,
        double brakingMargin,
        double responseTime,
        double damping,
        double counterSteer,
        double steerTrimRate,
        double previewTime,
        double speedKp,
        double speedKi) {

    /**
     * 校验全部字段：两个余量在 (0, 1] 内，其余为有限数且增益非负。
     *
     * @throws IllegalArgumentException 任一字段越界
     */
    public TrackingTuning {
        requireUnitInterval("cornering_margin", corneringMargin);
        requireUnitInterval("braking_margin", brakingMargin);
        requirePositive("response_time", responseTime);
        requirePositive("damping", damping);
        requireNonNegative("counter_steer", counterSteer);
        requireNonNegative("steer_trim_rate", steerTrimRate);
        requireNonNegative("preview_time", previewTime);
        requirePositive("speed_kp", speedKp);
        requireNonNegative("speed_ki", speedKi);
    }

    /**
     * 用代码常量补齐跟踪律常数，只由调用方给出两个余量。
     *
     * @param corneringMargin 过弯余量，取值范围 (0, 1]
     * @param brakingMargin 制动余量，取值范围 (0, 1]
     * @return 完整参数
     * @throws IllegalArgumentException 余量越界
     */
    public static TrackingTuning defaults(double corneringMargin, double brakingMargin) {
        return new TrackingTuning(
                corneringMargin,
                brakingMargin,
                TrackingDefaults.RESPONSE_TIME,
                TrackingDefaults.DAMPING,
                TrackingDefaults.COUNTER_STEER,
                TrackingDefaults.STEER_TRIM_RATE,
                TrackingDefaults.PREVIEW_TIME,
                TrackingDefaults.SPEED_KP,
                TrackingDefaults.SPEED_KI);
    }

    /**
     * 派生一份只改横向闭环时间常数的参数，供台架比较不同带宽。
     *
     * @param value 新的时间常数（s），须为有限正数
     * @return 只替换 {@link #responseTime()} 的新参数
     */
    public TrackingTuning withResponseTime(double value) {
        return new TrackingTuning(corneringMargin, brakingMargin, value, damping, counterSteer,
                steerTrimRate, previewTime, speedKp, speedKi);
    }

    private static void requireUnitInterval(String name, double value) {
        if (!Double.isFinite(value) || value <= 0.0 || value > 1.0) {
            throw new IllegalArgumentException(name + " 必须在 (0, 1] 内，实际为 " + value);
        }
    }

    private static void requirePositive(String name, double value) {
        if (!Double.isFinite(value) || value <= 0.0) {
            throw new IllegalArgumentException(name + " 必须是有限正数，实际为 " + value);
        }
    }

    private static void requireNonNegative(String name, double value) {
        if (!Double.isFinite(value) || value < 0.0) {
            throw new IllegalArgumentException(name + " 必须是有限非负数，实际为 " + value);
        }
    }
}
