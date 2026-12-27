package io.github.sweetzonzi.machine_max.network;

import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesGuidedStatePayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesHitPayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesHitPayload.HitEntry;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesSpawnPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProjectileHitStateTest {
    private static HitEntry entry(double[] values) {
        return new HitEntry(59, values[0], values[1], values[2], values[3], values[4], values[5],
                false, values[6], values[7], values[8], -2199022858304L, -25f, 5f, 2.25f);
    }

    @Test
    void spawnImpactAndGuidedCorrectionsPreserveSignedDistanceAndAlignment() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            var spawn = new ProjectilesSpawnPayload(List.of(new ProjectilesSpawnPayload.SpawnEntry(59,
                    128, 1, 2, 3, 4, 5, 6, 320f)));
            var terminal = new HitEntry(12, 1, 2, 3, 0, 1, 0, true, 0, 0, 0, null, 0, 0, 0);
            var vehicle = new HitEntry(20, 1, 2, 3, 0, 1, 0, false, 1, 2, 3, null, -10, 20, 0);
            var through = entry(new double[]{1, 2, 3, 0, 1, 0, 4, 5, 6});
            var impacts = new ProjectilesHitPayload(List.of(terminal, through, vehicle, terminal));
            var guided = new ProjectilesGuidedStatePayload(List.of(
                    new ProjectilesGuidedStatePayload.StateEntry(59, 1, 2, 3, 4, 5, 6, 15, -30f, 0f)));
            ProjectilesSpawnPayload.STREAM_CODEC.encode(buffer, spawn);
            ProjectilesHitPayload.STREAM_CODEC.encode(buffer, impacts);
            ProjectilesGuidedStatePayload.STREAM_CODEC.encode(buffer, guided);
            assertEquals(spawn, ProjectilesSpawnPayload.STREAM_CODEC.decode(buffer));
            assertEquals(impacts, ProjectilesHitPayload.STREAM_CODEC.decode(buffer));
            assertEquals(guided, ProjectilesGuidedStatePayload.STREAM_CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    void rejectInvalidCorrectionBeforeItReachesRendering() {
        assertFalse(new HitEntry(1, 1, 2, 3, 0, 1, 0, false, 1, 2, 3, null, Float.NaN, 0, 0).isFinite());
        assertFalse(new HitEntry(1, 1, 2, 3, 0, 1, 0, false, 1, 2, 3, null, 0, -1, 0).isFinite());
        assertFalse(new HitEntry(1, 1, 2, 3, 0, 1, 0, false, 1, 2, 3, null, 0, 0, Float.NaN).isFinite());
    }

    @Test
    void replayedNonFinite50mmHitIsRejectedBeforeClientEffects() {
        assertFalse(entry(new double[]{-7.222951889, -63, 96.341339, 0, 1, 0,
                Double.NaN, Double.NaN, Double.NaN}).isFinite());
    }

    @Test
    void everyGeometryAndVelocityComponentMustFitTheClientFloatArrays() {
        double[] valid = {-7.222951889, -63, 96.341339, 0, 1, 0, -30, -50, 800};
        assertTrue(entry(valid).isFinite());
        for (int component = 0; component < valid.length; component++) {
            for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY,
                    Double.NEGATIVE_INFINITY, Double.MAX_VALUE, -Double.MAX_VALUE}) {
                double[] values = valid.clone();
                values[component] = invalid;
                assertFalse(entry(values).isFinite(), "component=" + component + " value=" + invalid);
            }
        }
    }

    @Test
    void highRateBatchesKeepExactOriginsAndOnlyShareEqualValues() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            for (int mode = 0; mode < 3; ++mode) {
                var rounds = new java.util.ArrayList<ProjectilesSpawnPayload.SpawnEntry>();
                double origin = 20_000_000.01234567;
                for (int i = 0; i < 5; ++i) {
                    double x = mode == 2 ? origin + i * Math.ulp(origin) : origin;
                    rounds.add(new ProjectilesSpawnPayload.SpawnEntry(1000 + i, 1 + i % 2, x, 120, -origin,
                            12f + i, -0.5f, 700, mode == 0 ? 400f : (i % 2) * 400f));
                }
                var payload = new ProjectilesSpawnPayload(rounds);
                ProjectilesSpawnPayload.STREAM_CODEC.encode(buffer, payload);
                // 1 字节包头、2 字节对象号、1 字节弹种。位置段只共享逐位相同的原点。
                assertEquals(switch (mode) { case 0 -> 105; case 1 -> 121; default -> 216; },
                        buffer.readableBytes());
                assertEquals(payload, ProjectilesSpawnPayload.STREAM_CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
            }
        } finally {
            buffer.release();
        }
    }
}
