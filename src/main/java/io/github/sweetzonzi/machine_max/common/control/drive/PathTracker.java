package io.github.sweetzonzi.machine_max.common.control.drive;

import net.minecraft.world.phys.Vec3;

/**
 * 横向跟踪器：把一拍位姿与参考折算成驾驶输入。
 *
 * <p>入口只有一个值元组：位置、航向、车速、时间步。位置与车速都取<b>控制点</b>：运动学模型里
 * {@code ė = v·θ_e} 只对横向速度为零的那个点成立，常规前转向车上它就是后轴中点。车控把它的转向中心
 * 换算到世界坐标后喂进来（{@code CarControllerSubsystem#computedSteeringCenter}，与阿克曼转角绕的是同一个点）。
 * 喂质心会让横向误差带上“该点到质心距离 × 航向误差”量级的偏置，表现为弯道切内角。</p>
 *
 * <p>车速是同一个点的前向分量，不是质心的速度大小。刚体上一点的速度等于原点速度加 {@code ω × r}，
 * 平面横摆下这一项落在横向上，沿纵轴因此各点前向速度相同：{@code -vz} 直接就是控制点的前向速度，
 * 轴距不进这个换算；能改变它的只有横向偏移 {@code ω_y·x} 与高度差 {@code −ω_x·y}。</p>
 *
 * <p>一拍的计算顺序：投影求横向与航向误差 → 曲线限速 → 制动包络 → 前馈、反馈、阻尼三项曲率合成 →
 * 折算成归一化转向并限幅 → 车速环给出纵向需求，按符号拆成油门与制动两轴。符号全部右正，
 * 见 {@link #update} 的注释。</p>
 *
 * <p>线程：主线程（20 tps）。状态是上一拍的航向、转向偏置与车速积分，非线程安全。</p>
 */
public final class PathTracker {

    /** 制动包络的第一个采样距离（m），其后按倍增展开。 */
    private static final double HORIZON_BASE = 2.0;

    /** 制动包络的采样点数上限，防御异常输入导致的死循环。 */
    private static final int HORIZON_STEPS = 16;

    /** 判定转向贴限的阈值。 */
    private static final double SATURATION_THRESHOLD = 0.999;

    /** 反向滑行门限（m/s）：车速与参考方向相反且超过此值时先踩刹，不输出反方向油门。 */
    private static final double OPPOSITE_SPEED_TOLERANCE = 0.1;

    private ReferencePath reference;
    private final SpeedEnvelope envelope;
    private final TrackingTuning tuning;
    private final BrakingEstimator brakingEstimator;

    private double trim;
    private double speedIntegral;
    private double previousHeading;
    private boolean hasPreviousHeading;
    /** 上一拍投影到的弧长（m），传给 {@link ReferencePath#project} 消解等距分支，见那里的说明。 */
    private double previousProgress;
    /** 阻尼项用的横摆角速度误差（rad/s），一阶滤波后使用，见 {@link TrackingDefaults#YAW_RATE_FILTER}。 */
    private double yawRateErrorFiltered;

    /**
     * 构造跟踪器。
     *
     * @param reference 带速度剖面的参考
     * @param envelope 车控包络
     * @param tuning 跟踪参数
     */
    public PathTracker(ReferencePath reference, SpeedEnvelope envelope, TrackingTuning tuning) {
        this.reference = reference;
        this.envelope = envelope;
        this.tuning = tuning;
        this.brakingEstimator = new BrakingEstimator(envelope);
    }

    /**
     * 推进一拍。
     *
     * <p>符号约定与参考一致，全部右正：横向误差 {@code e = d · r}（{@code d} 为车到垂足的位移，
     * 右向量 {@code r = (−sin θ_ref, cos θ_ref)}），航向误差 {@code θ_e = wrap(θ_veh − θ_ref)}，
     * 曲率与转向正值为右。三组量同号之后，反馈项只需要“往反方向修”。</p>
     *
     * <p>后轴自行车模型下误差动态与曲率只差一个车速因子：{@code ė = v·θ_e}、
     * {@code ë = v²·(κ_veh − κ_ref)}。因此控制律在曲率域叠加：
     * {@code κ_fb = −(ω_n²/v²)·e − (2ζω_n/v)·θ_e}，其中 {@code ω_n = 1/response_time}。
     * 这一项闭环后得到 {@code ë + 2ζω_n·ė + ω_n²·e = 0}，超调只由阻尼比决定。</p>
     *
     * <p>阻尼项用实测横摆角速度而不是几何航向差 {@code θ_e/Δt}：打滑、侧风、单侧悬空推动车头时，
     * 横摆角速度比横向误差早一拍出现，这一项是抗扰主力。</p>
     *
     * <p>这一项在运动学自行车上等价于给横向加速度加了一项惯性：直线参考下 {@code ψ̇ = ë/v}，
     * 于是 {@code ë = −ω²e − 2ζω·ė − c·ë}，闭环实际阻尼是 {@code ζ/√(1+c)} 而不是 {@code ζ}。
     * 标称阻尼比因此按 {@link TrackingDefaults#DAMPING} 取 1.0 与权重 0.8 合成约 0.745。
     * 它的输入（横摆角速度误差）经过一阶滤波：参考曲率在段边界跳变、{@code ψ̇} 是逐拍差分，
     * 不滤波会把两种尖峰放大成一次转向冲击。</p>
     *
     * @param position 控制点的世界坐标（格），{@code y} 分量不参与计算
     * @param heading 车体航向（rad），从 +X 轴转向 +Z 轴为正
     * @param speed 控制点沿车身前向的有符号速度（m/s）：前进为正，倒车为负
     * @param dt 距上一拍的时间（s），须为有限正数
     * @return 本拍驾驶指令与全部中间量
     * @throws IllegalArgumentException 时间步非正，或位姿、车速含非有限数
     */
    public TrackingSnapshot update(Vec3 position, double heading, double speed, double dt) {
        if (!Double.isFinite(dt) || dt <= 0.0) {
            throw new IllegalArgumentException("时间步必须是有限正数（s），实际为 " + dt);
        }
        if (!Double.isFinite(position.x) || !Double.isFinite(position.z) || !Double.isFinite(heading)) {
            throw new IllegalArgumentException("位姿必须是有限数：position = " + position + ", heading = " + heading);
        }
        if (!Double.isFinite(speed)) {
            throw new IllegalArgumentException("车速必须是有限数（m/s），实际为 " + speed);
        }
        // d = +1 前进，d = -1 倒车：
        // 运动学满足 ė = d·v_s·θ_e，ë = v_s²·(κ_w - κ_ref)（d² = 1），
        // 故横向误差反馈与偏置积分同号，航向误差反馈与横摆阻尼按 d 翻号。
        double direction = reference.isReverse() ? -1.0 : 1.0;
        double signedTravelSpeed = direction * speed;
        double currentSpeed = Math.max(signedTravelSpeed, 0.0);
        double yawRate = hasPreviousHeading
                ? ReferencePath.wrapAngle(heading - previousHeading) / dt
                : 0.0;
        previousHeading = heading;
        hasPreviousHeading = true;

        ReferencePath.Projection projection = reference.project(position.x, position.z, previousProgress);
        ReferencePath.ReferencePoint foot = projection.point();
        previousProgress = foot.s();
        double lateralError = projection.lateralError();
        double headingError = ReferencePath.wrapAngle(heading - foot.heading());
        double controlSpeed = Math.max(currentSpeed, TrackingDefaults.MIN_CONTROL_SPEED);
        ReferencePath.ReferencePoint preview =
                reference.sampleAt(foot.s() + controlSpeed * tuning.previewTime());

        double planDeceleration = brakingEstimator.planDeceleration(tuning.brakingMargin());
        double speedLimit = speedCommand(foot.s(), preview, controlSpeed, planDeceleration);

        double omega = 1.0 / tuning.responseTime();
        double feedbackGain = omega * omega / (controlSpeed * controlSpeed);
        double headingGain = 2.0 * tuning.damping() * omega / controlSpeed;
        double curvatureFeedback = -feedbackGain * lateralError - direction * headingGain * headingError;

        double curvatureFeedForward = preview.curvature();
        double yawRateError = yawRate - direction * controlSpeed * foot.curvature();
        yawRateErrorFiltered += (yawRateError - yawRateErrorFiltered)
                * Math.min(1.0, dt / (TrackingDefaults.YAW_RATE_FILTER + dt));
        double curvatureDamping = -direction * tuning.counterSteer() * yawRateErrorFiltered / controlSpeed;

        trim -= tuning.steerTrimRate() * lateralError * dt;
        trim = Math.max(-TrackingDefaults.TRIM_LIMIT, Math.min(TrackingDefaults.TRIM_LIMIT, trim));

        double steer = clampToUnit(
                (curvatureFeedForward + curvatureFeedback + curvatureDamping)
                        * envelope.radiusAtSpeed(controlSpeed) + trim);

        DriveCommand command;
        if (signedTravelSpeed < -OPPOSITE_SPEED_TOLERANCE) {
            // 仍在朝参考的反方向滑动：先踩脚刹停住，不挂反方向油门（避免触发车控的反向裁剪或积分饱和）
            double brake = clampToUnit(tuning.speedKp() * (-signedTravelSpeed));
            command = new DriveCommand(steer, 0.0, Math.max(brake, 0.25));
        } else {
            double speedError = speedLimit - currentSpeed;
            double rawLongitudinal = tuning.speedKp() * speedError + tuning.speedKi() * speedIntegral;
            integrateSpeed(speedError, rawLongitudinal, dt);
            double longitudinal = clampToUnit(rawLongitudinal);
            double throttle = longitudinal > 0.0 ? direction * longitudinal : 0.0;
            double brake = longitudinal < 0.0 ? -longitudinal : 0.0;
            command = new DriveCommand(steer, throttle, brake);
        }

        brakingEstimator.observe(currentSpeed, dt, command.brake(),
                currentSpeed * currentSpeed * Math.abs(foot.curvature()));

        return new TrackingSnapshot(
                command,
                foot.s(),
                lateralError,
                headingError,
                foot.curvature(),
                curvatureFeedForward,
                curvatureFeedback,
                curvatureDamping,
                steer,
                trim,
                speedLimit,
                currentSpeed,
                planDeceleration,
                Math.abs(steer) >= SATURATION_THRESHOLD);
    }

    /**
     * 主线程：换一条参考，保留本拍之前学到的状态。
     *
     * <p>与 {@link #reset()} 的差别在于车有没有换：{@code reset()} 用在传送、重进恢复态这类
     * 位姿与车速都不连续的时刻，历史必须整体丢弃；本方法用在同一次接管里参考被重画（追击制导的定期
     * 重画）时——车还是那一辆，位姿与航向连续，因此转向偏置、车速积分、上一拍航向、横摆滤波与制动
     * 窗口全部保留。整份丢掉等于每重画一次就把控制器重启一次：积分项永远攒不起来，阻尼项在重启后的
     * 头两拍为零。</p>
     *
     * <p>投影先验归零：新参考的起点应当就是车辆此刻的控制点，弧长 0 才是它该在的位置；留在上一条参考
     * 的弧长上会让等距分支解到新参考的终点一侧。</p>
     *
     * @param next 新的参考，起点应当是车辆此刻的控制点，非空
     */
    public void retarget(ReferencePath next) {
        this.reference = next;
        this.previousProgress = 0.0;
    }

    /**
     * 清空本拍之前的状态：转向偏置、车速积分、上一拍航向、投影先验与制动窗口。
     *
     * <p>换参考、传送、重进恢复态时调用。上一拍航向必须清掉，否则换参考那一拍的横摆角速度
     * 会拿旧航向当当前角速度，阻尼项会给出一次满舵偏置；投影先验回到入口，因为新参考的起点就是
     * 车辆当时的位置，留在上一条参考的弧长上会让接缝处的等距分支解到终点一侧。</p>
     */
    public void reset() {
        trim = 0.0;
        speedIntegral = 0.0;
        previousHeading = 0.0;
        hasPreviousHeading = false;
        previousProgress = 0.0;
        yawRateErrorFiltered = 0.0;
        brakingEstimator.reset();
    }

    /**
     * 跟踪参数。
     *
     * @return 构造时传入的参数
     */
    public TrackingTuning tuning() {
        return tuning;
    }

    /**
     * 车控包络。
     *
     * @return 构造时传入的包络
     */
    public SpeedEnvelope envelope() {
        return envelope;
    }

    /**
     * 参考轨迹。
     *
     * @return 构造时传入的参考
     */
    public ReferencePath reference() {
        return reference;
    }

    /**
     * 本拍车速指令：剖面预览值、曲率物理上限与制动包络三者取小。
     *
     * <p>剖面值已含过弯余量，曲率物理上限是兜底——参考方只给名义车速（直线追击）时限速依然成立。
     * 制动包络把“前方 L 米处的限速”折算成“此刻允许的车速”{@code sqrt(v_L² + 2·a_plan·L)}，
     * 因此在线估计的减速度一旦变差，制动点会自动提前。</p>
     */
    private double speedCommand(double footS, ReferencePath.ReferencePoint preview,
                                double controlSpeed, double planDeceleration) {
        double limit = Math.min(preview.speedLimit(), envelope.vMax(Math.abs(preview.curvature())));
        double horizon = brakingLimitedSpeed(footS, controlSpeed, planDeceleration);
        return Math.min(limit, horizon);
    }

    /**
     * 沿参考向前扫描，按规划减速度反解此刻允许的车速。
     *
     * <p>对前方的采样距离 {@code L} 与那里的限速 {@code v_L}，此刻的车速最多是
     * {@code sqrt(v_L² + 2·a_plan·L)}：再多就以超过规划减速度的方式冲进那段。
     * 采样距离从 {@link #HORIZON_BASE} 起倍增，覆盖到当前车速的停车距离为止。</p>
     */
    private double brakingLimitedSpeed(double fromS, double controlSpeed, double planDeceleration) {
        double horizonEnd = controlSpeed * controlSpeed / (2.0 * Math.max(planDeceleration, 1.0e-3));
        double limit = Double.MAX_VALUE;
        double distance = 0.0;
        for (int i = 0; i < HORIZON_STEPS && distance <= horizonEnd + HORIZON_BASE; i++) {
            double limitHere = reference.sampleAt(fromS + distance).speedLimit();
            limit = Math.min(limit, Math.sqrt(limitHere * limitHere + 2.0 * planDeceleration * distance));
            distance = distance < HORIZON_BASE ? HORIZON_BASE : distance * 2.0;
        }
        double remaining = Math.max(0.0, reference.length() - fromS);
        double endLimit = reference.end().speedLimit();
        limit = Math.min(limit, Math.sqrt(endLimit * endLimit + 2.0 * planDeceleration * remaining));
        return limit;
    }

    /**
     * 车速误差的积分，带条件积分抗饱和。
     *
     * <p>只在误差落在积分带内、且纵轴没有顶到量程时累加：减速到再加速的过渡里，
     * 饱和期的积分会把油门顶住，表现为该加速时还在滑行。判断用的是限幅前的纵轴值，
     * 因为积分饱和的定义就是“控制器要的比执行器给得更多”。</p>
     */
    private void integrateSpeed(double speedError, double rawLongitudinal, double dt) {
        boolean saturated = (rawLongitudinal > 1.0 && speedError > 0.0)
                || (rawLongitudinal < -1.0 && speedError < 0.0);
        if (saturated || Math.abs(speedError) >= TrackingDefaults.SPEED_INTEGRAL_BAND) {
            return;
        }
        speedIntegral += speedError * dt;
        speedIntegral = Math.max(-TrackingDefaults.SPEED_INTEGRAL_LIMIT,
                Math.min(TrackingDefaults.SPEED_INTEGRAL_LIMIT, speedIntegral));
    }

    private static double clampToUnit(double value) {
        return Math.max(-1.0, Math.min(1.0, value));
    }
}
