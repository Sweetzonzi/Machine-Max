package io.github.sweetzonzi.machine_max.common.gametest;

import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.CustomConnectorData;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import io.github.sweetzonzi.machine_max.util.data.PosRot;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.UUID;

/** 在专用服务器用真实装配体和对象表验证采样、地址校验与字段写回。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PartAssemblyProgressGameTest {
    private PartAssemblyProgressGameTest() {
    }

    private static VehicleCore turret(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("t90a:t90a_turret"));
        var part = PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
        var vehicle = new VehicleCore(helper.getLevel(), part);
        helper.assertTrue(ObjectManager.registerVehicle(vehicle), "炮塔应完成登记");
        return vehicle;
    }

    /** 单独改变连接点、材料和组装形态时都要产生增量。挂入快照不能截走跟踪者的更新。 */
    @GameTest(template = "part_foundation", batch = "mmPartAssemblyProgress", timeoutTicks = 100)
    public static void samplesPartOnceAndConnectorOnOwningMember(GameTestHelper helper) {
        var vehicle = turret(helper);
        try {
            var part = vehicle.partMap.values().iterator().next();
            var root = part.rootSubPart;
            var child = part.subParts.values().stream()
                    .filter(c -> c != root && c.getConnector(0) != null && c.getConnector(0).getIntegrity() > 0)
                    .findFirst().orElseThrow();
            var point = child.getConnector(0);
            float integrity = point.getIntegrity();
            AssemblySync.collectChanges(vehicle);
            var defaults = AssemblySync.snapshot(vehicle);
            for (var entry : defaults.entries()) {
                var target = part.subParts.values().stream().filter(c -> c.getId() == entry.id()).findFirst().orElseThrow();
                helper.assertTrue((entry.staleness() != null) == (target == root)
                        && (entry.progress() != null) == (target == root), "仅根子件携带部件状态");
                int index = 0;
                for (var ignored : target.orderedConnectors()) {
                    helper.assertTrue(entry.connectors().get(index).index() == index, "连接点序号与所属子件的顺序一致");
                    index++;
                }
                helper.assertTrue(entry.connectors().size() == index, "快照应覆盖所有连接点");
            }

            part.setStaleness(0.01f);
            point.changeIntegrity(-integrity);
            AssemblySync.snapshot(vehicle);
            var points = AssemblySync.collectChanges(vehicle);
            var change = points.entries().getFirst();
            helper.assertTrue(points.repeatPose() && points.entries().size() == 1 && change.id() == child.getId()
                    && change.values().isEmpty() && change.connectors().size() == 1 && change.connectors().getFirst().index() == 0,
                    "同档做旧无需发送，静止子件只发送变化的连接点");
            point.changeIntegrity(integrity);
            helper.assertTrue(points.applyTo(vehicle, vehicle.getSyncedData(), List.of()) && point.getIntegrity() == 0f,
                    "连接点的零值应能覆盖客户端缓存");
            AssemblySync.collectChanges(vehicle);
            part.setMaterialProgress(0);
            var material = AssemblySync.collectChanges(vehicle);
            helper.assertTrue(material.repeatPose() && material.entries().size() == 1
                    && material.entries().getFirst().id() == root.getId()
                    && material.entries().getFirst().progress().materialProgress() == 0, "仅材料变化也应同步");
            part.setAssembling(false);
            helper.assertTrue(!AssemblySync.collectChanges(vehicle).entries().getFirst().progress().assembling(),
                    "组装形态可单独关闭");

            part.setAssemblingProgress(0.5f);
            part.setAssemblingProgress(0.25f);
            part.setAssembling(true);
            part.setStaleness(0.5f);
            var joined = AssemblySync.snapshot(vehicle);
            var updates = AssemblySync.collectChanges(vehicle);
            var state = updates.entries().stream().filter(e -> e.id() == root.getId()).findFirst().orElseThrow();
            helper.assertTrue(state.staleness() == 0.5f && state.progress().equals(new AssemblySync.Progress(0.25f, 0, true))
                    && joined.entries().stream().anyMatch(e -> e.id() == root.getId() && e.progress().equals(state.progress())),
                    "挂入快照和共享增量都应包含本轮最终制造状态");
            helper.assertTrue(AssemblySync.collectChanges(vehicle).entries().isEmpty(), "已发送的字段不应重复");
            helper.assertTrue(defaults.applyTo(vehicle, vehicle.getSyncedData(), List.of())
                    && part.getStaleness() == 0f && part.getAssemblingProgress() == 1f && point.getIntegrity() == integrity,
                    "挂入快照应覆盖缓存里的做旧、组装比例和连接点值");
            helper.assertTrue(updates.applyTo(vehicle, vehicle.getSyncedData(), List.of())
                    && part.getStaleness() == 0.5f && part.getAssemblingProgress() == 0.25f
                    && part.getMaterialProgress() == 0 && part.isAssembling(), "根子件应写回完整部件状态");
            helper.succeed();
        } finally {
            ObjectManager.removeVehicle(vehicle, false);
        }
    }

    /** 填孔会压缩动态孔序号。采样以结算时的连接点顺序为准。 */
    @GameTest(template = "part_foundation", batch = "mmPartAssemblyProgress", timeoutTicks = 100)
    public static void samplesCurrentConnectorIndexAfterFill(GameTestHelper helper) {
        var vehicle = turret(helper);
        try {
            var root = vehicle.partMap.values().iterator().next().rootSubPart;
            int presetCount = root.connectors.size();
            var id = ResourceLocation.parse("machine_max:fixed_up");
            var first = root.addCustomConnector(new CustomConnectorData(UUID.randomUUID(), id, new PosRot(new Transform())));
            var second = root.addCustomConnector(new CustomConnectorData(UUID.randomUUID(), id, new PosRot(new Transform())));
            AssemblySync.collectChanges(vehicle);
            float initial = second.getIntegrity();
            second.changeIntegrity(-initial);
            helper.assertTrue(root.fillCustomConnector(first.name), "应能填补第一个孔");
            var sync = AssemblySync.collectChanges(vehicle);
            var row = sync.entries().getFirst();
            helper.assertTrue(sync.repeatPose() && sync.entries().size() == 1 && row.id() == root.getId()
                    && row.connectors().size() == 1 && row.connectors().getFirst().index() == presetCount,
                    "动态孔按当前序号随根子件独立更新");
            second.changeIntegrity(initial);
            helper.assertTrue(initial > 0f && sync.applyTo(vehicle, vehicle.getSyncedData(), List.of())
                    && second.getIntegrity() == 0f, "变化应落在存活的动态孔上");
            helper.succeed();
        } finally {
            ObjectManager.removeVehicle(vehicle, false);
        }
    }

    /** 末项的地址或字段类型有误时，整批拒收，前面的根子件不能提前写入。 */
    @GameTest(template = "part_foundation", batch = "mmPartAssemblyProgress", timeoutTicks = 100)
    public static void rejectsInvalidPartAndConnectorBeforeApplying(GameTestHelper helper) {
        var vehicle = turret(helper);
        try {
            var part = vehicle.partMap.values().iterator().next();
            var root = part.rootSubPart;
            var child = part.subParts.values().stream().filter(c -> c != root && c.getConnector(0) != null)
                    .findFirst().orElseThrow();
            var state = new AssemblySync.Entry(root.getId(), List.of(), List.of(), 1f, new AssemblySync.Progress(0.25f, 0, true));
            var wrongType = new SynchedEntityData.DataValue<>(0, EntityDataSerializers.BOOLEAN, true);
            for (var invalid : List.of(
                    new AssemblySync.Entry(child.getId(), List.of(), List.of(), 0.75f, null),
                    new AssemblySync.Entry(child.getId(), List.of(), List.of(), null, state.progress()),
                    new AssemblySync.Entry(child.getId(), List.of(),
                            List.of(new AssemblySync.Connector(Integer.MAX_VALUE, List.of(wrongType))), null, null),
                    new AssemblySync.Entry(child.getId(), List.of(),
                            List.of(new AssemblySync.Connector(0, List.of(wrongType))), null, null))) {
                var batch = new AssemblySync(vehicle.uuid, List.of(state, invalid));
                helper.assertTrue(!batch.applyTo(vehicle, vehicle.getSyncedData(), List.of())
                        && part.getStaleness() == 0f && part.getAssemblingProgress() == 1f, "非法条目不得使前半批生效");
            }
            ObjectManager.removeDestroyableObject(root);
            helper.assertTrue(!new AssemblySync(vehicle.uuid, List.of(state)).applyTo(vehicle, vehicle.getSyncedData(), List.of())
                    && part.getAssemblingProgress() == 1f, "已注销根子件不能写入");
            helper.succeed();
        } finally {
            ObjectManager.removeVehicle(vehicle, false);
        }
    }
}
