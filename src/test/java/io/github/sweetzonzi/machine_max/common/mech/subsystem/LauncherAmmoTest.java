package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectileTablePayload;
import io.netty.buffer.Unpooled;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class LauncherAmmoTest {
    private static final ResourceLocation AP = ResourceLocation.parse("test:ap");
    private static final ResourceLocation HE = ResourceLocation.parse("test:he");

    @Test
    void absoluteInventoryAlsoOverridesOneRoundAndZero() {
        var belt = new AmmoBelt(null, "", List.of(new AmmoBelt.PatternEntry(AP, 1),
                new AmmoBelt.PatternEntry(HE, 1)), 120, 116, null);
        assertEquals(AP, belt.nextRoundId());
        belt.applySnapshot(115, 0, 0);
        assertEquals(HE, belt.nextRoundId());
        belt.applySnapshot(0, 0, 0);
        assertNull(belt.nextRoundId());
        belt.applySnapshot(120, 0, 0);
        assertEquals(AP, belt.nextRoundId());
    }

    @Test
    void detachedDefinitionWaitsForEarlierTableOnMainThread() {
        var belt = new AmmoBelt(null, "mixed", List.of(new AmmoBelt.PatternEntry(AP, 2),
                new AmmoBelt.PatternEntry(HE, 1)), 12, 6, null);
        var buf = Unpooled.buffer();
        try {
            ProjectileTablePayload.rebuild(java.util.Set.of(AP, HE));
            ProjectileTablePayload.disconnect();
            LauncherAmmo.Display.CODEC.encode(buf, LauncherAmmo.Display.detached(belt.spec()));
            var display = LauncherAmmo.Display.CODEC.decode(buf);
            assertFalse(buf.isReadable());
            ProjectileTablePayload.current().install();
            assertEquals(belt.spec(), display.resolve(null));
            assertSame(display.resolve(null), display.resolve(null));
        } finally {
            ProjectileTablePayload.disconnect();
            buf.release();
        }
    }

    @Test
    void failedPaymentCannotAccumulateUnlimitedCredit() {
        var belt = new AmmoBelt(null, "", List.of(new AmmoBelt.PatternEntry(AP, 1)),
                100, 0, new AmmoBelt.Recharge(600, 0, 3));
        for (int i = 0; i < 60; i++) belt.tickRecharge(cost -> false);
        assertEquals(0, belt.remaining());
        assertEquals(1, belt.rechargeProgress());
        belt.tickRecharge(cost -> true);
        assertEquals(1, belt.remaining());
    }

    @Test
    void invalidRateCannotEnterTheConfirmedSoundStream() {
        var net = new net.minecraft.network.FriendlyByteBuf(Unpooled.buffer());
        try {
            for (float rpm : new float[]{-1, Float.NaN, Float.POSITIVE_INFINITY, Float.MAX_VALUE}) {
                var fire = new WeaponEvent.Fire(1, 3);
                fire.append(1);
                fire.rpm = rpm;
                fire.write(net);
                assertThrows(IllegalArgumentException.class, () -> WeaponEvent.read(net));
                net.clear();
            }
        } finally {
            net.release();
        }
    }

    @Test
    void confirmedMixedRoundsAndStopRoundTripWithoutKeys() {
        var buf = Unpooled.buffer();
        try {
            var net = new net.minecraft.network.FriendlyByteBuf(buf);
            var fire = new WeaponEvent.Fire(1, 3);
            for (int i = 0; i < 5; i++) fire.append(128);
            fire.write(net);
            assertEquals(6, buf.readableBytes());
            assertEquals(5, ((WeaponEvent.Fire) WeaponEvent.read(net)).count);
            fire.append(2);
            fire.rpm = 375.5f;
            fire.stop = true;
            fire.write(net);
            var mixed = (WeaponEvent.Fire) WeaponEvent.read(net);
            assertEquals(6, mixed.count);
            assertEquals(375.5f, mixed.rpm);
            assertTrue(mixed.stop);
            assertEquals(128, mixed.type(4));
            assertEquals(2, mixed.type(5));
            var state = new LauncherAmmo.State(true, false, 115, 7, 7);
            LauncherAmmo.State.CODEC.encode(buf, state);
            assertEquals(3, buf.readableBytes());
            assertEquals(state, LauncherAmmo.State.CODEC.decode(buf));
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }
    }
}
