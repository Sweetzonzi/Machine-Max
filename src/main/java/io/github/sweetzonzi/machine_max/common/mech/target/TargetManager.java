package io.github.sweetzonzi.machine_max.common.mech.target;

import cn.solarmoon.spark_core.event.PhysicsSnapshotReadyEvent;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 双端共用的目标身份创建与主线程候选枚举入口，服务端在物理快照就绪时采集目标。
 * 管理器不持有锁定状态，也不缓存候选列表；调用方在查询回调中应用自己的规则并立即消费结果。
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID)
public final class TargetManager {

    // 仅服务端主线程分配。独立于各维度的时间和每批子步数。
    private static long lastBatch;

    /**
     * 服务端主线程在 Spark 完成刷新且物理步尚未启动时采集。没有投射物管理器的世界
     * 无消费方，首发提交时允许从零批次和提交点起飞。
     * @param event 本次已完成的世界快照
     */
    @SubscribeEvent
    public static void onSnapshotReady(PhysicsSnapshotReadyEvent event) {
        var physics = event.getPhysicsLevel();
        var level = physics.getMcLevel();
        if (level.isClientSide()) return;
        var manager = ObjectManager.levelProjectileManagers.get(level);
        if (manager == null) return;
        long previous = manager.targetBatch();
        long batch = ++lastBatch;
        for (Entity entity : physics.getEntities()) {
            if (entity.level() == level) EntityTarget.of(entity).captureTargetSample(previous, batch);
        }
        ObjectManager.forEachRegisteredVehicle(level, vehicle -> vehicle.captureTargetSample(batch));
        var objects = ObjectManager.levelDestroyableObjects.get(level);
        if (objects != null) {
            for (var object : objects.values()) {
                if (!(object instanceof SubPart sub)) continue;
                for (HitBox box : sub.hitBoxes.values()) {
                    if (box.attr.lockable) box.captureTargetSample(batch);
                }
            }
        }
        manager.beginTargetBatch(batch);
    }

    /**
     * 主线程只在实体间断出现或换维度时检查，防止覆盖另一维度在读的样本。
     * @param batch 该实例上一次参与的非零批次
     * @return 有世界尚未结束该批次时为真
     */
    public static boolean isBatchCurrent(long batch) {
        for (var manager : ObjectManager.levelProjectileManagers.values()) {
            if (manager.targetBatch() == batch) return true;
        }
        return false;
    }

    private TargetManager() {
    }

    /** 枚举本端已知且代表点落在范围内的实体目标。 */
    public static void forEachEntityTarget(Level level, AABB bounds, Consumer<? super EntityTarget> consumer) {
        forEachEntityTarget(level, Entity.class, bounds, candidate -> true, consumer);
    }

    /** 按调用方指定的实体类型和预过滤条件枚举目标，先过滤实体，再创建目标视图。 */
    public static <E extends Entity> void forEachEntityTarget(Level level, Class<E> entityClass, AABB bounds,
            Predicate<? super E> entityFilter, Consumer<? super EntityTarget> consumer) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(entityClass, "entityClass");
        Objects.requireNonNull(bounds, "bounds");
        Objects.requireNonNull(entityFilter, "entityFilter");
        Objects.requireNonNull(consumer, "consumer");
        for (E entity : level.getEntitiesOfClass(entityClass, bounds,
                candidate -> candidate instanceof EntityTarget && entityFilter.test(candidate))) {
            var box = entity.getBoundingBox();
            if (bounds.contains((box.minX + box.maxX) * .5, (box.minY + box.maxY) * .5, (box.minZ + box.maxZ) * .5)) {
                consumer.accept(EntityTarget.of(entity));
            }
        }
    }

    /** 枚举范围内已登记载具及其当前可锁的命中框。 */
    public static void forEachVehicleTarget(Level level, AABB bounds, Consumer<? super Target> consumer) {
        forEachVehicleTarget(level, bounds, vehicle -> true, consumer);
    }

    /** 按调用方提供的载具级条件筛选后，枚举其范围内的载具目标和可锁命中框。 */
    public static void forEachVehicleTarget(Level level, AABB bounds, Predicate<? super VehicleCore> vehicleFilter,
            Consumer<? super Target> consumer) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(bounds, "bounds");
        Objects.requireNonNull(vehicleFilter, "vehicleFilter");
        Objects.requireNonNull(consumer, "consumer");
        ObjectManager.forEachRegisteredVehicle(level, vehicle -> {
            if (level.isClientSide() && !ObjectManager.isVehicleActive(vehicle)) return;
            if (!vehicle.isLockable() || !vehicleFilter.test(vehicle)) return;
            if (bounds.contains(vehicle.point(1))) consumer.accept(vehicle);
            for (RegularPart part : vehicle.partMap.values()) {
                for (SubPart subPart : part.subParts.values()) {
                    if (subPart.isRemoved || subPart.isDestroyed()) continue;
                    for (HitBox hitBox : subPart.hitBoxes.values()) {
                        if (hitBox.isLockable() && bounds.contains(hitBox.point(1))) consumer.accept(hitBox);
                    }
                }
            }
        });
    }

    /** 枚举本端 Level 可见的全部内建目标种类。 */
    public static void forEachTarget(Level level, AABB bounds, Consumer<? super Target> consumer) {
        forEachEntityTarget(level, bounds, consumer::accept);
        forEachVehicleTarget(level, bounds, consumer);
    }

    /** 按注册的目标类型筛选并逐个访问范围内的目标，不创建中间列表。 */
    public static <T extends Target, I extends TargetIdentity> void forEachTarget(Level level, AABB bounds,
            TargetType<T, I> targetType,
            Consumer<? super T> consumer) {
        Objects.requireNonNull(targetType, "targetType");
        Objects.requireNonNull(consumer, "consumer");
        forEachTarget(level, bounds, target -> {
            if (target.type() == targetType) consumer.accept(targetType.targetClass().cast(target));
        });
    }

    /** 将指定注册类型的范围内目标追加到调用方提供的列表，不清空列表，也不创建结果列表。 */
    public static <T extends Target, I extends TargetIdentity> void collectTargets(Level level, AABB bounds,
            TargetType<T, I> targetType,
            List<? super T> output) {
        Objects.requireNonNull(output, "output");
        forEachTarget(level, bounds, targetType, output::add);
    }

    /** 为球形范围查询创建轴对齐的粗筛包围盒。 */
    public static AABB boundsAround(Vec3 origin, double radius) {
        if (!Double.isFinite(radius) || radius < 0) throw new IllegalArgumentException("半径必须是有限的非负数");
        return new AABB(origin.x - radius, origin.y - radius, origin.z - radius,
                origin.x + radius, origin.y + radius, origin.z + radius);
    }
}
