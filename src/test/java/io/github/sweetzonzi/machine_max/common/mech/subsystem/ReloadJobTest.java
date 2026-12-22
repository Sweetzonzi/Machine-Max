package io.github.sweetzonzi.machine_max.common.mech.subsystem;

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
    private static final AmmoRef TRANSPORTER = new AmmoRef(4, 3);
    private static final AmmoRef PROVIDER = new AmmoRef(5, 1);
    private static final ReloadJobKey KEY = new ReloadJobKey(3, 2, TRANSPORTER, PROVIDER);

    private static AmmoBelt belt(ResourceLocation containerId, String label, int length,
                                 int remaining, AmmoBelt.Recharge recharge) {
        return new AmmoBelt(containerId, label, List.of(new AmmoBelt.PatternEntry(AMMO, 1)),
                length, remaining, recharge);
    }

    private static AmmoBelt defaultBelt() {
        return belt(CONTAINER, "test belt", 8, 8, new AmmoBelt.Recharge(30f, 0f, 0f));
    }

    private static ReloadJob machineJob(int totalTicks) {
        return new ReloadJob(KEY, 7, defaultBelt(), 5, totalTicks);
    }

    private static ReloadJob humanJob(int totalTicks, double rate) {
        return new ReloadJob(KEY, 7, defaultBelt(), 5, ReloadJob.Stage.HUMAN, totalTicks, rate);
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
    void advanceToOnlyMovesForwardWithoutChangingPauseCount() {
        ReloadJob job = machineJob(9);
        job.advance(0);
        job.advanceTo(4);
        assertEquals(4, job.elapsedTicks());
        assertEquals(1, job.pausedTicks());

        job.advanceTo(2);
        assertEquals(4, job.elapsedTicks());

        job.advanceTo(99);
        assertEquals(9, job.elapsedTicks());
        assertTrue(job.isComplete());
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
    void alignRemoteAdoptsStageDurationChangesAndRound() {
        ReloadJob job = humanJob(100, 1.0);
        job.alignRemote(ReloadJob.Stage.HUMAN, 100, 50);
        assertEquals(50, job.elapsedTicks());

        job.alignRemote(ReloadJob.Stage.HUMAN, 50, 25);
        assertEquals(50, job.totalTicks());
        assertEquals(25, job.elapsedTicks());
        assertEquals(0.5f, job.progress());

        job.alignRemote(ReloadJob.Stage.HUMAN, 50, 10);
        assertEquals(25, job.elapsedTicks());

        job.alignRemote(ReloadJob.Stage.MACHINE, 0, 0);
        assertEquals(ReloadJob.Stage.MACHINE, job.stage());
        assertTrue(job.isComplete());

        job.adoptRound(12);
        assertEquals(12, job.round());
        job.adoptRound(0);
        assertEquals(12, job.round());
    }

    @Test
    void allocationSnapshotCopiesSpecAndRebuildsMatchingLocalJob() {
        ReloadJob source = machineJob(40);
        ReloadJobSpec spec = ReloadJobSpec.of(source);
        assertNotSame(source.spec(), spec.spec(), "同步样本必须复制弹链，防止两端共享可变实例");
        assertEquals(spec, roundTrip(ReloadJobSpec.STREAM_CODEC, spec));

        ReloadJobProgress zeroProgress = new ReloadJobProgress(1, 0, 0, ReloadJob.Stage.HUMAN);
        assertEquals(zeroProgress, roundTrip(ReloadJobProgress.STREAM_CODEC, zeroProgress));

        ReloadJobProgress progress = new ReloadJobProgress(7, 0, 40, ReloadJob.Stage.MACHINE).withElapsed(10);
        assertEquals(progress, roundTrip(ReloadJobProgress.STREAM_CODEC, progress));

        ReloadJob rebuilt = spec.toLocalJob(KEY, progress);
        assertEquals(10, rebuilt.elapsedTicks());
        assertEquals(40, rebuilt.totalTicks());
        assertTrue(rebuilt.allocationMatches(spec));
    }

    @Test
    void deliverySpecAndAllocationMatchDistinguishRechargeAndRoute() {
        AmmoBelt slow = belt(CONTAINER, "test belt", 8, 8, new AmmoBelt.Recharge(30f, 0f, 0f));
        AmmoBelt drained = belt(CONTAINER, "test belt", 8, 3, new AmmoBelt.Recharge(30f, 0f, 0f));
        AmmoBelt fast = belt(CONTAINER, "test belt", 8, 8, new AmmoBelt.Recharge(120f, 0f, 0f));
        AmmoBelt plain = belt(CONTAINER, "test belt", 8, 8, null);

        assertTrue(slow.sameDeliverySpec(drained));
        assertEquals(0, AmmoBelt.compareSpec(slow, fast), "排序全序不区分回充速率");
        assertFalse(slow.sameDeliverySpec(fast), "交付规格必须比到回充速率");
        assertFalse(slow.sameDeliverySpec(plain));
        assertFalse(slow.sameDeliverySpec(belt(CONTAINER, "other", 8, 8, new AmmoBelt.Recharge(30f, 0f, 0f))));
        assertFalse(slow.sameDeliverySpec(null));

        ReloadJob local = new ReloadJob(KEY, 42, slow, 6, 60);
        assertTrue(local.allocationMatches(new ReloadJobSpec(42, TRANSPORTER, PROVIDER, drained, 6)));
        assertTrue(local.allocationMatches(new ReloadJobSpec(43, TRANSPORTER, PROVIDER, slow, 6)));
        assertFalse(local.allocationMatches(new ReloadJobSpec(42, TRANSPORTER, new AmmoRef(5, 2), slow, 6)));
        assertFalse(local.allocationMatches(new ReloadJobSpec(42, new AmmoRef(4, 9), PROVIDER, slow, 6)));
        assertFalse(local.allocationMatches(new ReloadJobSpec(42, TRANSPORTER, PROVIDER, slow, 7)));
        assertFalse(local.allocationMatches(new ReloadJobSpec(42, TRANSPORTER, PROVIDER, fast, 6)));
    }

    @Test
    void crewSelectionPicksShortestEstimateAndTieBreaksDeterministically() {
        UUID alice = UUID.nameUUIDFromBytes("alice".getBytes());
        UUID bob = UUID.nameUUIDFromBytes("bob".getBytes());

        assertEquals(-1, ReloadCrewSelection.bestIndex(List.of()));
        assertEquals(1, ReloadCrewSelection.bestIndex(List.of(
                new ReloadCrewSelection.Candidate(alice, 2, "gunner_seat", 120),
                new ReloadCrewSelection.Candidate(bob, 3, "loader_seat", 80),
                new ReloadCrewSelection.Candidate(alice, 2, "commander_seat", 200))));

        // 同耗时按 subPartId -> seatName -> personUuid 决胜，与遍历顺序无关
        assertEquals(1, ReloadCrewSelection.bestIndex(List.of(
                new ReloadCrewSelection.Candidate(alice, 5, "loader_seat", 100),
                new ReloadCrewSelection.Candidate(alice, 2, "loader_seat", 100))));
        assertEquals(1, ReloadCrewSelection.bestIndex(List.of(
                new ReloadCrewSelection.Candidate(bob, 4, "loader_seat", 100),
                new ReloadCrewSelection.Candidate(alice, 4, "gunner_seat", 100))));
        int smallerUuid = alice.compareTo(bob) < 0 ? 1 : 0;
        assertEquals(smallerUuid, ReloadCrewSelection.bestIndex(List.of(
                new ReloadCrewSelection.Candidate(bob, 2, "loader_seat", 100),
                new ReloadCrewSelection.Candidate(alice, 2, "loader_seat", 100))));
    }
}
