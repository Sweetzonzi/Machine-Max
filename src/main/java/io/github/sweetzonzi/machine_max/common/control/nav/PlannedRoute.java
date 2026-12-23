package io.github.sweetzonzi.machine_max.common.control.nav;

import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingTuning;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 规划器的分段输出：按前进/倒车换向点切分成有序的单向段（{@link Leg}）。
 *
 * <p>每个 {@link Leg} 内部全是同向的定曲率直线与圆弧原语，可通过 {@link Leg#toReferencePath}
 * 无损构造成 {@link ReferencePath} 交给 {@code AutoDriver}/{@code PathTracker} 执行；
 * 换向点（段间边界）在构建剖面时将出口车速压到 0，车辆自然刹停后再切下一段，
 * 与车控 {@code abs(v) < 0.5} 的无人自动换挡方向门天然对齐。</p>
 *
 * <p>线程：不可变值对象，任意线程可读。</p>
 *
 * @param legs 有序单向段列表（可为空，表示起点已在目标容差内）
 * @param totalLength 全程总弧长（m）
 * @param totalCost 规划器评估的总时间代价（s，含换挡/倒车/曲率跳变惩罚）
 */
public record PlannedRoute(List<Leg> legs, double totalLength, double totalCost) {

    /**
     * 一段定曲率原语。
     *
     * @param curvature 转向曲率（1/m），正值为右打，0 为直线
     * @param length 弧长（m），正数
     */
    public record Segment(double curvature, double length) {
    }

    /**
     * 一段单向行驶（全前进或全倒车）的路径。
     *
     * @param reverse 是否为倒车段
     * @param start 本段起点位姿
     * @param end 本段终点位姿
     * @param segments 合并后的定曲率原语序列
     * @param length 本段总弧长（m）
     */
    public record Leg(boolean reverse, Pose2D start, Pose2D end, List<Segment> segments, double length) {

        /**
         * 将本单向段直接转换为带速度剖面的 {@link ReferencePath}。
         *
         * @param spacing 采样间距上限（m）
         * @param nominalSpeed 本段名义巡航车速（m/s）
         * @param entrySpeed 入口车速（m/s），非负
         * @param exitSpeed 出口车速上限（m/s），换向点与最终停靠点通常取 {@code 0.0}
         * @param envelope 车控包络
         * @param tuning 跟踪参数
         * @return 可直接喂给 {@code AutoDriver} / {@code PathTracker} 的参考轨迹
         */
        public ReferencePath toReferencePath(double spacing, double nominalSpeed, double entrySpeed,
                                             double exitSpeed, SpeedEnvelope envelope, TrackingTuning tuning) {
            ReferencePath.Builder builder = ReferencePath.builder(spacing)
                    .startAt(start.x(), start.z(), start.heading())
                    .reverse(reverse);
            for (Segment segment : segments) {
                builder.arc(segment.curvature(), segment.length());
            }
            return builder.build(nominalSpeed, entrySpeed, exitSpeed, envelope, tuning);
        }
    }

    /** 规划结果状态。 */
    public enum Status {
        /** 找到无碰撞可行路径。 */
        SUCCESS,
        /** 2D 障碍势场已确认起点与目标不连通，或搜索穷尽全部可达状态仍无解。 */
        UNREACHABLE,
        /** 达到节点扩展预算上限仍未找到解。 */
        BUDGET_EXCEEDED,
        /** 起点本身处于碰撞或越界状态。 */
        INVALID_START,
        /** 目标点本身处于碰撞或越界状态。 */
        INVALID_GOAL
    }

    /**
     * 一次规划请求的完整返回。
     *
     * @param status 结果状态
     * @param route 成功时的分段路径；失败时为 {@code null}
     * @param expandedNodes 本次搜索实际扩展的节点数
     */
    public record Result(Status status, @Nullable PlannedRoute route, int expandedNodes) {

        public boolean isSuccess() {
            return status == Status.SUCCESS && route != null;
        }
    }

    /** 全程换向（前进↔倒车）次数。 */
    public int gearSwitches() {
        return Math.max(0, legs.size() - 1);
    }

    /** 全程是否包含倒车段。 */
    public boolean usesReverse() {
        for (Leg leg : legs) {
            if (leg.reverse()) {
                return true;
            }
        }
        return false;
    }

    /** 终点位姿；空路线时返回 {@code null}。 */
    @Nullable
    public Pose2D endPose() {
        return legs.isEmpty() ? null : legs.get(legs.size() - 1).end();
    }
}
