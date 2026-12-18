package io.github.sweetzonzi.machine_max.common.mech.target;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import java.util.Objects;

/**
 * 由 Mixin 接入原版实体的目标接口，直接读取实体的显示名、包围盒和存活状态。
 */
public interface EntityTarget extends Target {

    /** 原版实体目标使用实体网络 ID 在接收端解析。 */
    @Override
    default TargetType<EntityTarget> type() {
        return TargetTypes.ENTITY;
    }

    /**
     * 从实体取得目标接口，不另建包装对象。
     *
     * @param entity 非空的原版实体实例
     * @return 同一实体的目标接口视图
     * @throws IllegalStateException 实体未接入 {@link EntityTarget} 时抛出
     */
    static EntityTarget of(Entity entity) {
        Objects.requireNonNull(entity, "entity");
        if (entity instanceof EntityTarget target) return target;
        throw new IllegalStateException("Machine-Max EntityTarget mixin is not applied to "
                + entity.getClass().getName());
    }

    /**
     * 访问实现此接口的原版实体。
     *
     * @return 目标接口所对应的同一实体实例
     */
    default Entity entity() {
        return (Entity) this;
    }

    /**
     * 读取实体的当前显示名称。
     *
     * @return 包含实体命名修饰的显示文本
     */
    @Override
    default Component label() {
        return entity().getDisplayName();
    }

    /**
     * 在本端主线程读取包围盒中心，并按实体位置的插值偏移调整该中心。
     *
     * @param partialTick 上一 tick 到本 tick 的插值比例，通常为 {@code [0, 1]}
     * @return 插值后的包围盒中心，世界坐标（格）
     */
    @Override
    default Vec3 point(Number partialTick) {
        Entity entity = entity();
        Vec3 center = entity.getBoundingBox().getCenter();
        Vec3 interpolatedPosition = entity.getPosition(partialTick.floatValue());
        return center.add(interpolatedPosition.subtract(entity.position()));
    }

    /**
     * 在本端主线程判定实体自身是否还可以作为锁定对象，不判断传感器的可见性。
     *
     * @return 未移除的实体为 {@code true}；生物实体还必须存活
     */
    @Override
    default boolean isLockable() {
        Entity entity = entity();
        return !entity.isRemoved() && (!(entity instanceof LivingEntity living) || living.isAlive());
    }
}
