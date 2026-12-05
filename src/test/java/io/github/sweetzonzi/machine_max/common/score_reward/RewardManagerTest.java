package io.github.sweetzonzi.machine_max.common.score_reward;

import org.junit.jupiter.api.Test;

import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class RewardManagerTest {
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
