package io.github.sweetzonzi.machine_max.common.item.prop;

import cn.solarmoon.spark_core.api.SpreadingSoundHelper;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.attachment.LivingEntityEyesightAttachment;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.menu.VehiclePaintMenu;
import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.network.payload.assembly.PartPaintPayload;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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

/**
 * 可反复使用的喷漆罐。开屏和应用涂装均不消耗物品数量或耐久。
 */
public class SprayCanItem extends CanModelItem {
    public SprayCanItem() {
        super(new Properties(), "spray_can");
    }

    /**
     * 服务端主线程为载具打开整车编辑器。其他宿主只轮换命中部件的贴图。
     * @param level 当前维度
     * @param player 操作玩家
     * @param usedHand 握持喷罐的手
     * @return 成功开屏、提示全车固定配色或完成单件喷涂时返回成功，保留手中的物品栈
     */
    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(Level level, @NotNull Player player, @NotNull InteractionHand usedHand) {
        if (player instanceof ServerPlayer server && SeatSubsystem.canUseItems(player)) {
            LivingEntityEyesightAttachment eyesight = player.getData(MMAttachments.getENTITY_EYESIGHT());
            SubPart part = eyesight.getSubPart();
            if (part != null && part.part.assembly instanceof VehicleCore) {
                // 命中件只用于定位载具。即使瞄准固定贴图的车轮，也可以编辑整车。
                return VehiclePaintMenu.open(server, usedHand, part) ? InteractionResultHolder.success(player.getItemInHand(usedHand))
                        : InteractionResultHolder.pass(player.getItemInHand(usedHand));
            }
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

    /**
     * 客户端主线程按宿主显示整车编辑或局部喷涂提示。
     * @param stack 喷罐物品
     * @param level 当前维度
     * @param entity 携带者
     * @param portId 背包槽位
     * @param isSelected 是否选中
     */
    @Override
    public void inventoryTick(@NotNull ItemStack stack, @NotNull Level level, @NotNull Entity entity, int portId, boolean isSelected) {
        super.inventoryTick(stack, level, entity, portId, isSelected);
        if (isSelected && level.isClientSide() && entity instanceof Player player) {
            // 座位上禁止使用物品时不给喷涂提示
            if (!SeatSubsystem.canUseItems(player)) return;
            LivingEntityEyesightAttachment eyesight = player.getData(MMAttachments.getENTITY_EYESIGHT());
            SubPart part = eyesight.getSubPart();
            if (part != null && part.part.assembly instanceof VehicleCore) {
                player.displayClientMessage(MMLanguageRegistry.PAINT_OPEN.translated(), true);
            } else if (part != null) {
                player.displayClientMessage(MMLanguageRegistry.TOOLTIP_SPRAY_CAN_INTERACT.translated().append(part.name), true);
            } else player.displayClientMessage(Component.empty(), true);
        }
    }
}
