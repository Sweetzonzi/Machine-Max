package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Quaternion;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.molang.MechMolangContext;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CarControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.EngineSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehiclePlacementService;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CarControlFeedbackGameTest {
    private static final int TIMEOUT = 600;

    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void ae86PublishesCabinFeedback(GameTestHelper helper) {
        checkCabinFeedback(helper, "ae86");
    }

    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void ae86atPublishesCabinFeedback(GameTestHelper helper) {
        checkCabinFeedback(helper, "ae86at");
    }

    private static void checkCabinFeedback(GameTestHelper helper, String name) {
        var template = MMDynamicRes.TEMPLATES.get(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, name));
        if (template == null) { helper.fail("Missing template: " + name); return; }
        var anchor = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(4, 2, 4)));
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
                        && driver.getSubPart().getEntity() != null, "Wait for active vehicle and driver seat"))
                .thenExecute(() -> {
                    var player = helper.makeMockPlayer(GameType.SURVIVAL);
                    player.setPos(anchor.x, anchor.y, anchor.z);
                    driver.setPassenger(player);
                    helper.assertTrue(player.getVehicle() == driver.getSubPart().getEntity(), "Driver must be seated");
                    driver.setMoveInputSignal(new byte[]{0, 0, 100, 0, -60, 0}, new byte[6]);
                })
                .thenWaitUntil(() -> {
                    double globalThrottle = molang.globalGet("throttle");
                    double localThrottle = molang.localGet("throttle");
                    helper.assertTrue(Math.abs(globalThrottle - 1.0) < 0.02 && Math.abs(localThrottle - 1.0) < 0.02,
                            "Expected full throttle; got global=" + globalThrottle + ", local=" + localThrottle
                                    + ", controller=" + controller.actualThrottle
                                    + ", buses=" + vehicle.getSubsystemController().getSignalStorage().get("throttle")
                                    + "/" + part.getSignalStorage().get("throttle")
                                    + ", loaded=" + vehicle.inLoadedChunk + ", active=" + controller.isActive());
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
     * 三项一并归零、未知字段与别的零件都读不到。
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

        var disabledDone = new CompletableFuture<Void>();
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(drivingDone.isDone(), "等待车控物理步完成");
                    join(drivingDone, helper);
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
                    }, disabledDone);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(disabledDone.isDone(), "等待停用后的物理步完成");
                    join(disabledDone, helper);
                })
                .thenExecute(() -> {
                    // 引擎转速是已有同步值的原样读数：未驱动的独立零件停在构造时的怠速上。
                    helper.assertTrue(engine.hasPresentationValue("angular_speed_rad_s")
                                    && engine.getPresentationValue("angular_speed_rad_s") > 0.0,
                            "引擎转速应有读数；实际 " + engine.getPresentationValue("angular_speed_rad_s"));
                    chassis.discardUnattached();
                    hull.discardUnattached();
                })
                .thenSucceed();
    }

    /** 按内容 id 造一个独立零件；不走装配体，因此没有任何东西会自动推进它的 tick。 */
    private static RegularPart createPart(GameTestHelper helper, String name) {
        var type = PartDefinitions.regular(false)
                .get(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, name));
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
