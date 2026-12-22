package io.github.sweetzonzi.machine_max.common.gametest;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.InteractBox;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPort;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.event.VehicleStructureChangeEvent;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;

/**
 * 交互区的目标解析与激活判据：多目标声明顺序与逐项回落、以及跨零件端口转译与 {@code onAddToLevel} 补建。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class InteractBoxGameTest {
    private static final String BATCH = "mmInteractBox";
    private static final String HATCH = "interact.k17.back_hatch";
    private static final String COMMANDER = "subsystem.machine_max.commander_seat";
    private static final String GUNNER = "subsystem.machine_max.gunner_seat";

    private InteractBoxGameTest() {
    }

    /** 多目标按声明序解析并在结构变化后保持一致；单个目标失效时顺序回落，全部不可用时才关闭交互。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void multiTargetOrderAndFallback(GameTestHelper helper) {
        RegularPart part = createPart(helper, "k17:k17_hull");
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        try {
            vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            InteractBox box = findBox(helper, part, HATCH);
            assertOrderAndFallthrough(helper, box);

            vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            assertOrderAndFallthrough(helper, box);
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    /**
     * 未连接时指向连接点的交互区无终端且不可交互；按真实模板装配顺序跨零件接线后，
     * {@code onAddToLevel} 补建必须沿连接点转译表解析到目标座位并激活交互。
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void crossPartPortTranslationAndOnAddToLevelBackfill(GameTestHelper helper) {
        RegularPart chassis = createPart(helper, "machine_max:ae86_chassis");
        RegularPart hull = createPart(helper, "machine_max:ae86_hull");
        RegularPart seatPart = createPart(helper, "machine_max:ae86_seat");

        // 独立车壳未接车架前：车门交互区无终端、无事件线、不激活，空调用安全。
        InteractBox detachedBox = findBox(helper, hull, "interact.machine_max.board_left_front_seat");
        helper.assertTrue(detachedBox.getInteractTargets().isEmpty() && detachedBox.getEventChannels().isEmpty()
                        && !detachedBox.canInteract(),
                "未连接车体时跨零件交互区不应有终端或激活");
        detachedBox.interact(null);

        VehicleCore vehicle = new VehicleCore(helper.getLevel(), chassis);
        try {
            vehicle.attachConnector(
                    connector(helper, chassis, "connector.machine_max.hull"),
                    connector(helper, hull, "connector.machine_max.chassis_connection"),
                    hull);
            vehicle.attachConnector(
                    connector(helper, chassis, "connector.machine_max.copilot_seat"),
                    connector(helper, seatPart, "connector.machine_max.chassis_connection"),
                    seatPart);
            vehicle.onAddToLevel();

            InteractBox box = findBox(helper, hull, "interact.machine_max.board_left_front_seat");
            Map<String, ISignalReceiver> firstHop = box.getTargets().get("interact_left_front_door");
            helper.assertTrue(firstHop != null && firstHop.size() == 1
                            && firstHop.values().iterator().next() instanceof SignalPort,
                    "首跳应为车壳自身的信号端口");
            SignalPort hullPort = (SignalPort) firstHop.values().iterator().next();
            SignalPort chassisPort = hullPort.getAttachedPort();
            helper.assertTrue(chassisPort != null, "车壳端口必须与车架端口对接");

            Map<String, ISignalReceiver> arrival = chassisPort.getTargets().get("interact_left_front_door");
            helper.assertTrue(arrival != null && arrival.size() == 1
                            && arrival.values().iterator().next() instanceof SignalPort,
                    "车架端口应把车门频道送给座位连接点");
            SignalPort seatPort = ((SignalPort) arrival.values().iterator().next()).getAttachedPort();
            helper.assertTrue(seatPort != null && "interact".equals(seatPort.translateChannel("interact_left_front_door")),
                    "座位端口应对接并转译车门频道为 interact");

            helper.assertTrue(box.getInteractTargets().size() == 1
                            && box.getInteractTargets().getFirst() instanceof SeatSubsystem
                            && box.getEventChannels().isEmpty() && box.canInteract(),
                    "跨零件交互区应经 onAddToLevel 补建解析到目标座位并可用");
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    private static void assertOrderAndFallthrough(GameTestHelper helper, InteractBox box) {
        List<AbstractSubsystem> targets = box.getInteractTargets();
        helper.assertTrue(targets.size() == 2
                        && COMMANDER.equals(targets.get(0).getName()) && GUNNER.equals(targets.get(1).getName())
                        && box.getEventChannels().isEmpty() && box.canInteract(),
                "多目标交互区应按声明序解析出两个可用座位，实际 " + targets.stream().map(AbstractSubsystem::getName).toList());

        SeatSubsystem commander = (SeatSubsystem) targets.get(0);
        SeatSubsystem gunner = (SeatSubsystem) targets.get(1);
        boolean commanderActive = commander.isActive();
        boolean gunnerActive = gunner.isActive();
        try {
            commander.setActive(false);
            helper.assertTrue(box.canInteract(), "首个目标失效后次目标应维持交互区可用");
            gunner.setActive(false);
            helper.assertFalse(box.canInteract(), "全部目标不可用时交互区必须不激活");
        } finally {
            commander.setActive(commanderActive);
            gunner.setActive(gunnerActive);
        }
    }

    private static RegularPart createPart(GameTestHelper helper, String id) {
        RegularPartType type = PartDefinitions.regular(false).get(ResourceLocation.parse(id));
        helper.assertTrue(type != null, id + " 的部件定义必须已加载");
        String variant = type.getVariants().keySet().iterator().next();
        return PartFactory.createRegular(type, variant, helper.getLevel());
    }

    private static InteractBox findBox(GameTestHelper helper, RegularPart part, String name) {
        InteractBox found = part.findInteractBox(name);
        helper.assertTrue(found != null, part.name + " 里必须有交互区 " + name);
        return found;
    }

    private static AbstractConnector connector(GameTestHelper helper, RegularPart part, String name) {
        AbstractConnector found = part.findConnector(name);
        helper.assertTrue(found != null, part.name + " 里必须有连接点 " + name);
        return found;
    }
}
