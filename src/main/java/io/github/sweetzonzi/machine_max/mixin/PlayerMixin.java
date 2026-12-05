package io.github.sweetzonzi.machine_max.mixin;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.score_reward.ExperienceReward;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardManager;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardScoring;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Player.class)
abstract public class PlayerMixin extends LivingEntity {


    protected PlayerMixin(EntityType<? extends LivingEntity> entityType, Level level) {
        super(entityType, level);
    }

    /** TAIL 只匹配正常到账的返回点；事件取消的提前返回不经过这里。 */
    @Inject(method = "giveExperiencePoints", at = @At("TAIL"))
    private void machineMax$rewardExperience(int xpPoints, CallbackInfo ci) {
        // NeoForge 已用事件的最终金额覆盖本地参数；这里读取到账金额。
        if ((Object) this instanceof ServerPlayer player && xpPoints > 0) {
            RewardManager.report(player, new ExperienceReward(RewardScoring.experience(xpPoints)));
        }
    }

    @Inject(method = "wantsToStopRiding", at = @At("HEAD"), cancellable = true)
    protected void wantsToStopRiding(CallbackInfoReturnable<Boolean> cir) {
        if (this instanceof IEntityMixin mixin
                && mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem) {
            cir.setReturnValue(false);
        }
    }
}
