package io.github.sweetzonzi.machine_max.control.drive;

import io.github.sweetzonzi.machine_max.common.control.drive.PathTracker;
import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingSnapshot;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingTuning;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleFunction;

/**
 * P0 台架的闭环夹具：把手写的参考、跟踪器与 {@link BicyclePlant} 接成一条 20 Hz 的闭环，
 * 逐拍记录快照，并把轨迹写成 CSV 供绘图脚本使用。
 *
 * <p>CSV 落在 {@code build/drive-bench/} 下，不是产品产物：断言只读内存里的行，绘图脚本读盘上的 CSV。
 * 写盘失败会直接失败用例——图是台架的一半产出，静默丢掉比失败更糟。</p>
 *
 * <p>线程：单线程使用。</p>
 */
final class TrackingBench {

    /** 控制周期（s）：与主线程 20 tps 对齐。 */
    static final double PERIOD = 0.05;

    /** 台架记录的原始数值目录，相对于项目根。 */
    private static final Path DUMP_DIRECTORY = Path.of("build", "drive-bench");

    /**
     * 一拍记录。
     *
     * @param time 时刻（s）
     * @param progress 参考上的投影弧长（m）
     * @param lateralError 横向误差（m），正值为车在参考右侧
     * @param headingError 航向误差（rad）
     * @param steer 归一化转向
     * @param speedLimit 车速指令（m/s）
     * @param speed 实际车速（m/s）
     * @param planDeceleration 本拍规划用减速度（m/s²）
     * @param curvatureReference 垂足处参考曲率（1/m）
     * @param curvatureFeedForward 前馈曲率（1/m）
     * @param curvatureFeedback 反馈曲率（1/m）
     * @param curvatureDamping 阻尼曲率（1/m）
     * @param trim 转向偏置
     * @param throttle 油门（正值为前进驱动，负值为倒车驱动）
     * @param brake 制动踏板
     * @param x 后轴中心 X 坐标（格）
     * @param z 后轴中心 Z 坐标（格）
     * @param saturated 转向是否贴到物理满舵
     */
    record Row(
            double time,
            double progress,
            double lateralError,
            double headingError,
            double steer,
            double speedLimit,
            double speed,
            double planDeceleration,
            double curvatureReference,
            double curvatureFeedForward,
            double curvatureFeedback,
            double curvatureDamping,
            double trim,
            double throttle,
            double brake,
            double x,
            double z,
            boolean saturated) {
    }

    private TrackingBench() {
    }

    /**
     * 跑一段闭环并记录逐拍数据。
     *
     * @param reference 参考轨迹
     * @param envelope 跟踪器使用的包络，通常是标定值
     * @param tuning 跟踪参数
     * @param plant 被控对象
     * @param duration 仿真时长（s）
     * @param csvName CSV 文件名（不含扩展名），传入空串则不写盘
     * @return 逐拍记录，长度是 {@code duration / PERIOD + 1}
     */
    static List<Row> drive(ReferencePath reference, SpeedEnvelope envelope, TrackingTuning tuning,
                           BicyclePlant plant, double duration, String csvName) {
        PathTracker tracker = new PathTracker(reference, envelope, tuning);
        int ticks = (int) Math.round(duration / PERIOD);
        List<Row> rows = new ArrayList<>(ticks + 1);
        for (int i = 0; i <= ticks; i++) {
            TrackingSnapshot snapshot = tracker.update(plant.position(), plant.heading(), plant.speed(), PERIOD);
            rows.add(new Row(
                    i * PERIOD,
                    snapshot.progress(),
                    snapshot.lateralError(),
                    snapshot.headingError(),
                    snapshot.steer(),
                    snapshot.speedLimit(),
                    snapshot.speed(),
                    snapshot.planDeceleration(),
                    snapshot.curvatureReference(),
                    snapshot.curvatureFeedForward(),
                    snapshot.curvatureFeedback(),
                    snapshot.curvatureDamping(),
                    snapshot.trim(),
                    snapshot.command().throttle(),
                    snapshot.command().brake(),
                    plant.position().x,
                    plant.position().z,
                    snapshot.steerSaturated()));
            if (i < ticks) {
                plant.advance(snapshot.command(), PERIOD);
            }
        }
        if (!csvName.isEmpty()) {
            writeCsv(csvName, rows);
        }
        return rows;
    }

    /**
     * 第一行的下标：时刻不早于给定值。
     *
     * @param rows 记录
     * @param time 时刻（s）
     * @return 下标，全部行都早于该时刻时返回 {@code rows.size()}
     */
    static int indexAt(List<Row> rows, double time) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).time() >= time) {
                return i;
            }
        }
        return rows.size();
    }

    /**
     * 区间内的均方根。
     *
     * @param rows 记录
     * @param from 起始下标（含）
     * @param to 结束下标（不含）
     * @param selector 取值函数
     * @return 均方根，区间为空时返回 0
     */
    static double rms(List<Row> rows, int from, int to, ToDoubleFunction<Row> selector) {
        double sum = 0.0;
        int count = 0;
        for (int i = Math.max(0, from); i < Math.min(rows.size(), to); i++) {
            double value = selector.applyAsDouble(rows.get(i));
            sum += value * value;
            count++;
        }
        return count == 0 ? 0.0 : Math.sqrt(sum / count);
    }

    /**
     * 区间内绝对值的最大值。
     *
     * @param rows 记录
     * @param from 起始下标（含）
     * @param to 结束下标（不含）
     * @param selector 取值函数
     * @return 最大绝对值，区间为空时返回 0
     */
    static double maxAbs(List<Row> rows, int from, int to, ToDoubleFunction<Row> selector) {
        double max = 0.0;
        for (int i = Math.max(0, from); i < Math.min(rows.size(), to); i++) {
            max = Math.max(max, Math.abs(selector.applyAsDouble(rows.get(i))));
        }
        return max;
    }

    /**
     * 区间内取值的最小值。
     *
     * @param rows 记录
     * @param from 起始下标（含）
     * @param to 结束下标（不含）
     * @param selector 取值函数
     * @return 最小值，区间为空时返回 0
     */
    static double min(List<Row> rows, int from, int to, ToDoubleFunction<Row> selector) {
        double min = Double.MAX_VALUE;
        for (int i = Math.max(0, from); i < Math.min(rows.size(), to); i++) {
            min = Math.min(min, selector.applyAsDouble(rows.get(i)));
        }
        return min == Double.MAX_VALUE ? 0.0 : min;
    }

    /**
     * 区间内取值的均值。
     *
     * @param rows 记录
     * @param from 起始下标（含）
     * @param to 结束下标（不含）
     * @param selector 取值函数
     * @return 均值，区间为空时返回 0
     */
    static double mean(List<Row> rows, int from, int to, ToDoubleFunction<Row> selector) {
        double sum = 0.0;
        int count = 0;
        for (int i = Math.max(0, from); i < Math.min(rows.size(), to); i++) {
            sum += selector.applyAsDouble(rows.get(i));
            count++;
        }
        return count == 0 ? 0.0 : sum / count;
    }

    /**
     * 统计区间内取值方向翻转的次数，忽略小于死区的变化。
     *
     * <p>用于“转向指令反向前次数”这类判据：平台段的一阶差分为 0，不构成翻转。</p>
     *
     * @param rows 记录
     * @param from 起始下标（含）
     * @param to 结束下标（不含）
     * @param selector 取值函数
     * @param deadband 判定为有效变化的差值下限
     * @return 方向翻转次数
     */
    static int reversals(List<Row> rows, int from, int to, ToDoubleFunction<Row> selector, double deadband) {
        int reversals = 0;
        int lastDirection = 0;
        for (int i = Math.max(0, from) + 1; i < Math.min(rows.size(), to); i++) {
            double delta = selector.applyAsDouble(rows.get(i)) - selector.applyAsDouble(rows.get(i - 1));
            if (Math.abs(delta) < deadband) {
                continue;
            }
            int direction = delta > 0.0 ? 1 : -1;
            if (lastDirection != 0 && direction != lastDirection) {
                reversals++;
            }
            lastDirection = direction;
        }
        return reversals;
    }

    /**
     * 区间内相邻两拍差值的最大绝对值，用来量化指令的逐拍抖动。
     *
     * @param rows 记录
     * @param from 起始下标（含）
     * @param to 结束下标（不含）
     * @param selector 取值函数
     * @return 最大逐拍变化，区间不足两拍时返回 0
     */
    static double maxStepChange(List<Row> rows, int from, int to, ToDoubleFunction<Row> selector) {
        double max = 0.0;
        for (int i = Math.max(0, from) + 1; i < Math.min(rows.size(), to); i++) {
            double delta = selector.applyAsDouble(rows.get(i)) - selector.applyAsDouble(rows.get(i - 1));
            max = Math.max(max, Math.abs(delta));
        }
        return max;
    }

    /**
     * 第一行的下标：参考弧长不早于给定值。
     *
     * @param rows 记录
     * @param progress 弧长（m）
     * @return 下标，全部行都早于该弧长时返回 {@code rows.size()}
     */
    static int indexAtProgress(List<Row> rows, double progress) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).progress() >= progress) {
                return i;
            }
        }
        return rows.size();
    }

    private static void writeCsv(String name, List<Row> rows) {
        StringBuilder builder = new StringBuilder(
                "time,progress,lateral_error,heading_error,steer,speed_limit,speed,plan_deceleration,"
                        + "curvature_reference,curvature_feedforward,curvature_feedback,curvature_damping,"
                        + "trim,throttle,brake,x,z,saturated\n");
        for (Row row : rows) {
            builder.append(String.format(Locale.ROOT,
                    "%.4f,%.4f,%.6f,%.6f,%.6f,%.5f,%.5f,%.4f,%.8f,%.8f,%.8f,%.8f,%.6f,%.5f,%.5f,%.5f,%.5f,%b%n",
                    row.time(), row.progress(), row.lateralError(), row.headingError(), row.steer(),
                    row.speedLimit(), row.speed(), row.planDeceleration(), row.curvatureReference(),
                    row.curvatureFeedForward(), row.curvatureFeedback(), row.curvatureDamping(), row.trim(),
                    row.throttle(), row.brake(), row.x(), row.z(), row.saturated()));
        }
        try {
            Files.createDirectories(DUMP_DIRECTORY);
            Files.writeString(DUMP_DIRECTORY.resolve(name + ".csv"), builder, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException("写出台架数据失败：" + name, exception);
        }
    }
}
