package io.github.sweetzonzi.machine_max.common.score_reward;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

/** 一次命中使完整履带出现断口。 */
public final class TrackBreakReward extends PlayerReward {
    public static final StreamCodec<RegistryFriendlyByteBuf, TrackBreakReward> STREAM_CODEC =
            RewardType.targetCodec(TrackBreakReward::new, reward -> reward.subPartId);

    public final int subPartId;

    /**
     * 构造断带战果。
     *
     * @param score 本次断带的分数
     * @param subPartId 命中时承伤的履带成员子零件运行时 ID，无法寻址时为 {@link #NO_TARGET}
     */
    public TrackBreakReward(int score, int subPartId) {
        super(score);
        this.subPartId = subPartId;
    }
}
