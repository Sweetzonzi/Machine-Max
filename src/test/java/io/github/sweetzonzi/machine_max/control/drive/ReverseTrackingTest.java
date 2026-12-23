package io.github.sweetzonzi.machine_max.control.drive;

import io.github.sweetzonzi.machine_max.common.control.drive.AutoDriver;
import io.github.sweetzonzi.machine_max.common.control.drive.DriveCommand;
import io.github.sweetzonzi.machine_max.common.control.drive.PathTracker;
import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingSnapshot;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingTuning;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 倒车段跟踪与末端刹停的闭环验证（纯 Java，不依赖世界与注册表）。
 */
class ReverseTrackingTest {

    private static final double DT = 0.05;
    private static final SpeedEnvelope ENVELOPE = SpeedEnvelope.constant(2.0, 20.0);
    private static final TrackingTuning TUNING = TrackingTuning.defaults(0.7, 0.7);

    @Test
    @DisplayName("倒车直线阶跃：1 格初始偏移稳定收敛，油门为负")
    void reverseStraightStepConverges() {
        double nominal = 3.0;
        ReferencePath reference = ReferencePath.builder(0.25)
                .startAt(0.0, 0.0, 0.0)
                .reverse()
                .line(40.0)
                .build(nominal, 0.5, 0.0, ENVELOPE, TUNING);
        assertTrue(reference.isReverse(), "参考应标记为倒车段");
        assertEquals(-40.0, reference.end().x(), 1.0e-6, "朝 +X 倒车 40 m 终点应在 x = -40");
        assertEquals(0.0, reference.end().heading(), 1.0e-6, "直线倒车航向不变");

        BicyclePlant plant = new BicyclePlant(ENVELOPE, 0.0, 1.0, 0.0, 0.0);
        AutoDriver driver = new AutoDriver(reference, ENVELOPE, TUNING);

        boolean sawNegativeThrottle = false;
        double minErrorAfterSettle = Double.POSITIVE_INFINITY;
        double maxAbsErrorAfterSettle = 0.0;
        for (int tick = 0; tick < 400 && !driver.finished(); tick++) {
            TrackingSnapshot snap = driver.advance(plant.position(), plant.heading(), plant.speed(), DT);
            if (snap.command().throttle() < -0.05) {
                sawNegativeThrottle = true;
            }
            assertTrue(snap.command().throttle() <= 0.0, "倒车段不应产生正前进油门");
            if (tick >= 120) {
                minErrorAfterSettle = Math.min(minErrorAfterSettle, snap.lateralError());
                maxAbsErrorAfterSettle = Math.max(maxAbsErrorAfterSettle, Math.abs(snap.lateralError()));
            }
            plant.advance(snap.command(), DT);
        }

        assertTrue(sawNegativeThrottle, "倒车过程应输出负油门");
        assertTrue(driver.finished(), "倒车直线应在时限内跑完");
        assertTrue(maxAbsErrorAfterSettle < 0.15,
                "倒车收敛后横向误差应小于 0.15 m，实测 " + maxAbsErrorAfterSettle);
        assertTrue(plant.position().distanceTo(new Vec3(-40.0, 0.0, 0.0)) < 0.8,
                "终点位置应落在目标 0.8 m 内，实测 " + plant.position());
    }

    @Test
    @DisplayName("倒车定弧：右打方向盘倒车 90°，车头向左转 90° 且稳定跟踪")
    void reverseArcTracksAccurately() {
        double radius = 4.0;
        double arcLen = radius * Math.PI * 0.5;
        ReferencePath reference = ReferencePath.builder(0.2)
                .startAt(0.0, 0.0, 0.0)
                .reverse()
                .arc(1.0 / radius, arcLen)
                .build(3.0, 0.5, 0.0, ENVELOPE, TUNING);

        // 右打方向盘（κ = +1/R）倒车 90°：圆心在 (0, +4)，终点 (-4, +4)，车头航向 -π/2
        assertEquals(-radius, reference.end().x(), 1.0e-5);
        assertEquals(radius, reference.end().z(), 1.0e-5);
        assertEquals(-Math.PI * 0.5, ReferencePath.wrapAngle(reference.end().heading()), 1.0e-5);

        BicyclePlant plant = new BicyclePlant(ENVELOPE, 0.0, 0.0, 0.0, 0.0);
        AutoDriver driver = new AutoDriver(reference, ENVELOPE, TUNING);
        double maxAbsError = 0.0;
        for (int tick = 0; tick < 200 && !driver.finished(); tick++) {
            TrackingSnapshot snap = driver.advance(plant.position(), plant.heading(), plant.speed(), DT);
            maxAbsError = Math.max(maxAbsError, Math.abs(snap.lateralError()));
            plant.advance(snap.command(), DT);
        }
        assertTrue(driver.finished(), "倒车 90° 弧应跑完");
        assertTrue(maxAbsError < 0.25, "倒车定弧横向误差应小于 0.25 m，实测 " + maxAbsError);
        assertTrue(Math.abs(ReferencePath.wrapAngle(plant.heading() - (-Math.PI * 0.5))) < Math.toRadians(6.0),
                "倒车定弧终点航向误差应小于 6°，实测 " + Math.toDegrees(plant.heading()));
    }

    @Test
    @DisplayName("反向滑行保护：仍向前滑行时切入倒车参考，先踩脚刹停住再挂倒挡")
    void oppositeSpeedBrakesBeforeReversing() {
        ReferencePath reversePath = ReferencePath.builder(0.25)
                .startAt(0.0, 0.0, 0.0)
                .reverse()
                .line(15.0)
                .build(3.0, 1.0, 0.0, ENVELOPE, TUNING);
        PathTracker tracker = new PathTracker(reversePath, ENVELOPE, TUNING);

        // 车仍以 +4.0 m/s 向前滑行
        TrackingSnapshot snap = tracker.update(new Vec3(0.0, 0.0, 0.0), 0.0, 4.0, DT);
        DriveCommand cmd = snap.command();
        assertEquals(0.0, cmd.throttle(), 1.0e-9, "仍在向前滑动时不得输出倒车油门");
        assertTrue(cmd.brake() > 0.2, "仍在向前滑动时必须踩脚刹");

        // 闭环在 BicyclePlant 上：应先刹停再倒回 -15 m
        BicyclePlant plant = new BicyclePlant(ENVELOPE, 0.0, 0.0, 0.0, 4.0);
        AutoDriver driver = new AutoDriver(reversePath, ENVELOPE, TUNING);
        for (int tick = 0; tick < 300 && !driver.finished(); tick++) {
            TrackingSnapshot s = driver.advance(plant.position(), plant.heading(), plant.speed(), DT);
            plant.advance(s.command(), DT);
        }
        assertTrue(driver.finished(), "带正向初速切入倒车段最终应刹停并完成倒车");
        assertTrue(plant.speed() <= 0.0, "完成倒车后速度不应为正");
    }
}
