package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.math.Quaternion;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.JointDriverSubsystem;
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
                        && vehicle.getActorEntity() != null, "等待整车入世 " + name))
                .thenExecute(() -> {
                    List<JointDriverSubsystem> drivers = new ArrayList<>();
                    for (String door : doors) {
                        String id = "subsystem.machine_max." + door + "_door_driver";
                        var driver = vehicle.getSubsystemController().getAllSubsystems().stream()
                                .filter(JointDriverSubsystem.class::isInstance).map(JointDriverSubsystem.class::cast)
                                .filter(d -> d.name.equals(id)).findFirst().orElseThrow();
                        var hull = driver.getSubPart().part;
                        var clip = new AnimInstance(hull, hull.getAnimController().getOriginAnimations()
                                .getAnimation(door + "_door_open"));
                        clip.setInTransitionTime(0f);
                        clip.setSpeed(0f);
                        clip.enter();
                        drivers.add(driver);
                    }
                    // 与 enter 同队列，在一个物理步内完成姿态混合和开位目标检查。
                    drivers.getFirst().getPhysicsLevel().submitImmediateTask(PPhase.ALL, () -> {
                        try {
                            drivers.getFirst().getSubPart().part.onPrePhysicsTick();
                            for (var driver : drivers) assertOpenTarget(name, driver);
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
