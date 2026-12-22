package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreference;
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreferenceAttachment;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.energy.IMechPowerConsumer;
import io.github.sweetzonzi.machine_max.common.mech.energy.MechPower;
import io.github.sweetzonzi.machine_max.common.mech.molang.MechMolangContext;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CarControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CouplerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.EngineSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.GearboxSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.MotorSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.RegenAmmoRackSubsystem;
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
import java.util.concurrent.atomic.AtomicReference;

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

    @GameTest(template = "vehicle_platform", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT,
            skyAccess = true)
    public static void ae86atPublishesCabinFeedback(GameTestHelper helper) {
        checkCabinFeedback(helper, "ae86at");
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
     * 电动机与引擎公开同一个 {@code rpm} 字段：数值由本端同步转速换算成每分钟转数并取绝对值。
     * <p>
     * 电动机在构造时不写转速初值，因此这里直接写同步值再读，固定的是「换算 + 取值口径」这一层，
     * 不依赖动力链是否在转；同时顺带核对停机是合法的零读数，以及反转与倒拖给正数。
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void motorRpmReadsItsSyncedSpeed(GameTestHelper helper) {
        RegularPart hull = createPart(helper, "mini_ev_hull");
        MotorSubsystem motor = (MotorSubsystem) hull.rootSubPart
                .findOwnSubsystem("subsystem.machine_max.motor");
        helper.assertTrue(motor != null, "mini_ev 车壳应装有电动机");
        if (motor == null) return;
        String instance = motor.getName();
        var molang = new MechMolangContext(hull);

        helper.assertTrue(motor.hasPresentationValue("rpm") && motor.getPresentationValue("rpm") == 0.0,
                "停机时 rpm 是合法的零读数；实际 " + motor.getPresentationValue("rpm"));
        motor.setRotSpeed((float) (3000 * Math.PI / 30));
        // 同步值是 float，往返换算留一点余量；这里固定的是口径，不是浮点精度。
        helper.assertTrue(Math.abs(motor.getPresentationValue("rpm") - 3000) < 1e-3,
                "正转 3000 rev/min 应读出 3000；实际 " + motor.getPresentationValue("rpm"));
        helper.assertTrue(Math.abs(molang.localSubsystemValue(instance, "rpm") - 3000) < 1e-3,
                "MoLang 直读应与子系统读数一致");
        motor.setRotSpeed((float) (-1200 * Math.PI / 30));
        helper.assertTrue(Math.abs(motor.getPresentationValue("rpm") - 1200) < 1e-3,
                "反转与倒拖按大小给出正数；实际 " + motor.getPresentationValue("rpm"));
        helper.assertTrue(motor.getPresentationValue("load") == 0.0,
                "没有电门时负载为 0；实际 " + motor.getPresentationValue("load"));
        hull.discardUnattached();
        helper.succeed();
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
            engine.getSignalChannel("car_control").put(engine, 1f);
            engine.onPrePhysicsTick();
            helper.assertTrue(Math.abs(engine.getPresentationValue("load") - 1.0) < 1e-9,
                    "满油门时负载应为 1；实际 " + engine.getPresentationValue("load"));
            engine.getSignalChannel("car_control").put(engine, 0f);
            engine.onPrePhysicsTick();
            helper.assertTrue(engine.getPresentationValue("load") == 0.0,
                    "松开油门后负载应为 0；实际 " + engine.getPresentationValue("load"));
            engine.setActive(false);
            engine.getSignalChannel("car_control").put(engine, 1f);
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
     * 档位读数：负数倒挡、0 空挡、正数前进挡，且序号与频道发出的档位名同源。
     * <p>
     * ae86 的六速手动箱是一倒五进、{@code ratios} 里没有 0，因此这里固定的是"前进挡按序递增、
     * 倒挡取负"。空挡位置只出现在带 0 比率的型号上，第一方内容没有这样的样例。
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void gearboxGearReadsSignedPosition(GameTestHelper helper) {
        RegularPart chassis = createPart(helper, "ae86_chassis");
        GearboxSubsystem gearbox = (GearboxSubsystem) chassis.rootSubPart
                .findOwnSubsystem("subsystem.machine_max.gearbox");
        helper.assertTrue(gearbox != null, "ae86 车架应装有变速箱");
        if (gearbox == null) return;
        helper.assertTrue(gearbox.getPresentationValue("gear") == 1.0,
                "初始应在一挡；实际 " + gearbox.getPresentationValue("gear"));
        gearbox.switchGear(gearbox.minPositiveGear + 1);
        helper.assertTrue(gearbox.getPresentationValue("gear") == 2.0,
                "升一挡应读出 2；实际 " + gearbox.getPresentationValue("gear"));
        int reverseIndex = -1;
        for (int i = 0; i < gearbox.gearRatios.length; i++) {
            if (gearbox.gearRatios[i] < 0) reverseIndex = i;
        }
        helper.assertTrue(reverseIndex >= 0, "ae86 变速箱应有一个倒挡");
        gearbox.switchGear(reverseIndex);
        helper.assertTrue(gearbox.getPresentationValue("gear") == -1.0,
                "倒挡应读出 -1；实际 " + gearbox.getPresentationValue("gear"));
        chassis.discardUnattached();
        helper.succeed();
    }

    /**
     * 空挡（传动比率 0）的契约：位置选得到，动力通路断开。
     * <p>
     * 固定三点：空挡时不向下游推送功率、动力源拿不到反馈（引擎因此自由升速）、挂回前进挡后两者
     * 立刻恢复，且输出轴转速是输入转速除以该挡比率。第一方内容没有带 0 比率的型号，这里把一个
     * 前进挡的比率改成 0 造出空挡位置；档位名与序号在构造期按原比率生成，本用例不核对读数。
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void gearboxNeutralBreaksTheDriveline(GameTestHelper helper) {
        RegularPart chassis = createPart(helper, "ae86_chassis");
        GearboxSubsystem gearbox = (GearboxSubsystem) chassis.rootSubPart
                .findOwnSubsystem("subsystem.machine_max.gearbox");
        helper.assertTrue(gearbox != null, "ae86 车架应装有变速箱");
        if (gearbox == null) return;
        helper.assertTrue(gearbox.isActive(), "新造的车架必须让变速箱处于有效状态");
        AtomicReference<MechPower> pushed = new AtomicReference<>(MechPower.ZERO);
        gearbox.getMechPowerTargets().put("probe", new IMechPowerConsumer() {
            @Override
            public String getName() {
                return "probe";
            }

            @Override
            public void onMechPowerReceived(String producerName, MechPower power) {
                pushed.set(power);
            }

            @Override
            public float getFeedbackSpeed() {
                return 0f;
            }

            @Override
            public void setFeedbackSpeed(float speed) {
            }
        });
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
            gearbox.onMechPowerReceived("probe", new MechPower(1000f, 100f));
            helper.assertFalse(gearbox.isPowerPathConnected("probe"), "空挡不得报告动力通路连通");
            gearbox.onPrePhysicsTick();
            helper.assertTrue(pushed.get().isEmpty(), "空挡必须推送空功率；实际 " + pushed.get());

            gearbox.setCurrentGear(engagedIndex);
            helper.assertTrue(gearbox.isPowerPathConnected("probe"), "挂回前进挡后动力通路应连通");
            gearbox.onPrePhysicsTick();
            MechPower engaged = pushed.get();
            helper.assertFalse(engaged.isEmpty(), "挂上挡后必须推送实际功率");
            float expectedSpeed = 100f / (float) gearbox.gearRatios[engagedIndex];
            helper.assertTrue(Math.abs(engaged.speed() - expectedSpeed) < 1e-4,
                    "输出轴转速应为输入转速除以比率；期望 " + expectedSpeed + "，实际 " + engaged.speed());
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
     * 离合器读数：{@code clutch} 是接合量（1 接合、0 分离），与 {@code clutch_outputs} 频道的值同源同向。
     * <p>
     * 用桑塔纳车壳：它是第一方内容里唯一配置了 {@code clutch_outputs} 的变速箱，因此这里把直读与
     * 频道两条路径放在一起核对，避免同一套语义在读数与频道上出现两个方向。
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void gearboxClutchReadsEngagement(GameTestHelper helper) {
        RegularPart hull = createPart(helper, "santana_hull");
        GearboxSubsystem gearbox = findSubsystem(hull, GearboxSubsystem.class);
        helper.assertTrue(gearbox != null, "桑塔纳车壳应装有变速箱");
        if (gearbox == null) return;
        var molang = new MechMolangContext(hull);
        // 首跳表平时由装配体在 onAttach 与结构变化时重建；独立零件没有装配体，这里手工走一次
        // 生产入口，否则按名投递在空表上直接返回 PASS、什么也不写。
        gearbox.setTargetFromNames();
        gearbox.setClutched(true);
        helper.assertTrue(gearbox.getPresentationValue("clutch") == 1.0,
                "接合时应读出 1；实际 " + gearbox.getPresentationValue("clutch"));
        gearbox.onTick();
        helper.assertTrue(molang.localGet("clutch_engaged") == 1.0,
                "接合时频道应发 1；实际 " + molang.localGet("clutch_engaged"));
        gearbox.setClutched(false);
        helper.assertTrue(gearbox.hasPresentationValue("clutch") && gearbox.getPresentationValue("clutch") == 0.0,
                "分离是合法的零读数；实际 " + gearbox.getPresentationValue("clutch"));
        gearbox.onTick();
        helper.assertTrue(molang.localGet("clutch_engaged") == 0.0,
                "分离时频道应发 0；实际 " + molang.localGet("clutch_engaged"));
        hull.discardUnattached();
        helper.succeed();
    }

    /**
     * 座位读数：{@code occupied} 为 1/0，空座是合法的零读数而不是缺样本。
     * <p>
     * 这里固定的是空座的「零 / 缺样本」区别。占用位的写入与跨端同步走座位登入、换座和下车路径，
     * 由座位 GameTest 覆盖；独立零件没有代理实体，不在本用例里伪造乘员身份。
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void seatOccupiedReadsBoardingState(GameTestHelper helper) {
        RegularPart seatPart = createPart(helper, "ae86_seat");
        SeatSubsystem seat = findSubsystem(seatPart, SeatSubsystem.class);
        helper.assertTrue(seat != null, "ae86 座位零件应装有座位子系统");
        if (seat == null) return;
        helper.assertTrue(seat.hasPresentationValue("occupied") && seat.getPresentationValue("occupied") == 0.0,
                "空座应读到 0，且仍是有效读数");
        seatPart.discardUnattached();
        helper.succeed();
    }

    /**
     * 锁扣读数：{@code coupled} 未锁上时读到 0，且仍是有效读数。
     * <p>
     * 锁上要两个零件在物理世界里配对，独立零件造不出来；这里固定的是「未耦合不是缺样本」。
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void couplerReadsLatchState(GameTestHelper helper) {
        RegularPart hull = createPart(helper, "van_hull");
        CouplerSubsystem coupler = findSubsystem(hull, CouplerSubsystem.class);
        helper.assertTrue(coupler != null, "面包车车壳应装有锁扣子系统");
        if (coupler == null) return;
        helper.assertTrue(coupler.hasPresentationValue("coupled") && coupler.getPresentationValue("coupled") == 0.0,
                "未锁上时应读到 0，且仍是有效读数");
        hull.discardUnattached();
        helper.succeed();
    }

    /**
     * 武器侧两项读数：发射器的 {@code ready} 与再生弹药架的 {@code ammo} / {@code regen_progress}。
     * <p>
     * {@code ready} 读的是 {@code onTick} 定下的那一位快照，与火控轮射挑管同源；空膛时是 0 而不是缺样本。
     * 弹药架的 {@code ammo} 读同步库存，服务端因此与运行态恒等。换装状态不进词表，本用例顺带固定
     * 这一点：它要摸本管逐 tick 变动的弹药状态，只在业务线程读。
     */
    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void weaponReadingsFollowTheirOwnSnapshots(GameTestHelper helper) {
        RegularPart turret = createPart(helper, "2s38:2s38_turret");
        LauncherSubsystem launcher = findSubsystem(turret, LauncherSubsystem.class);
        RegenAmmoRackSubsystem rack = findSubsystem(turret, RegenAmmoRackSubsystem.class);
        helper.assertTrue(launcher != null && rack != null, "2S38 炮塔应装有发射器与再生弹药架");
        if (launcher == null || rack == null) return;
        launcher.onTick();
        helper.assertTrue(launcher.hasPresentationValue("ready") && launcher.getPresentationValue("ready") == 0.0,
                "空膛时 ready 应读到 0，且仍是有效读数");
        helper.assertFalse(launcher.hasPresentationValue("swapping"), "换装状态不进 subsystem_value");
        helper.assertTrue(rack.getPresentationValue("ammo") == rack.getAmmoCount(),
                "ammo 读数应与服务端库存一致；实际 " + rack.getPresentationValue("ammo")
                        + " / " + rack.getAmmoCount());
        helper.assertTrue(rack.hasPresentationValue("regen_progress") && rack.getPresentationValue("regen_progress") == 0.0,
                "没有再生动作时进度应为 0；实际 " + rack.getPresentationValue("regen_progress"));
        turret.discardUnattached();
        helper.succeed();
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
        controller.getSignalChannel(inputChannel).put(clientSeat, fullThrottleIntent);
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
