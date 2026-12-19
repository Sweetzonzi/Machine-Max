package io.github.sweetzonzi.machine_max.network;

import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleInterest;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleInterestPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehiclePositionsPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehiclePositionsPayload.Position;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleInterest.priority;
import static org.junit.jupiter.api.Assertions.*;

class VehicleInterestTest {
    private static final ResourceKey<Level> WORLD = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse("test:roi"));

    @Test
    void longRangeScopeRevealsSmallTargetWithoutWideningTheFrustum() {
        assertEquals(0, priority(1300, 0, 0, 1, .7, 1.6, 1080));
        assertTrue(priority(1300, 0, 0, 1, .08, 1.6, 1080) > 0);
        assertEquals(0, priority(1300, 240, 0, 1, .08, 1.6, 1080));
        assertEquals(0, priority(-1300, 0, 0, 10, .08, 1.6, 1080));
    }

    @Test
    void sphereCrossingAViewportEdgeAndRemoteCameraVicinityArePrefetched() {
        assertTrue(priority(1000, 203, 0, 5, .1, 2, 900) > 0);
        assertEquals(0, priority(1000, 0, 180, 5, .1, 2, 900));
        assertTrue(priority(-5, 0, 0, 1, .1, 2, 900) > 0);
        assertTrue(priority(1000, 0, 0, 5, .1, 2, 900) > priority(1000, 100, 0, 5, .1, 2, 900));
        assertEquals(0, priority(Double.NaN, 0, 0, 5, .1, 2, 900));
    }

    @Test
    void coordinatesKeepSignAndAltitudeAtWorldEdge() {
        var point = new Vec3(-29999999.375, 8000.8, 28765432.25);
        var value = new Position(UUID.randomUUID(), point);
        assertTrue(point.distanceTo(value.center()) <= Math.sqrt(3) / 8);
        var batch = new VehiclePositionsPayload(WORLD, List.of(value));
        var buffer = Unpooled.buffer();
        try {
            VehiclePositionsPayload.STREAM_CODEC.encode(buffer, batch);
            assertEquals(batch, VehiclePositionsPayload.STREAM_CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test
    void orderedInterestAndExplicitWithdrawalRoundTrip() {
        var buffer = Unpooled.buffer();
        try {
            for (var ids : List.of(List.of(UUID.randomUUID(), UUID.randomUUID()), List.<UUID>of())) {
                var request = new VehicleInterestPayload(WORLD, ids);
                VehicleInterestPayload.STREAM_CODEC.encode(buffer, request);
                assertEquals(request, VehicleInterestPayload.STREAM_CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
            }
        } finally {
            buffer.release();
        }
    }

    @Test
    void oversizedListsAreRejectedBeforeReadingAnyEntry() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeResourceLocation(WORLD.location());
            buffer.writeVarInt(VehicleInterest.MAX_REQUESTS + 1);
            assertThrows(DecoderException.class, () -> VehicleInterestPayload.STREAM_CODEC.decode(buffer));
            buffer.clear();
            buffer.writeResourceLocation(WORLD.location());
            buffer.writeVarInt(VehiclePositionsPayload.MAX_ENTRIES + 1);
            assertThrows(DecoderException.class, () -> VehiclePositionsPayload.STREAM_CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }
}
