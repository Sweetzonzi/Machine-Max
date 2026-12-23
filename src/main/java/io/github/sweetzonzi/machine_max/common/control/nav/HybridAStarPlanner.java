package io.github.sweetzonzi.machine_max.common.control.nav;

import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingTuning;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * 纯 Java 混合 A*（Hybrid A*）载具运动规划器。
 *
 * <p>算法分层：</p>
 * <ol>
 *   <li>先通过 {@link ObstacleHeuristic} 在 2D 净空栅格上跑一遍 Dijkstra，秒判不可达并为三维搜索提供障碍感知下界；</li>
 *   <li>在 {@code (x, z, headingBin, direction)} 状态空间上按固定半径动作集展开：
 *       前进 7 档 {@code {0, ±1/R, ±1/(2R), ±1/(3R)}}，倒车 3 档 {@code {0, ±1/R}}（含直线倒车），
 *       其中规划半径 {@code R = minSteeringRadius / corneringMargin}，与 {@code ReferencePath} 的曲率可行性校验一致；</li>
 *   <li>搜索中定期触发解析扩张（{@link AnalyticCurves}：同时按真实时间代价比较纯前进 Dubins 与含倒车 Reeds-Shepp，
 *       只约束位置时再试单段直线/圆弧），无碰撞即记录为候选完整解，待优先队列下界追平最优解代价即终止。</li>
 * </ol>
 *
 * <p>本类不依赖世界、实体与注册表，可直接脱离 Minecraft 在 JUnit 中运行。</p>
 *
 * <p>线程：无状态纯工具类，任意线程可并发调用。</p>
 */
public final class HybridAStarPlanner {

    /** 给规划最小半径留一点浮点余量，避免 {@code κ / corneringMargin} 落在 {@code maxCurvature} 舍入边界上。 */
    private static final double RADIUS_SAFETY_FACTOR = 1.002;

    /** 相邻原语曲率之差低于此阈值时合并为同一段。 */
    private static final double CURVATURE_MERGE_EPS = 1.0e-6;

    /** 启发式轻微加权系数（Weighted A*）：显著压缩密林与障碍图的节点扩展，末端精度仍由解析扩张保证。 */
    private static final double HEURISTIC_TIE_BREAK = 1.20;

    /** 仅在距目标不超过此倍数的规划最小半径时计算非完整解析启发式（远距时 2D 绕障距离已占主导）。 */
    private static final double NONHOLONOMIC_HEURISTIC_RADIUS_FACTOR = 5.0;

    /** 解析扩张早停容差：当完整解代价已接近当前全局下界时直接收口，避免为曲率过渡开销白扩上千节点。 */
    private static final double ANALYTIC_ACCEPT_RATIO = 1.12;
    private static final double ANALYTIC_ACCEPT_SLACK_SECONDS = 0.5;
    /** 找到首个可行完整解后，最多再继续精化扩展的节点数上限。 */
    private static final int MAX_REFINEMENT_EXPANSIONS = 300;

    private HybridAStarPlanner() {
    }

    /**
     * 规划从 {@code start} 到目标位姿 {@code goal}（同时约束位置与朝向）的无碰撞分段路线。
     *
     * @param grid 不可变 2D 栅格快照
     * @param footprint 载具多圆包络
     * @param envelope 车控转向包络
     * @param tuning 跟踪参数（取其中的 {@code corneringMargin}）
     * @param config 规划器参数
     * @param start 起点控制点位姿
     * @param goal 终点控制点位姿
     * @return 规划结果（含状态、分段路线与扩展节点计数）
     */
    public static PlannedRoute.Result planToPose(
            NavGrid grid, VehicleFootprint footprint, SpeedEnvelope envelope,
            TrackingTuning tuning, PlannerConfig config, Pose2D start, Pose2D goal) {
        return plan(grid, footprint, envelope, tuning, config, start, goal.x(), goal.z(), goal);
    }

    /**
     * 规划从 {@code start} 到目标平面点 {@code (goalX, goalZ)}（不约束终朝向）的无碰撞分段路线。
     *
     * @param grid 不可变 2D 栅格快照
     * @param footprint 载具多圆包络
     * @param envelope 车控转向包络
     * @param tuning 跟踪参数（取其中的 {@code corneringMargin}）
     * @param config 规划器参数
     * @param start 起点控制点位姿
     * @param goalX 目标 X（格）
     * @param goalZ 目标 Z（格）
     * @return 规划结果（含状态、分段路线与扩展节点计数）
     */
    public static PlannedRoute.Result planToPosition(
            NavGrid grid, VehicleFootprint footprint, SpeedEnvelope envelope,
            TrackingTuning tuning, PlannerConfig config, Pose2D start, double goalX, double goalZ) {
        return plan(grid, footprint, envelope, tuning, config, start, goalX, goalZ, null);
    }

    private static PlannedRoute.Result plan(
            NavGrid grid, VehicleFootprint footprint, SpeedEnvelope envelope,
            TrackingTuning tuning, PlannerConfig config,
            Pose2D start, double goalX, double goalZ, @Nullable Pose2D goalPose) {

        if (!grid.isPoseFree(start, footprint)) {
            return new PlannedRoute.Result(PlannedRoute.Status.INVALID_START, null, 0);
        }
        if (goalPose != null) {
            if (!grid.isPoseFree(goalPose, footprint)) {
                return new PlannedRoute.Result(PlannedRoute.Status.INVALID_GOAL, null, 0);
            }
        } else if (!grid.isCircleFree(goalX, goalZ, footprint.inscribedRadius())) {
            return new PlannedRoute.Result(PlannedRoute.Status.INVALID_GOAL, null, 0);
        }

        if (reachedGoal(start, goalX, goalZ, goalPose, config)) {
            return new PlannedRoute.Result(PlannedRoute.Status.SUCCESS,
                    new PlannedRoute(List.of(), 0.0, 0.0), 0);
        }

        ObstacleHeuristic obstacleHeuristic = ObstacleHeuristic.compute(
                grid, goalX, goalZ, footprint.inscribedRadius());
        if (!obstacleHeuristic.isReachable(start.x(), start.z())) {
            return new PlannedRoute.Result(PlannedRoute.Status.UNREACHABLE, null, 0);
        }

        double minPlanRadius = envelope.minSteeringRadius() / tuning.corneringMargin() * RADIUS_SAFETY_FACTOR;
        Action[] actions = buildActionSet(minPlanRadius, envelope, tuning, config);

        int gridSpanX = Math.max(1, (int) Math.ceil((grid.maxX() - grid.minX()) / config.xyResolution()) + 1);
        int gridSpanZ = Math.max(1, (int) Math.ceil((grid.maxZ() - grid.minZ()) / config.xyResolution()) + 1);
        StateCostTable bestG = new StateCostTable(Math.min(config.maxExpansions() * 2, 4096));

        PriorityQueue<SearchNode> open = new PriorityQueue<>(Comparator.comparingDouble(node -> node.f));
        double startH = estimateHeuristic(start, goalX, goalZ, goalPose, minPlanRadius, obstacleHeuristic, config);
        SearchNode root = new SearchNode(start, null, 0.0, 0.0, false, false, 0.0, startH);
        open.add(root);
        bestG.putIfBetter(stateKey(start, false, grid, gridSpanX, gridSpanZ, config), 0.0);

        CompleteCandidate bestSolution = null;
        int expansionsSinceSolution = 0;
        int expanded = 0;

        while (!open.isEmpty() && expanded < config.maxExpansions()) {
            SearchNode current = open.poll();
            if (bestSolution != null && (current.f >= bestSolution.totalCost
                    || expansionsSinceSolution >= MAX_REFINEMENT_EXPANSIONS)) {
                break;
            }
            if (current.hasPrev) {
                long key = stateKey(current.pose, current.reverse, grid, gridSpanX, gridSpanZ, config);
                if (current.g > bestG.get(key) + 1.0e-9) {
                    continue;
                }
            }
            expanded++;
            if (bestSolution != null) {
                expansionsSinceSolution++;
            }

            if (reachedGoal(current.pose, goalX, goalZ, goalPose, config)) {
                if (bestSolution == null || current.g < bestSolution.totalCost) {
                    bestSolution = new CompleteCandidate(current, List.of(), current.g);
                }
                break;
            }

            // 定期尝试解析扩张：距离目标越近尝试越频繁，首节点立刻试一次直连（开阔地 1 步直出）
            double distToGoal = current.pose.distanceTo(goalX, goalZ);
            int interval = distToGoal < minPlanRadius * 3.0 ? 2 : (distToGoal < minPlanRadius * 6.0 ? 6 : 14);
            if (expanded == 1 || (expanded % interval == 0)) {
                CompleteCandidate analytic = tryAnalyticExpansion(
                        current, goalX, goalZ, goalPose, minPlanRadius, grid, footprint, envelope, tuning, config);
                if (analytic != null && (bestSolution == null || analytic.totalCost < bestSolution.totalCost)) {
                    bestSolution = analytic;
                    expansionsSinceSolution = 0;
                    if (bestSolution.totalCost <= current.f * ANALYTIC_ACCEPT_RATIO + ANALYTIC_ACCEPT_SLACK_SECONDS) {
                        break;
                    }
                }
            }

            double stepLength = config.stepLength();
            for (Action action : actions) {
                Pose2D nextPose = current.pose.advance(action.curvature, stepLength, action.reverse);
                if (!grid.isSegmentFree(current.pose, action.curvature, stepLength, action.reverse, footprint)) {
                    continue;
                }
                double edgeCost = segmentCost(
                        current.pose, nextPose, action.curvature, stepLength, action.reverse,
                        action.speed, current.hasPrev, current.reverse, current.curvature,
                        minPlanRadius, grid, footprint, config);
                double nextG = current.g + edgeCost;
                if (bestSolution != null && nextG >= bestSolution.totalCost) {
                    continue;
                }
                long nextKey = stateKey(nextPose, action.reverse, grid, gridSpanX, gridSpanZ, config);
                if (!bestG.putIfBetter(nextKey, nextG)) {
                    continue;
                }
                double nextH = estimateHeuristic(
                        nextPose, goalX, goalZ, goalPose, minPlanRadius, obstacleHeuristic, config);
                if (!Double.isFinite(nextH)) {
                    continue;
                }
                double nextF = nextG + nextH * HEURISTIC_TIE_BREAK;
                if (bestSolution != null && nextF >= bestSolution.totalCost) {
                    continue;
                }
                open.add(new SearchNode(
                        nextPose, current, action.curvature, stepLength, action.reverse, true, nextG, nextF));
            }
        }

        if (bestSolution != null) {
            PlannedRoute route = reconstructRoute(bestSolution);
            return new PlannedRoute.Result(PlannedRoute.Status.SUCCESS, route, expanded);
        }
        PlannedRoute.Status status = expanded >= config.maxExpansions()
                ? PlannedRoute.Status.BUDGET_EXCEEDED
                : PlannedRoute.Status.UNREACHABLE;
        return new PlannedRoute.Result(status, null, expanded);
    }

    private static Action[] buildActionSet(double minPlanRadius, SpeedEnvelope envelope,
                                           TrackingTuning tuning, PlannerConfig config) {
        double k1 = 1.0 / minPlanRadius;
        double k2 = 1.0 / (2.0 * minPlanRadius);
        double k3 = 1.0 / (3.0 * minPlanRadius);
        double[] forwardCurvatures = {0.0, k1, -k1, k2, -k2, k3, -k3};
        double[] reverseCurvatures = config.allowReverse() ? new double[]{0.0, k1, -k1} : new double[0];
        Action[] actions = new Action[forwardCurvatures.length + reverseCurvatures.length];
        int idx = 0;
        for (double k : forwardCurvatures) {
            double speed = segmentSpeed(k, false, envelope, tuning, config);
            actions[idx++] = new Action(k, false, speed);
        }
        for (double k : reverseCurvatures) {
            double speed = segmentSpeed(k, true, envelope, tuning, config);
            actions[idx++] = new Action(k, true, speed);
        }
        return actions;
    }

    private static double segmentSpeed(double curvature, boolean reverse,
                                       SpeedEnvelope envelope, TrackingTuning tuning, PlannerConfig config) {
        double nominal = reverse ? config.nominalReverseSpeed() : config.nominalForwardSpeed();
        double limit = envelope.speedLimitWithin(Math.abs(curvature), tuning.corneringMargin());
        if (limit <= 0.0) {
            return Math.min(nominal, 1.0);
        }
        return Math.min(nominal, limit);
    }

    private static double segmentCost(Pose2D from, Pose2D to, double curvature, double length, boolean reverse,
                                      double speed, boolean hasPrev, boolean prevReverse, double prevCurvature,
                                      double minPlanRadius, NavGrid grid, VehicleFootprint footprint,
                                      PlannerConfig config) {
        double baseTime = length / Math.max(speed, 0.25);
        double cost = reverse ? baseTime * config.reverseCostMultiplier() : baseTime;
        if (hasPrev) {
            if (reverse != prevReverse) {
                cost += config.gearSwitchPenalty();
            } else {
                cost += config.curvatureChangePenalty() * minPlanRadius * Math.abs(curvature - prevCurvature);
            }
        }
        // 贴墙软惩罚 + 栅格软代价（只按起点/终点中点粗查，低开销且偏向走廊中心）
        double midX = 0.5 * (from.x() + to.x());
        double midZ = 0.5 * (from.z() + to.z());
        if (config.clearancePenaltyWeight() > 0.0 && config.preferredClearance() > 0.0) {
            double desired = footprint.inscribedRadius() + config.preferredClearance();
            double clearance = grid.approxClearanceAt(midX, midZ);
            if (clearance < desired) {
                double ratio = (desired - clearance) / config.preferredClearance();
                cost += baseTime * config.clearancePenaltyWeight() * ratio;
            }
        }
        double soft = grid.softCost(grid.toCellX(midX), grid.toCellZ(midZ));
        if (soft > 0.0) {
            cost += baseTime * soft;
        }
        return cost;
    }

    private static double estimateHeuristic(Pose2D pose, double goalX, double goalZ, @Nullable Pose2D goalPose,
                                            double minPlanRadius, ObstacleHeuristic obstacleHeuristic,
                                            PlannerConfig config) {
        double obsDist = obstacleHeuristic.distanceAt(pose.x(), pose.z());
        if (!Double.isFinite(obsDist)) {
            return Double.POSITIVE_INFINITY;
        }
        double maxSpeed = config.nominalForwardSpeed();
        double hObs = obsDist / maxSpeed;
        double euclid = pose.distanceTo(goalX, goalZ);

        double hNonHolonomic;
        if (goalPose != null && euclid <= minPlanRadius * NONHOLONOMIC_HEURISTIC_RADIUS_FACTOR) {
            double curveLen = config.allowReverse()
                    ? AnalyticCurves.shortestReedsSheppLength(pose, goalPose, minPlanRadius)
                    : AnalyticCurves.shortestDubinsLength(pose, goalPose, minPlanRadius);
            hNonHolonomic = curveLen / maxSpeed;
        } else {
            hNonHolonomic = euclid / maxSpeed;
        }
        return Math.max(hObs, hNonHolonomic);
    }

    @Nullable
    private static CompleteCandidate tryAnalyticExpansion(
            SearchNode current, double goalX, double goalZ, @Nullable Pose2D goalPose,
            double minPlanRadius, NavGrid grid, VehicleFootprint footprint,
            SpeedEnvelope envelope, TrackingTuning tuning, PlannerConfig config) {

        List<AnalyticCurves.Curve> candidates = new ArrayList<>(3);
        if (goalPose != null) {
            // 同时试纯前进 Dubins 与含倒车 Reeds-Shepp：避免可前进直达时被 Reeds-Shepp 短距倒车误导
            candidates.add(AnalyticCurves.shortestDubins(current.pose, goalPose, minPlanRadius));
            if (config.allowReverse()) {
                candidates.add(AnalyticCurves.shortestReedsShepp(current.pose, goalPose, minPlanRadius));
            }
            // 再试“先对准目标朝向、再沿终朝向直行一段进场”：消除全舵圆弧直接收尾带来的末端航向滞后
            double approachDist = Math.min(2.0, minPlanRadius * 0.6);
            Pose2D preGoal = goalPose.advance(0.0, approachDist, true);
            if (current.pose.distanceTo(goalPose) > approachDist * 1.2
                    && grid.isPoseFree(preGoal, footprint)
                    && grid.isSegmentFree(preGoal, 0.0, approachDist, false, footprint)) {
                AnalyticCurves.Primitive approach = new AnalyticCurves.Primitive(0.0, approachDist, false);
                candidates.add(appendPrimitive(AnalyticCurves.shortestDubins(current.pose, preGoal, minPlanRadius), approach));
                if (config.allowReverse()) {
                    candidates.add(appendPrimitive(
                            AnalyticCurves.shortestReedsShepp(current.pose, preGoal, minPlanRadius), approach));
                }
            }
        } else {
            AnalyticCurves.Curve singleArc = AnalyticCurves.singleArcToPoint(
                    current.pose, goalX, goalZ, minPlanRadius, config.allowReverse());
            if (singleArc != null) {
                candidates.add(singleArc);
            }
            double bearing = Math.atan2(goalZ - current.pose.z(), goalX - current.pose.x());
            Pose2D bearingGoal = new Pose2D(goalX, goalZ, bearing);
            if (grid.isPoseFree(bearingGoal, footprint)) {
                candidates.add(AnalyticCurves.shortestDubins(current.pose, bearingGoal, minPlanRadius));
                if (config.allowReverse()) {
                    candidates.add(AnalyticCurves.shortestReedsShepp(current.pose, bearingGoal, minPlanRadius));
                }
            }
        }

        CompleteCandidate best = null;
        for (AnalyticCurves.Curve curve : candidates) {
            if (curve.primitives().isEmpty()) {
                continue;
            }
            CompleteCandidate evaluated = validateAndScoreCurve(
                    current, curve.primitives(), goalPose != null, minPlanRadius, grid, footprint, envelope, tuning, config);
            if (evaluated != null && (best == null || evaluated.totalCost < best.totalCost)) {
                best = evaluated;
            }
        }
        return best;
    }

    private static AnalyticCurves.Curve appendPrimitive(AnalyticCurves.Curve curve, AnalyticCurves.Primitive tail) {
        List<AnalyticCurves.Primitive> combined = new ArrayList<>(curve.primitives().size() + 1);
        combined.addAll(curve.primitives());
        combined.add(tail);
        return new AnalyticCurves.Curve(
                List.copyOf(combined), curve.totalLength() + tail.length(), curve.hasReverse() || tail.reverse());
    }

    @Nullable
    private static CompleteCandidate validateAndScoreCurve(
            SearchNode current, List<AnalyticCurves.Primitive> primitives, boolean alignTerminalHeading,
            double minPlanRadius, NavGrid grid, VehicleFootprint footprint,
            SpeedEnvelope envelope, TrackingTuning tuning, PlannerConfig config) {
        Pose2D cursor = current.pose;
        double cost = current.g;
        boolean hasPrev = current.hasPrev;
        boolean prevReverse = current.reverse;
        double prevCurvature = current.curvature;
        for (AnalyticCurves.Primitive primitive : primitives) {
            if (!grid.isSegmentFree(cursor, primitive.curvature(), primitive.length(), primitive.reverse(), footprint)) {
                return null;
            }
            Pose2D next = cursor.advance(primitive.curvature(), primitive.length(), primitive.reverse());
            double speed = segmentSpeed(primitive.curvature(), primitive.reverse(), envelope, tuning, config);
            cost += segmentCost(cursor, next, primitive.curvature(), primitive.length(), primitive.reverse(),
                    speed, hasPrev, prevReverse, prevCurvature, minPlanRadius, grid, footprint, config);
            cursor = next;
            hasPrev = true;
            prevReverse = primitive.reverse();
            prevCurvature = primitive.curvature();
        }
        // 位姿停靠时给“带着舵角收尾”加一笔回正代价（约 1 s），在空间允许时自然偏向先对准朝向再直线进场，
        // 避免高速接全舵短弧收尾导致执行器速率滞后而偏航。
        if (alignTerminalHeading && hasPrev && Math.abs(prevCurvature) > 1.0e-6) {
            cost += config.curvatureChangePenalty() * minPlanRadius * Math.abs(prevCurvature) * 4.0;
        }
        return new CompleteCandidate(current, primitives, cost);
    }

    private static boolean reachedGoal(Pose2D pose, double goalX, double goalZ,
                                       @Nullable Pose2D goalPose, PlannerConfig config) {
        if (pose.distanceTo(goalX, goalZ) > config.goalPositionTolerance()) {
            return false;
        }
        if (goalPose == null) {
            return true;
        }
        return Math.abs(pose.headingDeltaTo(goalPose.heading())) <= config.goalHeadingTolerance();
    }

    private static long stateKey(Pose2D pose, boolean reverse, NavGrid grid,
                                 int gridSpanX, int gridSpanZ, PlannerConfig config) {
        int gx = (int) Math.floor((pose.x() - grid.minX()) / config.xyResolution());
        int gz = (int) Math.floor((pose.z() - grid.minZ()) / config.xyResolution());
        gx = Math.max(0, Math.min(gridSpanX - 1, gx));
        gz = Math.max(0, Math.min(gridSpanZ - 1, gz));
        double normalizedHeading = pose.heading() + Math.PI; // (0, 2π]
        int bin = (int) Math.floor(normalizedHeading / (Math.PI * 2.0) * config.headingBins());
        bin = Math.floorMod(bin, config.headingBins());
        long cellIndex = (long) gz * gridSpanX + gx;
        return (cellIndex * config.headingBins() + bin) * 2L + (reverse ? 1L : 0L);
    }

    private static PlannedRoute reconstructRoute(CompleteCandidate solution) {
        List<AnalyticCurves.Primitive> raw = new ArrayList<>();
        SearchNode cursor = solution.leaf;
        while (cursor.parent != null) {
            raw.add(new AnalyticCurves.Primitive(cursor.curvature, cursor.length, cursor.reverse));
            cursor = cursor.parent;
        }
        Pose2D startPose = cursor.pose;
        Collections.reverse(raw);
        raw.addAll(solution.tail);

        if (raw.isEmpty()) {
            return new PlannedRoute(List.of(), 0.0, solution.totalCost);
        }

        // 先合并相邻的同向同曲率原语，再按换向点切分成有序单向段
        List<AnalyticCurves.Primitive> merged = new ArrayList<>(raw.size());
        for (AnalyticCurves.Primitive p : raw) {
            if (p.length() <= 1.0e-7) {
                continue;
            }
            if (!merged.isEmpty()) {
                AnalyticCurves.Primitive last = merged.get(merged.size() - 1);
                if (last.reverse() == p.reverse()
                        && Math.abs(last.curvature() - p.curvature()) <= CURVATURE_MERGE_EPS) {
                    merged.set(merged.size() - 1,
                            new AnalyticCurves.Primitive(last.curvature(), last.length() + p.length(), last.reverse()));
                    continue;
                }
            }
            merged.add(p);
        }

        List<PlannedRoute.Leg> legs = new ArrayList<>();
        double totalLength = 0.0;
        Pose2D pose = startPose;
        int i = 0;
        while (i < merged.size()) {
            boolean legReverse = merged.get(i).reverse();
            Pose2D legStart = pose;
            List<PlannedRoute.Segment> legSegments = new ArrayList<>();
            double legLength = 0.0;
            while (i < merged.size() && merged.get(i).reverse() == legReverse) {
                AnalyticCurves.Primitive p = merged.get(i++);
                legSegments.add(new PlannedRoute.Segment(p.curvature(), p.length()));
                legLength += p.length();
                pose = pose.advance(p.curvature(), p.length(), legReverse);
            }
            legs.add(new PlannedRoute.Leg(legReverse, legStart, pose, List.copyOf(legSegments), legLength));
            totalLength += legLength;
        }
        return new PlannedRoute(List.copyOf(legs), totalLength, solution.totalCost);
    }

    private record Action(double curvature, boolean reverse, double speed) {
    }

    private record CompleteCandidate(SearchNode leaf, List<AnalyticCurves.Primitive> tail, double totalCost) {
    }

    private static final class SearchNode {
        final Pose2D pose;
        @Nullable
        final SearchNode parent;
        final double curvature;
        final double length;
        final boolean reverse;
        final boolean hasPrev;
        final double g;
        final double f;

        SearchNode(Pose2D pose, @Nullable SearchNode parent, double curvature, double length,
                   boolean reverse, boolean hasPrev, double g, double f) {
            this.pose = pose;
            this.parent = parent;
            this.curvature = curvature;
            this.length = length;
            this.reverse = reverse;
            this.hasPrev = hasPrev;
            this.g = g;
            this.f = f;
        }
    }

    /** 原始类型开放寻址表（long 状态键 → 最小 g 代价），避免搜索期间大量 {@code Long/Double} 装箱。 */
    private static final class StateCostTable {

        private static final long EMPTY = Long.MIN_VALUE;

        private long[] keys;
        private double[] values;
        private int mask;
        private int size;
        private int threshold;

        StateCostTable(int expectedSize) {
            int cap = 16;
            while (cap < expectedSize * 2) {
                cap <<= 1;
            }
            this.keys = new long[cap];
            this.values = new double[cap];
            Arrays.fill(this.keys, EMPTY);
            this.mask = cap - 1;
            this.threshold = (int) (cap * 0.65);
        }

        double get(long key) {
            int slot = mix(key) & mask;
            while (true) {
                long existing = keys[slot];
                if (existing == EMPTY) {
                    return Double.POSITIVE_INFINITY;
                }
                if (existing == key) {
                    return values[slot];
                }
                slot = (slot + 1) & mask;
            }
        }

        boolean putIfBetter(long key, double cost) {
            if (size >= threshold) {
                rehash();
            }
            int slot = mix(key) & mask;
            while (true) {
                long existing = keys[slot];
                if (existing == EMPTY) {
                    keys[slot] = key;
                    values[slot] = cost;
                    size++;
                    return true;
                }
                if (existing == key) {
                    if (cost + 1.0e-9 < values[slot]) {
                        values[slot] = cost;
                        return true;
                    }
                    return false;
                }
                slot = (slot + 1) & mask;
            }
        }

        private void rehash() {
            long[] oldKeys = keys;
            double[] oldValues = values;
            int nextCap = oldKeys.length << 1;
            keys = new long[nextCap];
            values = new double[nextCap];
            Arrays.fill(keys, EMPTY);
            mask = nextCap - 1;
            threshold = (int) (nextCap * 0.65);
            for (int i = 0; i < oldKeys.length; i++) {
                long k = oldKeys[i];
                if (k == EMPTY) continue;
                int slot = mix(k) & mask;
                while (keys[slot] != EMPTY) {
                    slot = (slot + 1) & mask;
                }
                keys[slot] = k;
                values[slot] = oldValues[i];
            }
        }

        private static int mix(long key) {
            long h = key * 0x9E3779B97F4A7C15L;
            return (int) (h ^ (h >>> 32));
        }
    }
}
