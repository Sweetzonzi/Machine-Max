package io.github.sweetzonzi.machine_max.common.score_reward;

import org.junit.jupiter.api.Test;

import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RewardManagerTest {
    /** 乘员回放地址必须有有效的宿主，且只允许附着在本维度实体上。 */
    @Test
    void rejectsInvalidSeatAndMissingTarget() {
        assertThrows(IllegalArgumentException.class, () -> new EntityReward.CrewSeat(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> new EntityReward.CrewSeat(1, -2));
        var seat = new EntityReward.CrewSeat(1, 0);
        assertThrows(IllegalArgumentException.class, () -> new EntityHitReward(5, PlayerReward.NO_TARGET, seat));
    }

    /** 同一批次按生物分别合并，保留每名乘员的座位和独立击杀。 */
    @Test
    void keepsEachCrewMemberInTheBatch() {
        var pending = new RewardManager.Pending();
        var left = new EntityReward.CrewSeat(30, 0);
        var right = new EntityReward.CrewSeat(30, 1);
        pending.add(new EntityHitReward(10, 1, left));
        pending.add(new EntityHitReward(22, 2, right));
        pending.add(new EntityHitReward(35, 1, left));
        pending.add(new EntityKillReward(100, 1, left));

        var batch = pending.freeze(OptionalInt.empty()).entries();
        assertEquals(3, batch.size());
        assertEquals(2, batch.getFirst().count());
        assertEquals(45, batch.getFirst().totalScore());
        assertEquals(left, ((EntityHitReward) batch.getFirst().reward()).crew);
        assertEquals(right, ((EntityHitReward) batch.get(1).reward()).crew);
        assertEquals(22, batch.get(1).totalScore());
        assertEquals(1, ((EntityKillReward) batch.getLast().reward()).entityId);
    }

    @Test
    void mergesRoutineDamageBySeparateTypeAndKeepsLatestSubsystemAddress() {
        var pending = new RewardManager.Pending();
        pending.add(new HitReward(10, HitReward.Outcome.HIT, 1));
        pending.add(new SubsystemHitReward(20, 1, 0));
        var last = new SubsystemHitReward(30, 2, 1);
        pending.add(last);
        pending.add(new TrackHitReward(15));
        pending.add(new TrackHitReward(0));
        pending.add(new SubsystemDisableReward(100, 2, 1));

        var entries = pending.freeze(OptionalInt.empty()).entries();
        assertEquals(4, entries.size());
        assertSame(last, entries.get(1).reward());
        assertEquals(2, entries.get(1).count());
        assertEquals(50L, entries.get(1).totalScore());
        assertEquals(2, entries.get(2).count());
        assertEquals(15L, entries.get(2).totalScore());
        assertEquals(100L, entries.get(3).totalScore());
    }

    @Test
    void sameOutcomeMergesScoreAndCountIncludingZeroScore() {
        var pending = new RewardManager.Pending();
        var first = new HitReward(10, HitReward.Outcome.PENETRATED, 1);
        var last = new HitReward(0, HitReward.Outcome.PENETRATED, 3);
        pending.add(first);
        pending.add(new HitReward(20, HitReward.Outcome.PENETRATED, 2));
        pending.add(last);
        pending.add(new HitReward(0, HitReward.Outcome.RICOCHET, 3));

        var batch = pending.freeze(OptionalInt.empty());
        assertEquals(2, batch.entries().size());
        var merged = batch.entries().getFirst();
        assertSame(last, merged.reward());
        assertEquals(3, merged.count());
        assertEquals(30L, merged.totalScore());
        assertEquals(0L, batch.entries().getLast().totalScore());
    }

    @Test
    void keepsEveryIndividualRewardInOrderBeyondSixtyFourEntries() {
        var pending = new RewardManager.Pending();
        for (int id = 0; id < 128; id++) pending.add(new EntityKillReward(10, id));

        var batch = pending.freeze(OptionalInt.of(128));
        assertEquals(128, batch.entries().size());
        assertEquals(1280L, batch.entries().stream().mapToLong(RewardBatchEntry::totalScore).sum());
        for (int id = 0; id < 128; id++) {
            var entry = batch.entries().get(id);
            assertEquals(id, ((EntityKillReward) entry.reward()).entityId);
            assertEquals(1, entry.count());
        }
    }
}
