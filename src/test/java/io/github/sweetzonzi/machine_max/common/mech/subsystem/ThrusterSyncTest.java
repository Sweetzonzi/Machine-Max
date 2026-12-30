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
    @Test
    void valuesWeaponOnlyMixedAndBaselineShareWireBoundaries() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        List<WeaponEvent> weapons = List.of(new WeaponEvent.Mark(201, 1, ReloadJob.Stage.HUMAN, 3, -1, -1));
        var values = List.of(new SubsystemSyncPayload.Entry(201, 3, List.of()));
        var batches = List.of(
                new SubsystemSyncPayload(assembly, values),
                new SubsystemSyncPayload(assembly, List.of(), false, weapons),
                new SubsystemSyncPayload(assembly, values, false, weapons),
                new SubsystemSyncPayload(assembly, values, true, List.of()),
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
    void invalidCountsAddressesAndFullEventsAreRejected() {
        var mark = new WeaponEvent.Mark(201, 1, ReloadJob.Stage.HUMAN, 3, -1, -1);
        assertThrows(IllegalArgumentException.class, () ->
                new SubsystemSyncPayload(assembly, List.of(), true, List.of(mark)));
        for (int count : new int[]{-1, 1, 2, Integer.MAX_VALUE}) {
            var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
            try {
                buffer.writeUUID(assembly);
                buffer.writeVarInt(0);
                buffer.writeVarInt(count);
                assertThrows(IllegalArgumentException.class, () -> SubsystemSyncPayload.STREAM_CODEC.decode(buffer));
            } finally {
                buffer.release();
            }
        }
        for (int bad : new int[]{0, 1}) {
            var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
            try {
                buffer.writeUUID(assembly);
                buffer.writeVarInt(2);
                buffer.writeVarInt(bad == 0 ? -1 : 0);
                buffer.writeVarInt(bad == 1 ? -1 : 0);
                buffer.writeByte(255);
                buffer.writeVarInt(0);
                assertThrows(IllegalArgumentException.class, () -> SubsystemSyncPayload.STREAM_CODEC.decode(buffer));
            } finally {
                buffer.release();
            }
        }
    }

    @Test
    void fullSnapshotsAndNewInstallationsEstablishIndependentCounts() {
        ThrusterCodecTest.registerBus();
        var model = ThrusterCodecTest.model("'ignition':{'impulse':600}");
        var left = new ThrusterCycle(model);
        var right = new ThrusterCycle(model);
        assertEquals(2, left.receive(2, 0, false, false), "已跟踪宿主的新装设备只收到增量");
        assertEquals(1, right.receive(1, 0, false, false));
        assertEquals(0, left.receive(2, 0, false, false));
        assertEquals(0, left.receive(1, 0, false, false));
        assertEquals(0, left.receive(19, 800, true, true), "重新跟踪只恢复持续出力");
        assertEquals(800, left.thrust());
        assertTrue(left.state().igniting());
        assertEquals(1, left.receive(20, 0, false, false));
        var moved = new ThrusterCycle(model);
        assertTrue(moved.load(left.save()));
        assertEquals(0, moved.receive(20, 0, false, false));
        assertEquals(1, moved.receive(21, 0, false, false));
        assertEquals(0, moved.receive(1L << 40, 0, false, true));
        assertEquals(2, moved.receive((1L << 40) + 2, 0, false, false));
        assertEquals(64, moved.receive(Long.MAX_VALUE, 0, false, false));
    }
}
