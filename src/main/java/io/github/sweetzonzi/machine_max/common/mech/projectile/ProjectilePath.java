package io.github.sweetzonzi.machine_max.common.mech.projectile;

import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.TrajectoryStep;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;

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

    /** 局部空间内一条线段与单格碰撞盒集的穿透区间及进出面法线。 */
    record BlockRaySpan(double tEnter, double tExit, Vec3 enterNormal, Vec3 exitNormal) {}

    /**
     * 计算局部线段 {@code start → start + delta} 与方块碰撞子盒集合的合并穿透区间。
     *
     * @param start 局部起点（格）
     * @param delta 局部线段向量（格）
     * @param pos   方块局部坐标
     * @param boxes 该方块在局部格坐标 {@code [0, 1]³} 内的碰撞子盒
     * @return 有效穿透区间与进出面法线；线段未命中任何子盒或穿透长度为零时返回 null
     */
    @Nullable
    static BlockRaySpan rayBlockSpan(Vec3 start, Vec3 delta, BlockPos pos, List<AABB> boxes) {
        if (boxes.isEmpty()) return null;
        double minEnter = Double.POSITIVE_INFINITY;
        double maxExit = Double.NEGATIVE_INFINITY;
        Vec3 enterNormal = null;
        Vec3 exitNormal = null;

        int bx = pos.getX(), by = pos.getY(), bz = pos.getZ();
        for (int i = 0; i < boxes.size(); i++) {
            AABB box = boxes.get(i);
            double minX = bx + box.minX, maxX = bx + box.maxX;
            double minY = by + box.minY, maxY = by + box.maxY;
            double minZ = bz + box.minZ, maxZ = bz + box.maxZ;

            double tEnter = 0.0;
            double tExit = 1.0;
            int enterAxis = -1, exitAxis = -1;
            double enterSign = 0.0, exitSign = 0.0;

            if (Math.abs(delta.x) > 1e-12) {
                double inv = 1.0 / delta.x;
                double t0 = (minX - start.x) * inv;
                double t1 = (maxX - start.x) * inv;
                double sign0 = -1.0, sign1 = 1.0;
                if (t0 > t1) {
                    double tmp = t0; t0 = t1; t1 = tmp;
                    sign0 = 1.0; sign1 = -1.0;
                }
                if (t0 > tEnter) { tEnter = t0; enterAxis = 0; enterSign = sign0; }
                if (t1 < tExit) { tExit = t1; exitAxis = 0; exitSign = sign1; }
            } else if (start.x < minX || start.x > maxX) {
                continue;
            }

            if (Math.abs(delta.y) > 1e-12) {
                double inv = 1.0 / delta.y;
                double t0 = (minY - start.y) * inv;
                double t1 = (maxY - start.y) * inv;
                double sign0 = -1.0, sign1 = 1.0;
                if (t0 > t1) {
                    double tmp = t0; t0 = t1; t1 = tmp;
                    sign0 = 1.0; sign1 = -1.0;
                }
                if (t0 > tEnter) { tEnter = t0; enterAxis = 1; enterSign = sign0; }
                if (t1 < tExit) { tExit = t1; exitAxis = 1; exitSign = sign1; }
            } else if (start.y < minY || start.y > maxY) {
                continue;
            }

            if (Math.abs(delta.z) > 1e-12) {
                double inv = 1.0 / delta.z;
                double t0 = (minZ - start.z) * inv;
                double t1 = (maxZ - start.z) * inv;
                double sign0 = -1.0, sign1 = 1.0;
                if (t0 > t1) {
                    double tmp = t0; t0 = t1; t1 = tmp;
                    sign0 = 1.0; sign1 = -1.0;
                }
                if (t0 > tEnter) { tEnter = t0; enterAxis = 2; enterSign = sign0; }
                if (t1 < tExit) { tExit = t1; exitAxis = 2; exitSign = sign1; }
            } else if (start.z < minZ || start.z > maxZ) {
                continue;
            }

            if (tEnter >= tExit - 1e-9) continue;
            if (tEnter < minEnter) {
                minEnter = tEnter;
                enterNormal = axisNormal(enterAxis, enterSign);
            }
            if (tExit > maxExit) {
                maxExit = tExit;
                exitNormal = axisNormal(exitAxis, exitSign);
            }
        }
        if (!(maxExit > minEnter + 1e-7)) return null;
        double len = delta.length();
        Vec3 dir = len > 1e-9 ? delta.scale(1.0 / len) : new Vec3(0, 1, 0);
        if (enterNormal == null) enterNormal = dir.reverse();
        if (exitNormal == null) exitNormal = dir;
        return new BlockRaySpan(minEnter, maxExit, enterNormal, exitNormal);
    }

    @Nullable
    private static Vec3 axisNormal(int axis, double sign) {
        return switch (axis) {
            case 0 -> new Vec3(sign, 0.0, 0.0);
            case 1 -> new Vec3(0.0, sign, 0.0);
            case 2 -> new Vec3(0.0, 0.0, sign);
            default -> null;
        };
    }
}
