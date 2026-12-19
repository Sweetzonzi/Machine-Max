package io.github.sweetzonzi.machine_max.network;

import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 固定公共装配体段的地址、可选字段和连续消息边界。 */
class AssemblySyncTest {
    @Test
    void encodesPartStateWithOneMemberAddress() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            var root = new AssemblySync.Entry(13, List.of(), List.of(), 0.4375f, new AssemblySync.Progress(0.625f, 17, true));
            var sync = new AssemblySync(UUID.randomUUID(), true, List.of(root));
            AssemblySync.STREAM_CODEC.encode(buffer, sync);
            assertEquals(29, buffer.readableBytes());
            assertEquals(sync.assemblyId(), buffer.readUUID());
            assertEquals(3, buffer.readVarInt());
            assertEquals((13 << 3) | 6, buffer.readVarLong());
            assertEquals(255, buffer.readUnsignedByte());
            assertEquals(0.4375f, buffer.readFloat());
            assertEquals(0.625f, buffer.readFloat());
            assertEquals(17, buffer.readVarInt());
            assertTrue(buffer.readBoolean());
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    void roundTripsFullIdRangeDefaultsAndAdjacentBatches() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            var first = new AssemblySync(UUID.randomUUID(), List.of(
                    new AssemblySync.Entry(Integer.MIN_VALUE, List.of(), List.of(), 0f, null),
                    new AssemblySync.Entry(Integer.MAX_VALUE, List.of(), List.of(), null, new AssemblySync.Progress(0, 0, false)),
                    new AssemblySync.Entry(-1, List.of(), List.of(), 1f, new AssemblySync.Progress(1, Integer.MAX_VALUE, true))));
            var second = new AssemblySync(UUID.randomUUID(), true, List.of());
            AssemblySync.STREAM_CODEC.encode(buffer, first);
            AssemblySync.STREAM_CODEC.encode(buffer, second);
            assertEquals(first, AssemblySync.STREAM_CODEC.decode(buffer));
            assertEquals(17, buffer.readableBytes());
            assertEquals(second, AssemblySync.STREAM_CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    void rejectsInvalidValuesCountsAndDuplicateConnectorIndices() {
        assertThrows(IllegalArgumentException.class, () -> new AssemblySync.Progress(Float.NaN, 0, false));
        assertThrows(IllegalArgumentException.class, () -> new AssemblySync.Progress(1, -1, true));
        assertThrows(IllegalArgumentException.class, () -> new AssemblySync.Entry(1, List.of(), List.of(), 2f, null));
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            var point = new AssemblySync.Connector(4, List.of());
            var entry = new AssemblySync.Entry(7, List.of(), List.of(point, point), null, null);
            AssemblySync.STREAM_CODEC.encode(buffer, new AssemblySync(UUID.randomUUID(), List.of(entry)));
            assertThrows(DecoderException.class, () -> AssemblySync.STREAM_CODEC.decode(buffer));
            buffer.clear();
            buffer.writeUUID(UUID.randomUUID()).writeVarInt(2).writeVarLong(9).writeByte(255);
            buffer.writeVarInt(Integer.MAX_VALUE);
            assertThrows(DecoderException.class, () -> AssemblySync.STREAM_CODEC.decode(buffer));
            buffer.clear();
            buffer.writeUUID(UUID.randomUUID()).writeVarInt(2).writeVarLong(1L << 35).writeByte(255);
            assertThrows(DecoderException.class, () -> AssemblySync.STREAM_CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }
}
