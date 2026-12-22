package io.github.sweetzonzi.machine_max.common.gametest;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.item.prop.DrillItem;
import io.github.sweetzonzi.machine_max.common.item.prop.DrillSnap;
import net.minecraft.world.phys.Vec3;
import io.github.sweetzonzi.machine_max.common.item.prop.PuttyItem;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.core.BlockPos;
import io.github.sweetzonzi.machine_max.common.registry.MMItems;
import io.github.sweetzonzi.machine_max.network.payload.assembly.MountEditRequest;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.data.CustomConnectorData;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartData;
import io.github.sweetzonzi.machine_max.util.data.PosRot;
import com.jme3.math.Transform;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * 电钻/补土工具交互、换电配方，以及自定义孔位压缩与恢复后的连接点序号契约。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class StructureSequenceGameTest {

    /** 通过实际配方管理器验证换电、原物品保留及非法输入。 */
    @GameTest(template = "part_foundation", batch = "mmSequence", timeoutTicks = 100)
    public static void drillRecharge(GameTestHelper helper) {
        var level = helper.getLevel();
        var drill = new ItemStack(MMItems.getDRILL().get());
        var power = new ItemStack(MMItems.getPOWER_COMPONENT_1_ITEM().get(), 2);
        drill.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("试验电钻"));
        drill.setDamageValue(drill.getMaxDamage());
        var input = CraftingInput.of(2, 2, java.util.List.of(power, ItemStack.EMPTY, ItemStack.EMPTY, drill));
        var recipe = level.getRecipeManager().getRecipeFor(RecipeType.CRAFTING, input, level).orElseThrow().value();
        var charged = recipe.assemble(input, level.registryAccess());
        helper.assertTrue(charged.is(drill.getItem()) && charged.getDamageValue() == 0 && drill.getDamageValue() == 32
                && charged.getHoverName().equals(drill.getHoverName()), "换电应保留名称且不修改输入");
        helper.assertTrue(!recipe.matches(CraftingInput.of(2, 1, java.util.List.of(charged, power)), level), "满电不能换电");
        drill.setDamageValue(16);
        helper.assertTrue(recipe.matches(CraftingInput.of(2, 1, java.util.List.of(drill, power)), level), "半电可以换电");
        helper.assertTrue(!recipe.matches(CraftingInput.of(3, 1, java.util.List.of(drill, power, power)), level), "拒绝额外材料");
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = "mmMountRay", timeoutTicks = 120)
    public static void fillFreshHoleWithPutty(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:container_16x16x8"));
        var part = PartFactory.createRegular(type, "default", level);
        var pos = helper.absolutePos(new BlockPos(2, 3, 2));
        part.setTransform(new Transform().setTranslation(new com.jme3.math.Vector3f(
                pos.getX() + .5f, pos.getY(), pos.getZ() + .5f)));
        var vehicle = new VehicleCore(level, part);
        var host = part.rootSubPart;
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var drill = (DrillItem) MMItems.getDRILL().get();
        var putty = (PuttyItem) MMItems.getPUTTY().get();
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(drill));
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "注册货箱");
        helper.startSequence().thenWaitUntil(() -> {
            helper.assertTrue(ObjectManager.canInteractWithVehicle(vehicle), "等待载具激活");
            var center = host.transform.getTranslation();
            player.moveTo(center.x + 0.08, center.y + 0.02 - player.getEyeHeight(), center.z - 2, 0, 0);
            player.setYHeadRot(0);
            var target = drill.target(player);
            helper.assertTrue(target != null && target.status() == DrillItem.Status.READY, "等待瞄准货箱侧面");
            var coordinates = DrillItem.coordinatesFromSubPartOrigin(target.surface());
            helper.assertTrue(Math.abs(Math.abs(coordinates.z) - 0.5) < 0.005, "货箱半宽应为 0.5 m：" + coordinates);
        }).thenExecute(() -> {
            try {
                var snap = DrillSnap.DEFAULT.nextMode();
                // 模拟玩家的实际视线可能偏离世界轴，按自由命中的局部坐标独立求最近格点。
                var rawPoint = DrillItem.coordinatesFromSubPartOrigin(drill.target(player).surface());
                var expected = new Vec3(Math.round(rawPoint.x * 10) / 10.0, Math.round(rawPoint.y * 10) / 10.0, -0.5);
                for (var setting : java.util.List.of(snap, snap.nextMode())) {
                    var target = drill.target(player, player.getEyePosition(), setting);
                    helper.assertTrue(target != null && target.status() == DrillItem.Status.READY, "货箱吸附失败：" + target);
                    var point = DrillItem.coordinatesFromSubPartOrigin(target.surface());
                    helper.assertTrue(point.distanceTo(expected) < 0.001,
                            "预览应对齐网格：" + point + " 原始=" + rawPoint + " 模式=" + setting);
                }
                drill.drill(player, new MountEditRequest(host.getId(), "", snap, Vec3.ZERO));
                helper.assertTrue(host.customConnectorData().isEmpty() && player.getMainHandItem().getDamageValue() == 0,
                        "过期预览不能误钻相邻格或扣除耐久");
                var battery = player.getMainHandItem();
                helper.assertTrue(battery.getMaxDamage() == 32, "电钻满电可用 32 次");
                battery.setDamageValue(31);
                drill.drill(player, new MountEditRequest(host.getId(), "", snap, expected));
                helper.assertTrue(!battery.isEmpty() && battery.getDamageValue() == 32
                        && drill.target(player).status() == DrillItem.Status.EMPTY, "最后一孔应保留空电钻并禁止继续钻孔");
                helper.assertTrue(host.customConnectorData().size() == 1, "创建一个自定义孔");
                var name = host.customConnectorData().getFirst().name();
                var stack = new ItemStack(putty);
                helper.assertTrue(stack.getMaxDamage() == 8 && stack.getMaxStackSize() == 1, "补土每罐 8 点耐久，不可堆叠");
                player.setItemInHand(InteractionHand.MAIN_HAND, stack);
                var hit = putty.target(player);
                helper.assertTrue(hit != null && hit.status() == PuttyItem.Status.READY
                        && hit.connector() == host.getConnector(name), "立即选中新孔");
                helper.assertTrue(hit.coordinates().distanceTo(expected) < 0.001, "补土应显示实际孔心坐标");
                // 横移超过选取框半宽，准星仍落在同一块货箱面上。
                player.moveTo(player.getX() + 0.19, player.getY(), player.getZ(), 0, 0);
                player.setYHeadRot(0);
                var snapped = putty.target(player);
                helper.assertTrue(snapped != null && snapped.connector() == hit.connector()
                        && snapped.coordinates().distanceTo(expected) < 0.001, "偏离选取框后应吸附同一孔心：" + snapped + "，原孔=" + hit + "，视线=" + player.getViewVector(1));
                putty.fill(player, host.getId(), "custom.stale");
                helper.assertTrue(stack.getDamageValue() == 0 && host.getConnector(name) != null, "过期请求不消耗耐久");
                putty.fill(player, host.getId(), name);
                helper.assertTrue(stack.getCount() == 1 && stack.getDamageValue() == 1 && host.getConnector(name) == null,
                        "成功填孔只扣一点耐久，保留补土罐");
            } finally {
                ObjectManager.removeVehicle(vehicle, false);
            }
        }).thenSucceed();
    }


    /** 主手切换工具后拒绝过期请求，副手工具不能独立触发结构编辑。 */
    @GameTest(template = "part_foundation", batch = "mmSequence", timeoutTicks = 100)
    public static void mountEditsRequireMatchingMainHand(GameTestHelper helper) {
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var drill = MMItems.getDRILL().get();
        var putty = MMItems.getPUTTY().get();
        var create = new MountEditRequest(1, "");
        var fill = new MountEditRequest(1, "custom." + UUID.randomUUID());
        for (var main : java.util.List.of(drill, putty)) {
            var off = main == drill ? putty : drill;
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(main));
            player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(off));
            var held = player.getMainHandItem().getItem();
            helper.assertTrue(create.matches(held) == (main == drill) && fill.matches(held) == (main == putty),
                    "编辑请求必须匹配主手工具");
            helper.assertTrue(off.use(helper.getLevel(), player, InteractionHand.OFF_HAND).getResult() == InteractionResult.PASS,
                    "副手工具应放行交互");
        }
        helper.succeed();
    }


    /** 填孔只压缩动态序号；已取得的物理遍历视图、预设序号和存档名称各自保持稳定。 */
    @GameTest(template = "part_foundation", batch = "mmSequence", timeoutTicks = 100)
    public static void customConnectorOrderSurvivesFillAndRestore(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:container_16x16x8"));
        var part = PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
        try {
            var host = part.subParts.values().iterator().next();
            int count = host.connectors.size();
            var preset = host.getConnector(0);
            var id = ResourceLocation.parse("machine_max:fixed_up");
            var c = host.addCustomConnector(new CustomConnectorData(UUID.randomUUID(), id, new PosRot(new Transform())));
            var d = host.addCustomConnector(new CustomConnectorData(UUID.randomUUID(), id, new PosRot(new Transform())));
            var view = host.orderedConnectors();
            helper.assertTrue(!host.hasDrillClearance(c.offsetFromMassCenter.getTranslation()), "已有孔位不可重复打孔");
            helper.assertTrue(host.getConnector(-1) == null && host.getConnector(count + 2) == null, "列表边界外无连接点");
            helper.assertTrue(host.getConnector(count) == c && host.connectorIndex(d) == count + 1, "按创建顺序追加");
            helper.assertTrue(preset != null && !host.fillCustomConnector(preset.name), "预设点不能填补");
            helper.assertTrue(host.fillCustomConnector(c.name) && host.getConnector(c.name) == null
                    && part.findConnector(c.name) == null && !host.isCustomConnector(c), "填孔清理索引");
            helper.assertTrue(host.getConnector(count + 1) == null && !host.fillCustomConnector(c.name)
                    && host.isCustomConnector(d) && host.connectorIndex(d) == count, "填孔后旧序号失效，邻孔可用");
            helper.assertTrue(com.google.common.collect.Iterables.get(view, count) == c, "编辑不改变已取得的视图");
            helper.assertTrue(host.getConnector(0) == preset && host.connectors.size() == count
                    && host.getConnector(count) == d && host.getConnector(d.name) == d, "按名与按序号查询一致");
            var data = new RegularPartData(part);
            for (var mode : PartRestoreMode.values()) {
                var copy = PartFactory.restoreRegular(data, helper.getLevel(), mode);
                try {
                    var restored = copy.subParts.get(host.name);
                    helper.assertTrue(restored.getConnector(count) != null && restored.getConnector(count) == restored.getConnector(d.name)
                            && restored.getConnector(count + 1) == null, "恢复孔位：" + mode);
                } finally {
                    copy.discardUnattached();
                }
            }
        } finally {
            part.discardUnattached();
        }
        helper.succeed();
    }
}
