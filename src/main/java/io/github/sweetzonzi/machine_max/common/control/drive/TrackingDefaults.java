package io.github.sweetzonzi.machine_max.common.control.drive;

/**
 * 跟踪律的代码常量。
 *
 * <p>这里的数值不进内容包：作者无法验证 {@code response_time} 一类量对不对，配错的表现是高速画龙或弯道切内角，
 * 归因成本高；十三个内容包各存一份还会放大 schema 与副本维护面。调参走开发命令，验证后回写常量。
 * 内容包只碰 {@link TrackingTuning#corneringMargin()} 与 {@link TrackingTuning#brakingMargin()} 两个余量，
 * 它们由 AI 子系统的静态属性提供。</p>
 *
 * <p>线程：全部是 {@code static final} 常量，任意线程可读。</p>
 */
public final class TrackingDefaults {

    /** 横向闭环的时间常数（s）：误差收敛到零的速度由它决定，越小越激进。 */
    public static final double RESPONSE_TIME = 0.5;

    /**
     * 横向闭环的标称阻尼比。
     *
     * <p>它不是闭环的最终阻尼：横摆角速度阻尼项在运动学自行车上等价于给横向加速度加一项
     * {@code −counter_steer·ė}，因此闭环实际阻尼是 {@code DAMPING / sqrt(1 + COUNTER_STEER)}
     * （见 {@link PathTracker} 的推导）。取 1.0 与 0.8 的阻尼权重合成约 0.745，闭环超调在 1% 量级；
     * 按 0.75 配这一项会得到 0.56 的有效阻尼，1 格阶跃超调约 16%。</p>
     */
    public static final double DAMPING = 1.0;

    /** 横摆角速度阻尼的权重：抑制打滑与侧风推动车头，越大越不甩尾。 */
    public static final double COUNTER_STEER = 0.8;

    /** 横向误差对转向偏置的积分速率（1/s）：吸收横坡、转向零偏与模型误差。 */
    public static final double STEER_TRIM_RATE = 0.02;

    /** 转向偏置的限幅（归一化转向）：防止长期单侧误差把它积到满舵。 */
    public static final double TRIM_LIMIT = 0.15;

    /** 前馈的预览时间（s）：按当前车速向前取样参考，补偿执行器与转向响应滞后。 */
    public static final double PREVIEW_TIME = 0.35;

    /**
     * 阻尼项里横摆角速度误差的一阶滤波时间常数（s）。
     *
     * <p>误差是 {@code ψ̇ − v·κ_ref}，两端都带噪声：参考曲率在段边界跳变（直线接圆弧、规划器换动作），
     * {@code ψ̇} 由相邻两拍航向差分而来，20 Hz 下会把转向执行器的一拍滞后放大成隔拍抖动。
     * 曲率从 0 跳到 0.05 1/m 时，未经滤波的阻尼项单独就要 {@code 0.8 × 0.05 = 0.04 1/m}，
     * 比前馈本身还大，表现为进弯一瞬间的转向冲击与出弯的低频摆动。</p>
     *
     * <p>滤波只摊平瞬态，稳态值不变，因此不引入稳态误差；打滑与侧风的横摆角速度偏差是持续量，
     * 也不受影响。</p>
     */
    public static final double YAW_RATE_FILTER = 0.12;

    /** 车速误差的比例增益（归一化油门 / (m/s)）。 */
    public static final double SPEED_KP = 0.5;

    /** 车速误差的积分增益（归一化油门 / (m/s·s)）。 */
    public static final double SPEED_KI = 0.15;

    /** 车速误差的积分带（m/s）：误差超此范围时停止积分，避免减速与再加速之间的积分饱和。 */
    public static final double SPEED_INTEGRAL_BAND = 1.5;

    /** 速度积分器的限幅（m/s·s）：乘上 {@link #SPEED_KI} 后覆盖整个归一化油门量程。 */
    public static final double SPEED_INTEGRAL_LIMIT = 2.0;

    /** 横向控制的最低计算车速（m/s）：低于此速度时增益按此值折算，避免 {@code 1/v²} 发散。 */
    public static final double MIN_CONTROL_SPEED = 0.5;

    /** 速度剖面前向加速段的加速度（m/s²）：参考生成方用它把入口车速推到限速。 */
    public static final double PROFILE_ACCELERATION = 2.0;

    private TrackingDefaults() {
    }
}
