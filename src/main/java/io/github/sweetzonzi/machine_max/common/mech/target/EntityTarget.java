package io.github.sweetzonzi.machine_max.common.mech.target;

import io.github.sweetzonzi.machine_max.common.entity.MMProjectileEntity;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.BlockAttachedEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.Objects;

/**
 * 由 Mixin 接入原版实体的目标接口，直接读取实体的显示名、包围盒和存活状态。
 */
public interface EntityTarget extends Target {

    /** 原版实体目标使用实体网络 ID 在接收端解析。 */
    @Override
    default TargetType<EntityTarget, TargetTypes.EntityIdentity> type() {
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
     * 主线程在 Spark 快照就绪时保留本批的包围盒与移动量。
     * @param previous 本世界上批编号，首次为零
     * @param batch 本批编号，跨世界唯一
     */
    void captureTargetSample(long previous, long batch);

    /** {@inheritDoc} */
    @Override
    default boolean sample(float partialTick, TargetSample out) {
        Entity e = entity();
        if (!out.entity(e.getBoundingBox(), e.getKnownMovement())) return false;
        if (partialTick == 1f) return true;
        // 与 Entity.getPosition 一致，只给盒中心加插值位移。
        double back = 1.0 - partialTick;
        return out.position(out.x + (e.xo - e.getX()) * back, out.y + (e.yo - e.getY()) * back,
                out.z + (e.zo - e.getZ()) * back);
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
     * 按实体当前世界轴对齐包围盒投影特征尺寸。
     *
     * <p>原版实体没有 OBB，直接使用 {@link Entity#getBoundingBox()} 的三个边长与同一世界
     * 观察方向套用盒投影公式。斜向观察方盒时相对真实轮廓最多高估约 19%；盒退化或方向无效时
     * 返回 {@code 0}，不读取客户端渲染包围盒。</p>
     *
     * @param toViewer 从目标指向观察视点的世界方向，允许未归一化
     * @return 投影轮廓面积的平方根，单位为格；无有效几何或方向时为 {@code 0}
     */
    @Override
    default double visualExtent(Vec3 toViewer) {
        AABB bounds = entity().getBoundingBox();
        return TargetAcquisition.axisAlignedBoxExtent(
                bounds.getXsize(), bounds.getYsize(), bounds.getZsize(), toViewer);
    }

    /**
     * 在本端主线程判定实体自身是否还可以作为锁定对象，不判断传感器的可见性。
     * 经验球、掉落物、方块吸附实体、载具代理和模组投射物代理不进入目标锁定候选。
     *
     * @return 实体未移除、符合目标类别且生物仍存活时为 {@code true}
     */
    @Override
    default boolean isLockable() {
        Entity entity = entity();
        return !entity.isRemoved()
                && !(entity instanceof ExperienceOrb)
                && !(entity instanceof ItemEntity)
                && !(entity instanceof BlockAttachedEntity)
                && !(entity instanceof MMVehicleEntity)
                && !(entity instanceof MMProjectileEntity)
                && (!(entity instanceof LivingEntity living) || living.isAlive());
    }
}
