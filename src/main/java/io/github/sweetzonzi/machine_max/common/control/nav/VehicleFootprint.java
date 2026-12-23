package io.github.sweetzonzi.machine_max.common.control.nav;

import java.util.List;

/**
 * 载具平面包络：将底盘矩形自动分解为沿纵轴分布的覆盖圆序列。
 *
 * <p>坐标系以车控的控制点（{@code computedSteeringCenter}）为原点：前悬 {@code frontExtent} 沿车头方向，
 * 后悬 {@code rearExtent} 沿车尾方向，{@code halfWidth} 为半车宽。规划器不直接对旋转矩形逐格光栅化，
 * 而是按覆盖圆逐个查询 {@link NavGrid}：开阔地先用外接圆 {@link #circumscribedRadius()} 一次早退放行，
 * 贴近障碍时再逐圆查精确距离，兼顾窄巷精度与搜索速度。</p>
 *
 * <p>线程：构造完成后所有字段只读，任意线程可读。</p>
 */
public final class VehicleFootprint {

    /** 单圆相对半宽允许的最大膨胀比例，超出时自动增加圆数以减少窄巷虚胖。 */
    private static final double MAX_RADIAL_INFLATION = 1.15;

    /** 自动分解的覆盖圆数量上限，避免极细长车辆生成过多碰撞样本。 */
    private static final int MAX_CIRCLES = 8;

    /**
     * 沿车身纵轴布置的一个覆盖圆。
     *
     * @param longitudinalOffset 圆心相对控制点沿车头方向的偏移（m），正值朝前、负值朝后
     * @param radius 覆盖圆半径（m），已含安全边距
     */
    public record Circle(double longitudinalOffset, double radius) {
    }

    private final double rearExtent;
    private final double frontExtent;
    private final double halfWidth;
    private final double safetyMargin;
    private final double inscribedRadius;
    private final double circumscribedRadius;
    private final List<Circle> circles;

    /**
     * 以相对控制点的前后悬、半宽与安全边距构造平面包络。
     *
     * @param rearExtent 控制点到车尾的距离（m），非负
     * @param frontExtent 控制点到车头的距离（m），非负，且与 {@code rearExtent} 之和须为正
     * @param halfWidth 半车宽（m），须为正
     * @param safetyMargin 额外安全边距（m），非负
     * @throws IllegalArgumentException 任一尺寸非有限或越界
     */
    public VehicleFootprint(double rearExtent, double frontExtent, double halfWidth, double safetyMargin) {
        if (!Double.isFinite(rearExtent) || rearExtent < 0.0) {
            throw new IllegalArgumentException("后悬必须是非负有限数（m），实际为 " + rearExtent);
        }
        if (!Double.isFinite(frontExtent) || frontExtent < 0.0) {
            throw new IllegalArgumentException("前悬必须是非负有限数（m），实际为 " + frontExtent);
        }
        if (rearExtent + frontExtent <= 0.0) {
            throw new IllegalArgumentException("车长必须为正（m）");
        }
        if (!Double.isFinite(halfWidth) || halfWidth <= 0.0) {
            throw new IllegalArgumentException("半车宽必须是有限正数（m），实际为 " + halfWidth);
        }
        if (!Double.isFinite(safetyMargin) || safetyMargin < 0.0) {
            throw new IllegalArgumentException("安全边距必须是非负有限数（m），实际为 " + safetyMargin);
        }
        this.rearExtent = rearExtent;
        this.frontExtent = frontExtent;
        this.halfWidth = halfWidth;
        this.safetyMargin = safetyMargin;
        this.inscribedRadius = halfWidth + safetyMargin;
        this.circles = decompose(rearExtent, frontExtent, halfWidth, safetyMargin);
        double maxReach = 0.0;
        for (Circle circle : circles) {
            maxReach = Math.max(maxReach, Math.abs(circle.longitudinalOffset()) + circle.radius());
        }
        this.circumscribedRadius = maxReach;
    }

    /**
     * 由载具底盘局部 AABB 与转向中心偏移构造平面包络。
     *
     * <p>遵循 Machine-Max 车体局部坐标约定：局部 {@code -Z} 为车头方向，{@code +Z} 为车尾方向，
     * {@code X} 为横向。横向不对称时取左右到控制点中心线的较大值作为半宽，保证两侧都留够净空。</p>
     *
     * @param minX 底盘局部最小 X（格）
     * @param maxX 底盘局部最大 X（格）
     * @param minZ 底盘局部最小 Z（格，车头一侧）
     * @param maxZ 底盘局部最大 Z（格，车尾一侧）
     * @param steeringCenterX 控制点在底盘局部系下的 X（格）
     * @param steeringCenterZ 控制点在底盘局部系下的 Z（格）
     * @param safetyMargin 额外安全边距（m），非负
     * @return 平面包络
     */
    public static VehicleFootprint fromLocalBounds(
            double minX, double maxX, double minZ, double maxZ,
            double steeringCenterX, double steeringCenterZ, double safetyMargin) {
        if (maxX <= minX || maxZ <= minZ) {
            throw new IllegalArgumentException(
                    "局部 AABB 尺寸必须为正：x=[" + minX + ", " + maxX + "], z=[" + minZ + ", " + maxZ + "]");
        }
        double front = Math.max(0.0, steeringCenterZ - minZ);
        double rear = Math.max(0.0, maxZ - steeringCenterZ);
        double halfWidth = Math.max(Math.abs(minX - steeringCenterX), Math.abs(maxX - steeringCenterX));
        return new VehicleFootprint(rear, front, halfWidth, safetyMargin);
    }

    public double rearExtent() {
        return rearExtent;
    }

    public double frontExtent() {
        return frontExtent;
    }

    public double halfWidth() {
        return halfWidth;
    }

    public double safetyMargin() {
        return safetyMargin;
    }

    /**
     * 车体内切圆半径（半车宽加安全边距）。
     *
     * <p>2D 障碍启发式用它过滤掉“任何朝向都塞不进去”的狭缝格子。</p>
     *
     * @return 内切半径（m）
     */
    public double inscribedRadius() {
        return inscribedRadius;
    }

    /**
     * 以控制点为圆心的整车外接圆半径。
     *
     * <p>若控制点处到最近障碍的净空不小于该值，整车在任意航向下都必然无碰撞，可一次放行。</p>
     *
     * @return 外接半径（m）
     */
    public double circumscribedRadius() {
        return circumscribedRadius;
    }

    /**
     * 沿车身纵轴排列的覆盖圆列表（不可变）。
     *
     * @return 覆盖圆列表，至少包含 1 个圆
     */
    public List<Circle> circles() {
        return circles;
    }

    private static List<Circle> decompose(double rear, double front, double halfWidth, double margin) {
        double length = rear + front;
        int count = 1;
        while (count < MAX_CIRCLES) {
            double halfSpan = length / (2.0 * count);
            double coverRadius = Math.hypot(halfWidth, halfSpan);
            if (coverRadius <= halfWidth * MAX_RADIAL_INFLATION) {
                break;
            }
            count++;
        }
        double span = length / count;
        double radius = Math.hypot(halfWidth, span * 0.5) + margin;
        Circle[] result = new Circle[count];
        for (int i = 0; i < count; i++) {
            double offset = -rear + span * (i + 0.5);
            result[i] = new Circle(offset, radius);
        }
        return List.of(result);
    }
}
