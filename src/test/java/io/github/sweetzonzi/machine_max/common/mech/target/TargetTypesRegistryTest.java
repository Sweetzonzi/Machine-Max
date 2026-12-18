package io.github.sweetzonzi.machine_max.common.mech.target;

import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class TargetTypesRegistryTest {

    @Test
    void registersAllBuiltInTargetTypesForTheirImplementations() {
        assertBuiltIn(TargetTypes.ENTITY, EntityTarget.class, "entity");
        assertBuiltIn(TargetTypes.VEHICLE, VehicleCore.class, "vehicle");
        assertBuiltIn(TargetTypes.HIT_BOX, HitBox.class, "hit_box");
    }

    private static <T extends Target> void assertBuiltIn(TargetType<T> type, Class<T> targetClass, String path) {
        assertEquals(targetClass, type.targetClass());
        assertEquals(ResourceLocation.fromNamespaceAndPath("machine_max", path), type.id());
        assertSame(type, TargetTypes.get(type.id()));
    }
}
