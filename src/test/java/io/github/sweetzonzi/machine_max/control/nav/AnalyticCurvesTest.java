package io.github.sweetzonzi.machine_max.control.nav;

import io.github.sweetzonzi.machine_max.common.control.nav.AnalyticCurves;
import io.github.sweetzonzi.machine_max.common.control.nav.Pose2D;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 解析曲线（Dubins 6 族、Reeds-Shepp 48 族与单圆弧到点）的几何精确性属性测试。
 */
class AnalyticCurvesTest {

    private static Pose2D integrate(Pose2D start, AnalyticCurves.Curve curve) {
        Pose2D pose = start;
        for (AnalyticCurves.Primitive p : curve.primitives()) {
            pose = pose.advance(p.curvature(), p.length(), p.reverse());
        }
        return pose;
    }

    @Test
    @DisplayName("Dubins 6 族：2000 组随机起终点精确积分到目标且不含倒车")
    void dubinsHitsEveryRandomTargetExactly() {
        Random rng = new Random(20261223L);
        for (int i = 0; i < 2000; i++) {
            double r = 1.5 + rng.nextDouble() * 6.0;
            Pose2D start = new Pose2D(
                    (rng.nextDouble() - 0.5) * 40.0,
                    (rng.nextDouble() - 0.5) * 40.0,
                    (rng.nextDouble() - 0.5) * Math.PI * 2.0);
            Pose2D goal = new Pose2D(
                    start.x() + (rng.nextDouble() - 0.5) * 30.0,
                    start.z() + (rng.nextDouble() - 0.5) * 30.0,
                    (rng.nextDouble() - 0.5) * Math.PI * 2.0);
            AnalyticCurves.Curve curve = AnalyticCurves.shortestDubins(start, goal, r);
            assertTrue(!curve.hasReverse(), "Dubins 曲线不得包含倒车段");
            Pose2D end = integrate(start, curve);
            double posErr = end.distanceTo(goal);
            double headErr = Math.abs(end.headingDeltaTo(goal.heading()));
            assertTrue(posErr < 1.0e-5,
                    "第 " + i + " 组 Dubins 位置误差过大：" + posErr + " (start=" + start + ", goal=" + goal + ")");
            assertTrue(headErr < 1.0e-5,
                    "第 " + i + " 组 Dubins 航向误差过大：" + headErr + " (start=" + start + ", goal=" + goal + ")");
        }
    }

    @Test
    @DisplayName("Reeds-Shepp 48 族：2000 组随机起终点精确积分且不长于 Dubins")
    void reedsSheppHitsEveryRandomTargetAndNeverLongerThanDubins() {
        Random rng = new Random(20261224L);
        int reverseBetterCount = 0;
        for (int i = 0; i < 2000; i++) {
            double r = 1.5 + rng.nextDouble() * 5.0;
            Pose2D start = new Pose2D(
                    (rng.nextDouble() - 0.5) * 20.0,
                    (rng.nextDouble() - 0.5) * 20.0,
                    (rng.nextDouble() - 0.5) * Math.PI * 2.0);
            Pose2D goal = new Pose2D(
                    start.x() + (rng.nextDouble() - 0.5) * 18.0,
                    start.z() + (rng.nextDouble() - 0.5) * 18.0,
                    (rng.nextDouble() - 0.5) * Math.PI * 2.0);
            AnalyticCurves.Curve dubins = AnalyticCurves.shortestDubins(start, goal, r);
            AnalyticCurves.Curve rs = AnalyticCurves.shortestReedsShepp(start, goal, r);
            Pose2D end = integrate(start, rs);
            double posErr = end.distanceTo(goal);
            double headErr = Math.abs(end.headingDeltaTo(goal.heading()));
            assertTrue(posErr < 1.0e-5,
                    "第 " + i + " 组 Reeds-Shepp 位置误差过大：" + posErr
                            + " (start=" + start + ", goal=" + goal + ", prims=" + rs.primitives() + ")");
            assertTrue(headErr < 1.0e-5,
                    "第 " + i + " 组 Reeds-Shepp 航向误差过大：" + headErr
                            + " (start=" + start + ", goal=" + goal + ", prims=" + rs.primitives() + ")");
            assertTrue(rs.totalLength() <= dubins.totalLength() + 1.0e-5,
                    "Reeds-Shepp 弧长不应长于 Dubins：RS=" + rs.totalLength() + ", Dubins=" + dubins.totalLength());
            if (rs.hasReverse() && rs.totalLength() + 0.1 < dubins.totalLength()) {
                reverseBetterCount++;
            }
        }
        assertTrue(reverseBetterCount > 500, "随机近距工况里应有大量倒车更短的样本，实测 " + reverseBetterCount);
    }

    @Test
    @DisplayName("单圆弧到点：前方与后方可及点精确命中，曲率不超限")
    void singleArcToPointHitsExactCoordinates() {
        double r = 3.0;
        Pose2D start = new Pose2D(5.0, 5.0, 0.3);

        // 前方偏右目标
        AnalyticCurves.Curve fwd = AnalyticCurves.singleArcToPoint(start, 14.0, 9.0, r, true);
        assertNotNull(fwd, "前方温和偏右点应存在单圆弧连接");
        assertTrue(!fwd.hasReverse(), "前方点应前进连接");
        Pose2D endFwd = integrate(start, fwd);
        assertTrue(endFwd.distanceTo(14.0, 9.0) < 1.0e-6, "前进单弧应精确命中目标");
        for (AnalyticCurves.Primitive p : fwd.primitives()) {
            assertTrue(Math.abs(p.curvature()) <= 1.0 / r + 1.0e-9);
        }

        // 正后方偏左目标
        AnalyticCurves.Curve rev = AnalyticCurves.singleArcToPoint(start, -4.0, 1.0, r, true);
        assertNotNull(rev, "后方温和偏置点允许倒车时应存在单弧连接");
        assertTrue(rev.hasReverse(), "后方点应走倒车单弧");
        Pose2D endRev = integrate(start, rev);
        assertTrue(endRev.distanceTo(-4.0, 1.0) < 1.0e-6, "倒车单弧应精确命中目标");
    }
}
