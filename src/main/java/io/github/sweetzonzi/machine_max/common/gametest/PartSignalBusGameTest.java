package io.github.sweetzonzi.machine_max.common.gametest;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroup;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlMode;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.RegularInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPort;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalTopology;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.TrackDriverSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicSubsystemDynamicAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.TrackDriverSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.event.VehicleStructureChangeEvent;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.util.data.KeyInputMapping;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 信号总线、端口转译、拓扑重建、控制组隔离与物理/主线程反馈边界契约
 * （合并自 PartSignalBusGameTest、SignalPipelineGameTest 与 SignalTopologyGameTest）。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PartSignalBusGameTest {

    private static final String BATCH = "mmSignal";
    private static final String CHANNEL = "probe_part_bus";
    private static final ResourceLocation PROBE_DEFINITION = ResourceLocation.parse("machine_max_test:topology_probe");

    private PartSignalBusGameTest() {
    }

    /** 夹具部件：T-90A 炮塔包含炮塔与火炮两个 SubPart 的子系统。 */
    private static RegularPart turret(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("t90a:t90a_turret"));
        return PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
    }

    /** 1. local/global 订阅生命周期、跨部件隔离、跨子零件广播、共用来源槽及销毁清理。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void localAndGlobalSubscriptionLifecycle(GameTestHelper helper) {
        RegularPart first = turret(helper);
        RegularPart second = turret(helper);
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), first);
        try {
            Set<AbstractSubsystem> physical = first.getAllSubsystems();
            helper.assertTrue(!physical.isEmpty() && first.getAllSubscribers().containsAll(physical),
                    "构造完成后全部子系统默认订阅本部件的 local 总线");

            vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            AbstractSubsystem subsystem = physical.iterator().next();
            first.unsubscribe(subsystem);
            helper.assertTrue(!first.getAllSubscribers().contains(subsystem)
                            && vehicle.subSystemController.getAllSubscribers().contains(subsystem)
                            && first.getAllSubsystems().contains(subsystem),
                    "退订 local 不影响装配体总线订阅或物理归属");
            first.unsubscribe(subsystem);
            first.subscribe(subsystem);
            first.subscribe(subsystem);
            helper.assertTrue(first.getAllSubscribers().contains(subsystem), "重复订退幂等");

            // 跨部件隔离 + 跨 SubPart 广播 + 退订过滤
            SubPart turretSub = first.subParts.get("sub_part.machine_max.main");
            SubPart gunSub = first.subParts.get("sub_part.t90a.gun");
            ProbeEndpoint inTurret = new ProbeEndpoint("probe_turret", List.of(CHANNEL), turretSub);
            ProbeEndpoint inGun = new ProbeEndpoint("probe_gun", List.of(CHANNEL), gunSub);
            ProbeEndpoint otherPart = new ProbeEndpoint("probe_other_part", List.of(CHANNEL), null);
            ProbeEndpoint sender = new ProbeEndpoint("probe_sender", List.of(), null);
            first.subscribe(inTurret);
            first.subscribe(inGun);
            second.subscribe(otherPart);

            sender.sendSignalToTarget(CHANNEL, first, 1f);
            helper.assertTrue(numberOf(first.getSignalStorage().get(CHANNEL)) == 1f
                            && numberOf(inTurret.getSignalInputChannels().get(CHANNEL).get(sender)) == 1f
                            && numberOf(inGun.getSignalInputChannels().get(CHANNEL).get(sender)) == 1f
                            && inTurret.lastSender == sender,
                    "local 广播覆盖部件全部 SubPart 订阅者并保留原始发送者");
            helper.assertTrue(otherPart.getSignalInputChannels().isEmpty() && second.getSignalStorage().isEmpty(),
                    "另一个部件的订阅者与键值存储不受影响");

            sender.getTargets().put(CHANNEL, Map.of("local", first));
            int updates = inTurret.updates;
            List<ISignalReceiver> terminals = sender.resolveTargets(CHANNEL).get(CHANNEL);
            helper.assertTrue(terminals.containsAll(List.of(inTurret, inGun))
                            && !terminals.contains(first) && !terminals.contains(otherPart)
                            && inTurret.updates == updates,
                    "local 只读发现覆盖本部件订阅者、排除 Part 本身与其他部件、且不触发回调");

            first.unsubscribe(inGun);
            inGun.getSignalInputChannels().clear();
            sender.sendSignalToTarget(CHANNEL, first, 2f);
            helper.assertTrue(inGun.getSignalInputChannels().isEmpty()
                            && !sender.resolveTargets(CHANNEL).getOrDefault(CHANNEL, List.of()).contains(inGun),
                    "退订后不再收到广播也不出现在只读发现中");

            // 同一来源经 local 与 global 共用一个接收槽
            ProbeEndpoint shared = new ProbeEndpoint("probe_shared", List.of(CHANNEL), null);
            first.subscribe(shared);
            vehicle.subSystemController.subscribe(shared);
            sender.sendSignalToTarget(CHANNEL, first, 1f);
            sender.sendSignalToTarget(CHANNEL, vehicle.subSystemController, 2f);
            SignalChannel sharedSlot = shared.getSignalInputChannels().get(CHANNEL);
            helper.assertTrue(sharedSlot.size() == 1 && numberOf(sharedSlot.get(sender)) == 2f
                            && numberOf(first.getSignalStorage().get(CHANNEL)) == 1f
                            && numberOf(vehicle.subSystemController.getSignalStorage().get(CHANNEL)) == 2f
                            && shared.updates == 2,
                    "local 与 global 各自写自己的键值存储，但在接收者侧按原始发送者共用一个槽");
        } finally {
            vehicle.onRemoveFromLevel();
            second.discardUnattached();
        }

        // 正常销毁与构造失败回收释放全部订阅与临时信号
        ProbeEndpoint probe = new ProbeEndpoint("probe_cleanup", List.of(CHANNEL), null);
        RegularPart destroyed = turret(helper);
        destroyed.subscribe(probe);
        destroyed.getSignalStorage().put(CHANNEL, 1f);
        destroyed.destroy();
        helper.assertTrue(destroyed.getAllSubscribers().isEmpty() && destroyed.getSignalStorage().isEmpty(),
                "正常销毁释放全部 local 订阅与临时信号");

        RegularPart aborted = turret(helper);
        aborted.subscribe(probe);
        aborted.getSignalInputChannels().computeIfAbsent(CHANNEL, key -> new SignalChannel()).put(probe, 1f);
        aborted.getSignalStorage().put(CHANNEL, 1f);
        aborted.discardUnattached();
        helper.assertTrue(aborted.getAllSubscribers().isEmpty()
                        && aborted.getSignalStorage().isEmpty() && aborted.getSignalInputChannels().isEmpty(),
                "构造失败回收释放全部 local 订阅与临时信号");
        helper.succeed();
    }

    /** 2. 端口到达与转译、事件环路终止、以及跨子零件具名寻址。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void portTranslationEventsAndNamedCrossSubPartRouting(GameTestHelper helper) {
        RegularPart part = turret(helper);
        try {
            helper.assertTrue(part.acceptAllRoutingInput() && !part.acceptAllBroadcastInput(),
                    "Part 允许经连接器到达 local，但不作为另一条总线的无条件接收者");

            ProbeEndpoint subscriber = new ProbeEndpoint("probe_subscriber", List.of(CHANNEL), null);
            ProbeEndpoint sender = new ProbeEndpoint("probe_sender", List.of(), null);
            part.subscribe(subscriber);

            var near = part.allConnectors.values().stream()
                    .filter(connector -> connector.attachedConnector != null)
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("夹具部件没有已对接的连接点"));
            SignalPort source = near.signalPort;
            SignalPort far = near.attachedConnector.signalPort;
            far.getTargets().put(CHANNEL, Map.of("local", part));
            source.getSignalInputChannels().computeIfAbsent(CHANNEL, key -> new SignalChannel()).put(sender, 3f);
            helper.assertTrue(source.onSignalUpdated(CHANNEL, sender) == SignalResult.PASS
                            && numberOf(part.getSignalStorage().get(CHANNEL)) == 3f
                            && numberOf(subscriber.getSignalInputChannels().get(CHANNEL).get(sender)) == 3f
                            && subscriber.lastSender == sender,
                    "端口转发到达 local 后更新存储并保留原始发送者");

            sender.getTargets().put(CHANNEL, Map.of("near", source));
            List<ISignalReceiver> deliveryPoints = sender.resolveTargets(CHANNEL, true).getOrDefault(CHANNEL, List.of());
            helper.assertTrue(deliveryPoints.contains(part)
                            && deliveryPoints.stream().noneMatch(SignalPort.class::isInstance),
                    "投递点一档经端口把 local 记成终端且不包含端口本身");

            // 事件经对侧转译与接受条件过滤，环路在会话里终止，且不污染持续信号槽/存储
            part.getSignalStorage().clear();
            String arrival = CHANNEL + "_arrival";
            ProbeEndpoint accepted = new ProbeEndpoint("probe_event_accepted", List.of(arrival), null);
            ProbeEndpoint ignored = new ProbeEndpoint("probe_event_ignored", List.of("other_channel"), null);
            part.subscribe(accepted);
            part.subscribe(ignored);
            far.addTranslation(CHANNEL, arrival);
            far.getTargets().put(arrival, Map.of("local", part, "back", source));
            Object payload = new Object();
            sender.emitSignal(CHANNEL, payload);
            helper.assertTrue(accepted.eventChannels.equals(List.of(arrival))
                            && accepted.lastEventPayload == payload
                            && ignored.eventChannels.isEmpty()
                            && accepted.getSignalInputChannels().isEmpty()
                            && part.getSignalStorage().isEmpty(),
                    "事件按转译与接受条件投递、环路终止且不写持续槽或存储");

            // 跨 SubPart 具名目标解析与互不串台
            SubPart turretSub = part.getSubParts().get("sub_part.machine_max.main");
            SubPart gunSub = part.getSubParts().get("sub_part.t90a.gun");
            AbstractSubsystem remote = gunSub.ownSubsystems().iterator().next();
            AbstractSubsystem local = turretSub.ownSubsystems().stream()
                    .filter(s -> s != remote).findFirst().orElseThrow();
            helper.assertTrue(part.findSubsystem(remote.getName()) == remote
                            && part.findConnector("probe_missing_connector") == null,
                    "Part 级按名查找覆盖全部子零件，缺失连接点返回 null");
            ProbeEndpoint firstSender = new ProbeEndpoint("probe_first_target", List.of(), turretSub);
            ProbeEndpoint secondSender = new ProbeEndpoint("probe_second_target", List.of(), gunSub);
            firstSender.getTargetNames().put(CHANNEL, List.of(remote.getName()));
            secondSender.getTargetNames().put(CHANNEL, List.of(local.getName()));
            firstSender.setTargetFromNames();
            secondSender.setTargetFromNames();
            firstSender.sendSignalToAllTargets(CHANNEL, 1f);
            secondSender.sendSignalToAllTargets(CHANNEL, 2f);
            SignalChannel remoteChannel = remote.getSignalInputChannels().get(CHANNEL);
            SignalChannel localChannel = local.getSignalInputChannels().get(CHANNEL);
            helper.assertTrue(remoteChannel != null && numberOf(remoteChannel.get(firstSender)) == 1f
                            && remoteChannel.get(secondSender) == null
                            && localChannel != null && numberOf(localChannel.get(secondSender)) == 2f
                            && localChannel.get(firstSender) == null,
                    "跨子零件具名投递各自只到达自己指向的子系统");
            helper.succeed();
        } finally {
            part.discardUnattached();
        }
    }

    /** 3. 结构变化清理全部临时槽位与存储（保留显式退订），并把同名新实例重新绑定到首跳表。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void structureChangeClearAndSameNameRebind(GameTestHelper helper) {
        boolean registered = false;
        try {
            BasicSubsystemDynamicAttr attr = registerProbeAttr();
            registered = true;
            RegularPart part = turret(helper);
            VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
            try {
                SubPart main = part.subParts.get("sub_part.machine_max.main");
                SubPart gun = part.subParts.get("sub_part.t90a.gun");
                String senderName = "subsystem.machine_max_test.topology_sender";
                String targetName = "subsystem.machine_max_test.topology_target";
                String topoChannel = "probe_topology_channel";

                TopologyProbe sender = new TopologyProbe(main, senderName, attr);
                TopologyProbe oldTarget = new TopologyProbe(gun, targetName, attr);
                main.installSubsystem(senderName, sender);
                gun.installSubsystem(targetName, oldTarget);
                var controller = vehicle.subSystemController;
                controller.addSubsystems(List.of(sender, oldTarget));
                sender.targetNames.put(topoChannel, List.of(targetName));

                AbstractSubsystem unsubscribed = main.ownSubsystems().iterator().next();
                part.unsubscribe(unsubscribed);

                SignalTopology.clearSignalStorage(vehicle.partMap.values(), controller);
                SignalTopology.rebuildSignalTargets(vehicle.partMap.values());
                controller.onVehicleStructureChanged();
                helper.assertTrue(sender.getTargets().getOrDefault(topoChannel, Map.of()).get(targetName) == oldTarget
                                && oldTarget.changes == 1 && sender.changes == 1,
                        "具名目标应跨 SubPart 解析到旧实例并通知当前全部成员");
                sender.sendSignalToTarget(topoChannel, targetName, 3f);
                helper.assertTrue(numberOf(oldTarget.getSignalInputChannels().get(topoChannel).get(sender)) == 3f,
                        "按名直投应写入旧实例输入槽");

                controller.getSignalInputChannels().computeIfAbsent("probe_bus_channel", k -> new SignalChannel()).put(sender, 1f);
                controller.getSignalStorage().put("probe_bus_store", 1f);
                part.getSignalInputChannels().computeIfAbsent("probe_part_channel", k -> new SignalChannel()).put(sender, 1f);
                part.getSignalStorage().put("probe_part_store", 1f);
                sender.getSignalInputChannels().computeIfAbsent("probe_sender_channel", k -> new SignalChannel()).put(oldTarget, 1f);
                var port = part.allConnectors.values().iterator().next().signalPort;
                port.getSignalInputChannels().computeIfAbsent("probe_port_channel", k -> new SignalChannel()).put(sender, 1f);

                vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
                helper.assertTrue(controller.getSignalInputChannels().get("probe_bus_channel") == null
                                && controller.getSignalStorage().get("probe_bus_store") == null
                                && part.getSignalInputChannels().isEmpty() && part.getSignalStorage().isEmpty()
                                && oldTarget.getSignalInputChannels().isEmpty() && sender.getSignalInputChannels().isEmpty()
                                && port.getSignalInputChannels().isEmpty(),
                        "结构变化清理应清空总线、Part、子系统与端口的临时频道和存储");
                helper.assertTrue(!part.getAllSubscribers().contains(unsubscribed), "显式退订在结构变化后保留");

                // 拆下旧实例并安装同名新实例：重建后首跳指向新实例
                part.unsubscribe(oldTarget);
                controller.removeSubsystem(oldTarget, false);
                TopologyProbe newTarget = new TopologyProbe(gun, targetName, attr);
                gun.installSubsystem(targetName, newTarget);
                controller.addSubsystems(List.of(newTarget));
                int oldChanges = oldTarget.changes;
                SignalTopology.clearSignalStorage(vehicle.partMap.values(), controller);
                SignalTopology.rebuildSignalTargets(vehicle.partMap.values());
                controller.onVehicleStructureChanged();
                helper.assertTrue(sender.getTargets().getOrDefault(topoChannel, Map.of()).get(targetName) == newTarget
                                && !sender.getTargets().get(topoChannel).containsValue(oldTarget)
                                && newTarget.changes == 1 && oldTarget.changes == oldChanges,
                        "重建后首跳改指同名新实例且不再通知旧实例");
                sender.sendSignalToTarget(topoChannel, targetName, 4f);
                helper.assertTrue(numberOf(newTarget.getSignalInputChannels().get(topoChannel).get(sender)) == 4f
                                && oldTarget.getSignalInputChannels().isEmpty(),
                        "重建后投递只写入新实例");
                helper.succeed();
            } finally {
                vehicle.onRemoveFromLevel();
            }
        } finally {
            if (registered) MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(PROBE_DEFINITION);
        }
    }

    /** 4. 控制组编辑并集/按组投递隔离，以及切弹种专用频道不覆盖按住的扳机信号。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void controlGroupRoutingAndDedicatedAmmoSwitchChannel(GameTestHelper helper) {
        RegularPart part = turret(helper);
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        try {
            var turret = part.subParts.get("sub_part.machine_max.main");
            var seat = (SeatSubsystem) turret.findOwnSubsystem("subsystem.machine_max.gunner_seat");
            var weapon = (WeaponControllerSubsystem) turret.findOwnSubsystem("subsystem.machine_max.main_controller");
            var azimuth = turret.findOwnSubsystem("subsystem.machine_max.azimuth_driver");

            // 切弹种走专用频道且不改写按住的主武器复合信号
            Set<String> fireChannels = seat.getControlGroupSet().getMergedMainWeaponTargets().keySet();
            helper.assertTrue(!fireChannels.isEmpty() && seat.getActiveMainWeaponControllers().contains(weapon),
                    "预设控制组应配好主武器频道并发现主火控");
            helper.assertTrue(seat.setAimInputSignal(
                    new AimInputSignal(new Vec3(1, 2, 3), Vec2.ZERO, AimTargetState.Mode.WORLD), -1, ""), "座椅应可工作");
            seat.setMainWeaponInputSignal(KeyInputMapping.MAIN_FIRE, 0);
            Map<String, Object> held = new LinkedHashMap<>();
            for (String channel : fireChannels) {
                Object command = delivered(weapon, channel, seat);
                helper.assertTrue(command instanceof AimInputSignal aim && aim.firing, "按下扳机应保留带扳机位的复合信号");
                held.put(channel, command);
            }
            seat.setMainWeaponInputSignal(KeyInputMapping.NEXT_AMMO_TYPE, 0);
            for (String channel : fireChannels) {
                helper.assertTrue(delivered(weapon, channel, seat) == held.get(channel), "切弹种不得改写按住的复合信号");
            }
            helper.assertTrue(delivered(weapon, WeaponControllerSubsystem.AMMO_SWITCH_CHANNEL, seat)
                            instanceof RegularInputSignal switched && switched.getInputType() == KeyInputMapping.NEXT_AMMO_TYPE,
                    "切弹指令走控制器专用线");
            weapon.onTick();
            helper.assertTrue(delivered(weapon, WeaponControllerSubsystem.AMMO_SWITCH_CHANNEL, seat) == EmptySignal.INSTANCE,
                    "切弹指令消费后置空");
            for (String channel : fireChannels) {
                helper.assertTrue(delivered(weapon, channel, seat) == held.get(channel), "tick 不得改写主武器复合信号");
            }

            // 控制组编辑：同频道跨类别有序并集，删去频道退出首跳表
            helper.assertTrue(seat.getTargets().containsKey("crew_gunner_control"), "预设频道先在首跳表");
            Map<String, List<String>> move = Map.of("probe_shared", List.of("subsystem.machine_max.azimuth_driver"));
            Map<String, List<String>> weapons = Map.of(
                    "probe_shared", List.of("subsystem.machine_max.main_controller"),
                    "probe_control", List.of("subsystem.machine_max.main_controller"));
            ControlGroup base = new ControlGroup("probe_base", ControlMode.INHERIT,
                    move, Map.of(), Map.of(), weapons, Map.of(), List.of());
            seat.setControlGroupSet(new ControlGroupSet(base, List.of(), List.of(), -1));
            helper.assertTrue(seat.getTargets().get("probe_shared").keySet().equals(new LinkedHashSet<>(List.of(
                            "subsystem.machine_max.azimuth_driver", "subsystem.machine_max.main_controller")))
                            && !seat.getTargets().containsKey("crew_gunner_control")
                            && seat.getWeaponControllersByGroup().getOrDefault("base", List.of()).equals(List.of(weapon)),
                    "同一频道跨类别取有序并集、删去的频道退出首跳表、发现去重");

            // 同一频道在不同组里指向不同接收者时按组隔离发现与投递
            String fire = "probe_shared_fire";
            ControlGroup fireBase = new ControlGroup("probe_fire_base", ControlMode.INHERIT, Map.of(), Map.of(),
                    Map.of(), Map.of(fire, List.of("subsystem.machine_max.main_controller")), Map.of(), List.of());
            ControlGroup fireSub = new ControlGroup("probe_fire_sub", ControlMode.INHERIT, Map.of(), Map.of(),
                    Map.of(), Map.of(fire, List.of("subsystem.machine_max.azimuth_driver")), Map.of(), List.of());
            seat.setControlGroupSet(new ControlGroupSet(fireBase, List.of(fireSub), List.of(), -1));
            helper.assertTrue(seat.getWeaponControllersByGroup().getOrDefault("base", List.of()).equals(List.of(weapon))
                            && seat.getWeaponControllersByGroup().getOrDefault("probe_fire_sub", List.of()).isEmpty(),
                    "同名开火频道按组独立发现");

            String aim = "probe_shared_aim";
            ControlGroup aimBase = new ControlGroup("probe_aim_base", ControlMode.INHERIT, Map.of(),
                    Map.of(aim, List.of("subsystem.machine_max.azimuth_driver")), Map.of(), Map.of(), Map.of(), List.of());
            ControlGroup aimSub = new ControlGroup("probe_aim_sub", ControlMode.INHERIT, Map.of(),
                    Map.of(aim, List.of("subsystem.machine_max.main_controller")), Map.of(), Map.of(), Map.of(), List.of());
            seat.setControlGroupSet(new ControlGroupSet(aimBase, List.of(aimSub), List.of(), -1));
            seat.setAimInputSignal(new AimInputSignal(new Vec3(1, 2, 3), Vec2.ZERO, AimTargetState.Mode.WORLD), -1, "");
            helper.assertTrue(delivered(azimuth, aim, seat) instanceof AimInputSignal && delivered(weapon, aim, seat) == null,
                    "基础组视角目标只投递到基础组声明的接收者");
            seat.setControlGroupSet(new ControlGroupSet(aimBase, List.of(aimSub), List.of(), 0));
            seat.setAimInputSignal(new AimInputSignal(new Vec3(4, 5, 6), Vec2.ZERO, AimTargetState.Mode.WORLD), -1, "");
            helper.assertTrue(delivered(weapon, aim, seat) instanceof AimInputSignal
                            && delivered(azimuth, aim, seat) == EmptySignal.INSTANCE,
                    "切组后清空旧接收者并只投递到新组接收者");
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    /** 5. 物理步只发布反馈样本、主线程 tick 才按配置线路投递到接收者（动态挑选任意带速度输出的履带驱动部件）。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void feedbackIsPublishedInPhysicsAndDeliveredOnMainTick(GameTestHelper helper) {
        RegularPart part = partWithTrackSpeedOutput(helper);
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        try {
            TrackDriverSubsystem track = part.getAllSubsystems().stream()
                    .filter(TrackDriverSubsystem.class::isInstance)
                    .map(TrackDriverSubsystem.class::cast)
                    .filter(t -> !t.attr.speedOutputs.isEmpty())
                    .findFirst()
                    .orElseThrow();
            String channel = track.attr.speedOutputs.keySet().iterator().next();
            ProbeEndpoint probe = new ProbeEndpoint("probe_feedback", List.of(channel), null);
            vehicle.subSystemController.subscribe(probe);

            track.onPostPhysicsTick();
            helper.assertTrue(probe.getSignalInputChannels().get(channel) == null,
                    "物理步只发布采样，不能直接写入接收者");
            track.onTick();
            SignalChannel slot = probe.getSignalInputChannels().get(channel);
            helper.assertTrue(slot != null && slot.get(track) instanceof Float,
                    "主线程 tick 把发布值经配置线路投递到接收者");
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    private static RegularPart partWithTrackSpeedOutput(GameTestHelper helper) {
        return PartDefinitions.regular(false).entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .flatMap(entry -> entry.getValue().variants.entrySet().stream()
                        .sorted(Map.Entry.comparingByKey())
                        .filter(v -> v.getValue().subParts.values().stream()
                                .flatMap(sub -> sub.getSubsystems().values().stream())
                                .anyMatch(attr -> attr instanceof TrackDriverSubsystemAttr t && !t.speedOutputs.isEmpty()))
                        .map(v -> PartFactory.createRegular(entry.getValue(), v.getKey(), helper.getLevel())))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("内容包里没有带 speed_outputs 的履带驱动部件"));
    }

    private static BasicSubsystemDynamicAttr registerProbeAttr() {
        AbstractSubsystemStaticAttr staticAttr = AbstractSubsystemStaticAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"type\":\"machine_max:basic\",\"basic_durability\":100,"
                        + "\"pass_damage\":false,\"hidden\":true}")).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(PROBE_DEFINITION, staticAttr);
        return BasicSubsystemDynamicAttr.CODEC.codec().parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"definition\":\"" + PROBE_DEFINITION + "\"}")).getOrThrow();
    }

    @Nullable
    private static Object delivered(ISignalReceiver receiver, String channel, ISignalSender sender) {
        SignalChannel slot = receiver.getSignalInputChannels().get(channel);
        return slot == null ? null : slot.get(sender);
    }

    private static float numberOf(Object value) {
        return value instanceof Number number ? number.floatValue() : Float.NaN;
    }

    /** 可配置首跳表的探针端点：既作为订阅者接收广播/事件，也作为发送者查询/投递。 */
    private static final class ProbeEndpoint implements ISignalReceiver, ISignalSender {
        private final String address;
        private final List<String> accepted;
        private final SubPart subPart;
        private final ConcurrentMap<String, SignalChannel> channels = new ConcurrentHashMap<>();
        private final Map<String, List<String>> targetNames = new HashMap<>();
        private final Map<String, Map<String, ISignalReceiver>> targets = new HashMap<>();
        private final List<String> eventChannels = new ArrayList<>();
        private ISignalSender lastSender;
        private Object lastEventPayload;
        private int updates;

        private ProbeEndpoint(String address, List<String> accepted, SubPart subPart) {
            this.address = address;
            this.accepted = accepted;
            this.subPart = subPart;
        }

        @Override public String getSignalAddress() { return address; }
        @Override public ConcurrentMap<String, SignalChannel> getSignalInputChannels() { return channels; }
        @Override public List<String> getAcceptedChannels() { return accepted; }
        @Override public SubPart getSubPart() { return subPart; }
        @Override public Map<String, List<String>> getTargetNames() { return targetNames; }
        @Override public Map<String, Map<String, ISignalReceiver>> getTargets() { return targets; }

        @Override
        public SignalResult onSignalUpdated(String channelName, ISignalSender sender) {
            updates++;
            lastSender = sender;
            return SignalResult.PASS;
        }

        @Override
        public void onSignalEvent(String channelName, ISignalSender sender, Object payload) {
            eventChannels.add(channelName);
            lastEventPayload = payload;
        }
    }

    /** 可配置具名目标、记录结构变化回调次数的普通测试子系统。 */
    private static final class TopologyProbe extends BasicSubsystem {
        final Map<String, List<String>> targetNames = new LinkedHashMap<>();
        int changes;

        TopologyProbe(SubPart host, String name, BasicSubsystemDynamicAttr attr) {
            super(host, name, attr);
        }

        @Override public Map<String, List<String>> getTargetNames() { return targetNames; }
        @Override public void onVehicleStructureChanged() { changes++; }
    }
}
