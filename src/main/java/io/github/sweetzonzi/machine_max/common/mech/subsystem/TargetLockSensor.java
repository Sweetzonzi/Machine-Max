package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractViewpointSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CameraSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetAcquisition;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetSample;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetLighting;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetManager;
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
 * 宿主当前获取源的候选求值器。两端主线程共用距离、方向、光照与遮挡判定。
 * 虚拟来源以宿主锚点为中心全向搜索。渲染方向只影响客户端排序。
 */
final class TargetLockSensor {
    private static final double REFERENCE_HALF_FOV_RADIANS =
            Math.toRadians(AbstractViewpointSubsystemStaticAttr.REFERENCE_FOV / 2.0);
    private static final Comparator<Candidate> ORDER =
            Comparator.comparingDouble(Candidate::angleError)
                    .thenComparingDouble(Candidate::distanceSqr);

    private final ITargetLockHost host;
    private final TargetSample sample = new TargetSample();
    private final List<Candidate> candidates = new ArrayList<>();

    TargetLockSensor(ITargetLockHost host) {
        this.host = host;
    }

    /**
     * 重建宿主当前来源的候选，并按观察方向排序后写入三张输出表。
     *
     * @param observationPosition 渲染相机位置，仅用于排序；可为 {@code null}
     * @param observationForward  渲染方向，仅用于排序；可为 {@code null}
     * @param searchOutput        发现接触输出，先清空
     * @param lockOutput          锁定候选输出，先清空
     * @param identifiableOutput  此刻满足识别门的接触输出，先清空；调用方只用于当 tick 呈现
     * @param locked              当前锁定身份，预览时跳过
     * @return 可锁定设备的首个未持锁接触，保留本次距离采样，即使超距也可预览
     */
    @Nullable
    Candidate collect(@Nullable Vec3 observationPosition, @Nullable Vec3 observationForward,
                      List<Target> searchOutput, List<Target> lockOutput, List<Target> identifiableOutput,
                      @Nullable TargetIdentity locked) {
        Objects.requireNonNull(searchOutput, "searchOutput");
        Objects.requireNonNull(lockOutput, "lockOutput");
        Objects.requireNonNull(identifiableOutput, "identifiableOutput");
        searchOutput.clear();
        lockOutput.clear();
        identifiableOutput.clear();
        collectCandidates(observationPosition, observationForward, null);
        Candidate preview = null;
        for (Candidate candidate : candidates) {
            searchOutput.add(candidate.target());
            if (preview == null && candidate.ranges().canLock()
                    && (locked == null || !locked.equals(TargetIdentity.of(candidate.target())))) {
                preview = candidate;
            }
            if (candidate.holdRange() > 0.0) lockOutput.add(candidate.target());
            if (candidate.identifiable()) identifiableOutput.add(candidate.target());
        }
        candidates.clear();
        return preview;
    }

    /**
     * 服务端主线程只复核请求的目标，获取时的保持距离和候选来自同一次采样。
     *
     * @param identity 请求锁定的目标身份
     * @return 通过锁定门的候选，目标未找到或无法获取时为空
     */
    @Nullable
    Candidate findLockCandidate(TargetIdentity identity) {
        collectCandidates(null, null, identity);
        Candidate match = candidates.isEmpty() ? null : candidates.getFirst();
        candidates.clear();
        return match;
    }

    /**
     * 在主线程完成一次观测。服务端请求只对匹配身份的对象做投影和射线求值。
     *
     * @param observationPosition 排序相机的世界坐标，单位为格，为空时取观察源
     * @param observationForward 排序方向，缺失或退化时用来源光轴
     * @param requested 需要复核的身份，空值表示收集所有发现结果
     */
    private void collectCandidates(@Nullable Vec3 observationPosition, @Nullable Vec3 observationForward,
                                   @Nullable TargetIdentity requested) {
        ViewpointTargeting targeting = host.currentTargeting();
        if (targeting == null || (requested != null && !targeting.canLock())) return;
        Entity observer = host.targetSensorObserver();
        if (observer == null) return;
        AbstractViewpointSubsystem entity = host.currentEntityViewpoint();
        boolean virtual = entity == null;
        Vec3 origin;
        Vec3 axis = null;
        double halfAngleCosine = -1.0;
        if (virtual) {
            origin = host.targetLockAnchor();
            if (origin == null) return;
        } else {
            AimPose pose = entity.samplePose(1);
            if (pose == null) return;
            origin = pose.position();
            axis = pose.forward();
            if (!finite(axis) || axis.lengthSqr() < 1.0e-12) return;
            axis = axis.normalize();
            halfAngleCosine = Math.cos(sensorHalfAngle(entity));
        }
        if (!finite(origin)) return;
        double maxSearchRange = targeting.searchRange() * TargetAcquisition.SIGMA_MAX;
        if (!(maxSearchRange > 0.0) || !Double.isFinite(maxSearchRange)) return;
        double maxSearchRangeSquared = maxSearchRange * maxSearchRange;
        AABB bounds = TargetManager.boundsAround(origin, maxSearchRange);
        Vec3 normalizedObservationForward = finite(observationPosition) && finite(observationForward)
                && observationForward.lengthSqr() >= 1.0e-8 ? observationForward.normalize() : null;
        Vec3 sourceOrigin = origin;
        Vec3 sourceAxis = axis;
        double sourceCosHalfAngle = halfAngleCosine;
        TargetManager.forEachTarget(host.getLevel(), bounds, target -> {
            if (!target.isLockable() || host.isOwnTarget(target)) return;
            if (requested != null && !requested.equals(TargetIdentity.of(target))) return;
            if (!target.sample(1f, sample)) return;
            Vec3 point = new Vec3(sample.x, sample.y, sample.z);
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
            BlockHitResult obstruction = host.getLevel().clip(new ClipContext(sourceOrigin, point,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, observer));
            if (obstruction.getType() != BlockHitResult.Type.MISS) return;
            double lightFactor = TargetLighting.sample(host.getLevel(), target, sourceOrigin,
                    targeting.nightVision(), point, extent).lightFactor();
            // 按观察源最大有效范围求值，虚拟观察者使用单位倍率。
            TargetAcquisition.AcquisitionRanges ranges = TargetAcquisition.rangesForExtent(
                    targeting, extent, 1.0f, 1.0f, lightFactor);
            if (ranges.search() == null || !(distance <= ranges.search())) return;
            boolean lockable = ranges.lock() != null && distance <= ranges.lock();
            if (requested != null && !lockable) return;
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
            double holdRange = lockable ? targeting.lockRange() * sigma : 0.0;
            addCandidate(new Candidate(target, angleError, priorityDistanceSquared, holdRange, identifiable,
                    distance, ranges));
        });
        if (requested == null) candidates.sort(ORDER);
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

    /**
     * 主线程按目标实例去重。重合候选只保留观察方向最接近、距离最近的一项。
     *
     * @param candidate 本次采样的接触
     */
    private void addCandidate(Candidate candidate) {
        for (int i = 0; i < candidates.size(); i++) {
            Candidate existing = candidates.get(i);
            if (existing.target() != candidate.target()) continue;
            if (ORDER.compare(candidate, existing) < 0) candidates.set(i, candidate);
            return;
        }
        candidates.add(candidate);
    }

    /**
     * 主线程检查从世界或外部观察设备取得的坐标。
     *
     * @param vector 待校验的世界点或方向
     * @return 三个分量均为有限值时为真
     */
    static boolean finite(@Nullable Vec3 vector) {
        return vector != null && Double.isFinite(vector.x) && Double.isFinite(vector.y) && Double.isFinite(vector.z);
    }

    /**
     * 单次观测的候选。distanceSqr 用于相机排序，distance 是观察源到目标的实际距离。
     * ranges 包含本轮光照修正，holdRange 则用于成功获取后的保持判定。
     */
    record Candidate(Target target, double angleError, double distanceSqr, double holdRange,
                     boolean identifiable, double distance, TargetAcquisition.AcquisitionRanges ranges) {
    }
}
