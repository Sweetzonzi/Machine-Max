package io.github.sweetzonzi.machine_max.common.gametest;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.item.prop.DrillItem;
import io.github.sweetzonzi.machine_max.common.item.prop.DrillSnap;
import net.minecraft.world.phys.Vec3;
import io.github.sweetzonzi.machine_max.common.item.prop.PuttyItem;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.core.BlockPos;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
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
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.CustomConnectorData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.RegularPartData;
import io.github.sweetzonzi.machine_max.util.data.PosRot;
import com.jme3.math.Transform;
import java.util.UUID;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.AbstractConnector;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * 线上结构序号契约：子系统与连接点的序号是「声明序位置」，反查是同一个对象的逆映射，
 * 越界一律返回 {@code null}（调用方据此整包丢弃）；序号的作用域是单个子零件，不看部件整体。
 * 交互区不序号化：活表 {@code InteractBoxes} 是 {@code ConcurrentHashMap}，其载荷保持交互区名。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class StructureSequenceGameTest {

    /** 固定四档精度、三种模式；倾斜面两种投影都必须留在原平面上。 */
    @GameTest(template = "part_foundation", batch = "mmSequence", timeoutTicks = 100)
    public static void drillSnapGrid(GameTestHelper helper) {
        var snap = DrillSnap.DEFAULT;
        for (double step : new double[]{0.1, 0.25, 1, 1.0 / 16}) {
            helper.assertTrue(snap.step().meters == step, "精度循环错误：" + snap);
            snap = snap.nextStep();
        }
        var surface = snap.nextMode();
        var space = surface.nextMode();
        helper.assertTrue(snap.equals(DrillSnap.DEFAULT) && space.nextMode().equals(snap), "模式、精度应循环");
        var p = new Vec3(-0.19, 0.14, 0.37);
        var n = new Vec3(1, 1, 0).normalize();
        // 覆盖各主轴、负法线和水平面，验证预览相邻交点正是可吸附的下一格。
        for (var normal : java.util.List.of(n, new Vec3(1, -3, 2).normalize(), new Vec3(1, 2, -3).normalize(), new Vec3(0, 1, 0))) {
            for (var mode : java.util.List.of(surface.mode(), space.mode())) {
                for (var step : DrillSnap.Step.values()) {
                    var setting = new DrillSnap(mode, step);
                    var grid = setting.project(p, normal, "box");
                    helper.assertTrue(grid.u().cross(grid.v()).length() >= step.meters * step.meters - 1e-8, "网格不应退化");
                    for (var delta : java.util.List.of(grid.u(), grid.v())) {
                        var next = setting.project(p.add(delta), normal, "box").point();
                        helper.assertTrue(Math.abs(normal.dot(delta)) < 1e-7 && next.distanceTo(grid.point().add(delta)) < 1e-7,
                                "网格步进应与相邻吸附点一致：" + setting);
                    }
                }
            }
        }
        var a = surface.project(p, n, "box").point();
        var b = space.project(p, n, "box").point();
        helper.assertTrue(Math.abs(a.subtract(p).dot(n)) < 1e-7 && Math.abs(b.subtract(p).dot(n)) < 1e-7
                && Math.abs(b.y - 0.1) < 1e-7 && Math.abs(b.z - 0.4) < 1e-7 && a.distanceTo(b) > 0.01, "斜面网格投影");
        helper.assertTrue(surface.project(p, n, "sphere").point().equals(b)
                && surface.effectiveMode("box") == DrillSnap.Mode.SURFACE, "曲面只临时回退");
        var buffer = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        try {
            for (var request : java.util.List.of(new MountEditRequest(1, "custom.test"), new MountEditRequest(2, ""),
                    new MountEditRequest(3, "", surface, a), new MountEditRequest(4, "", space.nextStep(), b))) {
                MountEditRequest.STREAM_CODEC.encode(buffer, request);
                helper.assertTrue(request.equals(MountEditRequest.STREAM_CODEC.decode(buffer)) && !buffer.isReadable(), "工具请求往返");
            }
        } finally {
            buffer.release();
        }
        helper.succeed();
    }

    /** 使用真实货箱快照打孔，再由补土重新瞄准；不能要求快照包含触发体。 */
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


    /** 核对实际加载的基础材质和默认禁用的表面。 */
    @GameTest(template = "part_foundation", batch = "mmSequence", timeoutTicks = 100)
    public static void drillableBuiltinMaterials(GameTestHelper helper) {
        for (String name : java.util.List.of("structural_steel", "rha", "5083_aluminum_alloy", "7035_aluminum_alloy",
                "hardwood", "softwood", "pvc")) {
            var mount = MMDynamicRes.MATERIALS.get(ResourceLocation.parse("machine_max:" + name)).mount();
            helper.assertTrue(mount.drillable().orElse(false) && mount.connector().map(MMDynamicRes.CONNECTORS::get).isPresent(),
                    "材料应有可用的钻孔定义：" + name);
        }
        var glass = MMDynamicRes.MATERIALS.get(ResourceLocation.parse("machine_max:glass"));
        helper.assertTrue(!glass.mount().drillable().orElse(false), "玻璃默认禁止打孔");
        helper.succeed();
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


    /** 夹具部件：T-90A 炮塔含 5 个子零件、23 个子系统与 11 个连接点。 */
    private static RegularPart turret(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("t90a:t90a_turret"));
        return PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
    }

    @GameTest(template = "part_foundation", batch = "mmSequence", timeoutTicks = 100)
    public static void sequenceAddressesRoundTripWithinEachSubPart(GameTestHelper helper) {
        RegularPart part = turret(helper);
        try {
            int subParts = 0;
            int subsystems = 0;
            int connectors = 0;
            for (SubPart subPart : part.subParts.values()) {
                subParts++;

                int subsystemIndex = 0;
                for (AbstractSubsystem subsystem : subPart.ownSubsystems()) {
                    helper.assertTrue(subPart.subsystemIndex(subsystem) == subsystemIndex,
                            "子系统序号取声明序位置：" + subPart.name + " / " + subsystem.getName());
                    helper.assertTrue(subPart.subsystemAt(subsystemIndex) == subsystem,
                            "序号反查回到同一个子系统：" + subPart.name + " / " + subsystemIndex);
                    subsystemIndex++;
                }
                helper.assertTrue(subPart.subsystemAt(-1) == null, "负序号不解析：" + subPart.name);
                helper.assertTrue(subPart.subsystemAt(subsystemIndex) == null,
                        "越界序号不解析：" + subPart.name + " / " + subsystemIndex);
                subsystems += subsystemIndex;

                int connectorIndex = 0;
                for (AbstractConnector connector : subPart.connectors.values()) {
                    helper.assertTrue(subPart.connectorIndex(connector) == connectorIndex,
                            "连接点序号取声明序位置：" + subPart.name + " / " + connector.getName());
                    helper.assertTrue(subPart.getConnector(connectorIndex) == connector,
                            "序号反查回到同一个连接点：" + subPart.name + " / " + connectorIndex);
                    connectorIndex++;
                }
                helper.assertTrue(subPart.getConnector(connectorIndex) == null,
                        "越界连接点序号不解析：" + subPart.name + " / " + connectorIndex);
                connectors += connectorIndex;
            }
            helper.assertTrue(subParts > 1, "夹具部件应有多个子零件");
            helper.assertTrue(subsystems > 0 && connectors > 0,
                    "夹具部件两类序号都应有非空样本");
            helper.succeed();
        } finally {
            part.discardUnattached();
        }
    }

    @GameTest(template = "part_foundation", batch = "mmSequence", timeoutTicks = 100)
    public static void sequenceIsScopedToSubPartNotPart(GameTestHelper helper) {
        RegularPart part = turret(helper);
        try {
            SubPart first = part.subParts.get("sub_part.machine_max.main");
            SubPart second = part.subParts.get("sub_part.t90a.gun");
            helper.assertTrue(first != null && second != null, "夹具部件的两个子零件都应存在");
            AbstractSubsystem firstOfFirst = first.subsystemAt(0);
            AbstractSubsystem firstOfSecond = second.subsystemAt(0);
            helper.assertTrue(firstOfFirst != null && firstOfSecond != null,
                    "两个子零件都应有子系统");
            helper.assertTrue(firstOfFirst != firstOfSecond,
                    "同一个序号在两个子零件上指向不同对象：地址是 (子零件, 序号) 二元组");
            helper.assertTrue(first.subsystemAt(0) == firstOfFirst,
                    "按第一个子零件解析不会跨到第二个子零件");
            helper.succeed();
        } finally {
            part.discardUnattached();
        }
    }
}
