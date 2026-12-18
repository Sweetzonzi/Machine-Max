package io.github.sweetzonzi.machine_max.common.mech.target;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 双端共用的目标身份解析与主线程候选枚举入口。
 * 管理器不持有锁定状态，也不缓存候选列表；调用方在查询回调中应用自己的规则并立即消费结果。
 */
public final class TargetManager {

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
            EntityTarget target = EntityTarget.of(entity);
            if (bounds.contains(target.point(1))) consumer.accept(target);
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
    public static <T extends Target> void forEachTarget(Level level, AABB bounds, TargetType<T> targetType,
            Consumer<? super T> consumer) {
        Objects.requireNonNull(targetType, "targetType");
        Objects.requireNonNull(consumer, "consumer");
        forEachTarget(level, bounds, target -> {
            if (target.type() == targetType) consumer.accept(targetType.targetClass().cast(target));
        });
    }

    /** 将指定注册类型的范围内目标追加到调用方提供的列表，不清空列表，也不创建结果列表。 */
    public static <T extends Target> void collectTargets(Level level, AABB bounds, TargetType<T> targetType,
            List<? super T> output) {
        Objects.requireNonNull(output, "output");
        forEachTarget(level, bounds, targetType, output::add);
    }

    /** 编码目标类型与其身份字段，具体格式由目标类型负责。 */
    public static void write(RegistryFriendlyByteBuf buffer, Target target) {
        TargetTypes.write(buffer, target);
    }

    /** 按注册类型分派解析；目标尚未加载或已不存在时返回 {@code null}。 */
    @Nullable
    public static Target read(RegistryFriendlyByteBuf buffer, Level level) {
        return TargetTypes.read(buffer, level);
    }

    /** 为球形范围查询创建轴对齐的粗筛包围盒。 */
    public static AABB boundsAround(Vec3 origin, double radius) {
        if (!Double.isFinite(radius) || radius < 0) throw new IllegalArgumentException("半径必须是有限的非负数");
        return new AABB(origin.x - radius, origin.y - radius, origin.z - radius,
                origin.x + radius, origin.y + radius, origin.z + radius);
    }
}
