package io.github.sweetzonzi.machine_max.common.score_reward;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.sounds.SoundEvent;
import org.jetbrains.annotations.NotNull;

/** 一次命中使载具权威 HP 从正数降至零。 */
public final class VehicleDestroyReward extends PlayerReward {
    public static final StreamCodec<RegistryFriendlyByteBuf, VehicleDestroyReward> STREAM_CODEC =
            RewardType.targetCodec(VehicleDestroyReward::new, reward -> reward.subPartId);

    public final int subPartId;

    /**
     * 构造整车摧毁战果。
     *
     * @param score 本次摧毁的分数
     * @param subPartId 可回查该载具的代表子零件运行时 ID，无法寻址时为 {@link #NO_TARGET}
     */
    public VehicleDestroyReward(int score, int subPartId) {
        super(score);
        this.subPartId = subPartId;
    }

    /**
     * 击杀与整车摧毁类战果播 {@link RewardSounds#KILL}。
     *
     * @return 击杀与整车摧毁类战果的提示音事件
     */
    @Override
    public @NotNull SoundEvent getSoundEvent() {
        return RewardSounds.KILL;
    }
}
