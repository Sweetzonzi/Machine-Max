package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreference;
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreferenceAttachment;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroup;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlMode;
import io.github.sweetzonzi.machine_max.common.mech.molang.MechMolangContext;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.util.data.KeyInputMapping;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CarControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.EngineSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.GearboxSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehiclePlacementService;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.level.storage.WritableLevelData;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.ticks.LevelTickAccess;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CarControlFeedbackGameTest {
    private static final int TIMEOUT = 600;

    // part_foundation 只有 5×3×5，而整车碰撞盒约 5.25×6.75×3.6：车头车尾会穿出侧墙，车顶会顶到
    // 屏障顶盖（不带 skyAccess 时放在 maxY）。整车用例统一改在加宽的 vehicle_platform 上、且不围顶盖。
    @GameTest(template = "vehicle_platform", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT,
            skyAccess = true)
    public static void ae86PublishesCabinFeedback(GameTestHelper helper) {
        checkCabinFeedback(helper, "ae86");
    }

    private static void checkCabinFeedback(GameTestHelper helper, String name) {
        var template = MMDynamicRes.TEMPLATES.get(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, name));
        if (template == null) { helper.fail("Missing template: " + name); return; }
        // vehicle_platform 是 15×3×15 的石砖地台，结构块在地台下方一格：测试坐标的 y+1 才是地台顶面。
        // 锚点取台面正中、再抬高半格——整车碰撞 AABB 比放置锚点低约 0.2（碰撞边距/悬挂静置量），
        // 贴着台面生成会埋进石砖里，物理求解器挤出时的冲量足以把车架和悬挂直接打碎。
        var anchor = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(7, 2, 7))).add(0, 0.5, 0);
        var vehicle = new VehiclePlacementService(helper.getLevel(), template)
                .instantiateAndAdd(PartRestoreMode.FULL_STATE, anchor, new Quaternion(), true);
        if (vehicle == null) { helper.fail("Could not place " + name); return; }
        helper.runAtTickTime(TIMEOUT, () -> { if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle, false); });
        var controller = vehicle.getSubsystemController().getAllSubsystems().stream()
                .filter(CarControllerSubsystem.class::isInstance).map(CarControllerSubsystem.class::cast)
                .findFirst().orElseThrow();
        // The front passenger seat can use the same preset, but only the driver seat is wired to this controller.
        var driver = vehicle.getAllSeats().stream()
                .filter(seat -> seat.resolveTargets("crew_driver_move").getOrDefault("crew_driver_move", List.of())
                        .contains(controller))
                .findFirst().orElseThrow();
        var part = controller.getSubPart().part;
        var molang = new MechMolangContext(part);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && vehicle.getActorEntity() != null, "Wait for active vehicle and driver seat"))
                .thenExecute(() -> {
                    var player = helper.makeMockPlayer(GameType.SURVIVAL);
                    player.setPos(anchor.x, anchor.y, anchor.z);
                    driver.setPassenger(player);
                    helper.assertTrue(player.getVehicle() == vehicle.getActorEntity(), "Driver must ride the vehicle actor");
                    // 这条契约只核对驾驶输入到踏板/转向反馈这一层，不需要车真的开起来；断开动力源，
                    // 车不会在等待断言的这段时间里开出地台，反馈仍照常按输入变化。
                    vehicle.getSubsystemController().getAllSubsystems().stream()
                            .filter(EngineSubsystem.class::isInstance)
                            .forEach(engine -> engine.setActive(false));
                    driver.setMoveInputSignal(new byte[]{0, 0, 100, 0, -60, 0}, new byte[6]);
                })
                .thenWaitUntil(() -> {
                    // 客户端每 tick 重发移动输入；结构变化（零件被击落）会清空控制器的输入槽，
                    // 只发一次的话这一轮之后就再也收不到驾驶输入。这里按同一条管线重发。
                    driver.setMoveInputSignal(new byte[]{0, 0, 100, 0, -60, 0}, new byte[6]);
                    double globalThrottle = molang.globalGet("throttle");
                    double localThrottle = molang.localGet("throttle");
                    helper.assertTrue(Math.abs(globalThrottle - 1.0) < 0.02 && Math.abs(localThrottle - 1.0) < 0.02,
                            "Expected full throttle; got global=" + globalThrottle + ", local=" + localThrottle
                                    + ", controller=" + controller.actualThrottle
                                    + ", buses=" + vehicle.getSubsystemController().getSignalStorage().get("throttle")
                                    + "/" + part.getSignalStorage().get("throttle")
                                    + ", loaded=" + vehicle.inLoadedChunk + ", active=" + controller.isActive()
                                    + ", partDestroyed=" + part.isDestroyed()
                                    + ", progress=" + ((RegularPart) part).getAssemblingProgress()
                                    + ", occupied=" + driver.isOccupied());
                    helper.assertTrue(Math.abs(molang.globalGet("steering") + 0.6) < 0.02
                                    && Math.abs(molang.localGet("steering") + 0.6) < 0.02,
                            "Signed steering must reach the local and global MoLang queries");
                })
                .thenExecute(driver::removePassenger)
                .thenWaitUntil(() -> helper.assertTrue(molang.globalGet("throttle") == 0.0 && molang.localGet("throttle") == 0.0
                                && molang.globalGet("steering") == 0.0 && molang.localGet("steering") == 0.0,
                        "Leaving the driver's seat must return both feedback channels to zero"))
                .thenExecute(() -> ObjectManager.removeVehicle(vehicle, false))
                .thenSucceed();
    }

    /**
     * 车控座舱读数的契约：物理线程冻结一份样本并按本件实例公开，MoLang 直读它而不是频道。
     * <p>
     * 用独立零件而不是整车，是为了不让载具装配、座位接线与物理求解参与判据——这里要固定的是
     * 「读数口径」：驾驶中输入方向与幅度、反向给油取绝对值、松开输入后归零仍算有读数、停用后
     * 三项一并归零、未知字段与别的零件都读不到。车速取 {@code -局部 z} 线速度，与前两项的归零
     * 口径不同：驾驶输入与控制器停用都不会把它归零。
     * <p>
     * 首个物理步之前的空样本单独断言：那时 {@code has} 必须是 0，不能把缺失折成合法的零。
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void directReadingsFollowTheControllerSample(GameTestHelper helper) {
        RegularPart chassis = createPart(helper, "ae86_chassis");
        RegularPart hull = createPart(helper, "ae86_hull");
        CarControllerSubsystem controller = (CarControllerSubsystem) chassis.rootSubPart
                .findOwnSubsystem("subsystem.machine_max.car_controller");
        helper.assertTrue(controller != null, "ae86 车架应装有车控子系统");
        if (controller == null) return;
        helper.assertTrue(controller.isActive(), "新造的车架必须让车控处于有效状态");
        EngineSubsystem engine = (EngineSubsystem) chassis.rootSubPart
                .findOwnSubsystem("subsystem.machine_max.engine");
        helper.assertTrue(engine != null, "ae86 车架应装有发动机");
        String instance = controller.getName();
        var molang = new MechMolangContext(chassis);
        var hullMolang = new MechMolangContext(hull);

        // 首个物理步之前没有任何样本：读数缺失，不是合法的零。
        helper.assertTrue(!controller.hasPresentationValue("steering")
                        && !controller.hasPresentationValue("speed")
                        && molang.localHasSubsystemValue(instance, "steering") == 0.0,
                "首个物理步之前不应有可用读数");

        var drivingDone = new CompletableFuture<Void>();
        submitControlSteps(chassis, () -> {
            // 驾驶中：转向 -0.6、油门到底。直读与内部字段同源，但口径由样本统一给出。
            controller.moveInput = new byte[]{0, 0, 100, 0, -60, 0};
            controller.moveInputConflict = new byte[6];
            for (int i = 0; i < 40; i++) controller.onPrePhysicsTick();
            double steering = controller.getPresentationValue("steering");
            double throttle = controller.getPresentationValue("throttle");
            helper.assertTrue(Math.abs(steering + 0.6) < 0.02,
                    "转向直读应逼近输入 -0.6；实际 " + steering);
            helper.assertTrue(Math.abs(throttle - 1.0) < 0.02,
                    "油门直读应到达全开；实际 " + throttle);
            helper.assertTrue(Math.abs(molang.localSubsystemValue(instance, "steering") - steering) < 1e-9
                            && Math.abs(molang.localSubsystemValue(instance, "throttle") - throttle) < 1e-9,
                    "MoLang 直读必须与子系统读数一致");
            helper.assertTrue(molang.localHasSubsystemValue(instance, "steering") == 1.0
                            && molang.localHasSubsystemValue(instance, "throttle") == 1.0
                            && molang.localHasSubsystemValue(instance, "brake") == 1.0,
                    "驾驶中三项读数都应可用");

            // 未公开的字段与不存在的实例都不算有读数，数值折叠为 0。
            helper.assertTrue(controller.hasPresentationValue("no_such_field") == false
                            && controller.getPresentationValue("no_such_field") == 0.0
                            && molang.localHasSubsystemValue("subsystem.machine_max.no_such_instance", "steering") == 0.0,
                    "未公开字段与缺失实例都不应有读数");
            // 别的零件读同一个名字必须读不到：作用域是一个 Part。
            helper.assertTrue(hullMolang.localHasSubsystemValue(instance, "steering") == 0.0
                            && hullMolang.localSubsystemValue(instance, "steering") == 0.0,
                    "另一个零件不应按名字解析到这台车控");

            // 反向给油：直读是踏板开度绝对值，不表示倒车方向。
            controller.moveInput = new byte[]{0, 0, -100, 0, 0, 0};
            for (int i = 0; i < 40; i++) controller.onPrePhysicsTick();
            helper.assertTrue(Math.abs(controller.getPresentationValue("throttle") - 1.0) < 0.02,
                    "倒车给油同样应读出 1.0；实际 " + controller.getPresentationValue("throttle"));
            helper.assertTrue(Math.abs(controller.getPresentationValue("steering")) < 0.05,
                    "松开方向后应回中；实际 " + controller.getPresentationValue("steering"));

            // 松开驾驶输入：方向盘回中、踏板归零，样本仍然有效。
            controller.moveInput = null;
            controller.moveInputConflict = null;
            controller.onPrePhysicsTick();
            helper.assertTrue(controller.getPresentationValue("steering") == 0.0
                            && controller.getPresentationValue("throttle") == 0.0
                            && controller.getPresentationValue("brake") == 0.0,
                    "没有驾驶输入时三项都应归零");
            helper.assertTrue(controller.hasPresentationValue("steering"),
                    "回中的方向盘是合法的零，不是缺样本");
        }, drivingDone);

        // 车速相位单独一步：给一份非零线速度再推一次物理步。放在驾驶断言之后，是为了不让"车身正在
        // 高速前进"改变车控对反向油门的解释（那时反向输入是制动，不是倒车给油）。
        var speedDone = new CompletableFuture<Void>();
        var disabledDone = new CompletableFuture<Void>();
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(drivingDone.isDone(), "等待车控物理步完成");
                    join(drivingDone, helper);
                })
                .thenExecute(() -> {
                    chassis.rootSubPart.setLinearVelocity(new Vector3f(0f, 0f, -12f));
                    submitControlSteps(chassis, () -> {
                        controller.onPrePhysicsTick();
                        // 车速与频道同源：取本步开头的 -局部 z 线速度，正为前进、负为倒车。
                        double expectedSpeed = -chassis.rootSubPart.getLinearVelocityLocal().z;
                        helper.assertTrue(Math.abs(expectedSpeed) > 1.0,
                                "夹具应给出非零的局部纵向速度；实际 " + expectedSpeed);
                        double speed = controller.getPresentationValue("speed");
                        helper.assertTrue(Math.abs(speed - expectedSpeed) < 1e-4,
                                "车速直读应是 -局部 z 线速度；实际 " + speed + "，按刚体折算 " + expectedSpeed);
                        helper.assertTrue(Math.abs(molang.localSubsystemValue(instance, "speed") - speed) < 1e-9
                                        && molang.localHasSubsystemValue(instance, "speed") == 1.0,
                                "MoLang 车速直读必须与子系统读数一致且可用");
                    }, speedDone);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(speedDone.isDone(), "等待车速相位的物理步完成");
                    join(speedDone, helper);
                })
                .thenExecute(() -> {
                    controller.setActive(false);
                    submitControlSteps(chassis, () -> {
                        controller.onPrePhysicsTick();
                        helper.assertTrue(controller.getPresentationValue("steering") == 0.0
                                        && controller.getPresentationValue("throttle") == 0.0
                                        && controller.getPresentationValue("brake") == 0.0,
                                "停用后三项读数应归零");
                        helper.assertTrue(controller.hasPresentationValue("steering"),
                                "停用后样本仍然有效");
                        // 车速不随控制器停用归零：它是车身状态，不是控制器请求量。
                        double speedAtDisable = -chassis.rootSubPart.getLinearVelocityLocal().z;
                        helper.assertTrue(controller.hasPresentationValue("speed")
                                        && Math.abs(controller.getPresentationValue("speed") - speedAtDisable) < 1e-4,
                                "停用后车速读数仍应是车身速度；实际 " + controller.getPresentationValue("speed"));
                    }, disabledDone);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(disabledDone.isDone(), "等待停用后的物理步完成");
                    join(disabledDone, helper);
                })
                .thenExecute(() -> {
                    // 引擎转速是已有同步值换算出的每分钟转数：未驱动的独立零件停在构造时的怠速上。
                    double rpm = engine.getPresentationValue("rpm");
                    helper.assertTrue(engine.hasPresentationValue("rpm") && rpm > 0.0,
                            "引擎转速应有读数；实际 " + rpm);
                    double expected = Math.abs(30 * engine.getRotSpeed() / Math.PI);
                    helper.assertTrue(Math.abs(rpm - expected) < 1e-6,
                            "读数应是同步转速换算成的每分钟转数；实际 " + rpm + "，按 getRotSpeed 折算 " + expected);
                    chassis.discardUnattached();
                    hull.discardUnattached();
                })
                .thenSucceed();
    }

    /**
     * 引擎负载读数的契约：{@code load} 是本步实际施加到这台引擎上的油门开度，不是踏板请求、也不是转速。
     * <p>
     * 固定三点：没有油门信号时是 0（怠速不产生负载）、踩满时是 1、失效的动力源即使信号仍在也不报负载。
     * 口径与 FMOD 工况音的 {@code load} 参数相同，这里只核对它跟着施加量走。
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void engineLoadFollowsAppliedThrottle(GameTestHelper helper) {
        RegularPart chassis = createPart(helper, "ae86_chassis");
        EngineSubsystem engine = (EngineSubsystem) chassis.rootSubPart
                .findOwnSubsystem("subsystem.machine_max.engine");
        helper.assertTrue(engine != null, "ae86 车架应装有发动机");
        if (engine == null) return;
        helper.assertTrue(engine.isActive(), "新造的车架必须让发动机处于有效状态");
        var done = new CompletableFuture<Void>();
        submitControlSteps(chassis, () -> {
            engine.onPrePhysicsTick();
            helper.assertTrue(engine.getPresentationValue("load") == 0.0,
                    "没有油门信号时负载应为 0；实际 " + engine.getPresentationValue("load"));
            helper.assertTrue(Math.abs(engine.getRotSpeed() - engine.IDLE_SPEED) < 1e-8, "无负载时应稳定在标定怠速");
            double idle = engine.getRotSpeed();
            engine.getSignalChannel("car_control", SignalPins.THROTTLE).put(engine, 1f);
            engine.onPrePhysicsTick();
            helper.assertTrue(engine.getRotSpeed() > idle, "散件发动机给油后应自由升速");
            helper.assertTrue(Math.abs(engine.getPresentationValue("load") - 1.0) < 1e-9,
                    "满油门时负载应为 1；实际 " + engine.getPresentationValue("load"));
            engine.getSignalChannel("car_control", SignalPins.THROTTLE).put(engine, 0f);
            engine.onPrePhysicsTick();
            helper.assertTrue(engine.getPresentationValue("load") == 0.0,
                    "松开油门后负载应为 0；实际 " + engine.getPresentationValue("load"));
            engine.setActive(false);
            engine.getSignalChannel("car_control", SignalPins.THROTTLE).put(engine, 1f);
            engine.onPrePhysicsTick();
            helper.assertTrue(engine.getPresentationValue("load") == 0.0,
                    "失效的动力源不报负载；实际 " + engine.getPresentationValue("load"));
        }, done);
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(done.isDone(), "等待发动机物理步完成");
                    join(done, helper);
                })
                .thenExecute(chassis::discardUnattached)
                .thenSucceed();
    }

    /**
     * 主线程装配 AE86 车架，物理线程用一个前进挡模拟空挡并验证提交的传动比。
     * @param helper 当前测试场景
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void gearboxNeutralBreaksTheDriveline(GameTestHelper helper) {
        RegularPart chassis = createPart(helper, "ae86_chassis");
        GearboxSubsystem gearbox = (GearboxSubsystem) chassis.rootSubPart
                .findOwnSubsystem("subsystem.machine_max.gearbox");
        helper.assertTrue(gearbox != null, "ae86 车架应装有变速箱");
        if (gearbox == null) return;
        helper.assertTrue(gearbox.isActive(), "新造的车架必须让变速箱处于有效状态");
        int neutralIndex = gearbox.minPositiveGear;
        int engagedIndex = gearbox.minPositiveGear + 1;
        var done = new CompletableFuture<Void>();
        submitControlSteps(chassis, () -> {
            // 构造期为了落到一挡走过一次换挡，先把那段无动力窗口走完，后面只看挡位本身。
            for (int i = 0; i < 200 && gearbox.isShifting(); i++) gearbox.onPrePhysicsTick();
            helper.assertFalse(gearbox.isShifting(), "换挡窗口应已结束");
            gearbox.gearRatios[neutralIndex] = 0;
            gearbox.setCurrentGear(neutralIndex);
            gearbox.setClutched(true);
            helper.assertTrue(gearbox.engagedRatio() == 0, "空挡必须断开输入轴");
            gearbox.setCurrentGear(engagedIndex);
            helper.assertTrue(gearbox.engagedRatio() == gearbox.gearRatios[engagedIndex]
                    && gearbox.engagedRatio() > 0, "接合前进挡应提交该挡的传动比");
            gearbox.setClutched(false);
            helper.assertTrue(gearbox.engagedRatio() == 0, "离合分离时应断开输入轴");
        }, done);
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(done.isDone(), "等待变速箱物理步完成");
                    join(done, helper);
                })
                .thenExecute(chassis::discardUnattached)
                .thenSucceed();
    }

    /**
     * 客户端预测路径回归：座位在客户端不写 {@code passenger} 字段，车控必须经 {@code getPassenger()}
     * 按同步乘员 id 解析出玩家，否则 {@code controller} 恒空，意图模式全油门会被误判为分离踏板并拉满刹车。
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void clientSeatPassengerDrivesIntentModeWithoutFalseBrake(GameTestHelper helper) {
        RegularPart chassis = createPart(helper, "ae86_chassis");
        RegularPart seatPart = createPart(helper, "ae86_seat");
        VehicleCore seatVehicle = new VehicleCore(helper.getLevel(), seatPart);
        CarControllerSubsystem controller = findSubsystem(chassis, CarControllerSubsystem.class);
        SeatSubsystem serverSeat = findSubsystem(seatPart, SeatSubsystem.class);
        helper.assertTrue(controller != null && serverSeat != null, "ae86 夹具应提供车控与座位子系统");
        if (controller == null || serverSeat == null) {
            chassis.discardUnattached();
            seatVehicle.onRemoveFromLevel();
            return;
        }

        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.setData(MMAttachments.getCONTROL_PREFERENCE(), new ControlPreferenceAttachment(
                ControlPreference.FOLLOW_VEHICLE,
                ControlPreference.FOLLOW_VEHICLE,
                ControlPreference.FOLLOW_VEHICLE,
                true,
                false
        ));

        Map<Integer, Entity> tracked = new HashMap<>();
        ClientSideLevelView clientLevel = new ClientSideLevelView(helper.getLevel(), tracked);
        ISubsystemHost clientHost = new ClientSeatHost(chassis.rootSubPart, clientLevel);
        SeatSubsystem clientSeat = new SeatSubsystem(clientHost, "client_driver_seat", serverSeat.getAttr());

        // 服务端写同步乘员 id，推送给客户端镜像座位（不触发实体挂载，保留 passenger == null 的客户端形态）。
        serverSeat.attachForSwitch(player);
        var initial = new ArrayList<SynchedEntityData.DataValue<?>>();
        serverSeat.forEachSyncedValue(initial::add);
        clientSeat.getSynchedData().assignValues(initial);

        helper.assertTrue(clientSeat.passenger == null, "客户端座位的 passenger 字段必须保持为 null");
        helper.assertTrue(clientSeat.getPassenger() == null, "客户端尚未追踪到该实体时 getPassenger 应返回 null");

        tracked.put(player.getId(), player);
        helper.assertTrue(clientSeat.getPassenger() == player, "客户端追踪到实体后 getPassenger 应按同步 id 解析出玩家");

        String inputChannel = controller.getAcceptedChannels().getFirst();
        // 意图模式按住 W 的真实报文形状：input[2] 与 conflict[2] 同时为 +100。
        MoveInputSignal fullThrottleIntent = new MoveInputSignal(
                new byte[]{0, 0, 100, 0, 0, 0},
                new byte[]{0, 0, 100, 0, 0, 0}
        );
        controller.getSignalChannel(inputChannel, SignalPins.MOVE).put(clientSeat, fullThrottleIntent);
        controller.onTick();

        helper.assertTrue(controller.getController() == player,
                "车控应通过 clientSeat.getPassenger() 识别出客户端玩家操作者");
        helper.assertTrue(ControlPreference.hasHumanDriver(controller),
                "客户端应识别为有人驾驶而不是无人驾驶");
        helper.assertFalse(ControlPreference.shouldRawThrottleBrake(controller),
                "意图模式偏好下客户端不得误走分离踏板分支");

        var done = new CompletableFuture<Void>();
        submitControlSteps(chassis, () -> {
            for (int i = 0; i < 40; i++) controller.onPrePhysicsTick();
            helper.assertTrue(controller.actualThrottle > 0.9f,
                    "意图模式全油门应拉满油门；实际 " + controller.actualThrottle);
            helper.assertTrue(controller.actualBrake == 0.0f && controller.getPresentationValue("brake") == 0.0,
                    "意图模式按住 W 不得误报刹车；实际 actualBrake=" + controller.actualBrake
                            + ", presentation=" + controller.getPresentationValue("brake"));

            // 切到分离踏板偏好后，同一份 conflict[2]=100 报文才应驱动刹车。
            player.setData(MMAttachments.getCONTROL_PREFERENCE(), new ControlPreferenceAttachment(
                    ControlPreference.FOLLOW_VEHICLE,
                    ControlPreference.FOLLOW_VEHICLE,
                    ControlPreference.FOLLOW_VEHICLE,
                    true,
                    true
            ));
            helper.assertTrue(ControlPreference.shouldRawThrottleBrake(controller),
                    "分离踏板偏好下应进入分离分支");
            for (int i = 0; i < 40; i++) controller.onPrePhysicsTick();
            helper.assertTrue(controller.actualBrake > 0.9f,
                    "分离踏板模式下 conflict[2]=100 应拉满刹车；实际 " + controller.actualBrake);
        }, done);

        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(done.isDone(), "等待客户端意图模式回归物理步完成");
                    join(done, helper);
                })
                .thenExecute(() -> {
                    serverSeat.getSynchedData().packDirty();
                    serverSeat.detachForSwitch(player);
                    var changes = serverSeat.getSynchedData().packDirty();
                    if (changes != null) clientSeat.getSynchedData().assignValues(changes);
                    helper.assertTrue(clientSeat.getPassenger() == null, "同步清空乘员 id 后 getPassenger 必须返回 null");
                    controller.onTick();
                    helper.assertTrue(controller.getController() == null, "空座后车控操作者应清空");
                    chassis.discardUnattached();
                    seatVehicle.onRemoveFromLevel();
                })
                .thenSucceed();
    }

    /** 分离踏板的固定电驱用升降挡选方向，停车换人时丢弃待消费的按键。 */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void electricDirectionBelongsToDriver(GameTestHelper helper) {
        RegularPart hull = createPart(helper, "mini_ev_hull");
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), hull);
        var control = findSubsystem(hull, CarControllerSubsystem.class);
        var first = helper.makeMockPlayer(GameType.SURVIVAL);
        var second = helper.makeMockPlayer(GameType.SURVIVAL);
        for (var player : List.of(first, second)) player.setData(MMAttachments.getCONTROL_PREFERENCE(),
                new ControlPreferenceAttachment(ControlPreference.ALWAYS_DISABLED, ControlPreference.ALWAYS_DISABLED,
                        ControlPreference.FOLLOW_VEHICLE, true, true));
        var driver = new StubSender(first);
        var next = new StubSender(second);
        var released = new MoveInputSignal(new byte[6], new byte[6]);
        var gas = new MoveInputSignal(new byte[]{0, 0, 100, 0, 0, 0}, new byte[6]);
        driver.sendSignalToTarget("crew_driver_move", SignalPins.MOVE, control, released, 0);
        control.onTick();
        helper.assertTrue(control.getController() == first, "电车驾驶员未接管");
        var done = new CompletableFuture<Void>();
        submitControlSteps(hull, () -> {
            driver.emitSignal("crew_driver_regular", SignalPins.SHIFT_DOWN, control, null, 0);
            control.onPrePhysicsTick();
            driver.sendSignalToTarget("crew_driver_move", SignalPins.MOVE, control, gas, 0);
            control.onTick();
            control.onPrePhysicsTick();
            helper.assertTrue(control.requestedDirection() == -1, "无箱电车选 R 后正油门应请求倒车");
            driver.sendSignalToTarget("crew_driver_move", SignalPins.MOVE, control, released, 0);
            control.onTick();
            driver.emitSignal("crew_driver_regular", SignalPins.SHIFT_UP, control, null, 0);
            control.onPrePhysicsTick();
            driver.sendSignalToTarget("crew_driver_move", SignalPins.MOVE, control, gas, 0);
            control.onTick();
            control.onPrePhysicsTick();
            helper.assertTrue(control.requestedDirection() == 1, "停车升挡未恢复 D");
            driver.sendSignalToTarget("crew_driver_move", SignalPins.MOVE, control, released, 0);
            control.onTick();
            driver.emitSignal("crew_driver_regular", SignalPins.SHIFT_DOWN, control, null, 0);
            next.sendSignalToTarget("crew_driver_move", SignalPins.MOVE, control, released, 1);
            control.onTick();
            control.onPrePhysicsTick();
            next.sendSignalToTarget("crew_driver_move", SignalPins.MOVE, control, gas, 1);
            control.onTick();
            control.onPrePhysicsTick();
            helper.assertTrue(control.getController() == second && control.requestedDirection() == 1,
                    "驾驶权转移后不得执行前任的待处理倒车请求");
        }, done);
        helper.startSequence().thenWaitUntil(() -> {
            helper.assertTrue(done.isDone(), "等待电车换向");
            join(done, helper);
        }).thenExecute(vehicle::onRemoveFromLevel).thenSucceed();
    }

    /**
     * T08：同频道（{@code crew_driver_regular}）上按住 {@link SignalPins#CLUTCH} 同时触发
     * {@link SignalPins#SHIFT_UP} 事件，两者互不覆写：换挡生效且离合保持分离直至松开；
     * 同时验证按住型 {@link SignalPins#HAND_BRAKE} 与切换型 {@link SignalPins#TOGGLE_HAND_BRAKE} 独立。
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void clutchAndShiftUpOnSameChannelDoNotOverwrite(GameTestHelper helper) {
        RegularPart chassis = createPart(helper, "ae86_chassis");
        RegularPart seatSource = createPart(helper, "ae86_seat");
        var seatAttr = findSubsystem(seatSource, SeatSubsystem.class).getAttr();
        seatSource.discardUnattached();

        SeatSubsystem driver = new SeatSubsystem(chassis.rootSubPart, "probe_t08_driver", seatAttr);
        chassis.rootSubPart.installSubsystem(driver.getName(), driver);
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), chassis);
        CarControllerSubsystem controller = findSubsystem(chassis, CarControllerSubsystem.class);
        GearboxSubsystem gearbox = findSubsystem(chassis, GearboxSubsystem.class);
        helper.assertTrue(controller != null && gearbox != null, "ae86 车架应装有车控与变速箱");

        ControlGroup driverGroup = new ControlGroup("base", ControlMode.INHERIT,
                Map.of("crew_driver_move", List.of("global")),
                Map.of(),
                Map.of("crew_driver_regular", List.of("global")),
                Map.of(), Map.of(), List.of());
        driver.setControlGroupSet(new ControlGroupSet(driverGroup, List.of(), List.of(), -1));

        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.setData(MMAttachments.getCONTROL_PREFERENCE(), new ControlPreferenceAttachment(
                ControlPreference.ALWAYS_DISABLED, ControlPreference.ALWAYS_DISABLED, ControlPreference.FOLLOW_VEHICLE, true, false));
        driver.attachForSwitch(player);
        driver.setMoveInputSignal(new byte[6], new byte[6]);
        controller.onTick();

        var done = new CompletableFuture<Void>();
        submitControlSteps(chassis, () -> {
            for (int i = 0; i < 200 && gearbox.isShifting(); i++) gearbox.onPrePhysicsTick();
            int startGear = gearbox.minPositiveGear;
            gearbox.setCurrentGear(startGear);
            gearbox.setClutched(true);

            // 按住离合，再在同一频道发升挡事件
            driver.setRegularInputSignal(KeyInputMapping.CLUTCH, 0);
            driver.setRegularInputSignal(KeyInputMapping.UP_SHIFT, 0);
            helper.assertTrue(Boolean.TRUE.equals(
                            controller.getSignalValueFrom("crew_driver_regular", SignalPins.CLUTCH, driver)),
                    "同频道 SHIFT_UP 事件不得覆写按住的 CLUTCH 值槽");

            controller.onPrePhysicsTick();
            helper.assertTrue(gearbox.getCurrentGear() == startGear + 1,
                    "按住离合同时发 SHIFT_UP 应完成升挡，实际挡位 " + gearbox.getCurrentGear());
            helper.assertFalse(gearbox.isClutched(),
                    "升挡后离合踏板仍处于按住状态，变速箱应保持分离");

            // 松开离合踏板后恢复接合
            driver.setRegularInputSignal(KeyInputMapping.CLUTCH, 1);
            controller.onPrePhysicsTick();
            helper.assertTrue(gearbox.isClutched(), "松开离合踏板后变速箱应恢复接合");

            // 按住型 HAND_BRAKE 与驻车切换型 TOGGLE_HAND_BRAKE 各自独立，且手刹制动量瞬时生效/释放
            helper.assertFalse(controller.handBrake, "初始手刹应关闭");
            helper.assertTrue(controller.actualHandBrake == 0f, "初始手刹制动量应为 0");
            driver.setRegularInputSignal(KeyInputMapping.HAND_BRAKE, 0);
            controller.onPrePhysicsTick();
            helper.assertTrue(controller.handBrake, "按住 HAND_BRAKE 应拉起手刹");
            helper.assertTrue(controller.actualHandBrake == 1f, "按住 HAND_BRAKE 同一步手刹制动量应立即达到 1");

            driver.setRegularInputSignal(KeyInputMapping.TOGGLE_HAND_BRAKE, 0);
            controller.onPrePhysicsTick();
            helper.assertTrue(controller.handBrake, "按住期间切换驻车手刹应保持拉起");
            helper.assertTrue(controller.actualHandBrake == 1f, "驻车手刹接管期间制动量应保持 1");

            driver.setRegularInputSignal(KeyInputMapping.HAND_BRAKE, 1);
            controller.onPrePhysicsTick();
            helper.assertTrue(controller.handBrake, "松开按住型手刹后，已切换拉起的驻车手刹应继续保持");
            helper.assertTrue(controller.actualHandBrake == 1f, "仅松开按住型手刹时驻车手刹制动量应保持 1");

            driver.setRegularInputSignal(KeyInputMapping.TOGGLE_HAND_BRAKE, 0);
            controller.onPrePhysicsTick();
            helper.assertFalse(controller.handBrake, "再次切换驻车手刹后手刹应完全释放");
            helper.assertTrue(controller.actualHandBrake == 0f, "释放手刹同一步制动量应立即归零");

            // 自动手刹起步松开同样在同一步清零 actualHandBrake，不拖尾
            player.setData(MMAttachments.getCONTROL_PREFERENCE(), new ControlPreferenceAttachment(
                    ControlPreference.ALWAYS_DISABLED, ControlPreference.ALWAYS_ENABLED, ControlPreference.FOLLOW_VEHICLE, true, false));
            driver.setRegularInputSignal(KeyInputMapping.TOGGLE_HAND_BRAKE, 0);
            controller.onPrePhysicsTick();
            helper.assertTrue(controller.handBrake && controller.actualHandBrake == 1f, "重新拉起驻车手刹应立即生效");
            for (int tick = 0; tick < 21; tick++) controller.onTick();
            controller.moveInput = new byte[]{0, 0, 100, 0, 0, 0};
            controller.moveInputConflict = new byte[]{0, 0, 100, 0, 0, 0};
            controller.onPrePhysicsTick();
            helper.assertFalse(controller.handBrake, "踩油门起步应自动解除驻车手刹");
            helper.assertTrue(controller.actualHandBrake == 0f, "自动解除驻车手刹同一步制动量应立即归零");
        }, done);

        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(done.isDone(), "等待 T08 物理步验证完成");
                    join(done, helper);
                })
                .thenExecute(vehicle::onRemoveFromLevel)
                .thenSucceed();
    }

    /**
     * T09（车控侧）：由 {@link SignalPins#MOVE} 定唯一驾驶归属者；驾驶员在位时低档位车长发送的
     * {@code HAND_BRAKE} / {@code TOGGLE_HAND_BRAKE} / {@code SHIFT_UP} / {@code TOGGLE_ENGINE} 均被拒；
     * 车长越级（{@code priority = 1}）或驾驶员离座释放 {@code MOVE} 后立即生效。
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void groundControllerOwnerGatingBlocksLowPriorityCommander(GameTestHelper helper) {
        RegularPart chassis = createPart(helper, "ae86_chassis");
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), chassis);
        CarControllerSubsystem controller = findSubsystem(chassis, CarControllerSubsystem.class);
        GearboxSubsystem gearbox = findSubsystem(chassis, GearboxSubsystem.class);
        EngineSubsystem engine = findSubsystem(chassis, EngineSubsystem.class);
        helper.assertTrue(controller != null && gearbox != null && engine != null,
                "ae86 车架应装有车控、变速箱与发动机");

        Player driverPlayer = helper.makeMockPlayer(GameType.SURVIVAL);
        driverPlayer.setData(MMAttachments.getCONTROL_PREFERENCE(), new ControlPreferenceAttachment(
                ControlPreference.ALWAYS_DISABLED, ControlPreference.ALWAYS_DISABLED, ControlPreference.FOLLOW_VEHICLE, true, false));
        ISignalSender driver = new StubSender(driverPlayer);
        ISignalSender commander = new StubSender(null);

        // 驾驶员占领 MOVE（priority = 0）
        driver.sendSignalToTarget("crew_driver_move", SignalPins.MOVE, controller,
                new MoveInputSignal(new byte[6], new byte[6]), 0);
        controller.onTick();

        // 主线程准备：确保引擎初始启用，车长同级发 TOGGLE_ENGINE 被拒
        engine.setActive(true);
        commander.emitSignal("crew_commander_regular", SignalPins.TOGGLE_ENGINE, controller, null, 0);
        controller.onTick();
        helper.assertTrue(engine.isActive(), "驾驶员在位时低档位车长发 TOGGLE_ENGINE 必须被拒");

        var phase1 = new CompletableFuture<Void>();
        submitControlSteps(chassis, () -> {
            // 保持一定车速，避免无操作者阶段自动手刹自动拉起干扰断言
            chassis.rootSubPart.setLinearVelocity(new Vector3f(0f, 0f, -5f));
            for (int i = 0; i < 200 && gearbox.isShifting(); i++) gearbox.onPrePhysicsTick();
            int startGear = gearbox.minPositiveGear;
            gearbox.setCurrentGear(startGear);

            // 车长 priority=0 发 HAND_BRAKE、TOGGLE_HAND_BRAKE、SHIFT_UP 均被拒
            commander.sendSignalToTarget("crew_commander_regular", SignalPins.HAND_BRAKE, controller, Boolean.TRUE, 0);
            commander.emitSignal("crew_commander_regular", SignalPins.TOGGLE_HAND_BRAKE, controller, null, 0);
            commander.emitSignal("crew_commander_regular", SignalPins.SHIFT_UP, controller, null, 0);
            controller.onPrePhysicsTick();
            helper.assertFalse(controller.handBrake, "驾驶员在位时低档位车长发手刹与驻车切换均须被拒");
            helper.assertTrue(gearbox.getCurrentGear() == startGear,
                    "驾驶员在位时低档位车长发 SHIFT_UP 必须被拒，实际挡位 " + gearbox.getCurrentGear());

            // 车长越级（priority=1）发 HAND_BRAKE 与 SHIFT_UP 立即生效
            commander.sendSignalToTarget("crew_commander_regular", SignalPins.HAND_BRAKE, controller, Boolean.TRUE, 1);
            commander.emitSignal("crew_commander_regular", SignalPins.SHIFT_UP, controller, null, 1);
            controller.onPrePhysicsTick();
            helper.assertTrue(controller.handBrake, "车长越级（priority=1）按住手刹应立即生效");
            helper.assertTrue(gearbox.getCurrentGear() == startGear + 1,
                    "车长越级（priority=1）升挡应立即生效，实际挡位 " + gearbox.getCurrentGear());

            // 释放越级手刹后，驾驶员离座（释放 MOVE），车长普通优先级立即恢复可用
            commander.sendSignalToTarget("crew_commander_regular", SignalPins.HAND_BRAKE, controller,
                    EmptySignal.INSTANCE, 0);
            driver.sendSignalToTarget("crew_driver_move", SignalPins.MOVE, controller, EmptySignal.INSTANCE, 0);
            controller.onPrePhysicsTick();
            helper.assertFalse(controller.handBrake, "释放按住型手刹后应恢复关闭");

            commander.emitSignal("crew_commander_regular", SignalPins.TOGGLE_HAND_BRAKE, controller, null, 0);
            controller.onPrePhysicsTick();
            helper.assertTrue(controller.handBrake, "驾驶员释放 MOVE 后车长普通优先级驻车手刹应立即生效");
        }, phase1);

        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(phase1.isDone(), "等待 T09 车控物理步验证完成");
                    join(phase1, helper);
                })
                .thenExecute(() -> {
                    // 此时已无 MOVE 归属者：车长普通优先级 TOGGLE_ENGINE 生效，越级同理
                    commander.emitSignal("crew_commander_regular", SignalPins.TOGGLE_ENGINE, controller, null, 0);
                    controller.onTick();
                    helper.assertFalse(engine.isActive(), "无 MOVE 归属者时车长普通优先级 TOGGLE_ENGINE 应生效");

                    driver.sendSignalToTarget("crew_driver_move", SignalPins.MOVE, controller,
                            new MoveInputSignal(new byte[6], new byte[6]), 0);
                    commander.emitSignal("crew_commander_regular", SignalPins.TOGGLE_ENGINE, controller, null, 1);
                    controller.onTick();
                    helper.assertTrue(engine.isActive(), "驾驶员在位时车长越级（priority=1）TOGGLE_ENGINE 应生效");

                    vehicle.onRemoveFromLevel();
                })
                .thenSucceed();
    }

    private record StubSender(@Nullable net.minecraft.world.entity.LivingEntity operator) implements ISignalSender {
        @Override
        public @Nullable net.minecraft.world.entity.LivingEntity getSignalOperator() {
            return operator;
        }

        @Override
        public Map<String, List<String>> getTargetNames() {
            return Map.of();
        }

        @Override
        public Map<String, Map<String, ISignalReceiver>> getTargets() {
            return Map.of();
        }
    }

    /** 仅用于测试客户端座位解析的最小宿主：把 {@link #getLevel()} 指到客户端视图，其余沿用真实子零件。 */
    private static final class ClientSeatHost implements ISubsystemHost {
        private final SubPart subPart;
        private final Level clientLevel;
        private final Map<String, Float> extraMass = new HashMap<>();

        private ClientSeatHost(SubPart subPart, Level clientLevel) {
            this.subPart = subPart;
            this.clientLevel = clientLevel;
        }

        @Override
        public SubPart getSubPart() {
            return subPart;
        }

        @Override
        public Collection<AbstractSubsystem> ownSubsystems() {
            return subPart.ownSubsystems();
        }

        @Override
        public @Nullable AbstractSubsystem findOwnSubsystem(String name) {
            return subPart.findOwnSubsystem(name);
        }

        @Override
        public Level getLevel() {
            return clientLevel;
        }

        @Override
        public @NotNull SubsystemController getSubsystemController() {
            return subPart.getSubsystemController();
        }

        @Override
        public @NotNull Map<String, Float> getExtraMass() {
            return extraMass;
        }

        @Override
        public void onMassChange(float totalExtraMass) {
        }
    }

    /**
     * 服务端 GameTest 中用来演练客户端分支的最小 {@link Level} 视图：{@code isClientSide == true}，
     * {@link #getEntity(int)} 只从测试显式登记的本地追踪表取值。
     */
    private static final class ClientSideLevelView extends Level {
        private final ServerLevel backing;
        private final Map<Integer, Entity> tracked;
        private float dayTimeFraction;
        private float dayTimePerTick;

        private ClientSideLevelView(ServerLevel backing, Map<Integer, Entity> tracked) {
            super((WritableLevelData) backing.getLevelData(), backing.dimension(), backing.registryAccess(),
                    backing.dimensionTypeRegistration(), backing.getProfilerSupplier(),
                    true, backing.isDebug(), 0L, 0);
            this.backing = backing;
            this.tracked = tracked;
        }

        @Override
        public @Nullable Entity getEntity(int id) {
            return tracked.get(id);
        }

        @Override
        public void sendBlockUpdated(@NotNull BlockPos pos, @NotNull BlockState oldState,
                                     @NotNull BlockState newState, int flags) {
        }

        @Override
        public void playSeededSound(@Nullable Player player, double x, double y, double z,
                                    @NotNull Holder<SoundEvent> sound, @NotNull SoundSource source,
                                    float volume, float pitch, long seed) {
        }

        @Override
        public void playSeededSound(@Nullable Player player, @NotNull Entity entity,
                                    @NotNull Holder<SoundEvent> sound, @NotNull SoundSource source,
                                    float volume, float pitch, long seed) {
        }

        @Override
        public @NotNull String gatherChunkSourceStats() {
            return backing.gatherChunkSourceStats();
        }

        @Override
        public @NotNull TickRateManager tickRateManager() {
            return backing.tickRateManager();
        }

        @Override
        public @Nullable MapItemSavedData getMapData(@NotNull MapId mapId) {
            return backing.getMapData(mapId);
        }

        @Override
        public void setMapData(@NotNull MapId mapId, @NotNull MapItemSavedData data) {
        }

        @Override
        public @NotNull MapId getFreeMapId() {
            return backing.getFreeMapId();
        }

        @Override
        public void destroyBlockProgress(int breakerId, @NotNull BlockPos pos, int progress) {
        }

        @Override
        public @NotNull Scoreboard getScoreboard() {
            return backing.getScoreboard();
        }

        @Override
        public @NotNull RecipeManager getRecipeManager() {
            return backing.getRecipeManager();
        }

        @Override
        protected @NotNull LevelEntityGetter<Entity> getEntities() {
            throw new UnsupportedOperationException("ClientSideLevelView only supports getEntity(int)");
        }

        @Override
        public @NotNull PotionBrewing potionBrewing() {
            return backing.potionBrewing();
        }

        @Override
        public void setDayTimeFraction(float dayTimeFraction) {
            this.dayTimeFraction = dayTimeFraction;
        }

        @Override
        public float getDayTimeFraction() {
            return dayTimeFraction;
        }

        @Override
        public float getDayTimePerTick() {
            return dayTimePerTick;
        }

        @Override
        public void setDayTimePerTick(float dayTimePerTick) {
            this.dayTimePerTick = dayTimePerTick;
        }

        @Override
        public long nextSubTickCount() {
            return backing.nextSubTickCount();
        }

        @Override
        public @NotNull LevelTickAccess<Block> getBlockTicks() {
            return backing.getBlockTicks();
        }

        @Override
        public @NotNull LevelTickAccess<Fluid> getFluidTicks() {
            return backing.getFluidTicks();
        }

        @Override
        public @NotNull ChunkSource getChunkSource() {
            return backing.getChunkSource();
        }

        @Override
        public void levelEvent(@Nullable Player player, int type, @NotNull BlockPos pos, int data) {
        }

        @Override
        public void gameEvent(@NotNull Holder<GameEvent> gameEvent, @NotNull Vec3 pos,
                              @NotNull GameEvent.Context context) {
        }

        @Override
        public @NotNull List<? extends Player> players() {
            return List.of();
        }

        @Override
        public @NotNull Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) {
            return backing.getUncachedNoiseBiome(x, y, z);
        }

        @Override
        public float getShade(@NotNull Direction direction, boolean shade) {
            return backing.getShade(direction, shade);
        }

        @Override
        public @NotNull FeatureFlagSet enabledFeatures() {
            return backing.enabledFeatures();
        }
    }

    /** 在零件所有子零件里按类型找第一个子系统：这些类型可能挂在炮管一类的子零件上，不在根子零件。 */
    private static <T extends AbstractSubsystem> T findSubsystem(RegularPart part, Class<T> type) {
        for (var subPart : part.subParts.values()) {
            for (var candidate : subPart.ownSubsystems()) {
                if (type.isInstance(candidate)) return type.cast(candidate);
            }
        }
        return null;
    }

    /** 按内容 id 造一个独立零件；不走装配体，因此没有任何东西会自动推进它的 tick。 */
    private static RegularPart createPart(GameTestHelper helper, String name) {
        ResourceLocation id = name.indexOf(':') >= 0
                ? ResourceLocation.parse(name)
                : ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, name);
        var type = PartDefinitions.regular(false).get(id);
        return PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
    }

    /**
     * 在物理线程执行一组车控步进。
     * <p>
     * 独立零件没有装配体驱动，物理步必须自己投递；断言在物理线程里跑，异常经 future 带回主线程，
     * 否则 {@code GameTestHelper} 的失败会被静默吞掉。
     */
    private static void submitControlSteps(RegularPart part, Runnable steps, CompletableFuture<Void> done) {
        part.rootSubPart.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
            try {
                steps.run();
                done.complete(null);
            } catch (Throwable error) {
                done.completeExceptionally(error);
            }
            return null;
        });
    }

    /** 把物理线程上的断言结果搬回主线程；失败时按 GameTest 的失败处理。 */
    private static void join(CompletableFuture<Void> done, GameTestHelper helper) {
        try {
            done.join();
        } catch (CompletionException error) {
            helper.fail(error.getCause() == null ? error.toString() : error.getCause().toString());
        }
    }
}
