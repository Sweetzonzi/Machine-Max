package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import com.google.gson.JsonParser;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartData;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ItemDisplaySubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.ItemDisplaySubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.network.payload.SubsystemSyncPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.function.BiConsumer;

/** 通过内置快捷装备架验证物品展示的交互、联网、恢复和终止清理。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ItemDisplayGameTest {
    /**
     * 服务端主线程等待真实物理包围盒和挂接完成，确保交互资格与玩家使用时一致。
     *
     * @param helper 测试世界
     * @param check 针对活跃单件载具和附近玩家的检查
     */
    private static void withRack(GameTestHelper helper, BiConsumer<VehicleCore, Player> check) {
        var level = helper.getLevel();
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:equipment_rack"));
        var part = PartFactory.createRegular(type, type.variants.keySet().iterator().next(), level);
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        part.setTransform(new Transform().setTranslation(new Vector3f(pos.getX(), pos.getY(), pos.getZ())));
        var vehicle = new VehicleCore(level, part);
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "装备架应能登记");
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(ObjectManager.canInteractWithVehicle(vehicle)
                && part.rootSubPart.getPhysicsBoundingBox() != null, "等待装备架激活")).thenExecute(() -> {
            try {
                var player = helper.makeMockPlayer(GameType.SURVIVAL);
                player.setPos(part.rootSubPart.getPhysicsBoundingBox().getCenter());
                check.accept(vehicle, player);
            } finally {
                if (ObjectManager.isVehicleRegistered(vehicle)) ObjectManager.removeVehicle(vehicle, false);
            }
        }).thenSucceed();
    }

    /**
     * 主线程查找示例部件的物品展示实例。
     *
     * @param part 内置装备架
     * @return 对应的物品展示子系统，缺失即测试失败
     */
    private static ItemDisplaySubsystem rack(RegularPart part) {
        return part.getAllSubsystems().stream().filter(ItemDisplaySubsystem.class::isInstance)
                .map(ItemDisplaySubsystem.class::cast).findFirst().orElseThrow();
    }

    /**
     * 主线程按实际协议往返一批值并交给独立副本。
     *
     * @param source 服务端同步批次
     * @param target 接收本次同步的空展示位副本
     */
    private static void deliver(SubsystemSyncPayload source, ItemDisplaySubsystem target) {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), target.getLevel().registryAccess());
        try {
            SubsystemSyncPayload.STREAM_CODEC.encode(buf, source);
            var decoded = SubsystemSyncPayload.STREAM_CODEC.decode(buf);
            target.getSynchedData().assignValues(decoded.entries().getFirst().values());
        } finally {
            buf.release();
        }
    }

    /**
     * 服务端主线程在实际示例变体上检查挂点约束。拼错名称的安装项必须在发布前失败。
     *
     * @param helper 测试世界
     */
    @GameTest(template = "part_foundation", batch = "mmItemDisplay")
    public static void unknownDisplayLocatorIsRejected(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:equipment_rack"));
        var variant = type.variants.values().iterator().next();
        var attr = ItemDisplaySubsystemAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"definition":"machine_max:equipment_rack","locator":"missing_shown_item"}
                """)).getOrThrow();
        try {
            attr.validate(variant, "sub_part.machine_max.main", "subsystem.machine_max.item_display");
            helper.fail("物品展示不能使用宿主不存在的展示定位器");
        } catch (PackContentException expected) {
            helper.succeed();
        }
    }

    /**
     * 主线程从交互区投递，验证主手整叠交换及存档、全量和增量同步。
     *
     * @param helper 提供测试世界和断言
     */
    @GameTest(template = "part_foundation", batch = "mmItemDisplay", timeoutTicks = 150)
    public static void swapAndRestore(GameTestHelper helper) {
        withRack(helper, (vehicle, player) -> {
            var part = vehicle.partMap.values().iterator().next();
            var slot = rack(part);
            var box = part.rootSubPart.interactBoxes.values().iterator().next();
            var menu = player.containerMenu;
            helper.assertTrue(box.canInteract(), "装备架交互区应已接通");
            helper.assertTrue(slot.onInteract(player) == SignalResult.PASS, "双方皆空应放行");

            var stack = new ItemStack(Items.ARROW, 37);
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("Field kit"));
            player.setItemInHand(InteractionHand.MAIN_HAND, stack.copy());
            player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.TORCH, 4));
            helper.assertTrue(slot.canPreviewPlacement(player), "空槽在交互距离内应允许显示放置预览");
            slot.setActive(false);
            helper.assertTrue(!slot.canPreviewPlacement(player), "停用时不应显示放置预览");
            box.interact(player);
            helper.assertTrue(slot.getDisplayedItem().isEmpty() && !box.canInteract(), "停用时不能放上物品");
            slot.setActive(true);
            var near = player.position();
            player.setPos(near.add(32, 0, 0));
            helper.assertTrue(!slot.canPreviewPlacement(player), "超出交互距离时不应显示放置预览");
            box.interact(player);
            helper.assertTrue(slot.getDisplayedItem().isEmpty(), "拒绝远处的过期交互");
            player.setPos(near);
            box.interact(player);
            helper.assertTrue(!slot.canPreviewPlacement(player), "槽位已占用时不应再显示放置预览");
            helper.assertTrue(player.getMainHandItem().isEmpty() && ItemStack.matches(slot.getDisplayedItem(), stack),
                    "整叠放上应保留数量和组件");

            var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
            RegularPartData saved;
            try {
                RegularPartData.STREAM_CODEC.encode(buf, part.save());
                saved = RegularPartData.STREAM_CODEC.decode(buf);
            } finally {
                buf.release();
            }
            var full = PartFactory.restoreRegular(saved, helper.getLevel(), PartRestoreMode.FULL_STATE);
            var skeleton = PartFactory.restoreRegular(saved, helper.getLevel(), PartRestoreMode.STRUCTURE_ONLY);
            try {
                var peer = rack(skeleton);
                helper.assertTrue(ItemStack.matches(stack, rack(full).getDisplayedItem()), "完整恢复应保留物品组件");
                helper.assertTrue(peer.getDisplayedItem().isEmpty(), "蓝图不能复制库存");
                slot.packDirtyValues();
                deliver(vehicle.getSubsystemController().snapshotSyncedValues(vehicle.uuid), peer);
                helper.assertTrue(ItemStack.matches(stack, peer.getDisplayedItem()) && slot.packDirtyValues().isEmpty(),
                        "挂入时全量补发库存且不产生变化包");

                player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
                box.interact(player);
                helper.assertTrue(ItemStack.matches(stack, player.getMainHandItem())
                        && slot.getDisplayedItem().is(Items.DIAMOND_PICKAXE), "双方有物时交换");
                var subPart = slot.getSubPart();
                var entry = new SubsystemSyncPayload.Entry(subPart.getId(), subPart.subsystemIndex(slot), slot.packDirtyValues());
                deliver(new SubsystemSyncPayload(vehicle.uuid, List.of(entry)), peer);
                helper.assertTrue(peer.getDisplayedItem().is(Items.DIAMOND_PICKAXE), "交换后的变化包应更新展示物");

                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                box.interact(player);
                helper.assertTrue(player.getMainHandItem().is(Items.DIAMOND_PICKAXE)
                        && slot.getDisplayedItem().isEmpty(), "空手取出");
                peer.getSynchedData().assignValues(slot.packDirtyValues());
                helper.assertTrue(peer.getDisplayedItem().isEmpty(), "取出应同步空槽");
                helper.assertTrue(player.containerMenu == menu && player.getOffhandItem().is(Items.TORCH)
                        && player.getOffhandItem().getCount() == 4, "不打开菜单且不碰副手");
            } finally {
                full.discardUnattached();
                skeleton.discardUnattached();
            }
        });
    }

    /**
     * 服务端主线程模拟两名操作者连续触发同一个槽，检查使用状态、所有权和重复取出。
     *
     * @param helper 测试世界
     */
    @GameTest(template = "part_foundation", batch = "mmItemDisplay", timeoutTicks = 150)
    public static void onlyOnePlayerCanTakeTheDisplayedStack(GameTestHelper helper) {
        withRack(helper, (vehicle, owner) -> {
            var slot = rack(vehicle.partMap.values().iterator().next());
            var other = helper.makeMockPlayer(GameType.SURVIVAL);
            other.setPos(owner.position());
            var bow = new ItemStack(Items.BOW);
            bow.setDamageValue(22);
            owner.setItemInHand(InteractionHand.MAIN_HAND, bow.copy());
            owner.startUsingItem(InteractionHand.MAIN_HAND);
            helper.assertTrue(owner.isUsingItem(), "交互前玩家正在拉弓");
            helper.assertTrue(slot.onInteract(owner) == SignalResult.CONSUME && !owner.isUsingItem()
                    && owner.getMainHandItem().isEmpty(), "放入时应终止主手使用，不留手持副本");
            var spectator = helper.makeMockPlayer(GameType.SPECTATOR);
            spectator.setPos(owner.position());
            helper.assertTrue(slot.onInteract(spectator) == SignalResult.FAIL && ItemStack.matches(slot.getDisplayedItem(), bow),
                    "旁观者不能取走展示物品");
            helper.assertTrue(slot.onInteract(other) == SignalResult.CONSUME
                    && slot.onInteract(owner) == SignalResult.PASS, "同一刻连续取出只允许一人成功");
            helper.assertTrue(ItemStack.matches(other.getMainHandItem(), bow) && owner.getMainHandItem().isEmpty()
                    && slot.getDisplayedItem().isEmpty(), "只有成功的玩家持有保留耐久度的弓");
        });
    }

    /**
     * 主线程比较收纳、拆卸、摧毁再拆卸三条路径的实物总量。
     *
     * @param helper 测试世界
     * @param damageFirst 是否先摧毁子系统
     * @param dropItems 永久清理是否允许掉落
     */
    private static void checkRemoval(GameTestHelper helper, boolean damageFirst, boolean dropItems) {
        withRack(helper, (vehicle, player) -> {
            var slot = rack(vehicle.partMap.values().iterator().next());
            var region = slot.getSubPart().getPhysicsBoundingBox().inflate(2);
            var held = new ItemStack(Items.EMERALD, 9);
            player.setItemInHand(InteractionHand.MAIN_HAND, held.copy());
            helper.assertTrue(slot.onInteract(player) == SignalResult.CONSUME, "有效交互应消费");
            if (damageFirst) {
                slot.setDurability(0);
                slot.onTick();
                helper.assertTrue(slot.isDestroyed(), "耐久归零时应触发摧毁回调");
                helper.assertTrue(slot.getDisplayedItem().isEmpty() && !slot.isInteractable(), "摧毁后立即清空并停用");
            }
            helper.assertTrue(ObjectManager.removeVehicle(vehicle, dropItems), "应能清理装备架");
            var drops = helper.getLevel().getEntitiesOfClass(ItemEntity.class, region, e -> e.getItem().is(Items.EMERALD));
            helper.assertTrue(slot.getDisplayedItem().isEmpty() && (dropItems
                    ? drops.size() == 1 && ItemStack.matches(drops.getFirst().getItem(), held) : drops.isEmpty()),
                    "收纳清空现场副本，拆卸与摧毁只掉落一次");
            drops.forEach(ItemEntity::discard);
        });
    }

    /**
     * 服务端主线程检查收纳时的现场清理。
     *
     * @param helper 测试世界
     */
    @GameTest(template = "part_foundation", batch = "mmItemDisplay", timeoutTicks = 150)
    public static void packWithoutDrops(GameTestHelper helper) {
        checkRemoval(helper, false, false);
    }

    /**
     * 服务端主线程检查普通拆卸的掉落物。
     *
     * @param helper 测试世界
     */
    @GameTest(template = "part_foundation", batch = "mmItemDisplay", timeoutTicks = 150)
    public static void detachDropsStack(GameTestHelper helper) {
        checkRemoval(helper, false, true);
    }

    /**
     * 服务端主线程检查耐久归零与拆卸连续发生时的掉落总量。
     *
     * @param helper 测试世界
     */
    @GameTest(template = "part_foundation", batch = "mmItemDisplay", timeoutTicks = 150)
    public static void destroyThenDetachDropsOnce(GameTestHelper helper) {
        checkRemoval(helper, true, true);
    }
}
