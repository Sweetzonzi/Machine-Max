package io.github.sweetzonzi.machine_max.common.score_reward;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.sounds.SoundEvent;
import org.jetbrains.annotations.NotNull;

/** 一次实际扣除子系统耐久的命中，与宿主部件命中及子系统瘫痪分别计分。 */
public final class SubsystemHitReward extends PlayerReward {
    public static final StreamCodec<RegistryFriendlyByteBuf, SubsystemHitReward> STREAM_CODEC =
            RewardType.indexedTargetCodec(SubsystemHitReward::new, reward -> reward.subPartId, reward -> reward.subsystemIndex);

    public final int subPartId;
    public final int subsystemIndex;

    /**
     * @param score 本次实际耐久损失折算的分数
     * @param subPartId 宿主子零件运行时 ID，无法寻址时为 {@link #NO_TARGET}
     * @param subsystemIndex 子系统声明序号，无法寻址时为 {@link #NO_TARGET}
     */
    public SubsystemHitReward(int score, int subPartId, int subsystemIndex) {
        super(score);
        RewardType.checkIndexedTarget(subPartId, subsystemIndex);
        this.subPartId = subPartId;
        this.subsystemIndex = subsystemIndex;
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
