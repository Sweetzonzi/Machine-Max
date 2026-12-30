package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.network.payload.SubsystemSyncPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 网络线程的连续消息边界与客户端主线程按安装实例持有的消费进度。 */
class ThrusterSyncTest {
    private final UUID assembly = UUID.randomUUID();
    private final IgnitionEvent first = new IgnitionEvent(201, 3, 1, 600, 0);
    private final IgnitionEvent second = new IgnitionEvent(201, 3, 2, 600, 0);
    private final IgnitionEvent other = new IgnitionEvent(201, 4, 1L << 40, 0, 1600);

    @Test
    void eventOnlyWeaponOnlyMixedAndBaselineShareWireBoundaries() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        List<WeaponEvent> weapons = List.of(new WeaponEvent.Mark(201, 1, ReloadJob.Stage.HUMAN, 3, -1, -1));
        var batches = List.of(
                new SubsystemSyncPayload(assembly, List.of(), false, List.of(), List.of(first, second, other)),
                new SubsystemSyncPayload(assembly, List.of(), false, weapons),
                new SubsystemSyncPayload(assembly, List.of(new SubsystemSyncPayload.Entry(201, 3, List.of())),
                        false, weapons, List.of(first, other, second)),
                new SubsystemSyncPayload(assembly, List.of(), true, List.of()),
                new SubsystemSyncPayload(assembly, List.of()));
        try {
            for (var batch : batches) SubsystemSyncPayload.STREAM_CODEC.encode(buffer, batch);
            for (var batch : batches) assertEquals(batch, SubsystemSyncPayload.STREAM_CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    void invalidCountAddressSequenceSampleAndFullEventsCannotPlay() {
        assertThrows(IllegalArgumentException.class, () ->
                new SubsystemSyncPayload(assembly, List.of(), true, List.of(), List.of(first)));
        assertThrows(IllegalArgumentException.class, () -> new IgnitionEvent(0, -1, 1, 0, 100));
        assertThrows(IllegalArgumentException.class, () -> new IgnitionEvent(-1, 0, 1, 0, 100));
        assertThrows(IllegalArgumentException.class, () -> new IgnitionEvent(1, 0, 0, 10, 100));
        assertThrows(IllegalArgumentException.class, () -> new IgnitionEvent(1, 0, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new IgnitionEvent(1, 0, 1, Float.POSITIVE_INFINITY, 100));
        for (int count : new int[]{-1, 1, 2, Integer.MAX_VALUE}) {
            var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
            try {
                buffer.writeUUID(assembly);
                buffer.writeVarInt(0);
                buffer.writeVarInt(0);
                buffer.writeVarInt(count);
                if (count == 1) {
                    buffer.writeVarInt(4);
                    buffer.writeVarInt(1);
                    buffer.writeVarLong(3);
                    buffer.writeFloat(1);
                    buffer.writeFloat(Float.NaN);
                }
                assertThrows(IllegalArgumentException.class, () -> SubsystemSyncPayload.STREAM_CODEC.decode(buffer));
            } finally {
                buffer.release();
            }
        }
    }

    @Test
    void consumeBeforeMergingLastValueAndDoNotReplayOnLateTrackingOrAddressReuse() {
        var left = new IgnitionCursor();
        var right = new IgnitionCursor();
        var late = new IgnitionCursor();
        for (var active : List.of(left, right)) {
            active.merge(0, true);
            assertTrue(active.accept(first.sequence()));
            assertTrue(active.accept(second.sequence()));
            active.merge(2, false);
            assertFalse(active.accept(first.sequence()));
            assertFalse(active.accept(second.sequence()));
        }
        assertFalse(late.accept(2));
        late.merge(2, true);
        assertFalse(late.accept(2));
        for (var observer : List.of(left, right, late)) assertTrue(observer.accept(3));
        left.reset();
        left.merge(4, false);
        assertFalse(left.accept(5));
        left.merge(5, true);
        assertFalse(left.accept(4));
        assertTrue(left.accept(6));
    }
}
