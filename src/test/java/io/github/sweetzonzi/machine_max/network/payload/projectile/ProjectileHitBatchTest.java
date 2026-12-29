package io.github.sweetzonzi.machine_max.network.payload.projectile;

import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ProjectileHitBatchTest {
    /**
     * 测试线程构造含淘汰记录的命中包样本。
     *
     * @param index 样本编号
     * @param key 命中箱名
     * @return 可编码的完整样本或校验错误用的样本
     */
    private static ProjectilesHitPayload.HitEntry entry(int index, String key) {
        var decal = new ProjectilesHitPayload.Decal(new UUID(0, index), 200, Vec3.ZERO, new Vec3(0, 0, 1),
                PenetrationResult.PENETRATED, key, new UUID(1, index));
        return new ProjectilesHitPayload.HitEntry(index, 0, 0, 0, 0, 0, 1, false,
                0, 0, 10, null, 0, 0, 0, decal);
    }

    /**
     * 测试线程遍历条目数与字节预算两类拆包边界，逐包检查顺序和读写长度。
     */
    @Test
    void splitsAtBothLimitsWithoutLosingContactsOrEvictions() {
        String longest = "钢".repeat(HitDecal.NAME_LIMIT);
        for (String key : List.of("wheel", longest)) {
            var entries = IntStream.range(0, 4101).mapToObj(i -> entry(i, key)).toList();
            int start = 0, batches = 0;
            var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
            try {
                while (start < entries.size()) {
                    int end = ProjectilesHitPayload.batchEnd(entries, start);
                    assertTrue(end > start && end - start <= 4096);
                    var payload = new ProjectilesHitPayload(entries.subList(start, end));
                    ProjectilesHitPayload.STREAM_CODEC.encode(buf, payload);
                    assertTrue(buf.readableBytes() < 1 << 20);
                    assertEquals(payload, ProjectilesHitPayload.STREAM_CODEC.decode(buf));
                    assertFalse(buf.isReadable());
                    buf.clear();
                    batches++;
                    start = end;
                }
                if (key.equals(longest)) assertTrue(batches > 2);
                else assertEquals(2, batches);
                assertThrows(IllegalArgumentException.class, () -> ProjectilesHitPayload.STREAM_CODEC.encode(
                        buf, new ProjectilesHitPayload(entries)));
            } finally {
                buf.release();
            }
        }
    }

    /**
     * 测试线程验证超长键与纯空白键在网络两端均会被拒收。
     */
    @Test
    void rejectsOversizedAndWhitespaceKeys() {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            String large = "X".repeat(HitDecal.NAME_LIMIT + 1);
            assertThrows(IllegalArgumentException.class, () -> ProjectilesHitPayload.STREAM_CODEC.encode(
                    buf, new ProjectilesHitPayload(List.of(entry(1, large)))));
            buf.writeUtf(large);
            assertThrows(DecoderException.class, () -> HitDecal.readHitBoxKey(buf));
            buf.clear();
            assertThrows(IllegalArgumentException.class, () -> ProjectilesHitPayload.STREAM_CODEC.encode(
                    buf, new ProjectilesHitPayload(List.of(entry(1, "  ")))));
            buf.writeUtf("  ");
            assertThrows(DecoderException.class, () -> HitDecal.readHitBoxKey(buf));
        } finally {
            buf.release();
        }
    }
}
