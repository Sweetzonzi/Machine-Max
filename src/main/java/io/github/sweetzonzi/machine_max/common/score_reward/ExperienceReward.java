package io.github.sweetzonzi.machine_max.common.score_reward;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/** 一次已经增加到玩家身上的原版经验所产生的战果。 */
public final class ExperienceReward extends PlayerReward {
    public static final StreamCodec<RegistryFriendlyByteBuf, ExperienceReward> STREAM_CODEC =
            ByteBufCodecs.VAR_INT.map(ExperienceReward::new, PlayerReward::score).cast();

    /**
     * @param score 由经验折算得到的分数，不是原始经验值
     */
    public ExperienceReward(int score) {
        super(score);
    }
}
