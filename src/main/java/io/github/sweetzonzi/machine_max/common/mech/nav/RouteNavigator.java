package io.github.sweetzonzi.machine_max.common.mech.nav;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.drive.AutoDriver;
import io.github.sweetzonzi.machine_max.common.control.drive.DriveCommand;
import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingSnapshot;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingTuning;
import io.github.sweetzonzi.machine_max.common.control.nav.PlannedRoute;
import io.github.sweetzonzi.machine_max.common.control.nav.PlannerConfig;
import io.github.sweetzonzi.machine_max.common.control.nav.Pose2D;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * 服务端主线程的多段导航执行器：衔接局部世界采样、后台异步 Hybrid A* 规划、
 * 换向点刹停切段、以及卡死/偏航自救重规划。
 *
 * <p>单实例归属一台 {@code BasicAiSubsystem}，同时承载两种任务：
 * 显式点到点导航（{@code /mm autodrive goto}）与追击绕障导航。所有状态读写都在服务端主线程完成，
 * 只有不可变 {@link io.github.sweetzonzi.machine_max.common.control.nav.NavGrid} 与规划求值在
 * {@link AsyncRoutePlanner} 守护线程执行，并通过单调递增的 {@code generation} 过滤过期结果。</p>
 */
public final class RouteNavigator {

    /** 20 tps 主线程控制步长（s）。 */
    private static final double DT = 0.05;

    /** 参考采样间距（m）。 */
    private static final double ROUTE_SPACING = 0.25;

    /** 倒车段名义上限（m/s）。 */
    private static final double DEFAULT_REVERSE_SPEED = 3.0;

    /** 换向点与终点进站的末端低速（m/s），配合小余量收尾消除提前停稳误差。 */
    private static final double APPROACH_EXIT_SPEED = 0.6;

    /** 停靠与换向点切段的弧长余量（m）。 */
    private static final double STOP_FINISH_TOLERANCE = 0.25;

    /** 换向点允许切入反向段前的最大残余车速（m/s），对齐车控 0.5 m/s 自动换挡方向门。 */
    private static final double GEAR_SWITCH_MAX_SPEED = 0.45;

    /** 静止起步喂给剖面的最小入口车速（m/s）。 */
    private static final double PULL_AWAY_SPEED = 1.0;

    /** 卡死判据：持续给油门但位移不足 {@value #STUCK_MOVE_THRESHOLD} m 的 tick 上限（1.5 s）。 */
    private static final int STUCK_TICKS_LIMIT = 30;
    private static final double STUCK_MOVE_THRESHOLD = 0.35;

    /** 严重偏离参考的横向误差门槛（m）与持续 tick 数（0.6 s）。 */
    private static final double OFF_TRACK_LATERAL = 2.2;
    private static final int OFF_TRACK_TICKS_LIMIT = 12;

    /** 显式导航终点停靠允许的最大欧氏位置误差（m），超出时刹停后触发短距修正重规划。 */
    public static final double TERMINAL_POSITION_TOLERANCE = 0.75;
    /** 显式导航带航向目标时允许的最大航向误差（rad，约 12°）。 */
    public static final double TERMINAL_HEADING_TOLERANCE_RAD = Math.toRadians(12.0);
    /** 换向点处允许的最大横向偏差（m）；超限时等刹停后从实测位姿重规划剩余路段。 */
    private static final double CUSP_MAX_LATERAL_ERROR = 1.5;
    /** 单次显式导航允许的末端修正重规划上限，防止目标紧贴障碍时无限微调。 */
    private static final int MAX_TERMINAL_REPLANS = 2;
    /** 末端修正重规划使用的谨慎进站车速上限（m/s）。 */
    private static final double CORRECTIVE_APPROACH_SPEED = 3.5;

    /** 两次异步重规划之间的最小间隔（tick），避免高频反复采样。 */
    private static final int REPLAN_COOLDOWN_TICKS = 20;

    /** 追击目标移动超过该距离（m）时提前触发重规划。 */
    private static final double PURSUIT_GOAL_SHIFT_REPLAN = 3.5;

    /** 滚动窗口路线距子目标小于此距离（m）时提前续算下一窗。 */
    private static final double ROLLING_HORIZON_TRIGGER = 10.0;

    private static final DriveCommand HOLD_BRAKE = new DriveCommand(0.0, 0.0, 1.0);

    /**
     * 每拍推进结果。
     *
     * @param command 本拍驾驶指令；{@code null} 表示当前无可用规划（追击模式可回退直线追击）
     * @param arrived 显式导航已到达最终目标
     * @param failed 显式导航确认不可达或规划失败而终止
     */
    public record StepOutcome(@Nullable DriveCommand command, boolean arrived, boolean failed) {
        static final StepOutcome NONE = new StepOutcome(null, false, false);
        static final StepOutcome ARRIVED = new StepOutcome(null, true, false);
        static final StepOutcome FAILED = new StepOutcome(null, false, true);
    }

    private boolean gotoActive;
    private double targetX;
    private double targetZ;
    @Nullable
    private Double targetHeading;
    private double nominalForwardSpeed = 8.0;

    @Nullable
    private PlannedRoute currentRoute;
    private boolean currentRouteClipped;
    private int legIndex;
    @Nullable
    private AutoDriver legDriver;
    private boolean waitingForGearStop;
    /** 换向点偏离过大，等刹停后立即重规划而非直接切下一旧段。 */
    private boolean replanAfterGearStop;
    /** 末段纵向已走完但位置/航向超差，正等待刹停后发起末端修正重规划。 */
    private boolean waitingForCorrectiveStop;
    /** 本次显式导航已执行的末端修正重规划次数。 */
    private int terminalReplanCount;

    private long generation;
    @Nullable
    private CompletableFuture<PlannedRoute.Result> pendingPlan;
    private long pendingGeneration;
    private boolean pendingClipped;
    private double lastPlannedGoalX;
    private double lastPlannedGoalZ;
    private int replanCooldown;
    @Nullable
    private PlannedRoute.Status lastStatus;

    private boolean hasStuckAnchor;
    private double stuckAnchorX;
    private double stuckAnchorZ;
    private int stuckTicks;
    private int offTrackTicks;

    /** 是否正在执行显式点到点导航（{@code /mm autodrive goto}）。 */
    public boolean isGotoActive() {
        return gotoActive;
    }

    /** 当前正在跟随的单向段参考（供调试状态查询）。 */
    @Nullable
    public ReferencePath activeReference() {
        return legDriver == null ? null : legDriver.reference();
    }

    /** 最近一拍跟踪快照（供调试状态查询）。 */
    @Nullable
    public TrackingSnapshot activeSnapshot() {
        return legDriver == null ? null : legDriver.snapshot();
    }

    /** 返回简明的多段导航状态摘要，供 {@code /mm autodrive status} 拼接。 */
    public String statusSummary() {
        if (currentRoute != null && !currentRoute.legs().isEmpty()) {
            int idx = Math.min(legIndex, currentRoute.legs().size() - 1);
            PlannedRoute.Leg leg = currentRoute.legs().get(idx);
            String dir = leg.reverse() ? "倒车" : "前进";
            String cusp = waitingForGearStop ? "，换向刹停中" : "";
            String rolling = currentRouteClipped ? "，滚动窗口" : "";
            return String.format(Locale.ROOT, "第 %d/%d 段[%s]%s%s",
                    idx + 1, currentRoute.legs().size(), dir, cusp, rolling);
        }
        if (waitingForCorrectiveStop) {
            return "末端修正刹停中";
        }
        if (pendingPlan != null) {
            return terminalReplanCount > 0 ? "修正规划中" : "规划中";
        }
        return lastStatus == null ? "" : lastStatus.name();
    }

    /**
     * 取消当前导航与在途异步规划，清空全部状态。
     */
    public void cancel() {
        generation++;
        if (pendingPlan != null) {
            pendingPlan.cancel(false);
            pendingPlan = null;
        }
        gotoActive = false;
        currentRoute = null;
        currentRouteClipped = false;
        legIndex = 0;
        legDriver = null;
        waitingForGearStop = false;
        replanAfterGearStop = false;
        waitingForCorrectiveStop = false;
        terminalReplanCount = 0;
        replanCooldown = 0;
        resetRecoveryCounters();
    }

    /**
     * 启动一次显式点到点导航（{@code /mm autodrive goto}）。
     *
     * @return 成功采样并提交后台规划时返回 {@code true}；起点无地面支撑时返回 {@code false}
     */
    public boolean startGoto(Level level, Pose2D start, double refGroundY,
                             double goalX, double goalZ, @Nullable Double goalHeading,
                             double forwardSpeed, ChassisFootprintResolver.ChassisProfile profile,
                             SpeedEnvelope envelope, TrackingTuning tuning) {
        cancel();
        this.gotoActive = true;
        this.targetX = goalX;
        this.targetZ = goalZ;
        this.targetHeading = goalHeading;
        this.nominalForwardSpeed = Math.max(1.0, forwardSpeed);
        this.lastStatus = null;
        boolean submitted = submitAsyncPlan(level, start, refGroundY, goalX, goalZ, goalHeading,
                this.nominalForwardSpeed, profile, envelope, tuning, true);
        if (!submitted) {
            cancel();
            return false;
        }
        return true;
    }

    /**
     * 主线程每 tick 推进显式点到点导航。
     */
    public StepOutcome tickGoto(Level level, Pose2D start, double refGroundY, double speed,
                                ChassisFootprintResolver.ChassisProfile profile,
                                SpeedEnvelope envelope, TrackingTuning tuning) {
        if (!gotoActive) {
            return StepOutcome.NONE;
        }
        if (replanCooldown > 0) {
            replanCooldown--;
        }
        PlannedRoute.Status adoptedStatus = pollPendingPlan(speed, envelope, tuning);
        if (adoptedStatus != null && adoptedStatus != PlannedRoute.Status.SUCCESS && currentRoute == null) {
            MachineMax.LOGGER.info("自动驾驶 goto 规划失败：status={}，目标 ({}, {})",
                    adoptedStatus, targetX, targetZ);
            cancel();
            return StepOutcome.FAILED;
        }
        if (waitingForCorrectiveStop) {
            if (Math.abs(speed) <= GEAR_SWITCH_MAX_SPEED) {
                waitingForCorrectiveStop = false;
                terminalReplanCount++;
                double approachSpeed = Math.min(nominalForwardSpeed, CORRECTIVE_APPROACH_SPEED);
                boolean submitted = submitAsyncPlan(level, start, refGroundY, targetX, targetZ, targetHeading,
                        approachSpeed, profile, envelope, tuning, true);
                if (!submitted) {
                    cancel();
                    return StepOutcome.ARRIVED;
                }
            }
            return new StepOutcome(HOLD_BRAKE, false, false);
        }
        if (currentRoute == null) {
            // 等待首次后台规划返回（通常 1~8 ms，不足 1 tick），期间踩住脚刹保持原地
            return new StepOutcome(HOLD_BRAKE, false, false);
        }
        if (currentRoute.legs().isEmpty()) {
            cancel();
            return StepOutcome.ARRIVED;
        }

        // 滚动窗口接近中间子目标时提前续算下一段
        if (currentRouteClipped && pendingPlan == null && replanCooldown <= 0
                && start.distanceTo(lastPlannedGoalX, lastPlannedGoalZ) <= ROLLING_HORIZON_TRIGGER) {
            submitAsyncPlan(level, start, refGroundY, targetX, targetZ, targetHeading,
                    nominalForwardSpeed, profile, envelope, tuning, true);
        }

        StepOutcome driveOutcome = advanceActiveLegs(start, speed, envelope, tuning);
        if (replanAfterGearStop && !waitingForGearStop) {
            replanAfterGearStop = false;
            currentRoute = null;
            legDriver = null;
            if (pendingPlan == null) {
                boolean submitted = submitAsyncPlan(level, start, refGroundY, targetX, targetZ, targetHeading,
                        nominalForwardSpeed, profile, envelope, tuning, true);
                if (!submitted) {
                    cancel();
                    return StepOutcome.FAILED;
                }
            }
            return new StepOutcome(HOLD_BRAKE, false, false);
        }
        if (driveOutcome.arrived()) {
            if (currentRouteClipped) {
                currentRoute = null;
                legDriver = null;
                if (pendingPlan == null) {
                    boolean submitted = submitAsyncPlan(level, start, refGroundY, targetX, targetZ, targetHeading,
                            nominalForwardSpeed, profile, envelope, tuning, true);
                    if (!submitted) {
                        cancel();
                        return StepOutcome.FAILED;
                    }
                }
                return new StepOutcome(HOLD_BRAKE, false, false);
            }
            if (!isWithinTerminalTolerance(start, targetX, targetZ, targetHeading)
                    && terminalReplanCount < MAX_TERMINAL_REPLANS) {
                double posErr = start.distanceTo(targetX, targetZ);
                double hdgErrDeg = targetHeading == null ? 0.0
                        : Math.toDegrees(Math.abs(ReferencePath.wrapAngle(start.heading() - targetHeading)));
                MachineMax.LOGGER.debug("自动驾驶末段超差（posErr={}m, hdgErr={}°），准备第 {} 次修正重规划",
                        String.format(Locale.ROOT, "%.2f", posErr),
                        String.format(Locale.ROOT, "%.1f", hdgErrDeg),
                        terminalReplanCount + 1);
                currentRoute = null;
                legDriver = null;
                if (Math.abs(speed) <= GEAR_SWITCH_MAX_SPEED) {
                    terminalReplanCount++;
                    double approachSpeed = Math.min(nominalForwardSpeed, CORRECTIVE_APPROACH_SPEED);
                    boolean submitted = submitAsyncPlan(level, start, refGroundY, targetX, targetZ, targetHeading,
                            approachSpeed, profile, envelope, tuning, true);
                    if (!submitted) {
                        cancel();
                        return StepOutcome.ARRIVED;
                    }
                } else {
                    waitingForCorrectiveStop = true;
                }
                return new StepOutcome(HOLD_BRAKE, false, false);
            }
            cancel();
            return StepOutcome.ARRIVED;
        }

        // 卡死或严重偏航自救：触发重规划
        if (checkStuckOrOffTrack(start, driveOutcome.command()) && pendingPlan == null && replanCooldown <= 0) {
            MachineMax.LOGGER.debug("自动驾驶检测到卡死或严重偏航，触发重规划：pose={}", start);
            submitAsyncPlan(level, start, refGroundY, targetX, targetZ, targetHeading,
                    nominalForwardSpeed, profile, envelope, tuning, true);
        }
        return driveOutcome;
    }

    /**
     * 主线程每 tick 推进追击模式下的绕障导航。
     *
     * <p>有有效绕障路线时返回跟踪指令；在途等待首条路线、地形悬空（如浮空测试台）或尚未采样出绕障路线时
     * 返回 {@code null}，由调用方平滑回退直线 {@code PursuitDriver}。</p>
     */
    @Nullable
    public DriveCommand tickPursuit(Level level, Pose2D start, double refGroundY, double speed,
                                    double goalX, double goalZ, double forwardSpeed,
                                    ChassisFootprintResolver.ChassisProfile profile,
                                    SpeedEnvelope envelope, TrackingTuning tuning) {
        this.nominalForwardSpeed = Math.max(1.0, forwardSpeed);
        if (replanCooldown > 0) {
            replanCooldown--;
        }
        pollPendingPlan(speed, envelope, tuning);

        boolean goalShifted = Math.hypot(goalX - lastPlannedGoalX, goalZ - lastPlannedGoalZ) > PURSUIT_GOAL_SHIFT_REPLAN;
        boolean needReplan = currentRoute == null || goalShifted
                || (currentRouteClipped && start.distanceTo(lastPlannedGoalX, lastPlannedGoalZ) <= ROLLING_HORIZON_TRIGGER);

        if (needReplan && pendingPlan == null && replanCooldown <= 0) {
            submitAsyncPlan(level, start, refGroundY, goalX, goalZ, null,
                    this.nominalForwardSpeed, profile, envelope, tuning, true);
        }

        if (currentRoute == null || currentRoute.legs().isEmpty()) {
            return null;
        }

        StepOutcome outcome = advanceActiveLegs(start, speed, envelope, tuning);
        if (replanAfterGearStop && !waitingForGearStop) {
            replanAfterGearStop = false;
            currentRoute = null;
            legDriver = null;
            if (pendingPlan == null) {
                submitAsyncPlan(level, start, refGroundY, goalX, goalZ, null,
                        this.nominalForwardSpeed, profile, envelope, tuning, true);
            }
            return HOLD_BRAKE;
        }
        if (outcome.arrived()) {
            currentRoute = null;
            legDriver = null;
            return null;
        }
        if (checkStuckOrOffTrack(start, outcome.command()) && pendingPlan == null && replanCooldown <= 0) {
            submitAsyncPlan(level, start, refGroundY, goalX, goalZ, null,
                    this.nominalForwardSpeed, profile, envelope, tuning, true);
        }
        return outcome.command();
    }

    private boolean submitAsyncPlan(Level level, Pose2D start, double refGroundY,
                                    double goalX, double goalZ, @Nullable Double goalHeading,
                                    double forwardSpeed, ChassisFootprintResolver.ChassisProfile profile,
                                    SpeedEnvelope envelope, TrackingTuning tuning, boolean allowReverse) {
        WorldNavGridSampler.Sample sampled = WorldNavGridSampler.sample(
                level, start.x(), start.z(), refGroundY, goalX, goalZ, profile.clearanceHeight());
        if (!sampled.startGrounded()) {
            lastStatus = PlannedRoute.Status.INVALID_START;
            replanCooldown = REPLAN_COOLDOWN_TICKS;
            return false;
        }
        Pose2D goalPose = (!sampled.goalClipped() && goalHeading != null)
                ? new Pose2D(sampled.goalX(), sampled.goalZ(), goalHeading)
                : null;
        PlannerConfig config = PlannerConfig.defaults()
                .withSpeeds(forwardSpeed, Math.min(DEFAULT_REVERSE_SPEED, forwardSpeed))
                .withAllowReverse(allowReverse);

        long reqGen = ++generation;
        pendingGeneration = reqGen;
        pendingClipped = sampled.goalClipped();
        lastPlannedGoalX = sampled.goalX();
        lastPlannedGoalZ = sampled.goalZ();
        replanCooldown = REPLAN_COOLDOWN_TICKS;
        pendingPlan = AsyncRoutePlanner.submit(
                sampled.grid(), profile.footprint(), envelope, tuning, config,
                start, sampled.goalX(), sampled.goalZ(), goalPose);
        return true;
    }

    @Nullable
    private PlannedRoute.Status pollPendingPlan(double speed, SpeedEnvelope envelope, TrackingTuning tuning) {
        CompletableFuture<PlannedRoute.Result> future = pendingPlan;
        if (future == null || !future.isDone()) {
            return null;
        }
        pendingPlan = null;
        if (pendingGeneration != generation || future.isCancelled()) {
            return null;
        }
        PlannedRoute.Result result = future.getNow(null);
        if (result == null) {
            return null;
        }
        lastStatus = result.status();
        if (result.isSuccess()) {
            PlannedRoute route = result.route();
            currentRoute = route;
            currentRouteClipped = pendingClipped;
            legIndex = 0;
            legDriver = null;
            waitingForGearStop = false;
            resetRecoveryCounters();
            if (!route.legs().isEmpty()) {
                activateLeg(0, speed, envelope, tuning);
            }
        }
        return result.status();
    }

    private StepOutcome advanceActiveLegs(Pose2D start, double speed,
                                          SpeedEnvelope envelope, TrackingTuning tuning) {
        if (currentRoute == null || legIndex >= currentRoute.legs().size()) {
            return StepOutcome.ARRIVED;
        }
        if (waitingForGearStop) {
            if (Math.abs(speed) <= GEAR_SWITCH_MAX_SPEED) {
                waitingForGearStop = false;
                if (replanAfterGearStop) {
                    return new StepOutcome(HOLD_BRAKE, false, false);
                }
                legIndex++;
                if (legIndex >= currentRoute.legs().size()) {
                    return StepOutcome.ARRIVED;
                }
                activateLeg(legIndex, speed, envelope, tuning);
            } else {
                return new StepOutcome(HOLD_BRAKE, false, false);
            }
        }
        if (legDriver == null) {
            activateLeg(legIndex, speed, envelope, tuning);
        }
        if (legDriver == null) {
            return StepOutcome.FAILED;
        }
        TrackingSnapshot snap = legDriver.advance(
                new net.minecraft.world.phys.Vec3(start.x(), 0.0, start.z()), start.heading(), speed, DT);
        boolean isLastLeg = legIndex == currentRoute.legs().size() - 1;
        double finishTol = isLastLeg && !currentRouteClipped ? STOP_FINISH_TOLERANCE : 0.45;
        if (legDriver.finished(finishTol)) {
            if (isLastLeg) {
                return StepOutcome.ARRIVED;
            }
            // 进入换向点刹停阶段，等车速降到 0.45 m/s 以内再切下一段；若横向偏离过大则刹停后重规划
            waitingForGearStop = true;
            replanAfterGearStop = Math.abs(snap.lateralError()) > CUSP_MAX_LATERAL_ERROR;
            legDriver = null;
            return new StepOutcome(HOLD_BRAKE, false, false);
        }
        return new StepOutcome(snap.command(), false, false);
    }

    private void activateLeg(int index, double currentSpeed, SpeedEnvelope envelope, TrackingTuning tuning) {
        if (currentRoute == null || index < 0 || index >= currentRoute.legs().size()) {
            legDriver = null;
            return;
        }
        PlannedRoute.Leg leg = currentRoute.legs().get(index);
        double nominal = leg.reverse()
                ? Math.min(DEFAULT_REVERSE_SPEED, nominalForwardSpeed)
                : nominalForwardSpeed;
        double dirSpeed = leg.reverse() ? Math.max(-currentSpeed, 0.0) : Math.max(currentSpeed, 0.0);
        double entry = Math.min(Math.max(dirSpeed, PULL_AWAY_SPEED), nominal);
        boolean stopAtEnd = (index < currentRoute.legs().size() - 1) || !currentRouteClipped;
        double exitSpeed = stopAtEnd ? Math.min(APPROACH_EXIT_SPEED, nominal) : nominal;
        try {
            ReferencePath ref = leg.toReferencePath(ROUTE_SPACING, nominal, entry, exitSpeed, envelope, tuning);
            legDriver = new AutoDriver(ref, envelope, tuning);
        } catch (IllegalArgumentException rejected) {
            // 若车速对当前新段略高导致入场制动不可行，先以 0 入口重试（车会先刹车降速）
            ReferencePath ref = leg.toReferencePath(ROUTE_SPACING, nominal, PULL_AWAY_SPEED, exitSpeed, envelope, tuning);
            legDriver = new AutoDriver(ref, envelope, tuning);
        }
    }

    private boolean checkStuckOrOffTrack(Pose2D pose, @Nullable DriveCommand command) {
        if (waitingForGearStop || command == null) {
            resetRecoveryCounters();
            return false;
        }
        if (Math.abs(command.throttle()) > 0.15) {
            if (!hasStuckAnchor) {
                stuckAnchorX = pose.x();
                stuckAnchorZ = pose.z();
                hasStuckAnchor = true;
                stuckTicks = 0;
            } else if (pose.distanceTo(stuckAnchorX, stuckAnchorZ) >= STUCK_MOVE_THRESHOLD) {
                stuckAnchorX = pose.x();
                stuckAnchorZ = pose.z();
                stuckTicks = 0;
            } else {
                stuckTicks++;
            }
        } else {
            stuckTicks = 0;
        }

        TrackingSnapshot snap = activeSnapshot();
        if (snap != null && Math.abs(snap.lateralError()) > OFF_TRACK_LATERAL) {
            offTrackTicks++;
        } else {
            offTrackTicks = 0;
        }

        if (stuckTicks >= STUCK_TICKS_LIMIT || offTrackTicks >= OFF_TRACK_TICKS_LIMIT) {
            resetRecoveryCounters();
            return true;
        }
        return false;
    }

    /**
     * 判断当前位姿是否已落在显式导航的终点停靠容差之内（含欧氏位置误差与可选航向误差）。
     *
     * @param pose 车辆当前位姿
     * @param goalX 目标 X（格）
     * @param goalZ 目标 Z（格）
     * @param goalHeading 目标航向（rad），为 {@code null} 时不检查航向
     * @return 位置与航向均达标时为 {@code true}
     */
    public static boolean isWithinTerminalTolerance(Pose2D pose, double goalX, double goalZ,
                                                    @Nullable Double goalHeading) {
        if (pose.distanceTo(goalX, goalZ) > TERMINAL_POSITION_TOLERANCE) {
            return false;
        }
        if (goalHeading == null) {
            return true;
        }
        double headingError = Math.abs(ReferencePath.wrapAngle(pose.heading() - goalHeading));
        return headingError <= TERMINAL_HEADING_TOLERANCE_RAD;
    }

    private void resetRecoveryCounters() {
        hasStuckAnchor = false;
        stuckTicks = 0;
        offTrackTicks = 0;
    }
}
