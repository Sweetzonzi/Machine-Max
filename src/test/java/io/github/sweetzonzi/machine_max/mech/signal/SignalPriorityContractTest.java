package io.github.sweetzonzi.machine_max.mech.signal;

import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroup;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlMode;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 控制组按频道覆盖/继承越级优先级，以及手写 {@link ControlGroup#STREAM_CODEC} 往返契约。
 */
class SignalPriorityContractTest {

    private static ControlGroup group(String name, Map<String, Integer> priorities) {
        return new ControlGroup(name, ControlMode.INHERIT, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                priorities, List.of());
    }

    @Test
    void activeGroupOverridesTheBaseGroupPerChannel() {
        ControlGroup base = group("base", Map.of("crew_commander_control", 2));
        ControlGroup override = group("override", Map.of("crew_commander_secondary_control", 1));
        ControlGroupSet set = new ControlGroupSet(base, List.of(override), List.of(), 0);

        assertEquals(2, set.priorityOf("crew_commander_control"), "子组没声明的频道继承基础组");
        assertEquals(1, set.priorityOf("crew_commander_secondary_control"), "子组声明的频道按子组的值");
        assertEquals(0, set.priorityOf("crew_gunner_control"), "都没声明的频道按 0");

        assertTrue(set.activate(-1), "切回基础组");
        assertEquals(0, set.priorityOf("crew_commander_secondary_control"), "切出子组后回到 0");
        assertEquals(2, set.priorityOf("crew_commander_control"));
    }

    @Test
    void streamCodecRoundTripsTheTable() {
        ControlGroup source = group("override", Map.of("crew_commander_secondary_control_coax762", 1));
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ControlGroup.STREAM_CODEC.encode(buffer, source);
            ControlGroup decoded = ControlGroup.STREAM_CODEC.decode(buffer);
            assertEquals(source.priorities, decoded.priorities);
            assertEquals(source.name, decoded.name);
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }
}
