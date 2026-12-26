package io.github.sweetzonzi.machine_max.common.score_reward;

import io.github.sweetzonzi.machine_max.MachineMax;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.sounds.SoundEvent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import org.jetbrains.annotations.Nullable;

/** 一次非载具代理生物的致死伤害战果，后续取消死亡不影响结算。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID)
public final class EntityKillReward extends EntityReward {
    public static final StreamCodec<RegistryFriendlyByteBuf, EntityKillReward> STREAM_CODEC = codec(EntityKillReward::new);

    /**
     * @param score 本次击杀分数
     * @param entityId 收件人所在世界中的死亡实体 ID，或 {@link #NO_TARGET}
     */
    public EntityKillReward(int score, int entityId) {
        this(score, entityId, null);
    }

    /**
     * 构造服务端结算或网络解码得到的单次击杀。
     *
     * @param score 单次非负分数
     * @param entityId 收件人世界内的目标编号，跨维度为 {@link #NO_TARGET}
     * @param crew 死亡事件发生时的乘员回放地址，未在座或关闭回放时为空
     */
    public EntityKillReward(int score, int entityId, @Nullable CrewSeat crew) {
        super(score, entityId, crew);
    }

    /**
     * 以原版派发的死亡事件作为计分时点，不等待死亡提交，也不为取消而回滚。
     *
     * @param event 含死亡目标和致死来源的事件，允许已取消
     */
    @SubscribeEvent(receiveCanceled = true)
    public static void onLivingDeath(LivingDeathEvent event) {
        var killed = event.getEntity();
        var player = attacker(killed, event.getSource());
        if (player == null) return;
        int targetId = killed.level() == player.level() ? killed.getId() : NO_TARGET;
        RewardManager.report(player, new EntityKillReward(RewardScoring.entityKill(), targetId, capture(killed, player)));
    }

    /**
     * 击杀与整车摧毁类战果播 {@link RewardSounds#KILL}。
     *
     * @return 击杀与整车摧毁类战果的提示音事件
     */
    @Override
    @Nullable
    public SoundEvent getSoundEvent() {
        return RewardSounds.KILL;
    }
}
