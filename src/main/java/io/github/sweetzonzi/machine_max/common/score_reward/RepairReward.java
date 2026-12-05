package io.github.sweetzonzi.machine_max.common.score_reward;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

/** 一次实际恢复耐久或修复履带的作业。 */
public final class RepairReward extends PlayerReward {
    public static final StreamCodec<RegistryFriendlyByteBuf, RepairReward> STREAM_CODEC =
            RewardType.targetCodec(RepairReward::new, reward -> reward.subPartId);
    public final int subPartId;

    /**
     * @param score 本次维修分数
     * @param subPartId 收件人所在世界中的受修子零件 ID，或 {@link #NO_TARGET}
     */
    public RepairReward(int score, int subPartId) {
        super(score);
        this.subPartId = subPartId;
    }
}
