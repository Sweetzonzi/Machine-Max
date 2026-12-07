package io.github.sweetzonzi.machine_max.common.score_reward;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.sounds.SoundEvent;
import org.jetbrains.annotations.NotNull;

/** 履带装甲层承受的一次命中；目标固定为履带，不需要同步成员 ID。 */
public final class TrackHitReward extends PlayerReward {
    public static final StreamCodec<RegistryFriendlyByteBuf, TrackHitReward> STREAM_CODEC =
            ByteBufCodecs.VAR_INT.map(TrackHitReward::new, PlayerReward::score).cast();

    /**
     * @param score 本次实际材料损失折算的分数，挡住命中而未损失材料时为零
     */
    public TrackHitReward(int score) {
        super(score);
    }

    /**
     * 命中类战果播 {@link RewardSounds#HIT}。
     *
     * @return 命中类战果的提示音事件
     */
    @Override
    public @NotNull SoundEvent getSoundEvent() {
        return RewardSounds.HIT;
    }
}
