package io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy;

import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.buoyancy.BuoyancyConditions;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * 客户端主线程按呈现位姿寻找水线。每辆活跃车各持有一份探针和浮箱条件，
 * 只查已加载的水方块，不接触服务端物理步的流体批次。
 */
public final class VehicleWaterContact {
    private final Map<SubPart, BuoyancyConditions> hulls = new IdentityHashMap<>();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private final Vector3f arm = new Vector3f();
    private final Probe[] probes = {
            new Probe(1, 1), new Probe(1, -1), new Probe(-1, 1), new Probe(-1, -1),
            new Probe(0, 1), new Probe(0, -1), new Probe(0, 0)
    };

    /** 两侧迎水点，窄船体或单侧触水允许重合。 */
    public record Hull(Vec3 left, Vec3 right) {}

    /** 一整条履带的出水点、甩水方向、有效划水速度和深水标志。 */
    public record Wash(Vec3 position, Vec3 direction, double speed, boolean submerged) {}

    /** 迎水边缘、尾部、舷侧和最低点各取一个代表点，查询次数与浮箱密度无关。 */
    private static final class Probe {
        final int forward, side;
        double score, x, y, z, margin, surface, across;

        /**
         * 客户端主线程预置选点方向，两轴均为零时取最低点。
         * @param forward 前后权重，取 -1、0、1
         * @param side 两侧权重，取 -1、0、1
         */
        Probe(int forward, int side) {
            this.forward = forward;
            this.side = side;
        }
    }

    /**
     * 客户端主线程按水平运动方向选出船体两侧实测水线，倒车自动调换首尾。
     * @param vehicle 载具
     * @param direction 水平运动单位向量，静止时取水平参考方向
     * @return 可见的水线，干燥或深潜时为空
     */
    @Nullable
    public Hull hull(VehicleCore vehicle, Vec3 direction) {
        hulls.keySet().removeIf(p -> p.isRemoved || p.part.assembly != vehicle);
        for (Probe probe : probes) probe.score = Double.NEGATIVE_INFINITY;
        Vec3 center = vehicle.getPosition();
        Vec3 side = new Vec3(-direction.z, 0, direction.x);
        for (var part : vehicle.partMap.values()) {
            for (var sub : part.subParts.values()) {
                if (sub.isRemoved || sub.attr.getBuoyancyGeometry().pointCount() == 0) continue;
                var boxes = hulls.computeIfAbsent(sub, BuoyancyConditions::new);
                if (!boxes.update()) continue;
                Vec3 origin = sub.getPresentationPosition();
                var rotation = sub.getPresentationRotation();
                for (int b = 0; b < boxes.enabled.length; b++) {
                    if (!boxes.enabled[b]) continue;
                    var box = boxes.geometry.boxes.get(b);
                    for (var p : box.points()) {
                        rotation.transform(arm.set(p.x(), p.y(), p.z()));
                        double x = origin.x + arm.x, z = origin.z + arm.z;
                        double y = origin.y + arm.y - p.diameter() * 0.5;
                        double along = (x - center.x) * direction.x + (z - center.z) * direction.z;
                        double across = (x - center.x) * side.x + (z - center.z) * side.z;
                        for (var probe : probes) {
                            double score = along * probe.forward + across * probe.side - (y - center.y);
                            if (score <= probe.score) continue;
                            probe.score = score;
                            probe.x = x;
                            probe.y = y;
                            probe.z = z;
                            probe.margin = Math.min(0.75, 0.5 * Math.sqrt(p.volume() / box.attr().volumeRatio() / p.diameter()));
                        }
                    }
                }
            }
        }
        Probe left = null, right = null;
        double bestLeft = Double.NEGATIVE_INFINITY, bestRight = Double.NEGATIVE_INFINITY;
        for (var probe : probes) {
            if (!Double.isFinite(probe.score)) continue;
            double y = surface(vehicle.level, probe.x, probe.y, probe.z);
            if (!Double.isFinite(y)) continue;
            probe.surface = y;
            double dx = probe.x - center.x, dz = probe.z - center.z;
            double along = dx * direction.x + dz * direction.z;
            double across = probe.across = dx * side.x + dz * side.z;
            if (along + across > bestLeft) {
                bestLeft = along + across;
                left = probe;
            }
            if (along - across > bestRight) {
                bestRight = along - across;
                right = probe;
            }
        }
        if (left == null || right == null) return null;
        // 装甲车辆的排水舱常比翼子板窄。用两侧履带中心估计可见舷缘，限制跨部件外推距离。
        double low = 0, high = 0;
        for (var link : vehicle.trackLinks) {
            var sprocket = link.sprocket();
            if (sprocket == null || !link.isBuilt() || link.isDisposed()) continue;
            double lateral = sprocket.getPresentationPosition().subtract(center).dot(side);
            high = Math.max(high, lateral);
            low = Math.min(low, lateral);
        }
        return new Hull(edge(vehicle.level, left, side, high), edge(vehicle.level, right, side.reverse(), -low));
    }

    /**
     * 客户端主线程把格心推至舷侧，岸边以有水的格心兜底。
     * @param level 采样世界
     * @param probe 候选格心的底部高度和边距
     * @param side 指向舷外的水平单位向量
     * @param track 舷侧最外履带至中线的距离，米
     * @return 实际有水的水面坐标
     */
    private Vec3 edge(Level level, Probe probe, Vec3 side, double track) {
        double margin = Math.clamp(track - Math.abs(probe.across), probe.margin, probe.margin + 0.7) + 0.2;
        double x = probe.x + side.x * margin, z = probe.z + side.z * margin;
        double y = surface(level, x, probe.y, z);
        return Double.isFinite(y) ? new Vec3(x, y, z) : new Vec3(probe.x, probe.surface, probe.z);
    }

    /**
     * 客户端主线程用轮轴与世界向下方向确定下轮缘切线，沿拨水方向选择最后一个湿轮。
     * 单条履带按下行程估算一簇水花，只上报一次浸水形心。
     * @param link 载具上的履带
     * @return 当前划水表现，停转、干燥、断带或未启用划水时为空
     */
    @Nullable
    public Wash track(TrackLink link) {
        var sprocket = link.sprocket();
        if (sprocket == null || link.isDisposed() || !link.isBuilt() || link.isBroken()
                || link.attr().waterPropulsion().isEmpty()) return null;
        float belt = link.signedBeltSpeed();
        if (!(Math.abs(belt) > 0.2f)) return null;
        var axis = sprocket.getPresentationRotation().transform(arm.set(1, 0, 0));
        Vec3 tangent = new Vec3(axis.z, 0, -axis.x).normalize();
        if (tangent.lengthSqr() < 0.5) return null;
        double slip = SparkMathKt.toVec3(sprocket.getLinearVelocity()).dot(tangent) + belt;
        Vec3 direction = slip < 0 ? tangent.reverse() : tangent;
        Vec3 end = null, sum = Vec3.ZERO;
        double best = Double.NEGATIVE_INFINITY, immersion = 0;
        int count = 0;
        boolean deep = false;
        for (var member : link.members()) {
            if (member.isDestroyed() || member.getMaxActiveWheelRadius() <= 0) continue;
            Vec3 center = member.getPresentationPosition();
            double bottom = center.y - member.getMaxWheelRadius();
            double y = surface(member.level, center.x, bottom, center.z);
            if (Double.isNaN(y)) continue;
            sum = sum.add(center);
            count++;
            double projection = center.dot(direction);
            if (projection <= best) continue;
            best = projection;
            deep = !Double.isFinite(y);
            end = deep ? center : new Vec3(center.x, y, center.z);
            immersion = deep ? 1 : Math.min(1, (y - bottom) / link.attr().thicknessMeters());
        }
        link.reportWaterContact(count == 0 ? null : sum.scale(1d / count));
        double speed = Math.min(Math.abs(slip), Math.abs(belt)) * immersion;
        return end != null && speed > 0.35 ? new Wash(end, direction, speed, deep) : null;
    }

    /**
     * 客户端主线程从接水点沿连续水柱向上查找，水下遮挡或超过两米的水柱仅允许气泡。
     * @param level 采样世界
     * @param x 世界 X
     * @param y 接水点高度
     * @param z 世界 Z
     * @return 水面高度，干燥为 NaN，深水或封闭水柱为负无穷
     */
    private double surface(Level level, double x, double y, double z) {
        cursor.set(x, y, z);
        if (!level.hasChunkAt(cursor)) return Double.NaN;
        for (int i = 0; i <= 2; i++) {
            var fluid = level.getFluidState(cursor);
            if (!fluid.is(FluidTags.WATER)) return Double.NaN;
            double top = cursor.getY() + fluid.getHeight(level, cursor);
            if (top <= y) return Double.NaN;
            cursor.move(0, 1, 0);
            if (level.getFluidState(cursor).is(FluidTags.WATER)) continue;
            if (top - y > 2 || level.getBlockState(cursor).isSolidRender(level, cursor))
                return Double.NEGATIVE_INFINITY;
            return top;
        }
        return Double.NEGATIVE_INFINITY;
    }
}
