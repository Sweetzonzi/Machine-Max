package io.github.sweetzonzi.machine_max.common.score_reward;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import org.jetbrains.annotations.Nullable;

/** 一次非载具代理生物的致死伤害战果，后续取消死亡不影响结算。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID)
public final class EntityKillReward extends PlayerReward {
    public static final StreamCodec<RegistryFriendlyByteBuf, EntityKillReward> STREAM_CODEC =
            RewardType.targetCodec(EntityKillReward::new, reward -> reward.entityId);
    public final int entityId;

    /**
     * @param score 本次击杀分数
     * @param entityId 收件人所在世界中的死亡实体 ID，或 {@link #NO_TARGET}
     */
    public EntityKillReward(int score, int entityId) {
        super(score);
        this.entityId = entityId;
    }

    /**
     * 以原版派发的死亡事件作为计分时点，不等待死亡提交，也不为取消而回滚。
     *
     * @param event 含死亡目标和致死来源的事件，允许已取消
     */
    @SubscribeEvent(receiveCanceled = true)
    public static void onLivingDeath(LivingDeathEvent event) {
        var killed = event.getEntity();
        if (!(event.getSource().getEntity() instanceof ServerPlayer player) || killed == player
                || killed instanceof MMVehicleEntity || killed.level().isClientSide()
                || killed.isRemoved() || killed.getPose() == net.minecraft.world.entity.Pose.DYING) return;
        int targetId = killed.level() == player.level() ? killed.getId() : NO_TARGET;
        RewardManager.report(player, new EntityKillReward(RewardScoring.entityKill(), targetId));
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
