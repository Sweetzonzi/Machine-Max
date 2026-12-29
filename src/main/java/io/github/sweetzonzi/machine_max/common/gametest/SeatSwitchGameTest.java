package io.github.sweetzonzi.machine_max.common.gametest;

import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroup;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SeatSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 座位枚举顺序、控制组复位与乘员实体名称读取检查。
 *
 * <p>座次只由结构决定：部件安装序 → 子零件声明序 → 子系统声明序，不读位姿、名字与
 * {@code SubPart#id}。跨座位的客户端骑乘迁移放在实测验收；停用的服务端下车流程使用实际代理实体。
 * 本文件覆盖座位枚举与“下一个座位”的候选集、代理实体可用性、控制组复位，以及乘员改名、缺失和
 * 离座时的名称读数。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class SeatSwitchGameTest {

    private SeatSwitchGameTest() {
    }

    @GameTest(template = "part_foundation", batch = "mmSeatSwitch", timeoutTicks = 150)
    public static void vehicleDeactivationDismountsAndClearsSeat(GameTestHelper helper) {
        var level = helper.getLevel();
        Selection selected = seatPart();
        RegularPart part = PartFactory.createRegular(selected.type(), selected.variant(), level);
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        part.setTransform(new Transform().setTranslation(new Vector3f(pos.getX() + 0.5f, pos.getY(), pos.getZ() + 0.5f)));
        var vehicle = new VehicleCore(level, part);
        var seat = vehicle.getAllSeats().getFirst();
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        var occupant = (IEntityMixin) player;
        var operation = new AtomicReference<CompletableFuture<Boolean>>();
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "Vehicle should register");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && vehicle.getActorEntity() != null, "Wait for the vehicle actor"))
                .thenExecute(() -> {
                    var mount = vehicle.getActorEntity();
                    seat.setPassenger(player);
                    helper.assertTrue(player.getVehicle() == mount && mount.getPassengers().contains(player)
                                    && occupant.machine_Max$getControllingSubsystem() == seat && seat.isOccupied()
                                    && seat.getPassengerId() == player.getId(),
                            "Player must actually be mounted and controlling this seat");
                    operation.set(ObjectManager.deactivateVehicle(vehicle).toCompletableFuture());
                    helper.assertTrue(player.getVehicle() == null && mount.getPassengers().isEmpty()
                                    && occupant.machine_Max$getControllingSubsystem() == null
                                    && seat.passenger == null && !seat.isOccupied() && seat.getPassengerId() == -1,
                            "Deactivation must immediately clear riding, control and seat occupancy");
                })
                .thenWaitUntil(() -> helper.assertTrue(operation.get().isDone(), "Wait for physical detachment"))
                .thenExecute(() -> {
                    helper.assertTrue(operation.get().getNow(false), "Occupied vehicle should not reject deactivation");
                    operation.set(ObjectManager.activateVehicle(vehicle).toCompletableFuture());
                })
                .thenWaitUntil(() -> helper.assertTrue(operation.get().isDone(), "Wait for reactivation"))
                .thenExecute(() -> {
                    helper.assertTrue(operation.get().getNow(false) && player.getVehicle() == null
                                    && !seat.isOccupied() && seat.getPassengerId() == -1,
                            "Reactivating must not remount the former passenger");
                    helper.assertTrue(ObjectManager.removeVehicle(vehicle, false), "Remove the test vehicle");
                })
                .thenSucceed();
    }

    @GameTest(template = "part_foundation", batch = "mmSeatSwitch", timeoutTicks = 100)
    public static void occupantNameFollowsTheEntityAndClearsOnExit(GameTestHelper helper) {
        Selection selected = seatPart();
        RegularPart part = PartFactory.createRegular(selected.type(), selected.variant(), helper.getLevel());
        VehicleCore vehicle = null;
        try {
            vehicle = new VehicleCore(helper.getLevel(), part);
            SeatSubsystem seat = vehicle.getAllSeats().getFirst();
            helper.assertTrue(seat.getPassengerId() == -1 && !seat.isOccupied(), "an empty seat uses the -1 sentinel");
            var passenger = net.minecraft.world.entity.EntityType.PIG.create(helper.getLevel());
            helper.assertTrue(passenger != null, "the passenger entity is available");
            passenger.setCustomName(net.minecraft.network.chat.Component.literal("First name"));
            seat.attachForSwitch(passenger);
            helper.assertTrue(seat.getPassengerId() == passenger.getId() && seat.getOccupantName().equals("First name"),
                    "the seat stores the passenger entity id and reads the name from its server reference");
            passenger.setCustomName(net.minecraft.network.chat.Component.literal("Updated name"));
            helper.assertTrue(seat.getOccupantName().equals("Updated name"), "renaming is visible without a seat update");
            SeatSubsystem peer = new SeatSubsystem(seat.getOwner(), seat.getName(), seat.getAttr());
            var initial = new java.util.ArrayList<net.minecraft.network.syncher.SynchedEntityData.DataValue<?>>();
            seat.forEachSyncedValue(initial::add);
            peer.getSynchedData().assignValues(initial);
            helper.assertTrue(peer.passenger == null && peer.isOccupied()
                            && peer.getPassengerId() == passenger.getId() && peer.getOccupantName().isEmpty(),
                    "a synchronized passenger id marks the seat occupied without a local entity reference");
            seat.getSynchedData().packDirty();
            seat.detachForSwitch(passenger);
            helper.assertTrue(seat.getPassengerId() == -1 && seat.getOccupantName().isEmpty(),
                    "leaving clears the synchronized passenger id and local entity name");
            var changes = seat.getSynchedData().packDirty();
            helper.assertTrue(changes != null, "leaving publishes a dirty seat update");
            peer.getSynchedData().assignValues(changes);
            helper.assertTrue(peer.getPassengerId() == -1 && !peer.isOccupied() && peer.getOccupantName().isEmpty(),
                    "the normal delta update restores the empty-seat sentinel");
            helper.succeed();
        } finally {
            if (vehicle != null) vehicle.onRemoveFromLevel();
            else part.destroy();
        }
    }

    private record Selection(RegularPartType type, String variant) {
    }

    /**
     * 找一个**恰好一个座位**的普通部件型号，用于构造最小装配体。
     *
     * <p>必须按座位数量过滤：定义表是哈希映射，遍历顺序随机，单座断言因此只对单座型号成立。</p>
     */
    private static Selection seatPart() {
        return PartDefinitions.regular(false).values().stream()
                .flatMap(type -> type.variants.entrySet().stream()
                        .filter(entry -> entry.getValue().subParts.values().stream()
                                .flatMap(sub -> sub.getSubsystems().values().stream())
                                .filter(attr -> attr instanceof SeatSubsystemAttr)
                                .count() == 1)
                        .map(entry -> new Selection(type, entry.getKey())))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("内容包里没有恰好带一个座椅子系统的普通部件"));
    }

    private static Selection seatPartWithPreset() {
        return PartDefinitions.regular(false).values().stream()
                .flatMap(type -> type.variants.entrySet().stream()
                        .filter(entry -> {
                            List<SeatSubsystemAttr> seats = entry.getValue().subParts.values().stream()
                                    .flatMap(sub -> sub.getSubsystems().values().stream())
                                    .filter(SeatSubsystemAttr.class::isInstance)
                                    .map(SeatSubsystemAttr.class::cast)
                                    .toList();
                            return seats.size() == 1 && !seats.getFirst().controlGroupPreset
                                    .equals(AbstractSubsystemAttr.NO_CONTROL_GROUP_PRESET);
                        })
                        .map(entry -> new Selection(type, entry.getKey())))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("内容包里没有恰好带一个预设座椅子系统的普通部件"));
    }

    /** 期望的座次：部件安装序 → 子零件声明序 → 子系统声明序。 */
    private static List<SeatSubsystem> expectedSeatOrder(RegularPart... installed) {
        List<SeatSubsystem> expected = new ArrayList<>();
        for (RegularPart part : installed) {
            for (SubPart subPart : part.subParts.values()) {
                for (AbstractSubsystem subsystem : subPart.ownSubsystems()) {
                    if (subsystem instanceof SeatSubsystem seat) expected.add(seat);
                }
            }
        }
        return expected;
    }

    /** 优先找带 ≥2 个座位的部件以同时覆盖子零件/子系统声明序；没有时退回单座部件。 */
    private static Selection multiSeatOrSinglePart() {
        return PartDefinitions.regular(false).values().stream()
                .flatMap(type -> type.variants.entrySet().stream()
                        .filter(entry -> entry.getValue().subParts.values().stream()
                                .flatMap(sub -> sub.getSubsystems().values().stream())
                                .filter(attr -> attr instanceof SeatSubsystemAttr)
                                .count() >= 2)
                        .map(entry -> new Selection(type, entry.getKey())))
                .findFirst()
                .orElseGet(SeatSwitchGameTest::seatPart);
    }

    @GameTest(template = "part_foundation", batch = "mmSeatSwitch", timeoutTicks = 100)
    public static void seatEnumerationFollowsStructureAndIsRepeatable(GameTestHelper helper) {
        Selection firstSelection = multiSeatOrSinglePart();
        Selection secondSelection = seatPart();
        Level level = helper.getLevel();
        RegularPart partA = PartFactory.createRegular(firstSelection.type(), firstSelection.variant(), level);
        RegularPart partB = PartFactory.createRegular(secondSelection.type(), secondSelection.variant(), level);
        // 故意让首个部件的 UUID 更大，检验安装顺序与身份无关。
        boolean aHigher = partA.getUuid().compareTo(partB.getUuid()) > 0;
        RegularPart high = aHigher ? partA : partB;
        RegularPart low = aHigher ? partB : partA;
        VehicleCore vehicle = null;
        try {
            vehicle = new VehicleCore(level, high);
            vehicle.addPart(low);
            helper.assertTrue(high.getUuid().compareTo(low.getUuid()) > 0, "夹具必须以 UUID 降序插入两个部件");

            List<SeatSubsystem> seats = vehicle.getAllSeats();
            helper.assertTrue(seats.size() >= 2, "多部件夹具应至少包含 2 个座位，实际 " + seats.size());
            List<SeatSubsystem> expected = expectedSeatOrder(high, low);
            helper.assertTrue(seats.equals(expected), "座位枚举必须按 部件安装序 → 子零件声明序 → 子系统声明序");
            helper.assertTrue(seats.getFirst().getSubPart().part == high,
                    "先安装的部件应排在前面");
            helper.assertTrue(ISignalSender.compareSenders(seats.getFirst(), seats.getLast()) < 0
                            && ISignalSender.compareSenders(seats.getLast(), seats.getFirst()) > 0,
                    "同优先级、同频道的座位按安装序仲裁");
            helper.assertTrue(vehicle.getAllSeats().equals(seats), "同一台载具反复枚举得到同一顺序");

            SeatSubsystem seat = seats.getFirst();
            helper.assertTrue(vehicle.getFirstSeat() == seat, "第一个座位取结构顺序首位");
            helper.assertTrue(vehicle.getEmptySeats().size() == seats.size(), "未入世时全部座位记为未占用");
            // 部件未入世 → 没有代理实体 → 任何座位都不可换入
            helper.assertTrue(!seat.isAvailable(), "没有代理实体的座位不可用");
            helper.assertTrue(vehicle.nextSeat(seat, true) == null, "没有可用座位时没有下一个可换的座位");
            helper.assertTrue(vehicle.nextSeat(null, true) == null, "当前座位不在本装配体座位表里时没有目标");
            helper.succeed();
        } finally {
            if (vehicle != null) vehicle.onRemoveFromLevel();
            else {
                high.discardUnattached();
                low.discardUnattached();
            }
        }
    }

    @GameTest(template = "part_foundation", batch = "mmSeatSwitch", timeoutTicks = 100)
    public static void controlGroupResetIsIdempotent(GameTestHelper helper) {
        Selection selected = seatPartWithPreset();
        Level level = helper.getLevel();
        RegularPart part = PartFactory.createRegular(selected.type(), selected.variant(), level);
        VehicleCore vehicle = null;
        try {
            vehicle = new VehicleCore(level, part);
            SeatSubsystem seat = vehicle.getAllSeats().getFirst();

            int first = seat.resetControlGroupToPreset();
            ControlGroupSet afterFirst = seat.getControlGroupSet();
            int second = seat.resetControlGroupToPreset();
            helper.assertTrue(first == second, "复位目标稳定：两次调用得到同一个索引");
            helper.assertTrue(seat.getControlGroupSet() == afterFirst,
                    "第二次复位是幂等的：不重建集合、不重复清信号");

            ResourceLocation presetId = seat.getAttr().getControlGroupPresetRl();
            int expected = -1;
            if (!presetId.equals(AbstractSubsystemAttr.NO_CONTROL_GROUP_PRESET)) {
                ControlGroupSet preset = MMDynamicRes.CONTROL_GROUP_PRESETS.get(presetId);
                if (preset != null) {
                    helper.assertTrue(afterFirst != preset, "座位不能直接持有注册表的可变控制组");
                    expected = preset.getActiveIndex();
                }
            }
            helper.assertTrue(first == expected,
                    "复位值取该座位预设的默认活动组，没有预设时为 -1");

            if (!presetId.equals(AbstractSubsystemAttr.NO_CONTROL_GROUP_PRESET)) {
                ControlGroupSet originalPreset = MMDynamicRes.CONTROL_GROUP_PRESETS.get(presetId);
                if (originalPreset != null) {
                    ControlGroupSet replacement = new ControlGroupSet(
                            new ControlGroup("replacement", null, List.of()), List.of(), List.of(), -1);
                    MMDynamicRes.CONTROL_GROUP_PRESETS.put(presetId, replacement);
                    try {
                        seat.restoreControlGroupPreset();
                        helper.assertTrue(seat.getControlGroupSet() != originalPreset
                                        && seat.getControlGroupSet().baseGroup.name.equals(originalPreset.baseGroup.name),
                                "注册表替换后，现存座位仍从构造时绑定的预设恢复");
                    } finally {
                        MMDynamicRes.CONTROL_GROUP_PRESETS.put(presetId, originalPreset);
                    }
                }
            }
            helper.succeed();
        } finally {
            if (vehicle != null) vehicle.onRemoveFromLevel();
            else part.destroy();
        }
    }
}
