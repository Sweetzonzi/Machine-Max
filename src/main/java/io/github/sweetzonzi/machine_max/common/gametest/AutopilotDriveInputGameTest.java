package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreference;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CarControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.EngineSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.GearboxSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.MotorSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * 驾驶输入契约的 GameTest（计划文档 §2.2 与验收项 T11、T12）。
 *
 * <p>席位空着时车控按“能被驾驶”的形态工作：纵向两格直接是踏板，负油门是倒车请求，方向由车控自己推断；
 * 车型的 {@code manual_gear_shift} 不参与决定。这里用独立零件把这三条钉住——不放玩家、不装配体，
 * 只推车控的物理步，读它发给变速箱与动力源的东西。</p>
 *
 * <p>车辆是否真的开出去不在这里判：独立零件没有整车动力链，轮端不在同一个装配体里。
 * 本类固定的是“谁给方向、油门送多深”这一层，实机行驶由 T7 与 T12 的实机部分覆盖。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class AutopilotDriveInputGameTest {
    private static final int TIMEOUT = 400;

    /**
     * T11：无人驾驶停在原地给负油门，挡位落到倒挡索引，油门保持为负，发动机拿到的是幅值。
     * <p>
     * 三个量一起看才说明白方向归谁：挡位说明车控把它当成倒车请求，油门为负说明没被裁剪，
     * 发动机收到的是正数说明行进方向由变速箱的负比率持有，不是靠给发动机送负油门表达的——
     * 发动机收负值只会被夹成怠速，倒不了。
     * 顺带固定 T12 的换挡权：没有驾驶者时车控一律自动换挡，不看车型自己是手动挡还是自动挡。
     */
    @GameTest(template = "part_foundation", batch = "mmAutopilot", timeoutTicks = TIMEOUT)
    public static void autonomousReverseEngagesReverseGear(GameTestHelper helper) {
        RegularPart chassis = createPart(helper, "ae86_chassis");
        CarControllerSubsystem controller = findSubsystem(chassis, CarControllerSubsystem.class);
        GearboxSubsystem gearbox = findSubsystem(chassis, GearboxSubsystem.class);
        EngineSubsystem engine = findSubsystem(chassis, EngineSubsystem.class);
        helper.assertTrue(controller != null && gearbox != null && engine != null,
                "ae86 车架应装有车控、变速箱与发动机");
        if (controller == null || gearbox == null || engine == null) return;
        helper.assertTrue(gearbox.minNegativeGear >= 0, "ae86 变速箱应有倒挡位置");
        bindActuators(controller);

        var done = new CompletableFuture<Void>();
        submitControlSteps(chassis, () -> {
            helper.assertFalse(ControlPreference.hasHumanDriver(controller), "没有乘员时不应识别出人类驾驶者");
            helper.assertTrue(ControlPreference.shouldRawThrottleBrake(controller),
                    "无人驾驶必须按踏板形状解释纵向两格");
            helper.assertTrue(ControlPreference.shouldAutoSwitchGear(controller),
                    "无人驾驶必须自己换挡：没有驾驶者去拨挡");
            // 停车给负油门：这一份形状只有 AI 驾驶线会给，玩家侧那两条线在分离模式下只写非负值。
            controller.moveInput = new byte[]{0, 0, -100, 0, 0, 0};
            controller.moveInputConflict = new byte[6];
            for (int i = 0; i < 40; i++) controller.onPrePhysicsTick();
            helper.assertTrue(gearbox.getCurrentGear() == gearbox.minNegativeGear,
                    "停车给负油门应把挡位换到倒挡索引；实际 " + gearbox.getCurrentGear()
                            + "，倒挡索引 " + gearbox.minNegativeGear);
            helper.assertTrue(controller.actualThrottle < -0.9f,
                    "负油门不应被裁掉；实际 " + controller.actualThrottle);
            Object engineThrottle = engine.getSignalChannel("car_control", SignalPins.THROTTLE).get(controller);
            helper.assertTrue(engineThrottle instanceof Float value && Math.abs(value - 1f) < 0.01f,
                    "发动机应收到油门幅值而不是负值；实际 " + engineThrottle);
        }, done);

        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(done.isDone(), "等待车控物理步完成");
                    join(done, helper);
                })
                .thenExecute(chassis::discardUnattached)
                .thenSucceed();
    }

    /**
     * T11 的另一半：正向滚动时给负油门，油门在本拍被裁成 0，动力源拿不到加速量。
     * <p>
     * 不裁的话这一份负油门会变成同向动力（发动机收幅值）或反向驱动（电动机收带符号的值），
     * 两者都不是“正向滚动时要求反向”该有的一拍。
     * 减速交给制动格，不由负油门承担。
     */
    @GameTest(template = "part_foundation", batch = "mmAutopilot", timeoutTicks = TIMEOUT)
    public static void forwardRollingReverseThrottleIsClipped(GameTestHelper helper) {
        RegularPart chassis = createPart(helper, "ae86_chassis");
        CarControllerSubsystem controller = findSubsystem(chassis, CarControllerSubsystem.class);
        GearboxSubsystem gearbox = findSubsystem(chassis, GearboxSubsystem.class);
        EngineSubsystem engine = findSubsystem(chassis, EngineSubsystem.class);
        helper.assertTrue(controller != null && gearbox != null && engine != null,
                "ae86 车架应装有车控、变速箱与发动机");
        if (controller == null || gearbox == null || engine == null) return;
        bindActuators(controller);

        var done = new CompletableFuture<Void>();
        submitControlSteps(chassis, () -> {
            // 局部 z 为负 = 车身前进；车速在本步开头读，因此这一拍的方向是前进。
            chassis.rootSubPart.setLinearVelocity(new Vector3f(0f, 0f, -12f));
            controller.moveInput = new byte[]{0, 0, -100, 0, 0, 0};
            controller.moveInputConflict = new byte[6];
            controller.onPrePhysicsTick();
            helper.assertTrue(controller.speed > 1f, "夹具应让车身处于前进状态；实际车速 " + controller.speed);
            helper.assertTrue(Math.abs(controller.actualThrottle) < 0.01f,
                    "正向滚动时负油门应被裁成 0；实际 " + controller.actualThrottle);
            helper.assertTrue(gearbox.gearRatios[gearbox.getCurrentGear()] > 0,
                    "被裁掉的负油门不得把挡位带到倒挡；实际比率 "
                            + gearbox.gearRatios[gearbox.getCurrentGear()]);
            Object engineThrottle = engine.getSignalChannel("car_control", SignalPins.THROTTLE).get(controller);
            helper.assertTrue(engineThrottle instanceof Float value && Math.abs(value) < 0.01f,
                    "发动机不应收到加速量；实际 " + engineThrottle);
        }, done);

        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(done.isDone(), "等待车控物理步完成");
                    join(done, helper);
                })
                .thenExecute(chassis::discardUnattached)
                .thenSucceed();
    }

    /**
     * 电动机收带符号的油门：倒车方向由它自己持有，不靠变速箱。
     * <p>
     * 两种动力源的符号口径不同，这一条钉住电机那一半：发动机只能正转，方向由变速箱的负比率给出；
     * 电动机可以反转，负油门必须原样送到电机槽。纯电车型常常没有倒挡位、甚至没有变速箱，
     * 符号是那条动力链上唯一能表达倒车的东西。夹具用 mini_ev——它只有电机与传动，连变速箱都没有，
     * 因此这一拍里除了电机之外没有任何一级可能承担方向。
     */
    @GameTest(template = "part_foundation", batch = "mmAutopilot", timeoutTicks = TIMEOUT)
    public static void autonomousMotorTakesThrottleSign(GameTestHelper helper) {
        RegularPart hull = createPart(helper, "mini_ev_hull");
        CarControllerSubsystem controller = findSubsystem(hull, CarControllerSubsystem.class);
        MotorSubsystem motor = findSubsystem(hull, MotorSubsystem.class);
        helper.assertTrue(controller != null && motor != null, "mini_ev 车壳应装有车控与电动机");
        if (controller == null || motor == null) return;
        bindActuators(controller);

        var done = new CompletableFuture<Void>();
        submitControlSteps(hull, () -> {
            controller.moveInput = new byte[]{0, 0, -100, 0, 0, 0};
            controller.moveInputConflict = new byte[6];
            for (int i = 0; i < 10; i++) controller.onPrePhysicsTick();
            helper.assertTrue(controller.actualThrottle < -0.9f, "负油门不应被裁掉；实际 " + controller.actualThrottle);
            Object motorThrottle = motor.getSignalChannel("car_control", SignalPins.THROTTLE).get(controller);
            helper.assertTrue(motorThrottle instanceof Float value && Math.abs(value + 1f) < 0.01f,
                    "电动机应收到带符号的油门，即 -1 而不是幅值；实际 " + motorThrottle);
        }, done);

        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(done.isDone(), "等待车控物理步完成");
                    join(done, helper);
                })
                .thenExecute(hull::discardUnattached)
                .thenSucceed();
    }

    /** 按内容 id 造一个独立零件；不走装配体，因此没有任何东西会自动推进它的 tick。 */
    private static RegularPart createPart(GameTestHelper helper, String name) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, name);
        var type = PartDefinitions.regular(false).get(id);
        return PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
    }

    /**
     * 让独立零件上的车控发现自己的执行器。
     * <p>
     * 首跳表平时由装配体在入世与结构变化时重建，执行器发现挂在同一个结构变化回调上；独立零件没有装配体，
     * 因此手工走一次这两条生产入口：先建名字表，再触发结构变化把发动机、电机与变速箱绑上。
     * 先建名字表这一步不能省——发现是按名字查终端的，表是空的时候它什么也不找到，且不会报错。
     */
    private static void bindActuators(CarControllerSubsystem controller) {
        controller.setTargetFromNames();
        controller.onVehicleStructureChanged();
    }

    /** 在全部子零件里按类型找第一个子系统：这些类型可能挂在炮管一类的子零件上，不在根子零件。 */
    private static <T extends AbstractSubsystem> T findSubsystem(RegularPart part, Class<T> type) {
        for (var subPart : part.subParts.values()) {
            for (var candidate : subPart.ownSubsystems()) {
                if (type.isInstance(candidate)) return type.cast(candidate);
            }
        }
        return null;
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
