package io.github.sweetzonzi.machine_max.common.control.drive;

import java.util.Arrays;

/**
 * 制动减速度估计器：名义值加在线低分位估计。
 *
 * <p>车控包含非线性摩擦、ABS 与轮胎接触，没有可直接读取的减速度。本类只从车速序列反推：
 * 在“踩满刹车、车速够快、横向加速度不大”的样本上取 {@code Δv/Δt}，
 * 用一个两秒窗口的 20% 分位作为估计值。取低分位而不是均值，是因为碰撞尖峰落在高分位被截掉、
 * ABS 脉冲与路面颠簸被压平，估计偏保守——按保守值规划的制动距离偏长，最多提前刹，不会冲进弯道。</p>
 *
 * <p>碰撞本身不交给滤波器消化：{@code Δv/Δt} 超过 {@link #MAX_DECELERATION} 的样本直接丢弃，
 * 由上层状态机进恢复态、松油门、轻刹、重规划。</p>
 *
 * <p>线程：跟踪器在控制周期内串行调用，非线程安全。</p>
 */
public final class BrakingEstimator {

    /** 名义减速度相对 {@code a_lat(0)} 的比例：侧向附着通常高于纵向可用制动。 */
    public static final double NOMINAL_FACTOR = 0.8;

    /** 估计值的钳位下限（m/s²）。 */
    public static final double MIN_DECELERATION = 3.0;

    /** 估计值的钳位上限（m/s²）。 */
    public static final double MAX_DECELERATION = 9.0;

    /** 采样窗口长度（s）。 */
    public static final double WINDOW_SECONDS = 2.0;

    /** 进入估计所需的最少样本数，不足时退回名义值。 */
    public static final int MIN_SAMPLES = 10;

    /** 聚合用的分位数：越小越保守。 */
    public static final double QUANTILE = 0.2;

    /** 采样门控：制动量下限。 */
    public static final double SAMPLE_BRAKE_FLOOR = 0.8;

    /** 采样门控：车速下限（m/s），更低时 {@code Δv/Δt} 被量化噪声主导。 */
    public static final double SAMPLE_SPEED_FLOOR = 3.0;

    /** 采样门控：横向加速度上限（m/s²），超过说明在弯里，纵向减速度不再单由制动决定。 */
    public static final double SAMPLE_LATERAL_CEILING = 8.0;

    /** 有效样本的减速度下限（m/s²），更低说明只是在滑行。 */
    public static final double SAMPLE_DECELERATION_FLOOR = 1.0;

    /** 环形缓冲容量，按 20 Hz × 2 s 留一倍余量。 */
    private static final int CAPACITY = 64;

    private final double nominal;

    private final double[] sampleTimes = new double[CAPACITY];
    private final double[] sampleDecelerations = new double[CAPACITY];
    /** 分位计算用的临时数组，容量与环形缓冲一致。 */
    private final double[] scratch = new double[CAPACITY];

    private int head;
    private int size;
    private double clock;
    private double previousSpeed;
    private boolean hasPrevious;

    /**
     * 以车控包络构造估计器，名义减速度取 {@code 0.8 · a_lat(0)} 并钳位到估计区间。
     *
     * @param envelope 车控包络，提供 0 车速下的侧向加速度
     */
    public BrakingEstimator(SpeedEnvelope envelope) {
        this.nominal = nominalDeceleration(envelope);
    }

    /**
     * 由车控包络推导的名义减速度：{@code 0.8 · a_lat(0)} 钳位到估计区间。
     *
     * @param envelope 车控包络
     * @return 名义减速度（m/s²），在 [{@value #MIN_DECELERATION}, {@value #MAX_DECELERATION}] 内
     */
    public static double nominalDeceleration(SpeedEnvelope envelope) {
        return clamp(NOMINAL_FACTOR * envelope.lateralAccelerationAt(0.0));
    }

    /**
     * 名义减速度。
     *
     * @return 制动减速度（m/s²），在 [{@value #MIN_DECELERATION}, {@value #MAX_DECELERATION}] 内
     */
    public double nominal() {
        return nominal;
    }

    /**
     * 用本拍车速喂入一个样本；不满足门控的拍只推进时钟。
     *
     * @param speed 本拍车速（m/s），须为有限数
     * @param dt 距上一拍的时间（s），须为有限正数
     * @param brake 本拍制动踏板，取值范围 [0, 1]
     * @param lateralAcceleration 本拍横向加速度（m/s²），取绝对值参与门控
     * @throws IllegalArgumentException 车速或时间步非有限，或时间步非正
     */
    public void observe(double speed, double dt, double brake, double lateralAcceleration) {
        if (!Double.isFinite(speed)) {
            throw new IllegalArgumentException("车速必须是有限数（m/s），实际为 " + speed);
        }
        if (!Double.isFinite(dt) || dt <= 0.0) {
            throw new IllegalArgumentException("时间步必须是有限正数（s），实际为 " + dt);
        }
        clock += dt;
        if (!hasPrevious) {
            previousSpeed = speed;
            hasPrevious = true;
            return;
        }
        double deceleration = (previousSpeed - speed) / dt;
        previousSpeed = speed;
        if (brake <= SAMPLE_BRAKE_FLOOR
                || speed <= SAMPLE_SPEED_FLOOR
                || Math.abs(lateralAcceleration) >= SAMPLE_LATERAL_CEILING
                || !(deceleration >= SAMPLE_DECELERATION_FLOOR)
                || deceleration > MAX_DECELERATION) {
            return;
        }
        sampleTimes[head] = clock;
        sampleDecelerations[head] = deceleration;
        head = (head + 1) % CAPACITY;
        if (size < CAPACITY) {
            size++;
        }
    }

    /**
     * 当前估计的可用减速度：样本不足时取名义值，否则取窗口内的低分位。
     *
     * @return 减速度（m/s²），已与名义值取小并钳位到 [{@value #MIN_DECELERATION}, {@value #MAX_DECELERATION}]
     */
    public double estimate() {
        int count = collectWindow();
        if (count < MIN_SAMPLES) {
            return nominal;
        }
        Arrays.sort(scratch, 0, count);
        int index = (int) Math.round(QUANTILE * (count - 1));
        return clamp(Math.min(nominal, scratch[index]));
    }

    /**
     * 规划用减速度：估计值乘以制动余量。
     *
     * @param brakingMargin 制动余量，取值范围 (0, 1]
     * @return 规划减速度（m/s²）
     * @throws IllegalArgumentException 余量不在 (0, 1] 内
     */
    public double planDeceleration(double brakingMargin) {
        if (!(brakingMargin > 0.0) || brakingMargin > 1.0) {
            throw new IllegalArgumentException("制动余量必须在 (0, 1] 内，实际为 " + brakingMargin);
        }
        return estimate() * brakingMargin;
    }

    /**
     * 清空窗口与历史车速；换参考、传送或重进恢复态时调用。
     */
    public void reset() {
        head = 0;
        size = 0;
        clock = 0.0;
        previousSpeed = 0.0;
        hasPrevious = false;
    }

    private int collectWindow() {
        double oldest = clock - WINDOW_SECONDS;
        int count = 0;
        for (int i = 0; i < size; i++) {
            int index = (head - 1 - i + CAPACITY * 2) % CAPACITY;
            if (sampleTimes[index] < oldest) {
                break;
            }
            scratch[count++] = sampleDecelerations[index];
        }
        return count;
    }

    private static double clamp(double value) {
        return Math.max(MIN_DECELERATION, Math.min(MAX_DECELERATION, value));
    }
}
