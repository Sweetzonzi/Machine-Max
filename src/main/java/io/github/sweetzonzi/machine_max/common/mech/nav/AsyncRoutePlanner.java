package io.github.sweetzonzi.machine_max.common.mech.nav;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingTuning;
import io.github.sweetzonzi.machine_max.common.control.nav.HybridAStarPlanner;
import io.github.sweetzonzi.machine_max.common.control.nav.NavGrid;
import io.github.sweetzonzi.machine_max.common.control.nav.PlannedRoute;
import io.github.sweetzonzi.machine_max.common.control.nav.PlannerConfig;
import io.github.sweetzonzi.machine_max.common.control.nav.Pose2D;
import io.github.sweetzonzi.machine_max.common.control.nav.VehicleFootprint;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 载具运动规划的后台守护线程池：消费主线程采出的不可变 {@link NavGrid} 快照，
 * 在独立线程运行 {@link HybridAStarPlanner}，避免多台 AI 载具同 tick 重规划拖慢服务端主线程。
 *
 * <p>工作线程不访问任何 {@code Level}、{@code Entity} 或物理世界对象；全部入参均为不可变快照或值对象。</p>
 */
public final class AsyncRoutePlanner {

    private static final AtomicInteger THREAD_ID = new AtomicInteger(1);

    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "mm-nav-planner-" + THREAD_ID.getAndIncrement());
        thread.setDaemon(true);
        return thread;
    });

    private AsyncRoutePlanner() {
    }

    /**
     * 提交一次异步规划任务。{@code goalPose} 非空时规划精确位姿，否则规划平面位置。
     *
     * @param grid 主线程采集的不可变 2D 栅格快照
     * @param footprint 载具多圆包络
     * @param envelope 车控转向包络
     * @param tuning 跟踪参数
     * @param config 规划器参数
     * @param start 起点控制点位姿
     * @param goalX 目标 X（格）
     * @param goalZ 目标 Z（格）
     * @param goalPose 可选的精确终位姿；为 {@code null} 时只约束平面位置
     * @return 异步规划结果的 Future
     */
    public static CompletableFuture<PlannedRoute.Result> submit(
            NavGrid grid, VehicleFootprint footprint, SpeedEnvelope envelope,
            TrackingTuning tuning, PlannerConfig config,
            Pose2D start, double goalX, double goalZ, @Nullable Pose2D goalPose) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return goalPose != null
                        ? HybridAStarPlanner.planToPose(grid, footprint, envelope, tuning, config, start, goalPose)
                        : HybridAStarPlanner.planToPosition(grid, footprint, envelope, tuning, config, start, goalX, goalZ);
            } catch (Throwable error) {
                MachineMax.LOGGER.warn("后台载具路径规划异常，本次请求按不可达回退", error);
                return new PlannedRoute.Result(PlannedRoute.Status.UNREACHABLE, null, 0);
            }
        }, EXECUTOR);
    }
}
