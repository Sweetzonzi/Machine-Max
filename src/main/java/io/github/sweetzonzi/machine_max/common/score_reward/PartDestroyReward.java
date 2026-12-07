package io.github.sweetzonzi.machine_max.common.score_reward;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.sounds.SoundEvent;
import org.jetbrains.annotations.NotNull;

/** 一次命中摧毁一个部件的最后一个存活子零件。 */
public final class PartDestroyReward extends PlayerReward {
    public static final StreamCodec<RegistryFriendlyByteBuf, PartDestroyReward> STREAM_CODEC =
            RewardType.targetCodec(PartDestroyReward::new, reward -> reward.subPartId);

    public final int subPartId;

    /**
     * 构造部件摧毁战果。
     *
     * @param score 本次摧毁的分数
     * @param subPartId 被毁部件的根子零件运行时 ID，无法寻址时为 {@link #NO_TARGET}
     */
    public PartDestroyReward(int score, int subPartId) {
        super(score);
        this.subPartId = subPartId;
    }

    /**
     * 瘫痪与损毁类战果播 {@link RewardSounds#DISABLE}。
     *
     * @return 瘫痪与损毁类战果的提示音事件
     */
    @Override
    public @NotNull SoundEvent getSoundEvent() {
        return RewardSounds.DISABLE;
    }
}
