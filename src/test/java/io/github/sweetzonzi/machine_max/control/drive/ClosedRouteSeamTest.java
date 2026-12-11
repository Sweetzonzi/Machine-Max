package io.github.sweetzonzi.machine_max.control.drive;

import io.github.sweetzonzi.machine_max.common.control.drive.AutoDriver;
import io.github.sweetzonzi.machine_max.common.control.drive.PathTracker;
import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingSnapshot;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingTuning;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 闭合参考的接缝契约：终点与起点是同一个几何位置，投影必须靠上一拍的弧长消歧。
 *
 * <p>闭合参考（{@code /mm autodrive circle}、绕圈的追击）的终点与起点重合。只按距离取最近点，
 * 停在接缝上的车会把两根候选都算成零距离，而往接缝后错一微米就只剩终点那一根，于是接管的第一拍
 * 就被判到终点、车当场收尾停住。判据因此分两层：几何层要求 {@link ReferencePath#project} 在等距
 * 候选里按弧长先验选入口一侧、跑圈时全程跟随弧长；适配层要求 {@link AutoDriver#finished()} 在
 * 整圈跑完之前不为真。</p>
 *
 * <p>全部用例只构造参考与跟踪器，不启动 Minecraft、不建物理世界。</p>
 */
class ClosedRouteSeamTest {

    /** 满载舵半径（m），与内容包默认值一致。 */
    private static final double MIN_RADIUS = 5.0;

    /** 标定侧向加速度（m/s²），与内容包默认值一致。 */
    private static final double LATERAL_ACCELERATION = 8.0;

    private static final SpeedEnvelope ENVELOPE = SpeedEnvelope.constant(MIN_RADIUS, LATERAL_ACCELERATION);

    private static final TrackingTuning TUNING = TrackingTuning.defaults(0.7, 0.7);

    /** 参考采样间距（m）。 */
    private static final double SPACING = 0.25;

    /** 环线半径（m），与 {@code /mm autodrive circle 12} 同一个几何。 */
    private static final double CIRCLE_RADIUS = 12.0;

    /** 名义车速（m/s）。 */
    private static final double SPEED = 5.0;

    /** 仿真里模拟的位姿舍入误差（格）：游戏侧控制点来自物理位姿，不是参考上的精确点。 */
    private static final double POSE_NOISE = 1.0e-5;

    private static ReferencePath circle() {
        return ReferencePath.builder(SPACING)
                .startAt(0.0, 0.0, 0.0)
                .turn(CIRCLE_RADIUS, Math.PI * 2.0)
                .build(SPEED, 0.5, ENVELOPE, TUNING);
    }

    /**
     * 回环跑道：去程与回程各 10 m，两端各一段 10 m 半径的半圆，全长约 82.8 m，终点与起点重合。
     *
     * <p>与整圆不同，它的去程与回程相隔 20 m，因此“接缝消歧”与“换到另一条分支”两件事可以分开测。</p>
     */
    private static ReferencePath circuit() {
        return ReferencePath.builder(SPACING)
                .startAt(0.0, 0.0, 0.0)
                .line(10.0)
                .turn(10.0, Math.PI)
                .line(10.0)
                .turn(10.0, -Math.PI)
                .build(SPEED, 0.5, ENVELOPE, TUNING);
    }

    @Test
    @DisplayName("T14 闭合参考的接缝：停在入口（含向后错位）都投影到起点一侧，不落到终点")
    void seamKeepsTheEntrySide() {
        ReferencePath path = circle();
        double length = path.length();
        assertEquals(0.0, path.start().x(), 1.0e-9, "几何起点是原点");
        assertEquals(0.0, path.start().s(), 1.0e-9, "起点弧长为零");
        assertEquals(0.0, length - path.end().s(), 1.0e-9, "终点弧长等于全长");

        // 位姿误差只有分寸量级，方向可以是任意一侧：向后错位时终点那一根严格更近，只按距离就会翻到终点
        double[] backward = {-1.0e-6, -1.0e-4, -1.0e-3, -1.0e-2};
        for (double offset : backward) {
            ReferencePath.Projection projection = path.project(offset, 0.0);
            assertEquals(0.0, projection.point().s(), 0.05,
                    "向后错 " + offset + " 格仍应投影到入口，实测弧长 " + projection.point().s()
                            + "（参考全长 " + length + "）");
            assertEquals(0.0, projection.lateralError(), 0.01,
                    "落在起点之后的错位被吸进夹到零的进度里，不该报成横向误差，实测 "
                            + projection.lateralError() + " m");
        }

        // 向前错位同样停在入口一侧：两种情况都离接缝不足容差
        ReferencePath.Projection forward = path.project(1.0e-3, 0.0);
        assertTrue(forward.point().s() < 0.05,
                "向前错 1 mm 仍应留在入口，实测弧长 " + forward.point().s());
    }

    @Test
    @DisplayName("T14 闭合参考绕整圈：投影弧长跟随真实弧长，跨接缝不跳回起点")
    void projectionFollowsAFullLap() {
        ReferencePath path = circle();
        double length = path.length();
        PathTracker tracker = new PathTracker(path, ENVELOPE, TUNING);
        int steps = (int) Math.round(length / SPACING);
        double worst = 0.0;
        double previous = 0.0;
        for (int i = 0; i <= steps; i++) {
            double s = Math.min(i * SPACING, length);
            ReferencePath.ReferencePoint point = path.sampleAt(s);
            TrackingSnapshot snapshot = tracker.update(
                    new Vec3(point.x() + POSE_NOISE, 0.0, point.z() - POSE_NOISE),
                    point.heading(), SPEED, TrackingBench.PERIOD);
            double progress = snapshot.progress();
            worst = Math.max(worst, Math.abs(progress - s));
            assertTrue(progress >= previous - 1.0,
                    "弧长 " + s + " m 处投影回到 " + progress + " m，跨接缝时不该跳回起点");
            previous = progress;
            assertTrue(Math.abs(snapshot.lateralError()) < 0.01,
                    "参考上的点横向误差应接近零，弧长 " + s + " m 处实测 " + snapshot.lateralError() + " m");
        }
        assertTrue(worst < 0.05, "整圈投影弧长应跟随真实弧长，实测最大偏差 " + worst + " m");
    }

    @Test
    @DisplayName("T14 闭合参考的第一拍不判终点：入口向后错 1 cm 时 finished() 仍为假")
    void closedRouteDoesNotFinishOnTheFirstTick() {
        ReferencePath path = circle();
        AutoDriver driver = new AutoDriver(path, ENVELOPE, TUNING);
        // 接管位置取自物理位姿，与装参考时的控制点差一个毫米级舍入；朝后错是最坏的一侧
        driver.advance(new Vec3(-0.01, 0.0, 0.0), 0.0, 0.0, TrackingBench.PERIOD);

        TrackingSnapshot snapshot = driver.snapshot();
        assertEquals(0.0, snapshot.progress(), 0.05,
                "第一拍的进度应在入口，实测 " + snapshot.progress() + " m（参考全长 " + path.length() + " m）");
        assertFalse(driver.finished(), "刚接管、还没起步时不能判成跑完");
    }

    @Test
    @DisplayName("T14 闭合参考跑完最后半米才判终点")
    void closedRouteFinishesOnlyAfterTheLap() {
        ReferencePath path = circle();
        double length = path.length();
        AutoDriver driver = new AutoDriver(path, ENVELOPE, TUNING);
        for (double s = 0.0; s <= length - 1.0; s += SPACING) {
            ReferencePath.ReferencePoint point = path.sampleAt(s);
            driver.advance(new Vec3(point.x(), 0.0, point.z()), point.heading(), SPEED, TrackingBench.PERIOD);
            assertFalse(driver.finished(), "弧长 " + s + " m 处（全长 " + length + " m）不该判完");
        }
        ReferencePath.ReferencePoint end = path.end();
        driver.advance(new Vec3(end.x(), 0.0, end.z()), end.heading(), SPEED, TrackingBench.PERIOD);
        assertTrue(driver.finished(), "绕到终点应判完");
    }

    @Test
    @DisplayName("T14 距离差远大于容差时按真实最近点走：去程的车投到回程上是换分支，不是消歧")
    void genuineBranchChangeStillUsesTheNearestPoint() {
        ReferencePath path = circuit();
        // 去程 5 m 处（弧长 5 m），但车已经在回程上：回程最近点是弧长 41.42 + 5 = 46.42 m，距离 20 m
        ReferencePath.Projection projection = path.project(5.0, 20.0, 5.0);
        assertEquals(46.42, projection.point().s(), 0.2,
                "与先验相距 41 m 的真实最近点必须胜出，实测弧长 " + projection.point().s());
        assertEquals(0.0, projection.lateralError(), 0.01, "车正落在回程上，横向误差应为零");
    }

    @Test
    @DisplayName("T14 带先验的投影在折返参考上不锁死：先验在入口也能解到回程")
    void hintNeverLocksOntoThePreviousBranch() {
        ReferencePath path = circuit();
        // 先验停在入口（弧长 0），车却已经跑到回程中段：窗内最近点差 20 m，超过重捕容差
        ReferencePath.Projection projection = path.project(5.0, 20.0, 0.0);
        assertEquals(46.42, projection.point().s(), 0.2,
                "先验在入口时仍要按真实最近点解到回程，实测弧长 " + projection.point().s());
    }
}
