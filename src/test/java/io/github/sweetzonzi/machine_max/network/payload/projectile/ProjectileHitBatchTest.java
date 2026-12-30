package io.github.sweetzonzi.machine_max.network.payload.projectile;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ProjectileHitBatchTest {
    /** 测试线程按最长的地形穿透条目验证弹道分片的容量、字节预算和读写次序。 */
    @Test
    void fullBatchFitsEvenWithFiveByteIdsAndAllOptionalFields() {
        var entries = IntStream.range(0, 4101).mapToObj(i -> new ProjectilesHitPayload.HitEntry(
                Integer.MAX_VALUE - i, i, 0, 0, 0, 0, 1, false, 0, 0, 10, 123L, 1, 2, 3)).toList();
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            var first = new ProjectilesHitPayload(entries.subList(0, 4096));
            var last = new ProjectilesHitPayload(entries.subList(4096, entries.size()));
            ProjectilesHitPayload.STREAM_CODEC.encode(buf, first);
            assertEquals(2 + 4096 * 99, buf.readableBytes());
            assertTrue(buf.readableBytes() < 1 << 20);
            ProjectilesHitPayload.STREAM_CODEC.encode(buf, last);
            assertEquals(first, ProjectilesHitPayload.STREAM_CODEC.decode(buf));
            assertEquals(last, ProjectilesHitPayload.STREAM_CODEC.decode(buf));
            assertFalse(buf.isReadable());
            assertThrows(IllegalArgumentException.class, () -> ProjectilesHitPayload.STREAM_CODEC.encode(
                    buf, new ProjectilesHitPayload(entries)));
            assertFalse(buf.isReadable());
            buf.writeVarInt(4097);
            buf.writeZero(4097 * 99);
            assertThrows(DecoderException.class, () -> ProjectilesHitPayload.STREAM_CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }
}
