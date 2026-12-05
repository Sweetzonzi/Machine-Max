package io.github.sweetzonzi.machine_max.common.score_reward;

import java.util.Objects;

/**
 * 管理器合并后的播报条目；未合并的战果也以相同形状传输。
 *
 * @param reward 最新一笔战果，保留供客户端解析的目标等明细
 * @param count 该条目包含的独立战果次数，至少为一
 * @param totalScore 所有已合并战果的总分，不从代表项的分数反推
 */
public record RewardBatchEntry(PlayerReward reward, int count, long totalScore) {
    public RewardBatchEntry {
        Objects.requireNonNull(reward);
        if (count < 1 || totalScore < reward.score() || (count == 1 && totalScore != reward.score())
                || totalScore > (long) count * Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid reward entry");
        }
    }
}
