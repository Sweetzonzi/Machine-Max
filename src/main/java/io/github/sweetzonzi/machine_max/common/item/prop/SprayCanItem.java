package io.github.sweetzonzi.machine_max.common.item.prop;

import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;

import cn.solarmoon.spark_core.api.SpreadingSoundHelper;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.common.attachment.LivingEntityEyesightAttachment;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.network.payload.assembly.PartPaintPayload;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;

import java.util.Iterator;

public class SprayCanItem extends CanModelItem {
    public SprayCanItem() {
        super(new Properties(), "spray_can");
    }

    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(Level level, @NotNull Player player, @NotNull InteractionHand usedHand) {
        if (!level.isClientSide) {
            LivingEntityEyesightAttachment eyesight = player.getData(MMAttachments.getENTITY_EYESIGHT());
            SubPart part = eyesight.getSubPart();
            if (ObjectManager.canInteractWithObject(part)) {//改变瞄准的部件的涂装
                //TODO:粒子效果
                Iterator<String> iterator = part.part.variant.getTextures().keySet().iterator();
                String textureName = iterator.next();
                while (iterator.hasNext() && !textureName.equals(part.part.textureName))
                    textureName = iterator.next();
                if (iterator.hasNext()) textureName = iterator.next();
                else textureName = part.part.variant.getTextures().keySet().stream().toList().getFirst();
                // 涂装为 RegularPart 级：本地应用后由调用方广播（RegularPart.applyTexture 不广播）
                part.part.applyTexture(textureName);
                PacketDistributor.sendToPlayersInDimension((ServerLevel) level,
                        new PartPaintPayload(part.getId(), textureName));
                SoundEvent sound = SoundEvent.createFixedRangeEvent(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "item.part.painted"), 32f);
                SpreadingSoundHelper.playSpreadingSound(level, sound, SoundSource.PLAYERS, player.getPosition(1), player.getDeltaMovement().scale(20), (float) (1f + 0.2f * (Math.random() - 0.5f)), 1.0f,
                        SimulationScale.current().soundSpeed());
                return InteractionResultHolder.success(player.getItemInHand(usedHand));
            } else return InteractionResultHolder.pass(player.getItemInHand(usedHand));
        } else {
            return InteractionResultHolder.pass(player.getItemInHand(usedHand));
        }
    }

    @Override
    public void inventoryTick(@NotNull ItemStack stack, @NotNull Level level, @NotNull Entity entity, int portId, boolean isSelected) {
        super.inventoryTick(stack, level, entity, portId, isSelected);
        if (isSelected && level.isClientSide() && entity instanceof Player player) {
            // 座位上禁止使用物品时不给喷涂提示
            if (!SeatSubsystem.canUseItems(player)) return;
            LivingEntityEyesightAttachment eyesight = player.getData(MMAttachments.getENTITY_EYESIGHT());
            SubPart part = eyesight.getSubPart();
            if (part != null) {//提示信息
                player.displayClientMessage(MMLanguageRegistry.TOOLTIP_SPRAY_CAN_INTERACT.translated().append(part.name), true);
            } else player.displayClientMessage(Component.empty(), true);
        }
    }
}
