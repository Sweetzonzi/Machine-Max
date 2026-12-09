package io.github.sweetzonzi.machine_max.common.control.drive;

import java.util.function.DoubleUnaryOperator;

/**
 * 车控转向包络的只读副本：车速与曲率互换，并按曲率反解限速。
 *
 * <p>包络只由两件事决定：满舵几何半径 {@code min_steering_radius} 与侧向加速度随车速的曲线
 * {@code lateral_acceleration}。车控的转向半径公式是 {@code R(v) = max(v² / a_lat(v), minR)}，
 * 本类用同一条公式，只是把它搬到不依赖载具的地方，让跟踪器与内容包标定共用一份极限。</p>
 *
 * <p>曲率到限速的映射在构造期预先采样成表：半径从 {@code minSteeringRadius} 到
 * {@link #TABLE_MAX_RADIUS} 均匀取 {@link #TABLE_SIZE} 个点，逐点解出最高可行车速。
 * 运行时按半径线性插值。采样域取半径而不是曲率，是因为限速与半径的关系
 * （常值侧向加速度下 {@code v = sqrt(a·R)}）远比与曲率的关系平缓，同样的表长能把插值误差压低一个数量级。</p>
 *
 * <p>表本身不覆盖半径大于 {@link #TABLE_MAX_RADIUS} 的准直线段：那一档的限速已高于任何车速上限，
 * 速度剖面对它取 {@code min(nominal, ...)} 后不产生实际约束。</p>
 *
 * <p>线程：构造完成后所有字段只读，主线程与物理线程可并发查询。</p>
 */
public final class SpeedEnvelope {

    /** 曲率超过 {@code 1 / 满舵半径} 时的限速返回值：任何速度都不可行。 */
    public static final double INFEASIBLE = -1.0;

    /** 限速表的采样档数。 */
    private static final int TABLE_SIZE = 256;

    /** 限速表覆盖的最大半径（m）。更大的半径按此档取值，见类说明。 */
    private static final double TABLE_MAX_RADIUS = 500.0;

    /** 反解限速时向下扫描的起始车速（m/s）与步长（m/s）。 */
    private static final double SPEED_SCAN_MAX = 200.0;
    private static final double SPEED_SCAN_STEP = 0.05;

    /** 判定曲率超限时容许的相对误差。 */
    private static final double CURVATURE_EPSILON = 1.0e-9;

    private final double minSteeringRadius;
    private final DoubleUnaryOperator lateralAccelerationAt;
    /** 按半径升序的限速表，单调不减。 */
    private final double[] speedLimits;

    /**
     * 以满舵半径与侧向加速度曲线构造包络。
     *
     * @param minSteeringRadius 满舵几何半径（m），须为有限正数
     * @param lateralAccelerationAt 车速（m/s，非负）到侧向加速度（m/s²）的函数，定义域内须为有限正数
     * @throws IllegalArgumentException 半径或加速度曲线在采样点上非有限、非正
     */
    public SpeedEnvelope(double minSteeringRadius, DoubleUnaryOperator lateralAccelerationAt) {
        if (!Double.isFinite(minSteeringRadius) || minSteeringRadius <= 0.0) {
            throw new IllegalArgumentException("满舵半径必须是有限正数（m），实际为 " + minSteeringRadius);
        }
        if (lateralAccelerationAt == null) {
            throw new IllegalArgumentException("侧向加速度曲线不能为空");
        }
        this.minSteeringRadius = minSteeringRadius;
        this.lateralAccelerationAt = lateralAccelerationAt;
        this.speedLimits = buildSpeedLimits();
    }

    /**
     * 以常值侧向加速度构造包络，对应内容包只写一个数字的情形。
     *
     * @param minSteeringRadius 满舵几何半径（m），须为有限正数
     * @param lateralAcceleration 侧向加速度（m/s²），须为有限正数
     * @return 常值包络
     * @throws IllegalArgumentException 任一参数非有限或非正
     */
    public static SpeedEnvelope constant(double minSteeringRadius, double lateralAcceleration) {
        if (!Double.isFinite(lateralAcceleration) || lateralAcceleration <= 0.0) {
            throw new IllegalArgumentException("侧向加速度必须是有限正数（m/s²），实际为 " + lateralAcceleration);
        }
        return new SpeedEnvelope(minSteeringRadius, speed -> lateralAcceleration);
    }

    /**
     * 满舵几何半径。
     *
     * @return 半径（m），恒为正
     */
    public double minSteeringRadius() {
        return minSteeringRadius;
    }

    /**
     * 满舵半径对应的最大曲率。
     *
     * @return 曲率（1/m），大于此值的曲率任何速度都不可行
     */
    public double maxCurvature() {
        return 1.0 / minSteeringRadius;
    }

    /**
     * 查询某车速下的侧向加速度。
     *
     * @param speed 车速（m/s），负值按 0 处理；单位与内容包的 km/h 表不同，换算在构造包络处完成
     * @return 侧向加速度（m/s²）
     */
    public double lateralAccelerationAt(double speed) {
        return lateralAccelerationAt.applyAsDouble(Math.max(speed, 0.0));
    }

    /**
     * 查询某车速下的满舵半径。
     *
     * @param speed 车速（m/s），负值按 0 处理
     * @return 半径（m）：快车由侧向加速度限制（{@code v²/a}），慢车由几何下限兜底
     */
    public double radiusAtSpeed(double speed) {
        double v = Math.max(speed, 0.0);
        double acceleration = lateralAccelerationAt(v);
        if (!(acceleration > 0.0) || !Double.isFinite(acceleration)) {
            return minSteeringRadius;
        }
        return Math.max(v * v / acceleration, minSteeringRadius);
    }

    /**
     * 查询某车速下的满舵曲率。
     *
     * @param speed 车速（m/s），负值按 0 处理
     * @return 曲率（1/m），等于 {@code 1 / radiusAtSpeed(speed)}
     */
    public double curvatureAtSpeed(double speed) {
        return 1.0 / radiusAtSpeed(speed);
    }

    /**
     * 把曲率折算成归一化转向量，与车控同一个口径。
     *
     * @param curvature 期望曲率（1/m），正值为右转
     * @param speed 车速（m/s），负值按 0 处理
     * @return 归一化转向，绝对值超过 1 表示该曲率在此车速下不可达
     */
    public double normalizedSteering(double curvature, double speed) {
        return curvature * radiusAtSpeed(speed);
    }

    /**
     * 把归一化转向量折算回曲率。
     *
     * @param steering 归一化转向，正值为右打
     * @param speed 车速（m/s），负值按 0 处理
     * @return 曲率（1/m）
     */
    public double curvatureOfSteering(double steering, double speed) {
        return steering / radiusAtSpeed(speed);
    }

    /**
     * 判断某曲率是否存在可行车速。
     *
     * @param curvature 曲率（1/m），非负；0 表示直线，恒可行
     * @return 曲率不超过满舵半径对应的最大曲率时为 true
     */
    public boolean isFeasible(double curvature) {
        if (curvature < 0.0 || !Double.isFinite(curvature)) {
            throw new IllegalArgumentException("曲率必须是非负有限数（1/m），实际为 " + curvature);
        }
        return curvature <= maxCurvature() + CURVATURE_EPSILON;
    }

    /**
     * 反解某曲率下的最高可行车速。
     *
     * @param curvature 曲率（1/m），非负；0 表示直线
     * @return 最高车速（m/s）；曲率超过满舵能力时返回 {@link #INFEASIBLE}
     * @throws IllegalArgumentException 曲率为负或非有限
     */
    public double vMax(double curvature) {
        if (curvature < 0.0 || !Double.isFinite(curvature)) {
            throw new IllegalArgumentException("曲率必须是非负有限数（1/m），实际为 " + curvature);
        }
        if (curvature <= 1.0 / TABLE_MAX_RADIUS) {
            // 准直线：半径超出表的覆盖范围，取表顶档
            return speedLimits[TABLE_SIZE - 1];
        }
        double radius = 1.0 / curvature;
        if (radius < minSteeringRadius) {
            return INFEASIBLE;
        }
        double position = (radius - minSteeringRadius) / (TABLE_MAX_RADIUS - minSteeringRadius) * (TABLE_SIZE - 1);
        int index = (int) Math.floor(position);
        if (index >= TABLE_SIZE - 1) {
            return speedLimits[TABLE_SIZE - 1];
        }
        double fraction = position - index;
        return speedLimits[index] + (speedLimits[index + 1] - speedLimits[index]) * fraction;
    }

    /**
     * 把驾驶余量折进曲率后反解限速，即 {@code vMax(curvature / margin)}。
     *
     * <p>余量放大曲率，等价于只使用这一比例的可用侧向加速度：常值加速度下解出的车速满足
     * {@code curvature · R(v) = margin}。几何下限主导的紧弯里这条恒等式不成立，
     * 那一档由几何而非附着限制，慢速通过时与余量无关。</p>
     *
     * @param curvature 曲率（1/m），非负
     * @param margin 驾驶余量，取值范围 (0, 1]
     * @return 限速（m/s）；曲率放大后仍超过满舵能力时返回 {@link #INFEASIBLE}
     * @throws IllegalArgumentException 余量不在 (0, 1] 内
     */
    public double speedLimitWithin(double curvature, double margin) {
        if (!(margin > 0.0) || margin > 1.0) {
            throw new IllegalArgumentException("驾驶余量必须在 (0, 1] 内，实际为 " + margin);
        }
        return vMax(curvature / margin);
    }

    private double[] buildSpeedLimits() {
        double[] limits = new double[TABLE_SIZE];
        for (int i = 0; i < TABLE_SIZE; i++) {
            double radius = minSteeringRadius
                    + (TABLE_MAX_RADIUS - minSteeringRadius) * i / (TABLE_SIZE - 1);
            double limit = solveSpeedLimit(radius);
            if (i > 0 && limit < limits[i - 1]) {
                // 侧向加速度表非单调时逐点解算可能回落；抬高到前一点保证 vMax 随曲率单调不增
                limit = limits[i - 1];
            }
            limits[i] = limit;
        }
        return limits;
    }

    private double solveSpeedLimit(double radius) {
        for (double speed = SPEED_SCAN_MAX; speed > 0.0; speed -= SPEED_SCAN_STEP) {
            double acceleration = lateralAccelerationAt.applyAsDouble(speed);
            if (!Double.isFinite(acceleration) || acceleration <= 0.0) {
                throw new IllegalArgumentException("侧向加速度曲线在 " + speed + " m/s 处返回 " + acceleration);
            }
            if (speed * speed <= radius * acceleration) {
                return speed;
            }
        }
        return 0.0;
    }
}
