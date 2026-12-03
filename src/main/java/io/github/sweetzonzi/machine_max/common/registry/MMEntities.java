package io.github.sweetzonzi.machine_max.common.registry;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.entity.MMProjectileEntity;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

import java.util.function.Supplier;

/**
 * 实体类型注册（传统 DeferredRegister 方式）
 */
public class MMEntities {
    private static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(Registries.ENTITY_TYPE, MachineMax.MOD_ID);

    /** 载具代理的客户端跟踪半径，单位为区块。 */
    public static final int VEHICLE_ENTITY_TRACKING_RANGE_CHUNKS = 16;

    /** 每个已登记 VehicleCore 对应的唯一原版 LivingEntity 身份。 */
    public static final DeferredHolder<EntityType<?>, EntityType<MMVehicleEntity>> MM_VEHICLE_ENTITY = ENTITY_TYPES.register(
            "mm_vehicle",
            () -> EntityType.Builder.<MMVehicleEntity>of(MMVehicleEntity::new, MobCategory.MISC)
                    .noSummon()
                    .noSave()
                    .clientTrackingRange(VEHICLE_ENTITY_TRACKING_RANGE_CHUNKS)
                    .updateInterval(Integer.MAX_VALUE)
                    .fireImmune()
                    .eyeHeight(1.62F)
                    .sized(0.6F, 1.8F)
                    .setShouldReceiveVelocityUpdates(false)
                    .build("mm_vehicle")
    );

    /**
     * 投射物实体兼容层
     */
    public static final DeferredHolder<EntityType<?>, EntityType<MMProjectileEntity>> PROJECTILE_ENTITY = ENTITY_TYPES.register(
            "projectile",
            () -> EntityType.Builder.<MMProjectileEntity>of(MMProjectileEntity::new, MobCategory.MISC)
                    .noSummon()
                    .noSave()
                    .fireImmune()
                    .eyeHeight(0.0F)
                    .setShouldReceiveVelocityUpdates(false)
                    .updateInterval(Integer.MAX_VALUE)
                    .sized(0.1f, 0.1f)
                    .build("projectile")
    );

    /**
     * 将实体类型注册到事件总线
     */
    public static void register(net.neoforged.bus.api.IEventBus bus) {
        ENTITY_TYPES.register(bus);
    }
}
