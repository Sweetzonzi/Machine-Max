package io.github.sweetzonzi.machine_max.common.mech.projectile;

import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.TrajectoryStep;

/** 物理线程一次有序地形遍历的局部状态。长度以格输入，内部稳定距离以毫米结算。 */
final class ProjectilePath {
    private final BallisticProjectileType type;
    private final float mass, density, entrySpeed, entryPen, exponent, d, floor;
    private double spent, airSpeedRatio = 1;
    private double cursor;
    double state, covered, remaining;

    /**
     * 物理线程冻结本次扫描的入射条件。
     *
     * @param type 弹种
     * @param mass 本步质量，kg
     * @param density 段首空气密度，归一值
     * @param speed 入射速率，m/s
     * @param pen 入射基础穿深，mm RHA
     * @param state 有符号稳定距离，mm
     * @param covered 前方已由离散装甲接触结算的实距，mm
     */
    ProjectilePath(BallisticProjectileType type, float mass, float density, float speed, float pen,
                   float state, float covered) {
        this.type = type;
        this.mass = mass;
        this.density = density;
        entrySpeed = speed;
        entryPen = pen;
        remaining = pen;
        exponent = type.getPenetrationVelocityCoefficient();
        d = type.getStableDistance();
        floor = type.getUnstablePenFactor();
        this.state = state;
        this.covered = covered;
    }

    /**
     * 物理线程推进切片间的空隙和末尾的自由飞行。离散命中已结算的视厚度只推进一次。
     *
     * @param end 从扫描起点量起的实际距离，m
     */
    void airTo(double end) {
        double mm = Math.max(0, end - cursor) * 1000;
        cursor = end;
        double overlap = Math.min(covered, mm);
        covered -= overlap;
        mm -= overlap;
        if (!(d > 0 && state <= 0 && mm > 0)) return;
        double retention = TrajectoryStep.extraDragRetention(type.getBallisticConfig(), mass, density,
                type.getUnstableDragMultiplier(), ProjectileStability.airExposure(d, state, mm));
        state = ProjectileStability.advance(d, state, mm, 0);
        if (retention == 1) return;
        if (exponent == 0) {
            airSpeedRatio *= retention;
        } else {
            remaining *= Math.pow(retention, exponent);
            spent = entryPen - remaining;
        }
    }

    /**
     * 物理线程扣除本片防护，求取穿出点或材料内停点。
     *
     * @param end 切片末端至扫描起点距离，m
     * @param armor 每米实心占比加权防护，mm RHA/m
     * @param weight 每毫米的稳定消耗，含实心占比
     * @return 实际到达位置至扫描起点距离，m
     */
    double solidTo(double end, double armor, double weight) {
        double mm = Math.max(0, end - cursor) * 1000;
        double overlap = Math.min(mm, covered);
        double efficiency = ProjectileStability.efficiency(d, state, floor);
        double overlapCost = overlap > 0 ? overlap / efficiency : 0;
        double equivalent = overlapCost + ProjectileStability.equivalentLength(d, state, mm - overlap, weight, floor);
        spent += armor * (equivalent * 0.001);
        double left = Penetration.remaining(entryPen, spent);
        if (left <= 0) {
            double allowance = armor > 0 ? remaining * 1000 / armor : 0;
            mm = allowance <= overlapCost ? allowance * efficiency : overlap +
                    ProjectileStability.depth(d, state, mm - overlap, weight, floor, allowance - overlapCost);
            end = cursor + mm * 0.001;
        }
        state = ProjectileStability.advance(d, state, Math.max(0, mm - covered), weight);
        covered = Math.max(0, covered - mm);
        cursor = end;
        remaining = left;
        return end;
    }

    /**
     * 物理线程读取当前速度，常穿深弹仅受空气段额外阻力影响。
     *
     * @return 速率，m/s
     */
    float speed() {
        return (float) (airSpeedRatio * Penetration.exitSpeed(entrySpeed, entryPen, remaining, exponent));
    }
}
