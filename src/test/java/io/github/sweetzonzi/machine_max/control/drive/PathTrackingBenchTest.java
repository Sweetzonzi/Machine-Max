package io.github.sweetzonzi.machine_max.control.drive;

import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingTuning;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0 台架判据 T1、T2、T3、T6：跟踪律在简化动力学上的闭环表现。
 *
 * <p>夹具与判据来自 {@code docs/plan/计划中/载具系统-横向跟踪与自动驾驶实施计划.md}。
 * 全部用例只构造跟踪器与运动学模型，不启动 Minecraft、不建物理世界。</p>
 */
class PathTrackingBenchTest {

    /** 满载舵半径（m），与内容包默认值一致。 */
    private static final double MIN_RADIUS = 5.0;

    /** 标定侧向加速度（m/s²），与内容包默认值一致。 */
    private static final double LATERAL_ACCELERATION = 8.0;

    /** 跟踪器使用的标定包络。 */
    private static final SpeedEnvelope ENVELOPE = SpeedEnvelope.constant(MIN_RADIUS, LATERAL_ACCELERATION);

    /** 内容包默认的两个余量。 */
    private static final TrackingTuning TUNING = TrackingTuning.defaults(0.7, 0.7);

    /** 参考采样间距（m）。 */
    private static final double SPACING = 0.25;

    @Test
    @DisplayName("T1 直线阶跃：1 格初始偏移收敛，超调小于 10%")
    void straightStepConvergesWithoutOvershoot() {
        double nominal = 10.0;
        ReferencePath reference = ReferencePath.builder(SPACING)
                .line(300.0)
                .build(nominal, nominal, ENVELOPE, TUNING);
        // 车在参考右侧 1 格，航向与参考一致
        BicyclePlant plant = new BicyclePlant(ENVELOPE, 0.0, 1.0, 0.0, nominal);
        List<TrackingBench.Row> rows = TrackingBench.drive(reference, ENVELOPE, TUNING, plant, 12.0, "t1-straight-step");

        double overshoot = TrackingBench.min(rows, 0, rows.size(), TrackingBench.Row::lateralError);
        assertTrue(overshoot > -0.1,
                "1 格阶跃的超调应小于 10%，实测最低横向误差 " + overshoot + " m");

        int settledFrom = TrackingBench.indexAt(rows, 3.0);
        double settled = TrackingBench.maxAbs(rows, settledFrom, rows.size(), TrackingBench.Row::lateralError);
        assertTrue(settled < 0.1,
                "3 s（6 倍时间常数）内应收敛到 0.1 格内，实测 " + settled + " m");
    }

    @Test
    @DisplayName("T2 定圆：半径 30 m、车速 10 m/s，稳态误差小于 0.3，转向不贴限")
    void circleTracksWithinTolerance() {
        double nominal = 10.0;
        double radius = 30.0;
        ReferencePath reference = ReferencePath.builder(SPACING)
                .turn(radius, Math.PI * 2.0)
                .build(nominal, nominal, ENVELOPE, TUNING);
        BicyclePlant plant = new BicyclePlant(ENVELOPE, 0.0, 0.0, 0.0, nominal);
        List<TrackingBench.Row> rows = TrackingBench.drive(reference, ENVELOPE, TUNING, plant, 15.0, "t2-circle");

        int steadyFrom = TrackingBench.indexAt(rows, 5.0);
        double rms = TrackingBench.rms(rows, steadyFrom, rows.size(), TrackingBench.Row::lateralError);
        assertTrue(rms < 0.3, "定圆稳态 RMS 横向误差应小于 0.3，实测 " + rms + " m");

        double peakSteer = TrackingBench.maxAbs(rows, steadyFrom, rows.size(), TrackingBench.Row::steer);
        assertTrue(peakSteer < 0.999, "转向不应贴到物理满舵，实测 |u| 峰值 " + peakSteer);

        double meanSteer = TrackingBench.mean(rows, steadyFrom, rows.size(), row -> Math.abs(row.steer()));
        assertTrue(meanSteer > 0.30 && meanSteer < 0.50,
                "半径 30 m、车速 10 m/s 时 κ·R_base 约 0.42，实测均值 " + meanSteer);
    }

    @Test
    @DisplayName("T3 曲率阶跃：弯前减速，稳态转向反向次数小于 6")
    void curvatureStepDampensSteering() {
        List<TrackingBench.Row> rows = curvatureStepRun(TUNING, "t3-curvature-step");
        // 弯中稳态段：圆弧是 60~91.4 m，两端各留 6 m 过渡（约 0.6 s，略大于时间常数）。
        // 进弯的过渡从预览点越过分段处开始，出弯的过渡在预览点离开圆弧时开始（早于弧终点一个预览距离）。
        // 曲率阶跃在进出弯各会有一次“转早一点、再修回来”的过渡，那是参考本身不连续，
        // 不是控制律的振荡；判据要看的是稳态里有没有极限环。
        int from = TrackingBench.indexAtProgress(rows, 66.0);
        int to = TrackingBench.indexAtProgress(rows, 85.0);
        assertTrue(to - from > 20, "稳态段样本不足：" + (to - from) + " 拍");

        int reversals = TrackingBench.reversals(rows, from, to, TrackingBench.Row::steer, 0.002);
        assertTrue(reversals < 6, "弯中转向指令反向次数应小于 6，实测 " + reversals);

        double chatter = TrackingBench.maxStepChange(rows, from, to, TrackingBench.Row::steer);
        assertTrue(chatter < 0.02, "弯中转向指令逐拍变化应小于 0.02，实测 " + chatter);

        double peakError = TrackingBench.maxAbs(rows, 0, rows.size(), TrackingBench.Row::lateralError);
        assertTrue(peakError < 1.0, "曲率阶跃的横向误差应小于 1 格，实测 " + peakError + " m");

        double slowest = TrackingBench.min(rows, 0, rows.size(), TrackingBench.Row::speedLimit);
        assertTrue(slowest > 9.5 && slowest < 11.0,
                "半径 20 m 的弯按 0.7 余量限速约 10.6 m/s，实测剖面最低 " + slowest + " m/s");
    }

    @Test
    @DisplayName("T3 曲率阶跃：时间常数减半仍不发散")
    void halvedResponseTimeStaysBounded() {
        List<TrackingBench.Row> rows = curvatureStepRun(TUNING.withResponseTime(0.25), "t3-curvature-step-fast");
        double peakError = TrackingBench.maxAbs(rows, 0, rows.size(), TrackingBench.Row::lateralError);
        assertTrue(peakError < 1.5, "时间常数减半后横向误差应仍有界，实测 " + peakError + " m");
        double peakSteer = TrackingBench.maxAbs(rows, 0, rows.size(), TrackingBench.Row::steer);
        assertTrue(peakSteer <= 1.0, "转向指令不应越界，实测 " + peakSteer);
    }

    @Test
    @DisplayName("T6 低附着：车比标定滑，仍不发散")
    void lowGripStaysBounded() {
        double nominal = 10.0;
        double radius = 30.0;
        ReferencePath reference = ReferencePath.builder(SPACING)
                .turn(radius, Math.PI * 2.0)
                .build(nominal, nominal, ENVELOPE, TUNING);
        // 只降低被控对象的侧向附着，跟踪器仍按标定值算
        SpeedEnvelope grip = SpeedEnvelope.constant(MIN_RADIUS, LATERAL_ACCELERATION * 0.7);
        BicyclePlant plant = new BicyclePlant(grip, 0.0, 0.0, 0.0, nominal);
        List<TrackingBench.Row> rows = TrackingBench.drive(reference, ENVELOPE, TUNING, plant, 15.0, "t6-low-grip");

        int steadyFrom = TrackingBench.indexAt(rows, 5.0);
        double rms = TrackingBench.rms(rows, steadyFrom, rows.size(), TrackingBench.Row::lateralError);
        assertTrue(rms < 0.6, "低附着稳态 RMS 横向误差应小于 0.6，实测 " + rms + " m");
        double peakError = TrackingBench.maxAbs(rows, steadyFrom, rows.size(), TrackingBench.Row::lateralError);
        assertTrue(peakError < 1.5, "低附着不应发散，实测峰值 " + peakError + " m");
    }

    private static List<TrackingBench.Row> curvatureStepRun(TrackingTuning tuning, String csvName) {
        double nominal = 12.0;
        ReferencePath reference = ReferencePath.builder(SPACING)
                .line(60.0)
                .turn(20.0, Math.PI / 2.0)
                .line(60.0)
                .build(nominal, nominal, ENVELOPE, tuning);
        BicyclePlant plant = new BicyclePlant(ENVELOPE, 0.0, 0.0, 0.0, nominal);
        return TrackingBench.drive(reference, ENVELOPE, tuning, plant, 12.0, csvName);
    }
}
