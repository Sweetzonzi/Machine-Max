package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractViewpointSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CameraSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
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
 * 座位目标锁定使用的候选传感器：按本座位可用视点的量程、视场与遮挡筛选目标，再按观察方向排序。
 * <p>查询在主线程即时完成，不保存快照；排序结果写入本对象的候选表，输出列表只带目标引用。
 * 目标锁定状态本身由 {@link SeatSubsystem} 持有，本类不处理网络与同步。</p>
 */
final class SeatTargetLockSensor {
    /** 光学锁定最大距离，单位为游戏世界格；Spark 刚体位置与 Minecraft 世界坐标采用相同尺度。 */
    private static final double RANGE = 128.0;
    private static final double RANGE_SQR = RANGE * RANGE;
    /** 基准观察半角为参考 FOV 的一半；可转视点再叠加自身允许转离光轴的最大包络。 */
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
     * 收集本座位全部可用视点能锁定的目标，并按观察方向排序。
     *
     * @param observationPosition 当前渲染相机位置（世界坐标）；与 {@code observationForward} 同时为空时按视点自身光轴排序
     * @param observationForward  从观察位置指向瞄准意图点的方向（世界坐标）；零向量按未提供处理
     * @param output 调用方持有的结果列表；方法先清空再按排序写入
     */
    void collect(@Nullable Vec3 observationPosition, @Nullable Vec3 observationForward, List<Target> output) {
        Objects.requireNonNull(output, "output");
        collectCandidates(observationPosition, observationForward);
        output.clear();
        for (Candidate candidate : candidates) output.add(candidate.target());
    }

    /** 在服务端全部可用视点能锁定的候选中查找与请求身份相同的目标。 */
    @Nullable
    Target findCandidate(TargetIdentity identity) {
        Objects.requireNonNull(identity, "identity");
        collectCandidates(null, null);
        for (Candidate candidate : candidates) {
            if (TargetIdentity.of(candidate.target()).equals(identity)) return candidate.target();
        }
        return null;
    }

    /** 目标是否仍在至少一个当前可用视点的光学量程内。 */
    boolean isWithinViewRange(Target target) {
        Vec3 point = target.point(1);
        for (AbstractControllableSubsystem.ViewCandidate view : seat.getViewCandidates()) {
            if (view.viewpoint().samplePose(1).position().distanceToSqr(point) <= RANGE_SQR) return true;
        }
        return false;
    }

    private void collectCandidates(@Nullable Vec3 observationPosition, @Nullable Vec3 observationForward) {
        candidates.clear();
        Entity observer = seat.targetSensorObserver();
        if (observer == null) return;
        Vec3 normalizedObservationForward = observationPosition == null || observationForward == null
                || observationForward.lengthSqr() < 1.0e-8 ? null : observationForward.normalize();
        VehicleCore vehicle = seat.getVehicleCore();
        for (AbstractControllableSubsystem.ViewCandidate view : seat.getViewCandidates()) {
            AbstractViewpointSubsystem viewpoint = view.viewpoint();
            AimPose pose = viewpoint.samplePose(1);
            AABB bounds = TargetManager.boundsAround(pose.position(), RANGE);
            TargetManager.forEachTarget(seat.getLevel(), bounds, target -> {
                if (!target.isLockable() || isOwnTarget(target, vehicle, observer)) return;
                Vec3 point = target.point(1);
                double distanceSqr = pose.position().distanceToSqr(point);
                if (distanceSqr > RANGE_SQR) return;
                Vec3 direction = point.subtract(pose.position());
                if (direction.lengthSqr() < 1.0e-8) return;
                double alignment = pose.forward().dot(direction.normalize());
                if (alignment < Math.cos(sensorHalfAngle(viewpoint))) return;
                BlockHitResult obstruction = seat.getLevel().clip(new ClipContext(pose.position(), point,
                        ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, observer));
                if (obstruction.getType() != BlockHitResult.Type.MISS) return;
                double priorityAlignment = alignment;
                double priorityDistanceSqr = distanceSqr;
                if (observationPosition != null && normalizedObservationForward != null) {
                    Vec3 observationDirection = point.subtract(observationPosition);
                    double observationDistanceSqr = observationDirection.lengthSqr();
                    if (observationDistanceSqr > 1.0e-8) {
                        priorityAlignment = normalizedObservationForward.dot(
                                observationDirection.scale(1.0 / Math.sqrt(observationDistanceSqr)));
                        priorityDistanceSqr = observationDistanceSqr;
                    }
                }
                addCandidate(target, 1.0 - priorityAlignment, priorityDistanceSqr);
            });
        }
        candidates.sort(ORDER);
    }

    private static double sensorHalfAngle(AbstractViewpointSubsystem viewpoint) {
        double envelope = 0;
        if (viewpoint instanceof CameraSubsystem camera) {
            CameraSubsystemStaticAttr attr = camera.attr.staticAttribute;
            envelope = Math.max(Math.max(Math.abs(attr.minPitch), Math.abs(attr.maxPitch)), attr.yawLimit / 2.0);
        }
        return REFERENCE_HALF_FOV_RADIANS + Math.toRadians(envelope);
    }

    private void addCandidate(Target target, double angleError, double distanceSqr) {
        for (int i = 0; i < candidates.size(); i++) {
            Candidate existing = candidates.get(i);
            if (existing.target() != target) continue;
            if (angleError < existing.angleError()
                    || (angleError == existing.angleError() && distanceSqr < existing.distanceSqr())) {
                candidates.set(i, new Candidate(target, angleError, distanceSqr));
            }
            return;
        }
        candidates.add(new Candidate(target, angleError, distanceSqr));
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

    /** 候选的观察方向偏差与观察距离，只用于排序和去重。 */
    private record Candidate(Target target, double angleError, double distanceSqr) {
    }
}
