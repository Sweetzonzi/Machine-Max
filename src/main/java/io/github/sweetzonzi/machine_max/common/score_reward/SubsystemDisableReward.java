package io.github.sweetzonzi.machine_max.common.score_reward;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.sounds.SoundEvent;
import org.jetbrains.annotations.NotNull;

/** 一次命中使子系统达到瘫痪条件。 */
public final class SubsystemDisableReward extends PlayerReward {
    public static final StreamCodec<RegistryFriendlyByteBuf, SubsystemDisableReward> STREAM_CODEC =
            RewardType.indexedTargetCodec(SubsystemDisableReward::new, reward -> reward.subPartId, reward -> reward.subsystemIndex);

    public final int subPartId;
    public final int subsystemIndex;

    /**
     * 构造子系统瘫痪战果，地址两项须同时存在或同时缺省。
     *
     * @param score 本次瘫痪的分数
     * @param subPartId 宿主子零件的运行时 ID，无法寻址时为 {@link #NO_TARGET}
     * @param subsystemIndex 子系统声明序号，无法寻址时为 {@link #NO_TARGET}
     */
    public SubsystemDisableReward(int score, int subPartId, int subsystemIndex) {
        super(score);
        RewardType.checkIndexedTarget(subPartId, subsystemIndex);
        this.subPartId = subPartId;
        this.subsystemIndex = subsystemIndex;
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
