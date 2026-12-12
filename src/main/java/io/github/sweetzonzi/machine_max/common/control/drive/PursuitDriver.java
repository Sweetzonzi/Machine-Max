package io.github.sweetzonzi.machine_max.common.control.drive;

import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 追击制导：把“要去的那一点”折算成每拍的驾驶输入。
 *
 * <p>它与 {@link AutoDriver} 是同一层的两个适配器：{@code AutoDriver} 跟一条装好后不再变的参考，
 * 本类跟一个每拍都可能移动的目标点。做法是“直追线 + 定期重画”——参考永远是从车控的控制点出发、
 * 指向目标点的一条直线，每 {@value #REPLAN_INTERVAL} 秒重画一次。车头方向与目标方向之间的夹角交给
 * 跟踪器已有的航向误差反馈项去消：那一条的增益就是为“车偏离参考”设计的，这里只是把“偏离”的
 * 来源从横向误差换成航向误差。</p>
 *
 * <p>重画不重建跟踪器（{@link AutoDriver#retarget(ReferencePath)}），转向偏置、车速积分与横摆滤波
 * 因此跨重画延续；重画只是把参考的起点挪到车此刻的位置。目标点若换成“武器的开火距离里侧一点”，
 * 直线长度就等于到那个点还有多远，剖面的末端限速会把车一路收到停——这也是这套几何不需要单独写
 * 一条“减速接近”律的原因。</p>
 *
 * <p>三条限速取小：巡航值、转向需求折出来的车速（航向误差越大越慢）与剖面自身的限速。巡航值是
 * 内容包的 {@code drive.chase_speed}。模型侧不建模倒车：目标在正后方时要先转过去，本类不解这个
 * 问题，也不产生负油门。</p>
 *
 * <p>所有距离都按水平面算，{@code y} 不参与：驾驶是平面上的事。地面目标的水平距离与真实距离只差
 * 一点点；目标悬得足够高时水平距离已经进了停车带、真实距离却还在交战门外，车会停下来既不开火也不再
 * 接近——那种目标地面炮本来就够不着，不为此把几何改成三维。</p>
 *
 * <p>线程：主线程（20 tps），与 {@link PathTracker} 相同。状态非线程安全；两个静态几何方法是纯函数。</p>
 */
public final class PursuitDriver {

    /** 重画参考的周期（s）：目标在半秒内最多移动几米，再密也只是重复同一份几何。 */
    public static final double REPLAN_INTERVAL = 0.5;

    /** 参考的采样间距（m）：与驾驶环画路时同一个口径。 */
    private static final double SPACING = 1.0;

    /** 参考的最短长度（m）：位姿与目标点几乎重合时也要构得出一条参考。 */
    private static final double MIN_LENGTH = 2.0;

    /**
     * 制动距离之外额外留的长度（m）。
     *
     * <p>参考的速度剖面要求入口车速不超过 {@code s = 0} 处的限速，而直线段的 {@code s = 0} 限速是
     * {@code sqrt(2·a_plan·L)}。长度按“以入口车速正好停住”算出来时，浮点误差与离散采样会把它压到入口
     * 车速以下，构造器于是抛出“入场制动不可行”。留两米余量，可行性不再取决于最后一格采样。</p>
     */
    private static final double LENGTH_MARGIN = 2.0;

    /**
     * 静止起步时喂给剖面的最小入口车速（格/秒）。
     *
     * <p>剖面的 {@code s = 0} 限速就是入口车速，而跟踪器的制动包络从当前弧长开始取样：入口车速为 0 时
     * 这条式子把指令钉在 0 上，实际车速也是 0，车永远不动。给一个最小入口车速，剖面的第一拍就有正的
     * 限速。与驾驶环 {@code BasicAiSubsystem.beginAutopilot} 取同一个值。</p>
     */
    private static final double PULL_AWAY_SPEED = 1.0;

    /** 折转向限速时用来摊开航向误差的最短距离（m）：目标点太近时不让 {@code 1/距离} 发散。 */
    private static final double TURN_SPAN_MIN = 6.0;

    /** 停车容差占交战门的比例。 */
    public static final double STANDOFF_FRACTION = 0.1;

    /** 停车容差的下限（格）：近距离火器也要留出一点余量，否则车会贴到目标身上。 */
    public static final double MIN_STANDOFF_GAP = 2.0;

    /** 停车容差的上限（格）：远射程的型号不必为这 10% 多开几百米。 */
    public static final double MAX_STANDOFF_GAP = 10.0;

    /** 停车容差最多吃掉交战门的这一比例：配置把交战门写得很小时，容差不能把它整个吃掉。 */
    private static final double MAX_STANDOFF_SHARE = 0.5;

    private final SpeedEnvelope envelope;
    private final TrackingTuning tuning;
    private final double chaseSpeed;
    /** 规划制动减速度（m/s²）：启动与参考无关地把名义减速度折进制动余量，用于反解直线长度。 */
    private final double planDeceleration;

    /** 当前参考的适配器；{@code null} 表示还没跑第一拍。 */
    @Nullable
    private AutoDriver driver;
    /** 距上一次重画的时长（s）。 */
    private double sinceReplan;

    /**
     * 构造一个追击制导器。
     *
     * @param envelope 车控包络，非空
     * @param tuning 跟踪参数，两个余量取自内容包，其余为代码常量
     * @param chaseSpeed 巡航车速（m/s），须为有限正数
     * @throws IllegalArgumentException 巡航车速非有限或非正
     */
    public PursuitDriver(SpeedEnvelope envelope, TrackingTuning tuning, double chaseSpeed) {
        if (!Double.isFinite(chaseSpeed) || chaseSpeed <= 0.0) {
            throw new IllegalArgumentException("追击车速必须是有限正数（m/s），实际为 " + chaseSpeed);
        }
        this.envelope = envelope;
        this.tuning = tuning;
        this.chaseSpeed = chaseSpeed;
        this.planDeceleration = BrakingEstimator.nominalDeceleration(envelope) * tuning.brakingMargin();
    }

    /**
     * 主线程：推进一拍，必要时先重画参考。
     *
     * @param controlPoint 控制点的世界坐标（格），{@code y} 分量不参与计算
     * @param heading 车体航向（rad），从 +X 轴转向 +Z 轴为正
     * @param speed 控制点沿车身前向的速度（m/s），负值按 0 处理
     * @param goal 目标点，只取 {@code x}/{@code z}
     * @param dt 距上一拍的时间（s），须为有限正数
     * @return 本拍驾驶指令
     * @throws IllegalArgumentException 时间步非正，或位姿、车速含非有限数
     */
    public DriveCommand advance(Vec3 controlPoint, double heading, double speed, Vec3 goal, double dt) {
        double bearing = Math.atan2(goal.z - controlPoint.z, goal.x - controlPoint.x);
        double goalDistance = Math.hypot(goal.x - controlPoint.x, goal.z - controlPoint.z);
        if (driver == null || sinceReplan >= REPLAN_INTERVAL) {
            replan(controlPoint, heading, speed, bearing, goalDistance);
        }
        sinceReplan += dt;
        return driver.advance(controlPoint, heading, speed, dt).command();
    }

    /**
     * 主线程：丢掉参考与跟踪器历史，下一次 {@link #advance} 从当时的位姿重新起步。
     */
    public void reset() {
        driver = null;
        sinceReplan = 0.0;
    }

    /**
     * 主线程：读取最近一拍的跟踪输出。
     *
     * @return 最近一拍；还没跑过第一拍时为 {@code null}
     */
    @Nullable
    public TrackingSnapshot snapshot() {
        return driver == null ? null : driver.snapshot();
    }

    /**
     * 主线程：读取当前装着的参考。
     *
     * @return 参考；还没跑过第一拍时为 {@code null}
     */
    @Nullable
    public ReferencePath reference() {
        return driver == null ? null : driver.reference();
    }

    /**
     * 主线程：从当前车速刹停所需的距离（m）。
     *
     * <p>调用方用它决定“现在该开始收尾了”：目标点还在几十米外时不必踩刹，剩余距离进到这个数以内
     * 再交给刹停程序，车才会停在目标点附近而不是冲过去。</p>
     *
     * @param speed 车速（m/s），负值按 0 处理
     * @return 制动距离（m），按名义减速度乘制动余量算，非负
     */
    public double stoppingDistance(double speed) {
        double clamped = Math.max(speed, 0.0);
        return clamped * clamped / (2.0 * planDeceleration);
    }

    /**
     * 主线程：由交战门算停车点相对目标的距离（格）。
     *
     * <p>容差取交战门的 {@value #STANDOFF_FRACTION}，夹在
     * [{@value #MIN_STANDOFF_GAP}, {@value #MAX_STANDOFF_GAP}] 格之间，并且最多吃掉交战门的一半——
     * 交战门写得很小时，容差不能把“停在哪里”推到目标另一侧。</p>
     *
     * @param engageRange 交战门（格），须为有限正数
     * @return 停车点与目标的距离（格），落在 {@code (0, engageRange)}
     */
    public static double standoffDistance(double engageRange) {
        double gap = Math.max(engageRange * STANDOFF_FRACTION, MIN_STANDOFF_GAP);
        gap = Math.min(gap, MAX_STANDOFF_GAP);
        gap = Math.min(gap, engageRange * MAX_STANDOFF_SHARE);
        return engageRange - gap;
    }

    /**
     * 主线程：在“目标 → 车”的方向上、距目标 {@code standoff} 处取停车点。
     *
     * <p>这个点永远落在车与目标的连线上，因此“开向它”与“开向目标”是同一个方向，不会因为目标绕到
     * 身后而解到目标另一侧。车与目标重合时退化为目标本身。</p>
     *
     * @param from 车控控制点的世界坐标（格）
     * @param target 目标的世界坐标（格）
     * @param standoff 停车点与目标的距离（格），非负
     * @return 停车点，{@code y} 为 0
     */
    public static Vec3 goalPoint(Vec3 from, Vec3 target, double standoff) {
        double dx = from.x - target.x;
        double dz = from.z - target.z;
        double distance = Math.hypot(dx, dz);
        if (distance < 1.0e-6) return new Vec3(target.x, 0.0, target.z);
        return new Vec3(target.x + dx / distance * standoff, 0.0, target.z + dz / distance * standoff);
    }

    /**
     * 主线程：按当前航向误差与剩余距离重画一条直追线。
     *
     * <p>名义车速取“巡航值与转向需求折出的车速的较小者”。入口车速按它收口而不是取实际车速：
     * 剖面在 {@code s = 0} 处的限速就是入口车速，若把它抬到实际车速，每一次重画都会把上一拍的
     * 车速当成新的上限——车速环那一点点超调会被逐次固化成“允许更快”，几十秒后就跑出巡航值了。
     * 按名义值收口则相反：实际车速超过巡航值时剖面第一拍就低于实际车速，车速环自己刹回来。</p>
     *
     * <p>直线长度按实际车速的制动距离兜底，因此剖面末端的减速对已经在跑的车同样可行。</p>
     *
     * @param point 控制点
     * @param heading 车体航向（rad）
     * @param speed 当前车速（m/s）
     * @param bearing 从控制点指向目标点的方位角（rad）
     * @param goalDistance 到目标点的直线距离（m）
     */
    private void replan(Vec3 point, double heading, double speed, double bearing, double goalDistance) {
        double nominal = Math.max(PULL_AWAY_SPEED,
                Math.min(chaseSpeed, turnSpeedCap(bearing - heading, goalDistance)));
        double entrySpeed = Math.min(Math.max(speed, PULL_AWAY_SPEED), nominal);
        double length = Math.max(MIN_LENGTH,
                Math.max(goalDistance, stoppingDistance(Math.max(speed, entrySpeed)) + LENGTH_MARGIN));
        ReferencePath next = ReferencePath.builder(SPACING)
                .startAt(point.x, point.z, bearing)
                .line(length)
                .build(nominal, entrySpeed, envelope, tuning);
        if (driver == null) {
            driver = new AutoDriver(next, envelope, tuning);
        } else {
            driver.retarget(next);
        }
        sinceReplan = 0.0;
    }

    /**
     * 主线程：按“还要转多少弯”折出允许的车速。
     *
     * <p>把航向误差摊到剩余距离上得到需要的曲率，再按过弯余量反解限速：正对着目标时没有约束，
     * 目标点在近处且车头偏得厉害时降到满舵可承受的量级。曲率先夹到满舵能力的余量以内，
     * 否则 {@link SpeedEnvelope#speedLimitWithin} 会返回 {@link SpeedEnvelope#INFEASIBLE}。</p>
     *
     * @param headingError 车头方向与目标方向的夹角（rad），未归一化
     * @param goalDistance 到目标点的直线距离（m）
     * @return 允许车速（m/s），恒为正
     */
    private double turnSpeedCap(double headingError, double goalDistance) {
        double needed = Math.abs(ReferencePath.wrapAngle(headingError)) / Math.max(goalDistance, TURN_SPAN_MIN);
        double feasible = Math.min(needed, envelope.maxCurvature() * tuning.corneringMargin());
        return envelope.speedLimitWithin(feasible, tuning.corneringMargin());
    }
}
