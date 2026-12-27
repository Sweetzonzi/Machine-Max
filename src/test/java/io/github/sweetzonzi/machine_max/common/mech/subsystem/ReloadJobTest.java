package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ReloadJob} 推进/暂停/换段/重定时/远端对齐、同步样本脱钩重建、交付规格匹配与人工段选人的核心契约。
 */
class ReloadJobTest {

    private static final ResourceLocation AMMO = ResourceLocation.parse("machine_max:test_ap");
    private static final ResourceLocation CONTAINER = ResourceLocation.parse("machine_max:test_rack");

    private static AmmoBelt belt(ResourceLocation containerId, String label, int length,
                                 int remaining, AmmoBelt.Recharge recharge) {
        return new AmmoBelt(containerId, label, List.of(new AmmoBelt.PatternEntry(AMMO, 1)),
                length, remaining, recharge);
    }

    private static AmmoBelt defaultBelt() {
        return belt(CONTAINER, "test belt", 8, 8, new AmmoBelt.Recharge(30f, 0f, 0f));
    }

    private static ReloadJob machineJob(int totalTicks) {
        return new ReloadJob(null, defaultBelt().spec(), 7, ReloadJob.Stage.MACHINE, totalTicks);
    }

    private static ReloadJob humanJob(int totalTicks, double rate) {
        var job = new ReloadJob(null, defaultBelt().spec(), 7, ReloadJob.Stage.HUMAN, totalTicks);
        job.retimeHuman(rate);
        return job;
    }

    private static <T> T roundTrip(StreamCodec<ByteBuf, T> codec, T value) {
        ByteBuf buf = Unpooled.buffer();
        try {
            codec.encode(buf, value);
            T decoded = codec.decode(buf);
            assertEquals(0, buf.readableBytes());
            return decoded;
        } finally {
            buf.release();
        }
    }

    @Test
    void advancesStallsClearsPauseAndHandlesZeroLengthStage() {
        ReloadJob job = machineJob(9);
        job.advance(2);
        job.advance(0);
        job.advance(-3);
        assertEquals(2, job.elapsedTicks());
        assertEquals(2, job.pausedTicks());

        job.advance(1);
        assertEquals(0, job.pausedTicks());
        job.advance(20);
        assertEquals(9, job.elapsedTicks());
        assertEquals(1f, job.progress());
        assertTrue(job.isComplete());

        ReloadJob instant = machineJob(0);
        assertTrue(instant.isComplete());
        assertEquals(1f, instant.progress());
        instant.advance(1);
        assertEquals(0, instant.elapsedTicks());
    }

    @Test
    void stageTransitionAndRetimeHumanPreserveProgressRatio() {
        ReloadJob job = humanJob(100, 1.0);
        job.advance(50);
        assertTrue(job.retimeHuman(2.0));
        assertEquals(0.5f, job.progress());
        assertEquals(100, job.remainingTicks());
        assertEquals(2.0, job.humanRate());

        assertFalse(job.retimeHuman(2.0));
        assertFalse(job.retimeHuman(0));
        assertFalse(job.retimeHuman(Double.NaN));

        job.advance(100);
        job.enterMachineStage(30);
        assertEquals(ReloadJob.Stage.MACHINE, job.stage());
        assertEquals(0, job.elapsedTicks());
        assertEquals(1.0, job.humanRate());
        assertFalse(job.retimeHuman(2.0));

        ReloadJob toZeroMachine = humanJob(10, 1.0);
        toZeroMachine.enterMachineStage(0);
        assertTrue(toZeroMachine.isComplete());
        assertEquals(1f, toZeroMachine.progress());
    }

    @Test
    void progressAnchorsPreservePauseAndRoundButCarryNoReservation() {
        var job = machineJob(9);
        job.advance(4);
        job.advance(0);
        var paused = ReloadJobProgress.of(job);
        assertTrue(paused.paused());
        assertEquals(new ReloadJobProgress(7, 4, 9, ReloadJob.Stage.MACHINE, true),
                roundTrip(ReloadJobProgress.STREAM_CODEC, paused));
        job.advance(1);
        assertFalse(ReloadJobProgress.of(job).paused());
        assertNotEquals(job, machineJob(9));
    }
    @Test
    void deliverySpecAndAllocationMatchDistinguishRechargeAndRoute() {
        AmmoBelt slow = belt(CONTAINER, "test belt", 8, 8, new AmmoBelt.Recharge(30f, 0f, 0f));
        AmmoBelt drained = belt(CONTAINER, "test belt", 8, 3, new AmmoBelt.Recharge(30f, 0f, 0f));
        AmmoBelt fast = belt(CONTAINER, "test belt", 8, 8, new AmmoBelt.Recharge(120f, 0f, 0f));
        AmmoBelt plain = belt(CONTAINER, "test belt", 8, 8, null);

        assertTrue(slow.sameDeliverySpec(drained));
        assertTrue(AmmoBelt.compareSpec(slow, fast) < 0);
        assertFalse(slow.sameDeliverySpec(fast), "交付规格必须比到回充速率");
        assertFalse(slow.sameDeliverySpec(plain));
        assertFalse(slow.sameDeliverySpec(belt(CONTAINER, "other", 8, 8, new AmmoBelt.Recharge(30f, 0f, 0f))));
        assertFalse(slow.sameDeliverySpec(null));

        assertEquals(0, AmmoBelt.compareSpec(slow, drained));
        assertNotEquals(0, AmmoBelt.compareSpec(slow, belt(null, "test belt", 8, 8, slow.recharge())));
        assertSame(slow.spec(), slow.freshCopy(1).spec());
    }

    @Test
    void crewSelectionBreaksTiesDeterministically() {
        UUID alice = UUID.nameUUIDFromBytes("alice".getBytes());
        UUID bob = UUID.nameUUIDFromBytes("bob".getBytes());

        assertTrue(ReloadCrewSelection.precedes(2, "loader", alice, 5, "gunner", bob));
        assertFalse(ReloadCrewSelection.precedes(5, "gunner", bob, 2, "loader", alice));
        assertTrue(ReloadCrewSelection.precedes(4, "gunner", alice, 4, "loader", bob));
        assertEquals(alice.compareTo(bob) < 0,
                ReloadCrewSelection.precedes(2, "loader", alice, 2, "loader", bob));
    }
}
