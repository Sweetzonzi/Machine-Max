package io.github.sweetzonzi.machine_max.common.entity;

import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import io.github.sweetzonzi.machine_max.common.registry.MMEntities;

/**
 * 在此注册所有实体的属性
 * @Author 甜粽子
 */
public final class MMAttributeHandler {
    private MMAttributeHandler() {
    }

    /** 注册载具实体所需的原版属性。 */
    public static void attr(EntityAttributeCreationEvent event) {
        event.put(MMEntities.MM_VEHICLE_ENTITY.get(), IMMPartEntityAttribute.createVehicleEntityAttributes().build());
    }
}
