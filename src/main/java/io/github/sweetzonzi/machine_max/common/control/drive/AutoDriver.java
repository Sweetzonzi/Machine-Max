package io.github.sweetzonzi.machine_max.common.control.drive;

import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import net.minecraft.world.phys.Vec3;

/**
 * 自动驾驶的一拍适配：把控制点的位姿喂给跟踪器，并把跑出来的指令装成车控读的移动输入。
 *
 * <p>它是跟踪器与载具之间的接缝：跟踪器只认 {@code (位置, 航向, 车速, dt)}，载具侧只认
 * {@link DriveCommand} 与 {@link MoveInputSignal}，两边都不认识对方的类型。参考与包络在构造时定死，
 * 换参考就是换一个适配实例——跟踪器的转向偏置、车速积分与上一拍航向随新实例一起归零，上一条参考
 * 学到的偏置不会被带进下一条（换参考时留着旧偏置，第一拍就会朝与参考无关的方向打一把舵）。</p>
 *
 * <p>“跑完了”按投影弧长判定，留半米余量：最后半米里参考的切线与车头方向的夹角由几何决定，
 * 再修正反而会在终点前甩一下方向，收尾交给车控的制动。</p>
 *
 * <p>线程：主线程（20 tps），与 {@link PathTracker} 相同。状态非线程安全；{@link #signalOf} 是纯函数。</p>
 */
public final class AutoDriver {

    /** 判定跑完参考的弧长余量（m）。 */
    private static final double FINISH_TOLERANCE = 0.5;

    /** 移动输入数组长度：三个平移分量在前，三个旋转分量在后，与玩家输入缓存同形。 */
    private static final int AXIS_COUNT = 6;

    /** 纵向分量在数组里的下标：平移轴的 z。 */
    private static final int LONGITUDINAL = 2;

    /** 转向分量在数组里的下标：绕 y 轴的旋转。 */
    private static final int STEER = 4;

    /** 满量程：车控按 {@code 字节 / 100} 还原成 [-1, 1]。 */
    private static final int FULL_SCALE = 100;

    private final PathTracker tracker;
    /** 最近一拍输出；{@code null} 表示还没跑过第一拍。 */
    private TrackingSnapshot last;

    /**
     * 为一条参考建一个适配实例，跟踪器随之初始化并清空全部历史状态。
     *
     * @param reference 已带速度剖面的参考，非空
     * @param envelope 车控包络，非空
     * @param tuning 跟踪参数，非空
     */
    public AutoDriver(ReferencePath reference, SpeedEnvelope envelope, TrackingTuning tuning) {
        this.tracker = new PathTracker(reference, envelope, tuning);
    }

    /**
     * 主线程：换一条参考，保留跟踪器已经学到的历史。
     *
     * <p>用在同一次接管里参考被重画的情形（追击制导的定期重画）：车没换、位姿与车速连续，
     * 转向偏置与车速积分因此不该清零。最近一拍输出随之作废——它挂在旧参考的弧长上，
     * 新参考要跑一拍才有读数。</p>
     *
     * @param next 新的参考，起点应当是车辆此刻的控制点，非空
     */
    public void retarget(ReferencePath next) {
        tracker.retarget(next);
        last = null;
    }

    /**
     * 推进一拍。
     *
     * @param controlPoint 控制点的世界坐标（格），{@code y} 分量不参与计算
     * @param heading 车体航向（rad），从 +X 轴转向 +Z 轴为正
     * @param speed 控制点沿车身前向的有符号速度（m/s）：前进为正，倒车为负
     * @param dt 距上一拍的时间（s），须为有限正数
     * @return 本拍输出，含驾驶指令与全部中间量
     * @throws IllegalArgumentException 时间步非正，或位姿、车速含非有限数
     */
    public TrackingSnapshot advance(Vec3 controlPoint, double heading, double speed, double dt) {
        last = tracker.update(controlPoint, heading, speed, dt);
        return last;
    }

    /**
     * 查询参考是否已经跑完。
     *
     * @return 投影弧长进入最后 {@value #FINISH_TOLERANCE} 米以内时为 {@code true}；还没跑过第一拍时为
     *         {@code false}
     */
    public boolean finished() {
        return finished(FINISH_TOLERANCE);
    }

    /**
     * 按自定义弧长余量查询参考是否已经跑完。
     *
     * <p>多段停靠与换向点收尾（末端已带低速/零速剖面）可使用更小的余量，减少低速提前刹停留下的位置残差。</p>
     *
     * @param tolerance 距参考终点的弧长余量（m），非负
     * @return 投影弧长进入最后 {@code tolerance} 米以内时为 {@code true}；还没跑过第一拍时为 {@code false}
     */
    public boolean finished(double tolerance) {
        return last != null && last.progress() >= tracker.reference().length() - Math.max(tolerance, 0.0);
    }

    /**
     * 读取最近一拍的输出。
     *
     * <p>调用方要画叠层或打印读数时读它，不要自己再存一份：同一拍的数据只该有一个所有者。</p>
     *
     * @return 最近一拍的输出；{@link #advance} 还没跑过时为 {@code null}
     */
    public TrackingSnapshot snapshot() {
        return last;
    }

    /**
     * 由车身前向向量求本包约定的航向。
     *
     * <p>参考与跟踪器都按「{@code 0} 指向 +X，向 +Z 方向转动为正」计角，因此航向是
     * {@code atan2(前向 z, 前向 x)}。车身局部前向是 {@code -z}（局部线速度取负号才是前进），
     * 所以前向向量必须先转到世界系再喂进来——直接把局部 {@code -z} 的常数角度当成航向，
     * 车一转就全错。</p>
     *
     * <p>纯函数。</p>
     *
     * @param forwardX 车身前向在世界系里的 x 分量
     * @param forwardZ 车身前向在世界系里的 z 分量
     * @return 航向（rad），落在 {@code (-π, π]}；两个分量都是零（位姿尚未就绪）时为 0
     */
    public static double headingOf(double forwardX, double forwardZ) {
        if (forwardX == 0.0 && forwardZ == 0.0) return 0.0;
        return Math.atan2(forwardZ, forwardX);
    }

    /**
     * 清空跟踪器历史，保留参考：重进恢复态、传送、玩家让位后再接管时调用。
     */
    public void reset() {
        tracker.reset();
        last = null;
    }

    /**
     * 读取本实例当前跟随的参考。
     *
     * @return 最近一次构造或 {@link #retarget(ReferencePath)} 装上的参考
     */
    public ReferencePath reference() {
        return tracker.reference();
    }

    /**
     * 把一拍驾驶指令装成车控读的移动输入。
     *
     * <p>字节形状由车控的读法定义：{@code [2]} 是带符号的纵向分量，{@code [4]} 是转向，
     * {@code moveInputConflict[2]} 是制动，三者都以 {@value #FULL_SCALE} 为满量程。制动单列一格而不是
     * 写进纵向分量的负半轴，因为车控对“负油门”与“踩刹车”的处理不同——前者是倒车请求，后者才是减速。</p>
     *
     * <p>转向的符号在这里翻一次，两侧的口径不同：{@link DriveCommand#steer()} 与整个
     * {@code common.control.drive} 包一样按「正值为右打」，而车控的转向输入按「正值为左打」
     * （左转键加正步、漂移环拿 {@code 实际转向 × 最大横摆角速度} 当横摆角速度的目标值，正号都指向左）。
     * 翻在这一层而不是跟踪器里，是因为跟踪律的曲率、航向误差与横向误差全部右正，翻进那三项会让
     * 整个包内部先自相矛盾。</p>
     *
     * <p>纯函数，与实例状态无关：同一份指令在任何时刻装出来的字节相同。</p>
     *
     * @param command 本拍驾驶指令，非空
     * @return 投给 {@code autopilot_move} 频道的移动输入
     */
    public static MoveInputSignal signalOf(DriveCommand command) {
        byte[] input = new byte[AXIS_COUNT];
        byte[] conflict = new byte[AXIS_COUNT];
        input[LONGITUDINAL] = percent(command.throttle());
        input[STEER] = percent(-command.steer());
        conflict[LONGITUDINAL] = percent(command.brake());
        return new MoveInputSignal(input, conflict);
    }

    /**
     * 把 [-1, 1] 的归一化量换算成满量程 {@value #FULL_SCALE} 的字节。
     *
     * @param value 归一化量，{@link DriveCommand} 已保证在 [-1, 1] 内
     * @return 四舍五入后的字节
     */
    private static byte percent(double value) {
        return (byte) Math.round(value * FULL_SCALE);
    }
}
