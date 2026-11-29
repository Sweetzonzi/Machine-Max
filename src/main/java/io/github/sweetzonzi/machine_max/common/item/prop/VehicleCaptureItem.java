package io.github.sweetzonzi.machine_max.common.item.prop;

import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.registry.MMDataComponents;
import io.github.sweetzonzi.machine_max.common.registry.MMItems;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

public interface VehicleCaptureItem {
    /**
     * 服务端主线程收纳视线目标；注销成功才交付载具物品，不等待物理摘除。
     * @param level 当前维度
     * @param player 执行收纳的玩家
     * @param sourceStack 发起收纳的物品堆
     * @param consumeOnSuccess 成功后是否消耗一个发起物品
     * @return 收纳提交是否成功的交互结果
     */
    static InteractionResultHolder<ItemStack> captureVehicleToAssembly(Level level, Player player, ItemStack sourceStack, boolean consumeOnSuccess) {
        if (level.isClientSide()) {
            return InteractionResultHolder.sidedSuccess(sourceStack, true);
        }
        if (!player.hasData(MMAttachments.getENTITY_EYESIGHT())) {
            player.sendSystemMessage(MMLanguageRegistry.MESSAGE_BLUEPRINT_PASS.translated());
            return InteractionResultHolder.pass(sourceStack);
        }

        var eyesight = player.getData(MMAttachments.getENTITY_EYESIGHT());
        SubPart subPart = eyesight.getSubPart();
        VehicleCore vehicle = subPart != null && subPart.part != null && subPart.part.assembly instanceof VehicleCore vc ? vc : null;
        if (vehicle == null || !ObjectManager.canInteractWithVehicle(vehicle)) {
            player.sendSystemMessage(MMLanguageRegistry.MESSAGE_BLUEPRINT_PASS.translated());
            return InteractionResultHolder.pass(sourceStack);
        }

        ItemStack assemblyStack = new ItemStack(MMItems.getASSEMBLY_ITEM().get());
        // 收纳时归一化坐标并清零速度：放出来的载具以原点为基准、静止，状态（进度/耐久/血量）原样保留
        assemblyStack.set(MMDataComponents.getVEHICLE_DATA(), new VehicleData(vehicle).rebased());
        if (!ObjectManager.removeVehicle(vehicle, false)) return InteractionResultHolder.pass(sourceStack);
        if (!player.addItem(assemblyStack)) {
            player.drop(assemblyStack, false);
        }

        if (consumeOnSuccess) {
            sourceStack.consume(1, player);
        }
        player.sendSystemMessage(Component.translatable("message.machine_max.vehicle_capture_success"));
        return InteractionResultHolder.sidedSuccess(sourceStack, false);
    }
}
