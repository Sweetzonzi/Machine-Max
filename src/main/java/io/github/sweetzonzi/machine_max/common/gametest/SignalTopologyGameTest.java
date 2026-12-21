package io.github.sweetzonzi.machine_max.common.gametest;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalTopology;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicSubsystemDynamicAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link SignalTopology} 的共用清理与首跳表重建契约。
 *
 * <p>用普通测试子系统搭一个真正的 {@link VehicleCore}：发送者在炮塔子零件，接收者在火炮子零件，
 * 具名目标跨 SubPart 解析并投递；清理覆盖总线、Part、子系统输入与连接点端口；同名新实例替换旧实例后，
 * 重建把首跳指向新实例，旧实例的输入槽已被清空且不再收到投递。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class SignalTopologyGameTest {
    private static final String BATCH = "mmSignalTopology";
    private static final ResourceLocation PROBE_DEFINITION = ResourceLocation.parse("machine_max_test:topology_probe");
    private static final String CHANNEL = "probe_topology_channel";
    private static final String SENDER_NAME = "subsystem.machine_max_test.topology_sender";
    private static final String TARGET_NAME = "subsystem.machine_max_test.topology_target";

    private SignalTopologyGameTest() {
    }

    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void clearAndRebuildRebindSameNameAcrossSubParts(GameTestHelper helper) {
        boolean registered = false;
        try {
            BasicSubsystemDynamicAttr attr = registerProbeAttr();
            registered = true;
            var type = PartDefinitions.regular(false).get(ResourceLocation.parse("t90a:t90a_turret"));
            RegularPart part = PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
            VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
            try {
                SubPart main = part.subParts.get("sub_part.machine_max.main");
                SubPart gun = part.subParts.get("sub_part.t90a.gun");
                ProbeEndpoint sender = new ProbeEndpoint(main, SENDER_NAME, attr);
                ProbeEndpoint oldTarget = new ProbeEndpoint(gun, TARGET_NAME, attr);
                main.installSubsystem(SENDER_NAME, sender);
                gun.installSubsystem(TARGET_NAME, oldTarget);
                vehicle.subSystemController.addSubsystems(List.of(sender, oldTarget));
                sender.targetNames.put(CHANNEL, List.of(TARGET_NAME));

                SignalTopology.clearSignalStorage(vehicle.partMap.values(), vehicle.subSystemController);
                SignalTopology.rebuildSignalTargets(vehicle.partMap.values());
                vehicle.subSystemController.onVehicleStructureChanged();
                helper.assertTrue(sender.getTargets().getOrDefault(CHANNEL, Map.of()).get(TARGET_NAME) == oldTarget,
                        "具名目标应跨 SubPart 解析到火炮子零件上的旧实例");
                helper.assertTrue(oldTarget.changes == 1 && sender.changes == 1,
                        "onVehicleStructureChanged 应通知当前全部成员");
                sender.sendSignalToTarget(CHANNEL, TARGET_NAME, 3f);
                helper.assertTrue(valueOf(oldTarget.getSignalInputChannels().get(CHANNEL), sender) == 3f,
                        "按名直投应写入旧实例的输入槽");

                var controller = vehicle.subSystemController;
                controller.getSignalInputChannels().computeIfAbsent("probe_bus_channel", k -> new SignalChannel()).put(sender, 1f);
                controller.getSignalStorage().put("probe_bus_store", 1f);
                part.getSignalInputChannels().computeIfAbsent("probe_part_channel", k -> new SignalChannel()).put(sender, 1f);
                part.getSignalStorage().put("probe_part_store", 1f);
                sender.getSignalInputChannels().computeIfAbsent("probe_sender_channel", k -> new SignalChannel()).put(oldTarget, 1f);
                var port = part.allConnectors.values().iterator().next().signalPort;
                port.getSignalInputChannels().computeIfAbsent("probe_port_channel", k -> new SignalChannel()).put(sender, 1f);

                SignalTopology.clearSignalStorage(vehicle.partMap.values(), controller);
                helper.assertTrue(controller.getSignalInputChannels().isEmpty() && controller.getSignalStorage().isEmpty(),
                        "清理应清空装配体总线的输入频道与存储");
                helper.assertTrue(part.getSignalInputChannels().isEmpty() && part.getSignalStorage().isEmpty(),
                        "清理应清空 Part 的输入频道与键值存储");
                helper.assertTrue(oldTarget.getSignalInputChannels().isEmpty() && sender.getSignalInputChannels().isEmpty(),
                        "清理应清空全部子系统的输入槽，包括上一笔已投递的值");
                helper.assertTrue(port.getSignalInputChannels().isEmpty(), "清理应清空连接点信号端口的输入缓冲");

                // 拆下旧实例：退订本地总线并从装配体控制器移除，再安装同名新实例。
                part.unsubscribe(oldTarget);
                controller.removeSubsystem(oldTarget, false);
                ProbeEndpoint newTarget = new ProbeEndpoint(gun, TARGET_NAME, attr);
                gun.installSubsystem(TARGET_NAME, newTarget);
                controller.addSubsystems(List.of(newTarget));
                int oldChanges = oldTarget.changes;
                SignalTopology.clearSignalStorage(vehicle.partMap.values(), controller);
                SignalTopology.rebuildSignalTargets(vehicle.partMap.values());
                controller.onVehicleStructureChanged();
                helper.assertTrue(sender.getTargets().getOrDefault(CHANNEL, Map.of()).get(TARGET_NAME) == newTarget,
                        "重建后同一发送者的首跳应改指同名新实例");
                helper.assertTrue(!sender.getTargets().get(CHANNEL).containsValue(oldTarget),
                        "旧实例不得留在首跳表里");
                helper.assertTrue(newTarget.changes == 1 && oldTarget.changes == oldChanges,
                        "结构变化发现只通知当前成员，旧实例不再收到");
                sender.sendSignalToTarget(CHANNEL, TARGET_NAME, 4f);
                helper.assertTrue(valueOf(newTarget.getSignalInputChannels().get(CHANNEL), sender) == 4f,
                        "重建后的投递只写入同名新实例");
                helper.assertTrue(oldTarget.getSignalInputChannels().isEmpty(), "旧实例不再收到任何持续信号");
                helper.succeed();
            } finally {
                vehicle.onRemoveFromLevel();
            }
        } finally {
            if (registered) MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(PROBE_DEFINITION);
        }
    }

    private static BasicSubsystemDynamicAttr registerProbeAttr() {
        AbstractSubsystemStaticAttr staticAttr = AbstractSubsystemStaticAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"type\":\"machine_max:basic\",\"basic_durability\":100,"
                        + "\"pass_damage\":false,\"hidden\":true}")).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(PROBE_DEFINITION, staticAttr);
        return BasicSubsystemDynamicAttr.CODEC.codec().parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"definition\":\"" + PROBE_DEFINITION + "\"}")).getOrThrow();
    }

    private static float valueOf(SignalChannel channel, Object sender) {
        if (channel == null) return Float.NaN;
        Object value = channel.get(sender);
        return value instanceof Number number ? number.floatValue() : Float.NaN;
    }

    /** 可配置具名目标、记录结构变化回调次数的普通测试子系统。 */
    private static final class ProbeEndpoint extends BasicSubsystem {
        final Map<String, List<String>> targetNames = new LinkedHashMap<>();
        int changes;

        ProbeEndpoint(SubPart host, String name, BasicSubsystemDynamicAttr attr) {
            super(host, name, attr);
        }

        @Override
        public Map<String, List<String>> getTargetNames() {
            return targetNames;
        }

        @Override
        public void onVehicleStructureChanged() {
            changes++;
        }
    }
}