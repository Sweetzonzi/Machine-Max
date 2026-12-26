package io.github.sweetzonzi.machine_max.common.item.prop;

import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;

import cn.solarmoon.spark_core.api.SpreadingSoundHelper;
import io.github.sweetzonzi.machine_max.common.mech.beam.BeamPreset;
import io.github.sweetzonzi.machine_max.common.mech.beam.BeamSlotTable;
import io.github.sweetzonzi.machine_max.common.mech.beam.RayManager;
import io.github.sweetzonzi.machine_max.common.registry.MMDataComponents;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 独立光束实验品（薄壳调用方）。
 *
 * <p>所有射线扫描、载具 {@code SubPart} 穿甲、微体素烧蚀、OU 漂移与视觉同步都交给
 * {@link RayManager}；本物品只负责切换 {@link BeamPreset}、采样玩家位姿与触发开停火。</p>
 */
public class BeamTestItem extends Item {

    private static final int USE_DURATION_TICKS = 72000;
    private static final double MUZZLE_FORWARD_M = 0.55;
    private static final double MUZZLE_SIDE_M = 0.22;
    private static final double MUZZLE_DOWN_M = 0.16;

    public BeamTestItem() {
        super(new Item.Properties().stacksTo(1));
    }

    public static BeamPreset getPreset(ItemStack stack) {
        Integer raw = stack.get(MMDataComponents.BEAM_TEST_MODE.get());
        return raw == null ? BeamPreset.PULSE : BeamPreset.byOrdinal(raw);
    }

    @Override
    public @NotNull Component getName(@NotNull ItemStack stack) {
        return Component.literal("光束测试器 [" + getPreset(stack).displayName() + "]");
    }

    @Override
    public void appendHoverText(@NotNull ItemStack stack, @NotNull TooltipContext context,
                                @NotNull List<Component> tooltip, @NotNull TooltipFlag flag) {
        BeamPreset preset = getPreset(stack);
        tooltip.add(Component.literal("模式: " + preset.displayName() + "（" + preset.controlHint() + "）")
                .withStyle(ChatFormatting.AQUA));
        tooltip.add(Component.literal("潜行 + 右键：切换光束预设")
                .withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.literal(String.format("射程: %.0fm  伤害: %.0f→%.0f  穿深: %.0f→%.0fmm",
                        preset.range(),
                        preset.nearDamage(), preset.farDamage(),
                        preset.nearPenetrationMm(), preset.farPenetrationMm()))
                .withStyle(ChatFormatting.DARK_GRAY));
        if (preset.isBurst()) {
            tooltip.add(Component.literal(String.format("爆发时长: %.1fs（脱手自动完成）",
                            preset.burstDurationTicks() / 20.0))
                    .withStyle(ChatFormatting.DARK_GRAY));
        }
    }

    @Override
    public int getUseDuration(@NotNull ItemStack stack, @NotNull LivingEntity entity) {
        return USE_DURATION_TICKS;
    }

    @Override
    public @NotNull UseAnim getUseAnimation(@NotNull ItemStack stack) {
        return UseAnim.BOW;
    }

    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(@NotNull Level level, @NotNull Player player,
                                                           @NotNull InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        BeamPreset preset = getPreset(stack);

        if (player.isShiftKeyDown()) {
            if (!level.isClientSide) {
                BeamPreset next = preset.next();
                stack.set(MMDataComponents.BEAM_TEST_MODE.get(), next.ordinal());
                player.displayClientMessage(
                        Component.literal("光束预设: " + next.displayName() + "（" + next.controlHint() + "）")
                                .withStyle(ChatFormatting.AQUA),
                        true
                );
                level.playSound(null, player.getX(), player.getY(), player.getZ(),
                        SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.PLAYERS, 0.7f, 1.2f);
            }
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }

        if (preset.isContinuous()) {
            player.startUsingItem(hand);
            if (level instanceof ServerLevel serverLevel) {
                BeamSlotTable.BeamPose pose = samplePlayerPose(serverLevel, player, hand);
                if (pose != null) {
                    RayManager.get(serverLevel).startOrUpdateContinuous(player.getId(), pose, preset, player, null);
                    playStartSound(serverLevel, pose.visualOrigin(), preset);
                }
            }
            return InteractionResultHolder.consume(stack);
        }

        if (level instanceof ServerLevel serverLevel) {
            BeamSlotTable.BeamPose pose = samplePlayerPose(serverLevel, player, hand);
            if (pose != null) {
                RayManager manager = RayManager.get(serverLevel);
                if (preset.isBurst()) {
                    manager.startBeam(0, pose, preset, player,
                            () -> samplePlayerPose(serverLevel, player, hand), null);
                } else {
                    manager.scanPulse(pose, preset, player, null);
                }
                playStartSound(serverLevel, pose.visualOrigin(), preset);
            }
            if (preset.cooldownTicks() > 0) {
                player.getCooldowns().addCooldown(this, preset.cooldownTicks());
            }
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    @Override
    public void onUseTick(@NotNull Level level, @NotNull LivingEntity entity, @NotNull ItemStack stack,
                          int remainingUseDuration) {
        if (!(level instanceof ServerLevel serverLevel) || !(entity instanceof Player player)) {
            return;
        }
        BeamPreset preset = getPreset(stack);
        if (!preset.isContinuous()) {
            return;
        }
        BeamSlotTable.BeamPose pose = samplePlayerPose(serverLevel, player, player.getUsedItemHand());
        if (pose == null) {
            RayManager.get(serverLevel).stopByOwnerKey(player.getId());
            return;
        }
        RayManager.get(serverLevel).startOrUpdateContinuous(player.getId(), pose, preset, player, null);
        if ((serverLevel.getGameTime() & 3L) == 0L) {
            SpreadingSoundHelper.playSpreadingSound(
                    serverLevel, SoundEvents.BEACON_AMBIENT, SoundSource.PLAYERS,
                    pose.visualOrigin(), Vec3.ZERO, 0.95f, 0.7f,
                    SimulationScale.current().soundSpeed());
        }
    }

    @Override
    public void releaseUsing(@NotNull ItemStack stack, @NotNull Level level, @NotNull LivingEntity entity,
                             int timeCharged) {
        stopContinuousIfServer(level, entity, getPreset(stack));
    }

    @Override
    public void onStopUsing(@NotNull ItemStack stack, @NotNull LivingEntity entity, int count) {
        stopContinuousIfServer(entity.level(), entity, getPreset(stack));
    }

    private static void stopContinuousIfServer(Level level, LivingEntity entity, BeamPreset preset) {
        if (level instanceof ServerLevel serverLevel && preset.isContinuous()) {
            RayManager.get(serverLevel).stopByOwnerKey(entity.getId());
        }
    }

    @Nullable
    public static BeamSlotTable.BeamPose samplePlayerPose(ServerLevel level, Player player, InteractionHand hand) {
        if (!player.isAlive() || player.isRemoved() || player.level() != level) {
            return null;
        }
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle().normalize();
        Vec3 ref = Math.abs(look.y) > 0.95 ? new Vec3(1.0, 0.0, 0.0) : new Vec3(0.0, 1.0, 0.0);
        Vec3 right = look.cross(ref).normalize();
        Vec3 up = right.cross(look).normalize();

        double handSign = hand == InteractionHand.MAIN_HAND ? 1.0 : -1.0;
        Vec3 desiredStart = eye
                .add(look.scale(MUZZLE_FORWARD_M))
                .add(right.scale(handSign * MUZZLE_SIDE_M))
                .subtract(up.scale(MUZZLE_DOWN_M));
        HitResult muzzleClip = level.clip(new ClipContext(
                eye, desiredStart, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        Vec3 visualStart = muzzleClip.getType() == HitResult.Type.BLOCK
                ? eye.lerp(muzzleClip.getLocation(), 0.85)
                : desiredStart;

        return new BeamSlotTable.BeamPose(eye, visualStart, look, up);
    }

    private static void playStartSound(ServerLevel level, Vec3 pos, BeamPreset preset) {
        switch (preset) {
            case PULSE -> SpreadingSoundHelper.playSpreadingSound(
                    level, SoundEvents.FIREWORK_ROCKET_BLAST, SoundSource.PLAYERS,
                    pos, Vec3.ZERO, 1.0f, 1.75f,
                    SimulationScale.current().soundSpeed());
            case BURST -> SpreadingSoundHelper.playSpreadingSound(
                    level, SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS,
                    pos, Vec3.ZERO, 1.1f, 1.55f,
                    SimulationScale.current().soundSpeed());
            case WAVE_PULSE -> {
                SpreadingSoundHelper.playSpreadingSound(
                        level, SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS,
                        pos, Vec3.ZERO, 1.2f, 1.35f,
                        SimulationScale.current().soundSpeed());
                SpreadingSoundHelper.playSpreadingSound(
                        level, SoundEvents.GENERIC_EXPLODE.value(), SoundSource.PLAYERS,
                        pos, Vec3.ZERO, 0.9f, 1.6f,
                        SimulationScale.current().soundSpeed());
            }
            case CONTINUOUS -> SpreadingSoundHelper.playSpreadingSound(
                    level, SoundEvents.BEACON_AMBIENT, SoundSource.PLAYERS,
                    pos, Vec3.ZERO, 0.95f, 0.7f,
                    SimulationScale.current().soundSpeed());
        }
    }
}
