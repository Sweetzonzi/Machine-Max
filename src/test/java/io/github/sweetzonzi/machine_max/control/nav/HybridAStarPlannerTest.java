package io.github.sweetzonzi.machine_max.control.nav;

import io.github.sweetzonzi.machine_max.common.control.drive.AutoDriver;
import io.github.sweetzonzi.machine_max.common.control.drive.DriveCommand;
import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingSnapshot;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingTuning;
import io.github.sweetzonzi.machine_max.common.control.nav.HybridAStarPlanner;
import io.github.sweetzonzi.machine_max.common.control.nav.NavGrid;
import io.github.sweetzonzi.machine_max.common.control.nav.PlannedRoute;
import io.github.sweetzonzi.machine_max.common.control.nav.PlannerConfig;
import io.github.sweetzonzi.machine_max.common.control.nav.Pose2D;
import io.github.sweetzonzi.machine_max.common.control.nav.VehicleFootprint;
import io.github.sweetzonzi.machine_max.control.drive.BicyclePlant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 纯 Java 混合 A* 规划器及“规划 → 跟踪 → BicyclePlant”全闭环台架测试。
 *
 * <p>不启动 Minecraft、不建世界、不访问注册表（沿用 P0 的 T0 纪律）。</p>
 */
class HybridAStarPlannerTest {

    private static final double DT = 0.05;

    /** MUTE-7 标定包络：最小半径 2.0 m、侧向加速度 20 m/s²（按 0.7 余量规划最紧半径 2.86 m）。 */
    private static final SpeedEnvelope MUTE7_ENVELOPE = SpeedEnvelope.constant(2.0, 20.0);
    private static final TrackingTuning TUNING = TrackingTuning.defaults(0.7, 0.7);
    private static final VehicleFootprint MUTE7_FOOTPRINT = VehicleFootprint.fromLocalBounds(
            -0.655, 0.655, -1.09, 1.09, 0.0, 0.0, 0.15);
    private static final PlannerConfig CONFIG = PlannerConfig.defaults();

    @Test
    @DisplayName("开阔地直达：1 步解析扩张命中精确位姿，不触发倒车")
    void openFieldReachesExactPoseWithoutReverse() {
        NavGrid grid = NavGrid.builder(0.0, 0.0, 1.0, 40, 40).build();
        Pose2D start = new Pose2D(5.0, 20.0, 0.0);
        Pose2D goal = new Pose2D(30.0, 24.0, Math.toRadians(20.0));

        PlannedRoute.Result result = HybridAStarPlanner.planToPose(
                grid, MUTE7_FOOTPRINT, MUTE7_ENVELOPE, TUNING, CONFIG, start, goal);

        assertTrue(result.isSuccess(), "开阔地应规划成功：" + result.status());
        PlannedRoute route = result.route();
        assertNotNull(route);
        assertFalse(route.usesReverse(), "开阔地顺向目标不应触发倒车");
        assertTrue(result.expandedNodes() <= 5, "开阔地应靠首步解析扩张极速完成，实测扩展 " + result.expandedNodes());
        assertRouteCollisionFreeAndFeasible(grid, MUTE7_FOOTPRINT, MUTE7_ENVELOPE, TUNING, route);
        assertNotNull(route.endPose());
        assertTrue(route.endPose().distanceTo(goal) < 0.05, "解析扩张终点应精确到达");
        assertTrue(Math.abs(route.endPose().headingDeltaTo(goal.heading())) < Math.toRadians(1.0));
    }

    @Test
    @DisplayName("单墙绕障 + BicyclePlant 闭环：全程无碰撞且 T9 精度到达（< 0.5 格 / < 5°）")
    void wallDetourClosesLoopWithTrackerAndPlant() {
        NavGrid.Builder builder = NavGrid.builder(0.0, 0.0, 1.0, 36, 28);
        // 竖墙挡在 x = 16..17, z = 4..20 之间，留下方 z = 21..26 通道绕行
        builder.fillBlocked(16, 4, 17, 20);
        NavGrid grid = builder.build();

        Pose2D start = new Pose2D(6.0, 12.0, 0.0);
        Pose2D goal = new Pose2D(28.0, 12.0, 0.0);

        PlannedRoute.Result result = HybridAStarPlanner.planToPose(
                grid, MUTE7_FOOTPRINT, MUTE7_ENVELOPE, TUNING, CONFIG, start, goal);

        assertTrue(result.isSuccess(), "单墙绕障应规划成功：" + result.status());
        PlannedRoute route = result.route();
        assertNotNull(route);
        assertRouteCollisionFreeAndFeasible(grid, MUTE7_FOOTPRINT, MUTE7_ENVELOPE, TUNING, route);

        // 把规划出的每一段喂给 AutoDriver + BicyclePlant 跑完整闭环
        Pose2D finalPose = driveRouteClosedLoop(grid, MUTE7_FOOTPRINT, MUTE7_ENVELOPE, TUNING, CONFIG, start, route);
        double posError = finalPose.distanceTo(goal);
        double headErrorDeg = Math.toDegrees(Math.abs(finalPose.headingDeltaTo(goal.heading())));
        assertTrue(posError < 0.5, "T9 终点位置误差应 < 0.5 格，实测 " + posError);
        assertTrue(headErrorDeg < 5.0, "T9 终点朝向误差应 < 5°，实测 " + headErrorDeg
                + "° (final=" + finalPose + ", goal=" + goal + ", legs=" + route.legs() + ")");
    }

    @Test
    @DisplayName("死胡同直线倒车退出再掉头 + BicyclePlant 多段换向闭环")
    void deadEndRequiresStraightReverseThenForwardExit() {
        // 窄死胡同：左侧 x = 2..14, z = 11..13 为 3 格宽单车道死胡同（z=10 与 z=14 是墙，x=14 是尽头墙），
        // 车头朝 +X 停在死胡同里面 (10.5, 12.5)，必须先直线倒车退出到左侧开阔区再掉头开往出口 (24, 20)
        NavGrid.Builder builder = NavGrid.builder(0.0, 0.0, 1.0, 32, 26);
        builder.fillBlocked(0, 0, 31, 0);
        builder.fillBlocked(0, 25, 31, 25);
        builder.fillBlocked(0, 0, 0, 25);
        builder.fillBlocked(31, 0, 31, 25);
        // 死胡同上下墙（x=11..24）与尽头墙（x=24）
        builder.fillBlocked(11, 10, 24, 10);
        builder.fillBlocked(11, 14, 24, 14);
        builder.fillBlocked(24, 10, 24, 14);
        NavGrid grid = builder.build();

        Pose2D start = new Pose2D(19.5, 12.5, 0.0);
        Pose2D goal = new Pose2D(20.0, 20.0, 0.0);

        PlannedRoute.Result result = HybridAStarPlanner.planToPose(
                grid, MUTE7_FOOTPRINT, MUTE7_ENVELOPE, TUNING,
                CONFIG.withMaxExpansions(15_000), start, goal);

        assertTrue(result.isSuccess(), "死胡同退车掉头应规划成功：" + result.status());
        PlannedRoute route = result.route();
        assertNotNull(route);
        assertTrue(route.usesReverse(), "死胡同场景必须用到倒车段");
        assertTrue(route.gearSwitches() >= 1, "应至少包含一次倒车→前进换向");
        assertTrue(route.legs().get(0).reverse(), "第一段应为倒车退出死胡同");
        assertRouteCollisionFreeAndFeasible(grid, MUTE7_FOOTPRINT, MUTE7_ENVELOPE, TUNING, route);

        // 在 BicyclePlant 上跑完整个“倒车退出 → 换向刹停 → 前进开到目标”闭环
        Pose2D finalPose = driveRouteClosedLoop(grid, MUTE7_FOOTPRINT, MUTE7_ENVELOPE, TUNING, CONFIG, start, route);
        double posError = finalPose.distanceTo(goal);
        double headErrorDeg = Math.toDegrees(Math.abs(finalPose.headingDeltaTo(goal.heading())));
        assertTrue(posError < 0.6, "多段换向闭环终点位置误差应 < 0.6 格，实测 " + posError);
        assertTrue(headErrorDeg < 6.0, "多段换向闭环终点朝向误差应 < 6°，实测 " + headErrorDeg + "°");
    }

    @Test
    @DisplayName("U 型陷阱绕出：2D 障碍势场引导跳出局部极小")
    void uShapedTrapEscapesCleanly() {
        NavGrid.Builder builder = NavGrid.builder(0.0, 0.0, 1.0, 34, 30);
        // U 型口袋开口朝左（-X），车在口袋内朝 +X，目标在口袋正后方右侧
        builder.fillBlocked(10, 9, 20, 10);
        builder.fillBlocked(10, 19, 20, 20);
        builder.fillBlocked(20, 9, 21, 20);
        NavGrid grid = builder.build();

        Pose2D start = new Pose2D(15.0, 15.0, 0.0);
        double goalX = 27.0;
        double goalZ = 15.0;

        PlannedRoute.Result result = HybridAStarPlanner.planToPosition(
                grid, MUTE7_FOOTPRINT, MUTE7_ENVELOPE, TUNING, CONFIG, start, goalX, goalZ);

        assertTrue(result.isSuccess(), "U 型陷阱应通过 2D 障碍启发式绕出：" + result.status());
        PlannedRoute route = result.route();
        assertNotNull(route);
        assertRouteCollisionFreeAndFeasible(grid, MUTE7_FOOTPRINT, MUTE7_ENVELOPE, TUNING, route);
        assertNotNull(route.endPose());
        assertTrue(route.endPose().distanceTo(goalX, goalZ) <= CONFIG.goalPositionTolerance() + 0.05);
    }

    @Test
    @DisplayName("封闭不可达区域秒判 UNREACHABLE，零节点浪费；极小预算返回 BUDGET_EXCEEDED")
    void unreachableAndBudgetLimitsBehavePredictably() {
        NavGrid enclosed = NavGrid.fromAscii(
                "##############",
                "#.....##.....#",
                "#.....##.....#",
                "#.....##.....#",
                "#.....##.....#",
                "#.....##.....#",
                "##############"
        );
        PlannedRoute.Result unreachable = HybridAStarPlanner.planToPosition(
                enclosed, MUTE7_FOOTPRINT, MUTE7_ENVELOPE, TUNING, CONFIG,
                new Pose2D(3.5, 3.5, 0.0), 10.5, 3.5);
        assertEquals(PlannedRoute.Status.UNREACHABLE, unreachable.status());
        assertEquals(0, unreachable.expandedNodes(), "2D 启发式不连通时应零扩展直接返回");

        NavGrid.Builder wall = NavGrid.builder(0.0, 0.0, 1.0, 36, 28);
        wall.fillBlocked(16, 4, 17, 20);
        PlannedRoute.Result budgetHit = HybridAStarPlanner.planToPose(
                wall.build(), MUTE7_FOOTPRINT, MUTE7_ENVELOPE, TUNING,
                CONFIG.withMaxExpansions(3),
                new Pose2D(6.0, 12.0, 0.0), new Pose2D(28.0, 12.0, 0.0));
        assertEquals(PlannedRoute.Status.BUDGET_EXCEEDED, budgetHit.status());
        assertEquals(3, budgetHit.expandedNodes());
    }

    @Test
    @DisplayName("末端停靠容差同时检查位置误差与可选航向误差")
    void terminalToleranceChecksPositionAndOptionalHeading() {
        // 精准停靠：位置 0.15 m、航向 -1.2° -> 放行
        Pose2D good = new Pose2D(10.45, 49.64, Math.toRadians(-1.2));
        assertTrue(io.github.sweetzonzi.machine_max.common.mech.nav.RouteNavigator.isWithinTerminalTolerance(
                good, 10.5, 49.5, 0.0));

        // 纵向过线但横向漂出 2.07 m -> 拒绝，触发修正重规划
        Pose2D drifted = new Pose2D(24.32, -1.57, Math.toRadians(-25.2));
        assertFalse(io.github.sweetzonzi.machine_max.common.mech.nav.RouteNavigator.isWithinTerminalTolerance(
                drifted, 24.5, 0.5, 0.0));
        assertFalse(io.github.sweetzonzi.machine_max.common.mech.nav.RouteNavigator.isWithinTerminalTolerance(
                drifted, 24.5, 0.5, null));

        // 位置达标但航向偏 20° -> 带航向目标时拒绝，仅位置目标时放行
        Pose2D badHeading = new Pose2D(24.4, 0.4, Math.toRadians(20.0));
        assertFalse(io.github.sweetzonzi.machine_max.common.mech.nav.RouteNavigator.isWithinTerminalTolerance(
                badHeading, 24.5, 0.5, 0.0));
        assertTrue(io.github.sweetzonzi.machine_max.common.mech.nav.RouteNavigator.isWithinTerminalTolerance(
                badHeading, 24.5, 0.5, null));
    }

    /** 逐段逐 0.2 m 校验几何连续性、无碰撞性与曲率合规性。 */
    private static void assertRouteCollisionFreeAndFeasible(
            NavGrid grid, VehicleFootprint footprint, SpeedEnvelope envelope,
            TrackingTuning tuning, PlannedRoute route) {
        for (PlannedRoute.Leg leg : route.legs()) {
            Pose2D cursor = leg.start();
            for (PlannedRoute.Segment seg : leg.segments()) {
                assertTrue(envelope.isFeasible(Math.abs(seg.curvature()) / tuning.corneringMargin()),
                        "规划段曲率超过车控过弯余量下限：" + seg.curvature());
                assertTrue(grid.isSegmentFree(cursor, seg.curvature(), seg.length(), leg.reverse(), footprint, 0.2),
                        "规划段在 " + cursor + " 附近发生碰撞");
                cursor = cursor.advance(seg.curvature(), seg.length(), leg.reverse());
            }
            assertTrue(cursor.distanceTo(leg.end()) < 1.0e-5, "单向段积分终点应与记录一致");
        }
    }

    /**
     * 将规划出的多段路线依次转为 {@link ReferencePath}，在 {@link BicyclePlant} 上跑完整闭环：
     * 每段以 {@code exitSpeed = 0} 收尾，段末触发脚刹停稳后再切入下一段（模拟真实换向点流程），
     * 并断言全过程每一拍都处于无碰撞净空内。
     */
    private static Pose2D driveRouteClosedLoop(
            NavGrid grid, VehicleFootprint footprint, SpeedEnvelope envelope,
            TrackingTuning tuning, PlannerConfig config, Pose2D start, PlannedRoute route) {
        BicyclePlant plant = new BicyclePlant(envelope, start.x(), start.z(), start.heading(), 0.0);
        VehicleFootprint physicalFootprint = new VehicleFootprint(
                footprint.rearExtent(), footprint.frontExtent(), footprint.halfWidth(), 0.0);
        for (PlannedRoute.Leg leg : route.legs()) {
            double nominal = leg.reverse() ? config.nominalReverseSpeed() : config.nominalForwardSpeed();
            double entry = Math.min(Math.max(Math.abs(plant.speed()), 1.0), nominal);
            // 末端保留 0.6 m/s 低速平滑进站到最后 0.08 m 再交脚刹收尾，保证 T9 位姿停靠精度
            ReferencePath ref = leg.toReferencePath(0.2, nominal, entry, 0.6, envelope, tuning);
            AutoDriver driver = new AutoDriver(ref, envelope, tuning);

            double lastSteer = 0.0;
            int maxTicks = (int) Math.ceil((leg.length() / 0.5 + 15.0) / DT);
            for (int tick = 0; tick < maxTicks && !driver.finished(0.08); tick++) {
                TrackingSnapshot snap = driver.advance(plant.position(), plant.heading(), plant.speed(), DT);
                lastSteer = snap.command().steer();
                plant.advance(snap.command(), DT);
                Pose2D now = new Pose2D(plant.position().x, plant.position().z, plant.heading());
                assertTrue(grid.isPoseFree(now, physicalFootprint),
                        "闭环行驶在 " + now + " 触碰障碍（leg reverse=" + leg.reverse() + ", tick=" + tick + "）");
            }
            assertTrue(driver.finished(0.08), "单向段应在时限内完成（reverse=" + leg.reverse() + "）");

            // 段末收尾刹停到静止再换挡/结束，保持当前舵角滑完最后几厘米
            for (int tick = 0; tick < 80 && Math.abs(plant.speed()) > 0.05; tick++) {
                plant.advance(new DriveCommand(lastSteer, 0.0, 1.0), DT);
                Pose2D now = new Pose2D(plant.position().x, plant.position().z, plant.heading());
                assertTrue(grid.isPoseFree(now, physicalFootprint), "刹停滑行在 " + now + " 触碰障碍");
            }
        }
        return new Pose2D(plant.position().x, plant.position().z, plant.heading());
    }
}
