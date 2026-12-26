package io.github.sweetzonzi.machine_max.common.score_reward;

import io.github.sweetzonzi.machine_max.MachineMax;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.sounds.SoundEvent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import org.jetbrains.annotations.Nullable;

/** 一次穿过护甲、格挡和吸收量后扣除生命值的非致命命中。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID)
public final class EntityHitReward extends EntityReward {
    public static final StreamCodec<RegistryFriendlyByteBuf, EntityHitReward> STREAM_CODEC = codec(EntityHitReward::new);

    /**
     * 构造服务端结算或网络解码得到的单次命中。
     *
     * @param score 单次非负分数
     * @param entityId 收件人世界内的目标编号，跨维度为 {@link #NO_TARGET}
     * @param crew 乘员回放地址，未在座或关闭回放时为空
     */
    public EntityHitReward(int score, int entityId, @Nullable CrewSeat crew) {
        super(score, entityId, crew);
    }

    /**
     * 服务端主线程在实际扣血后计分。生命归零由死亡事件单独处理，
     * 避免过量伤害和击杀重复入账。被座舱拦截的攻击没有乘员扣血事件。
     *
     * @param event 已完成减伤与吸收的伤害结算
     */
    @SubscribeEvent
    public static void onLivingDamage(LivingDamageEvent.Post event) {
        float damage = event.getNewDamage();
        var target = event.getEntity();
        if (!(damage > 0) || !Float.isFinite(damage) || target.isDeadOrDying()) return;
        var player = attacker(target, event.getSource());
        if (player == null) return;
        int id = target.level() == player.level() ? target.getId() : NO_TARGET;
        RewardManager.report(player, new EntityHitReward(RewardScoring.hit(damage), id, capture(target, player)));
    }

    /** @return 客户端按批次去重的普通命中提示音 */
    @Override
    public SoundEvent getSoundEvent() {
        return RewardSounds.HIT;
    }
}
