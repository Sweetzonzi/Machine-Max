package io.github.sweetzonzi.machine_max.common.score_reward;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.sounds.SoundEvent;
import org.jetbrains.annotations.NotNull;

/** 一次伤害冲击使连接点实际解除配对，不要求载具分裂。 */
public final class ConnectorDetachReward extends PlayerReward {
    public static final StreamCodec<RegistryFriendlyByteBuf, ConnectorDetachReward> STREAM_CODEC =
            RewardType.indexedTargetCodec(ConnectorDetachReward::new, reward -> reward.subPartId, reward -> reward.connectorIndex);

    public final int subPartId;
    public final int connectorIndex;

    /**
     * 构造一条连接断开战果，目标地址的两项须同时存在或同时缺省。
     *
     * @param score 本次断开获得的分数
     * @param subPartId 受冲击连接点所属子零件的运行时 ID，无法寻址时为 {@link #NO_TARGET}
     * @param connectorIndex 连接点在所属子零件中的声明序号，缺省时为 {@link #NO_TARGET}
     */
    public ConnectorDetachReward(int score, int subPartId, int connectorIndex) {
        super(score);
        RewardType.checkIndexedTarget(subPartId, connectorIndex);
        this.subPartId = subPartId;
        this.connectorIndex = connectorIndex;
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
