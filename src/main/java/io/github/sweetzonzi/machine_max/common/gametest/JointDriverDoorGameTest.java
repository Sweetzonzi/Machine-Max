package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonParser;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.JointDriverSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.JointDriverSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.JointDriverSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehiclePlacementService;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** 校验随包整车的开门片段、驱动轴和单向限位。检查马达指令与关节顺序，避开锁扣受力与刚体跟踪时延。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class JointDriverDoorGameTest {
    private static final int TIMEOUT = 600;

    @GameTest(template = "vehicle_platform", batch = "mmHinges", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void santanaDoors(GameTestHelper helper) {
        check(helper, "santana", List.of("left_front", "right_front", "left_back", "right_back"));
    }

    @GameTest(template = "vehicle_platform", batch = "mmHinges", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void kluoDoors(GameTestHelper helper) {
        check(helper, "kluo", List.of("left_front", "right_front"));
    }

    @GameTest(template = "vehicle_platform", batch = "mmHinges", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void wineFoxDoors(GameTestHelper helper) {
        check(helper, "wine_fox", List.of("left_front", "right_front"));
    }

    @GameTest(template = "vehicle_platform", batch = "mmHinges", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void vanDoors(GameTestHelper helper) {
        check(helper, "van", List.of("left_front", "right_front", "left_back", "right_back"));
    }

    /**
     * 主线程装车并播放各门的开门片段，物理线程检查开位和滑门的驱动目标。
     *
     * @param helper 当前测试场景
     * @param name 整车模板名
     * @param doors 车门的动画和执行器名称前缀
     */
    private static void check(GameTestHelper helper, String name, List<String> doors) {
        var template = MMDynamicRes.TEMPLATES.get(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, name));
        var anchor = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(7, 2, 7))).add(0, 0.5, 0);
        var vehicle = new VehiclePlacementService(helper.getLevel(), template)
                .instantiateAndAdd(PartRestoreMode.FULL_STATE, anchor, new Quaternion(), true);
        if (vehicle == null) {
            helper.fail("无法放置整车 " + name);
            return;
        }
        helper.runAtTickTime(TIMEOUT, () -> {
            if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle, false);
        });
        var done = new CompletableFuture<Void>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && vehicle.getActorEntity() != null && !vehicle.isWaitingForTerrain(), "等待整车和物理地形就绪 " + name))
                .thenExecute(() -> {
                    List<JointDriverSubsystem> drivers = new ArrayList<>();
                    var clips = new HashMap<AdvancedConnector, AnimInstance>();
                    for (String door : doors) {
                        String id = "subsystem.machine_max." + door + "_door_driver";
                        var driver = vehicle.getSubsystemController().getAllSubsystems().stream()
                                .filter(JointDriverSubsystem.class::isInstance).map(JointDriverSubsystem.class::cast)
                                .filter(d -> d.name.equals(id)).findFirst().orElseThrow();
                        var hull = driver.getSubPart().part;
                        var clip = new AnimInstance(hull, hull.getAnimController().getOriginAnimations()
                                .getAnimation(door + "_door_open"));
                        clip.setInTransitionTime(name.equals("van") && door.equals("left_back") ? 2f : 0f);
                        clip.setSpeed(0f);
                        clip.enter();
                        clips.put(driver.connector, clip);
                        drivers.add(driver);
                    }
                    // 只打开第一扇门的锁扣。相邻车门仍有平行边，不能影响这条独立的 IK 链。
                    var hinge = drivers.getFirst().connector;
                    var latch = vehicle.getTopology().edgesConnecting(vehicle.partMap.get(hinge.subPart.part.uuid),
                                    vehicle.partMap.get(hinge.attachedConnector.subPart.part.uuid))
                            .stream().filter(pair -> pair.getFirst() != hinge).toList();
                    helper.assertTrue(latch.size() == 1, "第一扇门应有一条与铰链并行的锁扣边 " + name);
                    vehicle.detachConnections(latch, java.util.Map.of());
                    var slidingDoor = name.equals("van") ? drivers.stream()
                            .filter(d -> d.name.contains(".left_back_door_")).findFirst().orElseThrow() : null;
                    var slider = slidingDoor == null ? null : sliderWithFeedforward(slidingDoor);
                    // 解除地形等待的刚体钉住在 PRE 阶段执行，排在它之后检查驱动出力。
                    drivers.getFirst().getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
                        try {
                            drivers.getFirst().getSubPart().part.onPrePhysicsTick();
                            var ik = vehicle.getSubsystemController().ik();
                            var tip = new org.joml.Vector3f(0, 0, 1);
                            var chain = ik.bindPosition(hinge, hinge.attachedConnector.subPart, tip);
                            if (chain == null || !chain.isValid()) {
                                throw new AssertionError("解锁的门应能沿唯一铰链绑定 IK " + name);
                            }
                            var locked = drivers.get(1).connector;
                            if (ik.bindPosition(locked, locked.attachedConnector.subPart, tip) != null) {
                                throw new AssertionError("有锁扣闭环的门应拒绝绑定 IK " + name);
                            }
                            if (slider != null) {
                                slidingDoor.setActive(false);
                                slidingDoor.onPostAnimationPhysicsTick();
                                checkServoLead(slider, clips.get(slider.connector));
                                slidingDoor.setActive(true);
                            }
                            for (var driver : drivers) assertOpenTarget(name, driver);
                            if (slider != null) checkFeedforward(slider);
                            done.complete(null);
                        } catch (RuntimeException | Error error) {
                            done.completeExceptionally(error);
                        }
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待开门目标 " + name))
                .thenExecute(() -> {
                    ObjectManager.removeVehicle(vehicle, false);
                    done.join();
                }).thenSucceed();
    }

    /**
     * 主线程为滑门构造独立测试型号。安装属性持有定义，构造后即可清理登记。
     *
     * @param door 实车滑门的驱动器
     * @return 共用滑门挂点、仅用于原驱动释放后的前馈试验的执行器
     */
    private static JointDriverSubsystem sliderWithFeedforward(JointDriverSubsystem door) {
        var id = ResourceLocation.parse("machine_max_test:slider_feedforward");
        var definition = JointDriverSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"linear":{"max_force":1,"max_speed":0.8,"max_feedforward":20},"axes":{"Y":{},"Z":{"spring":true}}}
                """)).getOrThrow();
        if (MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.putIfAbsent(id, definition) != null) {
            throw new AssertionError("试验型号冲突 " + id);
        }
        try {
            return new JointDriverSubsystemAttr(id, door.attr.controlledConnector)
                    .createSubsystem(door.getOwner(), "slider_feedforward");
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(id, definition);
        }
    }

    /**
     * 物理线程检查本步仅接收一次负载，接管前、释放后和锁定轴上都不能施力。
     *
     * @param driver 原滑门驱动已释放的测试执行器
     */
    private static void checkFeedforward(JointDriverSubsystem driver) {
        var joint = driver.connector.joint;
        var body = joint.getBodyB();
        var before = body.totalAppliedForce(null);
        if (joint.get(MotorParam.LowerLimit, 1) != joint.get(MotorParam.UpperLimit, 1)) {
            throw new AssertionError("滑门的平动 Y 轴应锁定");
        }
        var basis = joint.calculatedBasisA(null);
        var direction = basis.mult(Vector3f.UNIT_Z, new Vector3f());
        // X 未声明，Y 已声明但锁定，只有 Z 应收到限幅后的力。
        var force = basis.mult(new Vector3f(100, 100, 100), new Vector3f());
        driver.applyFeedforward(joint, force, Vector3f.ZERO);
        if (!body.totalAppliedForce(null).equals(before)) throw new AssertionError("接管前不应施力");
        driver.onPostAnimationPhysicsTick();
        driver.applyFeedforward(joint, force, Vector3f.ZERO);
        driver.applyFeedforward(joint, force, Vector3f.ZERO);
        var delta = body.totalAppliedForce(null).subtractLocal(before);
        if (!(delta.distance(direction.mult(20f)) < 1e-3f)) {
            throw new AssertionError("滑门应只接收一次 20 N 前馈，实际 " + delta
                    + "，刚体平动系数 " + body.getLinearFactor(null));
        }
        driver.onPostAnimationPhysicsTick();
        driver.setActive(false);
        driver.onPostAnimationPhysicsTick();
        driver.applyFeedforward(joint, force, Vector3f.ZERO);
        if (!body.totalAppliedForce(null).subtractLocal(before).equals(delta)) {
            throw new AssertionError("释放后的滑门仍在接收前馈");
        }
    }

    /**
     * 物理线程改变滑门片段的混合权重，检查伺服提前量只作用于电机。
     * 释放并重接时相邻样本间断，第一步只能使用新姿态。
     *
     * @param driver 已释放的滑门试验驱动器
     * @param clip 从关闭位置平移到开位的常量片段
     */
    private static void checkServoLead(JointDriverSubsystem driver, AnimInstance clip) {
        var joint = driver.connector.joint;
        var physics = driver.getPhysicsLevel();
        float erp = physics.getWorld().getSolverInfo().jointErp();
        var hull = driver.getSubPart().part;
        // 滑门沿 Z 平移一米，两秒混合产生 0.5 m/s 的目标速度，低于伺服速限。
        for (int i = 0; i < 3; i++) {
            if (i == 2) {
                driver.setActive(false);
                driver.onPostAnimationPhysicsTick();
                driver.setActive(true);
            }
            hull.onPrePhysicsTick();
            float weight = clip.getCurrentWeight();
            float previous = driver.connector.animationTarget(2);
            if (Float.isNaN(previous) != (i != 1)) throw new AssertionError("滑门目标历史与接管状态不一致");
            driver.onPostAnimationPhysicsTick();
            float target = driver.connector.animationTarget(2);
            float servo = joint.get(MotorParam.ServoTarget, 2);
            float spring = joint.get(MotorParam.Equilibrium, 2);
            float reached = Float.isNaN(previous) ? servo : previous + erp * (servo - previous);
            if (!(weight > 0f && weight < 1f && (i != 1 || previous > target)
                    && Math.abs(target + weight) < 1e-5f && Math.abs(spring - target) < 1e-5f
                    && Math.abs(reached - target) < 1e-5f)) {
                throw new AssertionError("滑门速度前馈异常，权重 " + weight + " 目标 " + target
                        + " 前一目标 " + previous + " 弹簧 " + spring + " 伺服 " + servo);
            }
        }
        driver.setActive(false);
        driver.onPostAnimationPhysicsTick();
        driver.setActive(true);
        // 完成混合，供随包驱动检查全开位置。
        for (int step = 0; step < clip.getInTransitionTick() && clip.isInTransition(); step++) clip.stepWeight();
        hull.onPrePhysicsTick();
    }

    private static void assertOpenTarget(String name, JointDriverSubsystem driver) {
        var joint = driver.connector.joint;
        if (name.equals("van") && driver.name.contains("_back_door_")) {
            driver.onPostAnimationPhysicsTick();
            float target = joint.get(MotorParam.ServoTarget, 2);
            if (!joint.isServoEnabled(2) || !(Math.abs(target + 1f) < 1e-5f)) {
                throw new AssertionError(driver.name + " 滑门 Z 目标应为 -1 m，实际 " + target);
            }
            driver.setActive(false);
            driver.onPostAnimationPhysicsTick();
            if (joint.isServoEnabled(2)) {
                throw new AssertionError(driver.name + " 滑门释放时应关闭平动伺服");
            }
            return;
        }
        driver.onPostAnimationPhysicsTick();
        if (joint.getRotationOrder() != RotationOrder.XYZ || !joint.checkRotationOrder()) {
            throw new AssertionError(driver.name + " 旋转驱动应默认使用 XYZ");
        }
        boolean left = driver.name.contains(".left_");
        double open = joint.get(left ? MotorParam.UpperLimit : MotorParam.LowerLimit, 4);
        double target = joint.get(MotorParam.ServoTarget, 4);
        if (!joint.isServoEnabled(4) || !(Math.abs(open) > 0.01 && Math.abs(target - open) < 1e-5)) {
            throw new AssertionError(name + " " + driver.name + " 应到达开位 " + Math.toDegrees(open)
                    + "°，实际目标 " + Math.toDegrees(target) + "°");
        }
    }
}
