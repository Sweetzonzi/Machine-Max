package io.github.sweetzonzi.machine_max.common.mech.target;

import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TargetTypesRegistryTest {

    @Test
    void builtInTypesDeclareTheirTargetClassAndStableId() {
        assertBuiltIn(TargetTypes.ENTITY, EntityTarget.class, "entity");
        assertBuiltIn(TargetTypes.VEHICLE, VehicleCore.class, "vehicle");
        assertBuiltIn(TargetTypes.HIT_BOX, HitBox.class, "hit_box");
    }

    @Test
    void eachIdentityRecordPointsBackToItsType() {
        assertSame(TargetTypes.ENTITY, new TargetTypes.EntityIdentity(731).type());
        assertSame(TargetTypes.VEHICLE, new TargetTypes.VehicleIdentity(UUID.randomUUID()).type());
        assertSame(TargetTypes.HIT_BOX, new TargetTypes.HitBoxIdentity(19, "turret_front").type());
    }

    @Test
    void eachBuiltInTypeRoundTripsItsCompactIdentityValue() {
        assertRoundTrip(TargetTypes.ENTITY.identityCodec(), new TargetTypes.EntityIdentity(731));
        assertRoundTrip(TargetTypes.VEHICLE.identityCodec(),
                new TargetTypes.VehicleIdentity(UUID.fromString("90a0a22b-1263-47e0-ae6a-75f275ec65d9")));
        assertRoundTrip(TargetTypes.HIT_BOX.identityCodec(), new TargetTypes.HitBoxIdentity(19, "turret_front"));
    }

    @Test
    void identityRecordsRejectNegativeNumericIds() {
        assertThrows(IllegalArgumentException.class, () -> new TargetTypes.EntityIdentity(-1));
        assertThrows(IllegalArgumentException.class, () -> new TargetTypes.HitBoxIdentity(-1, "turret_front"));
    }

    private static <T> void assertRoundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T value) {
        ByteBuf raw = Unpooled.buffer();
        try {
            RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(raw, RegistryAccess.EMPTY);
            codec.encode(buffer, value);
            T decoded = codec.decode(buffer);
            assertEquals(value, decoded);
            assertEquals(0, buffer.readableBytes(), "身份值往返不应留下未消费字节");
        } finally {
            raw.release();
        }
    }

    private static <T extends Target, I extends TargetIdentity> void assertBuiltIn(
            TargetType<T, I> type, Class<T> targetClass, String path) {
        assertEquals(targetClass, type.targetClass());
        assertEquals(ResourceLocation.fromNamespaceAndPath("machine_max", path), type.id());
    }
}
