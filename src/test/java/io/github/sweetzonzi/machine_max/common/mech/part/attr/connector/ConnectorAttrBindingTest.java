package io.github.sweetzonzi.machine_max.common.mech.part.attr.connector;

import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.ConnectorAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.ConnectorStaticAttr;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class ConnectorAttrBindingTest {
    private static final ResourceLocation PROBE_DEFINITION =
            ResourceLocation.parse("machine_max_test:cached_connector");

    @AfterEach
    void clearProbeDefinition() {
        MMDynamicRes.CONNECTORS.remove(PROBE_DEFINITION);
    }

    @Test
    void connectorKeepsItsBoundDefinitionWhenRegistryChanges() {
        ConnectorStaticAttr original = new ConnectorStaticAttr(
                "advanced", Axis.YP, 12f, 0.3f, 2f, 2f, 1f,
                List.of(), List.of(), List.of(), Map.of());
        MMDynamicRes.CONNECTORS.put(PROBE_DEFINITION, original);
        ConnectorAttr attr = new ConnectorAttr(
                "probe", PROBE_DEFINITION, null, "", Map.of(), Map.of(), false);

        MMDynamicRes.CONNECTORS.put(PROBE_DEFINITION, new ConnectorStaticAttr(
                "simple", Axis.YP, 99f, 0.3f, 2f, 2f, 1f,
                List.of(), List.of(), List.of(), Map.of()));

        assertSame(original, attr.getEffectiveAttr());
        assertEquals(12f, attr.getEffectiveAttr().integrity());
    }
}
