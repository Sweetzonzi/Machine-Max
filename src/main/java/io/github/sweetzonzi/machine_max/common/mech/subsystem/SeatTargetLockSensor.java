package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractViewpointSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CameraSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetAcquisition;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetLighting;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.ClipContext;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 座位当前获取源的目标候选求值器。
 *
 * <p>每个座位只读取当前确认的观察来源：实体设备按自身参考面积、量程、照明、最大可达范围与
 * 可转方向包络判定；座位虚拟观察者按自己的 360° 与固定座位锚点判定。排序使用渲染方向，
 * 但不影响资格。本类不持锁，锁定生命周期归 {@link SeatSubsystem}。</p>
 */
final class SeatTargetLockSensor {
    private static final double REFERENCE_HALF_FOV_RADIANS =
            Math.toRadians(AbstractViewpointSubsystemStaticAttr.REFERENCE_FOV / 2.0);
    private static final Comparator<Candidate> ORDER =
            Comparator.comparingDouble(Candidate::angleError)
                    .thenComparingDouble(Candidate::distanceSqr);

    private final SeatSubsystem seat;
    private final List<Candidate> candidates = new ArrayList<>();

    SeatTargetLockSensor(SeatSubsystem seat) {
        this.seat = Objects.requireNonNull(seat, "seat");
    }

    /**
     * 重建本座位当前来源的候选，并按观察方向排序后写入三张输出表。
     *
     * @param observationPosition 渲染相机位置，仅用于排序；可为 {@code null}
     * @param observationForward  渲染方向，仅用于排序；可为 {@code null}
     * @param searchOutput        发现接触输出，先清空
     * @param lockOutput          锁定候选输出，先清空
     * @param identifiableOutput  此刻满足识别门的接触输出，先清空；调用方只用于当 tick 呈现
     */
    void collect(@Nullable Vec3 observationPosition, @Nullable Vec3 observationForward,
                 List<Target> searchOutput, List<Target> lockOutput, List<Target> identifiableOutput) {
        Objects.requireNonNull(searchOutput, "searchOutput");
        Objects.requireNonNull(lockOutput, "lockOutput");
        Objects.requireNonNull(identifiableOutput, "identifiableOutput");
        searchOutput.clear();
        lockOutput.clear();
        identifiableOutput.clear();
        collectCandidates(observationPosition, observationForward);
        for (Candidate candidate : candidates) {
            searchOutput.add(candidate.target());
            if (candidate.lockable()) lockOutput.add(candidate.target());
            if (candidate.identifiable()) identifiableOutput.add(candidate.target());
        }
    }

    /**
     * 在当前来源的锁定候选中按身份查找目标；服务端受理与客户端候选表使用同一判定。
     *
     * @param identity 请求锁定的目标身份
     * @return 仍通过完整锁定获取门的同一目标；没有时为 {@code null}
     */
    @Nullable
    Target findLockCandidate(TargetIdentity identity) {
        Objects.requireNonNull(identity, "identity");
        collectCandidates(null, null);
        for (Candidate candidate : candidates) {
            if (candidate.lockable() && TargetIdentity.of(candidate.target()).equals(identity)) {
                return candidate.target();
            }
        }
        return null;
    }

    /**
     * 按当前来源参考面积与目标此刻的投影求获取瞬间的尺寸系数。
     *
     * <p>不含倍率与照明因子；调用方成功获取后把它冻结进保持上限。</p>
     *
     * @param target 已通过锁定候选判定的目标
     * @return 位于尺寸标定区间的视觉系数；来源失效、配置缺失或几何非法时返回 {@link Double#NaN}
     */
    double sigmaAtAcquire(Target target) {
        if (!seat.hasCurrentTargetSource()) return Double.NaN;
        ViewpointTargeting targeting = seat.currentTargeting();
        if (targeting == null || !targeting.canLock()) return Double.NaN;
        AbstractViewpointSubsystem entity = seat.currentEntityViewpoint();
        Vec3 origin;
        if (entity != null) {
            AimPose pose = entity.samplePose(1);
            if (pose == null) return Double.NaN;
            origin = pose.position();
        } else {
            origin = seat.targetLockAnchor();
        }
        if (origin == null) return Double.NaN;
        Vec3 point = target.point(1);
        double extent = target.visualExtent(origin.subtract(point));
        return TargetAcquisition.visualSigma(extent, targeting.referenceSilhouetteArea());
    }

    private void collectCandidates(@Nullable Vec3 observationPosition, @Nullable Vec3 observationForward) {
        candidates.clear();
        if (!seat.hasCurrentTargetSource()) return;
        ViewpointTargeting targeting = seat.currentTargeting();
        if (targeting == null) return;
        Entity observer = seat.targetSensorObserver();
        if (observer == null) return;
        AbstractViewpointSubsystem entity = seat.currentEntityViewpoint();
        boolean virtual = entity == null;
        Vec3 origin;
        Vec3 axis = null;
        double halfAngleCosine = -1.0;
        if (virtual) {
            origin = seat.targetLockAnchor();
            if (origin == null) return;
        } else {
            if (!seat.hasViewCandidate(entity)) return;
            AimPose pose = entity.samplePose(1);
            if (pose == null) return;
            origin = pose.position();
            axis = pose.forward();
            if (axis == null || axis.lengthSqr() < 1.0e-12) return;
            axis = axis.normalize();
            halfAngleCosine = Math.cos(sensorHalfAngle(entity));
        }
        if (!finite(origin)) return;
        double maxSearchRange = targeting.searchRange() * TargetAcquisition.SIGMA_MAX;
        if (!(maxSearchRange > 0.0) || !Double.isFinite(maxSearchRange)) return;
        double maxSearchRangeSquared = maxSearchRange * maxSearchRange;
        AABB bounds = TargetManager.boundsAround(origin, maxSearchRange);
        VehicleCore vehicle = seat.getVehicleCore();
        Vec3 normalizedObservationForward = finite(observationPosition) && finite(observationForward)
                && observationForward.lengthSqr() >= 1.0e-8 ? observationForward.normalize() : null;
        Vec3 sourceOrigin = origin;
        Vec3 sourceAxis = axis;
        double sourceCosHalfAngle = halfAngleCosine;
        TargetManager.forEachTarget(seat.getLevel(), bounds, target -> {
            if (!target.isLockable() || isOwnTarget(target, vehicle, observer)) return;
            Vec3 point = target.point(1);
            if (!finite(point)) return;
            Vec3 offset = point.subtract(sourceOrigin);
            double distanceSquared = offset.lengthSqr();
            if (!(distanceSquared <= maxSearchRangeSquared) || !Double.isFinite(distanceSquared)) return;
            double distance = Math.sqrt(distanceSquared);
            Vec3 targetToViewer = sourceOrigin.subtract(point);
            double extent = target.visualExtent(targetToViewer);
            double sigma = TargetAcquisition.visualSigma(extent, targeting.referenceSilhouetteArea());
            double maximumSearch = targeting.searchRange() * sigma;
            if (!(distance <= maximumSearch)) return;
            double alignment = -1.0;
            if (!virtual) {
                if (!(distanceSquared > 1.0e-8)) return;
                alignment = sourceAxis.dot(offset.scale(1.0 / distance));
                if (alignment < sourceCosHalfAngle) return;
            }
            BlockHitResult obstruction = seat.getLevel().clip(new ClipContext(sourceOrigin, point,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, observer));
            if (obstruction.getType() != BlockHitResult.Type.MISS) return;
            double lightFactor = TargetLighting.sample(seat.getLevel(), target, sourceOrigin,
                    targeting.nightVision()).lightFactor();
            // P5 前实体按最大有效范围求值；倍率因子为 1，虚拟观察者同样固定无缩放。
            TargetAcquisition.AcquisitionRanges ranges = TargetAcquisition.rangesForExtent(
                    targeting, extent, 1.0f, 1.0f, lightFactor);
            if (ranges.search() == null || !(distance <= ranges.search())) return;
            boolean lockable = ranges.lock() != null && distance <= ranges.lock();
            boolean identifiable = ranges.identify() != null && distance <= ranges.identify();
            double angleError;
            double priorityDistanceSquared = distanceSquared;
            if (normalizedObservationForward != null) {
                Vec3 observationOffset = point.subtract(observationPosition);
                double observationDistanceSquared = observationOffset.lengthSqr();
                if (observationDistanceSquared > 1.0e-8) {
                    double observationAlignment = normalizedObservationForward.dot(
                            observationOffset.scale(1.0 / Math.sqrt(observationDistanceSquared)));
                    angleError = 1.0 - observationAlignment;
                    priorityDistanceSquared = observationDistanceSquared;
                } else {
                    angleError = 0.0;
                }
            } else {
                angleError = virtual ? 0.0 : 1.0 - alignment;
            }
            addCandidate(target, angleError, priorityDistanceSquared, lockable, identifiable);
        });
        candidates.sort(ORDER);
    }

    /**
     * 实体视点在当前阶段的方向语义：基准前向的可转行程包络加参考 FOV 半角。
     * 竖直或水平连续回转覆盖全球面时，总包络封顶在 180°。
     *
     * @param viewpoint 实体观察设备
     * @return 方向门半角，单位为弧度，位于 {@code [REFERENCE_HALF_FOV, π]}
     */
    static double sensorHalfAngle(AbstractViewpointSubsystem viewpoint) {
        double envelopeDegrees = 0.0;
        if (viewpoint instanceof CameraSubsystem camera) {
            CameraSubsystemStaticAttr attr = camera.attr.staticAttribute;
            envelopeDegrees = Math.max(Math.max(Math.abs(attr.minPitch), Math.abs(attr.maxPitch)),
                    Math.abs(attr.yawLimit) / 2.0);
        }
        if (!Double.isFinite(envelopeDegrees)) return Math.PI;
        double total = REFERENCE_HALF_FOV_RADIANS + Math.toRadians(envelopeDegrees);
        return Math.clamp(total, REFERENCE_HALF_FOV_RADIANS, Math.PI);
    }

    private void addCandidate(Target target, double angleError, double distanceSqr,
                              boolean lockable, boolean identifiable) {
        for (int i = 0; i < candidates.size(); i++) {
            Candidate existing = candidates.get(i);
            if (existing.target() != target) continue;
            if (angleError < existing.angleError()
                    || (angleError == existing.angleError() && distanceSqr < existing.distanceSqr())) {
                candidates.set(i, new Candidate(target, angleError, distanceSqr, lockable, identifiable));
            }
            return;
        }
        candidates.add(new Candidate(target, angleError, distanceSqr, lockable, identifiable));
    }

    /** 排除本载具自身、自身碰撞箱以及本车载员（含操作者），避免视点把己方单位列为目标。 */
    private boolean isOwnTarget(Target target, @Nullable VehicleCore vehicle, Entity observer) {
        if (target instanceof EntityTarget entityTarget) {
            Entity entity = entityTarget.entity();
            if (entity == observer) return true;
            if (vehicle == null) return false;
            Entity actor = vehicle.getActorEntity();
            if (entity == actor || actor != null && entity.getVehicle() == actor) return true;
            return entity instanceof IEntityMixin mixin
                    && mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem otherSeat
                    && otherSeat.getVehicleCore() == vehicle;
        }
        if (vehicle == null) return false;
        if (target instanceof VehicleCore targetVehicle) return targetVehicle == vehicle;
        if (target instanceof HitBox hitBox) return hitBox.getSubPart().getPart().assembly == vehicle;
        return false;
    }

    private static boolean finite(Vec3 vector) {
        return vector != null && Double.isFinite(vector.x) && Double.isFinite(vector.y) && Double.isFinite(vector.z);
    }

    /** 候选的观察方向偏差、观察距离与当前能力门结果，只用于排序和输出分类。 */
    private record Candidate(Target target, double angleError, double distanceSqr,
                             boolean lockable, boolean identifiable) {
    }
}
