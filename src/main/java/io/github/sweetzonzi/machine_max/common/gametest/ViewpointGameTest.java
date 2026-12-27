package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.control.view.ViewMath;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.RotationSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.CameraSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SightSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.WeaponControllerSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CameraSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SeatSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.visual.HudLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import jme3utilities.math.MyMath;
import jme3utilities.math.MyQuaternion;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 真实服务端验证可转镜头约束、观察角与 WC 多执行器握手；原生读取和目标写入安排在物理线程。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ViewpointGameTest {
    private static final ResourceLocation CAMERA_PROBE_DEF = ResourceLocation.parse("machine_max:test_camera_view");
    private static final Vec3 CAMERA_TARGET = new Vec3(0, 0, -1000);

    /** 合并自 CameraViewGameTest：验证双稳/单稳/无稳约束、转速预算、行程限位与目标圈前导。 */
    @GameTest(template = "part_foundation", batch = "mmViewpoints", timeoutTicks = 100)
    public static void cameraStabilizationLimitsAndReticle(GameTestHelper helper) {
        // 1. 双稳读取挂点后保持世界方向且采样只读（步进 4° 在 90°/s * 0.05s = 4.5°/tick 转速预算内）
        var cam = probeCamera(true, true);
        cam.enterView(CAMERA_TARGET);
        for (double yaw : new double[]{4, 8, 12, 8, 4, 0, -4, -8, -12, -8, -4, 0}) {
            cam.updateView(.05f);
            cam.publishMount(ViewMath.lookRotation(deg(0, yaw)));
            Vec2 committed = cam.getViewAngles();
            for (float partial : new float[]{1, .25f, .75f, .5f, 1}) {
                assertNear(helper, 0, cam.samplePose(partial).forward().distanceTo(CAMERA_TARGET.normalize()), 2e-6);
            }
            helper.assertTrue(committed.equals(cam.getViewAngles()), "采样不能推进观察角");
        }
        // 2. 补偿超速预算时仅漂移超出部分并逐刻追回
        cam = probeCamera(true, true);
        cam.enterView(CAMERA_TARGET);
        cam.updateView(.05f);
        cam.publishMount(ViewMath.lookRotation(deg(0, 10)));
        assertYaw(helper, 5.5, cam.samplePose(1));
        assertYaw(helper, 2.75, cam.samplePose(.5f));
        for (double expected : new double[]{1, 0, 0}) {
            cam.updateView(.05f);
            cam.publishMount(ViewMath.lookRotation(deg(0, 10)));
            assertYaw(helper, expected, cam.samplePose(1));
        }
        // 3. 行程限位与反向输入无隐性积压
        cam = probeCamera(true, true);
        cam.enterView(CAMERA_TARGET);
        for (int i = 0; i < 8; i++) {
            cam.updateView(.05f);
            cam.publishMount(ViewMath.lookRotation(deg(0, 20)));
        }
        assertYaw(helper, 5, cam.samplePose(1));
        cam.turnView(deg(0, -100));
        cam.turnView(deg(0, 2));
        cam.updateView(.05f);
        assertYaw(helper, 7, cam.samplePose(1));
        // 4. 双稳输入与水平线与自由观察一致
        cam = probeCamera(true, true);
        cam.publishMount(new Quaternion().fromAngleNormalAxis((float) Math.toRadians(30), Vector3f.UNIT_Z));
        cam.enterView(CAMERA_TARGET);
        Vec2 input = deg(1, 2);
        cam.turnView(input);
        AimPose freeExpected = ViewMath.free(ViewMath.advanceFree(CAMERA_TARGET, Vec3.ZERO, input), Vec3.ZERO).pose();
        AimPose freeActual = cam.samplePose(1);
        assertNear(helper, 0, freeExpected.forward().distanceTo(freeActual.forward()), 2e-6);
        assertNear(helper, 0, MyQuaternion.rotate(freeExpected.rotation(), Vector3f.UNIT_Y, null)
                .distance(MyQuaternion.rotate(freeActual.rotation(), Vector3f.UNIT_Y, null)), 2e-6);
        // 5. 无稳轴与单轴稳像相对挂点
        cam = probeCamera(false, false);
        cam.enterView(CAMERA_TARGET);
        cam.turnView(deg(2, 3));
        cam.updateView(.05f);
        Quaternion mount = ViewMath.lookRotation(deg(4, 8));
        cam.publishMount(mount);
        assertNear(helper, 0, ViewMath.follow(mount, deg(2, 3), Vec3.ZERO).pose().forward()
                .distanceTo(cam.samplePose(1).forward()), 2e-6);
        for (boolean yawStable : new boolean[]{true, false}) {
            cam = probeCamera(yawStable, !yawStable);
            cam.enterView(CAMERA_TARGET);
            cam.updateView(.05f);
            cam.publishMount(ViewMath.lookRotation(yawStable ? deg(0, 4) : deg(4, 0)));
            assertNear(helper, 0, cam.samplePose(1).forward().distanceTo(CAMERA_TARGET.normalize()), 2e-6);
        }
        // 6. 四种稳定组合下的目标圈前导与只读帧内采样
        for (boolean yawStable : new boolean[]{true, false}) {
            for (boolean pitchStable : new boolean[]{true, false}) {
                cam = probeCamera(yawStable, pitchStable);
                cam.enterView(CAMERA_TARGET);
                cam.turnView(deg(0, 12));
                assertYaw(helper, 4.5, cam.samplePose(1));
                Vec3 target = cam.sampleViewTarget(1);
                helper.assertTrue(target != null, "有效观察必须提供目标圈位置");
                assertNear(helper, 12, Math.toDegrees(ViewMath.directionAngles(target.normalize()).y), 2e-4);
                cam.publishMount(ViewMath.lookRotation(deg(0, 4)));
                Vec2 committed = cam.getViewAngles();
                for (float partial : new float[]{.25f, .75f, .5f, 1}) {
                    Vec3 point = cam.sampleViewTarget(partial);
                    helper.assertTrue(point != null, "帧内目标采样必须有效");
                    assertNear(helper, yawStable ? 12 : 12 + 4 * partial,
                            Math.toDegrees(ViewMath.directionAngles(point.normalize()).y), 2e-4);
                }
                helper.assertTrue(committed.equals(cam.getViewAngles()), "目标圈采样不能推进实际观察角");
            }
        }
        helper.succeed();
    }

    /**
     * 服务端主线程让两台独立控制器接收同一条非座椅输入，物理线程检查各自采用的指向。
     *
     * @param helper 当前测试世界和断言入口
     */
    @GameTest(template = "part_foundation", batch = "mmViewpoints", timeoutTicks = 100)
    public static void controllersChooseTrackingIndependently(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("k17:k17_turret"));
        RegularPart part = PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
        var host = part.subParts.get("sub_part.machine_max.main");
        var automatic = trackingProbe(host, "automatic", """
                {"track_locked_target":true}
                """);
        var manual = trackingProbe(host, "manual", """
                {"fire_control":{"predict_lead":true}}
                """);
        var entity = EntityType.COW.create(helper.getLevel());
        if (entity == null) throw new AssertionError("目标创建失败");
        entity.setPos(23, 12, 34);
        var lock = EntityTarget.of(entity);
        Vec3 point = new Vec3(10, 5, -90);
        var signal = new AimInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD, false, 0, lock)
                .withFiring(true).withPriority(3);
        helper.assertTrue(signal.target == lock && signal.value == point && signal.viewOnly().target == lock
                && !signal.viewOnly().firing && !signal.viewOnly().origin.fireControl(), "复制输入必须保持锁定与只瞄限制");
        for (var wc : List.of(automatic, manual)) {
            wc.getSignalChannel("crew_gunner_control", SignalPins.AIM_FIRE).put(automatic, signal);
        }
        var simulation = new SubsystemController(helper.getLevel());
        simulation.addSubsystems(List.of(automatic, manual));
        simulation.tick();
        Vec3 sampled = lock.point(1);
        var server = helper.getLevel().getServer();
        var result = physics(automatic, () -> {
            automatic.onPrePhysicsTick();
            manual.onPrePhysicsTick();
            helper.assertTrue(sampled.equals(automatic.getTargetPosition()) && point.equals(manual.getTargetPosition()),
                    "显式开启跟踪的型号采用锁定点，仅开启预测的型号默认保留手动点");
            helper.assertTrue(automatic.isFiring() && manual.isFiring(), "两台控制器保留同一扳机请求");
        }).thenComposeAsync(done -> {
            entity.setPos(35, 12, 26);
            Vec3 moved = lock.point(1);
            manual.getSignalChannel("crew_gunner_control", SignalPins.AIM_FIRE).put(automatic, signal.withFiring(false));
            simulation.tick();
            helper.assertTrue(!manual.isFiring() && automatic.isFiring(), "松开扳机在本游戏刻生效，无需物理确认");
            return physics(automatic, () -> {
                automatic.onPrePhysicsTick();
                manual.onPrePhysicsTick();
                helper.assertTrue(!manual.isFiring() && automatic.isFiring(), "松开扳机后不得沿用已发布的开火请求");
                helper.assertTrue(!sampled.equals(moved) && moved.equals(automatic.getTargetPosition())
                        && point.equals(manual.getTargetPosition()), "同一信号仅让开启跟踪的机构随目标移动");
            });
        }, server).thenComposeAsync(done -> {
            entity.discard();
            manual.getSignalChannel("crew_gunner_control", SignalPins.AIM_FIRE).put(automatic, EmptySignal.INSTANCE);
            simulation.tick();
            return physics(automatic, () -> {
                automatic.onPrePhysicsTick();
                manual.onPrePhysicsTick();
                helper.assertTrue(point.equals(automatic.getTargetPosition()), "目标失效立即恢复原始手瞄点");
                helper.assertTrue(manual.getTargetPosition() == null && !manual.isFiring(), "撤回输入必须释放瞄准和扳机");
            });
        }, server);
        helper.succeedWhen(() -> {
            helper.assertTrue(result.isDone(), "等待两台控制器的物理步");
            try {
                result.join();
            } finally {
                part.discardUnattached();
            }
        });
    }

    /**
     * 主线程从独立的临时型号构建无弹道执行器的控制器，构造结束即解除注册。
     *
     * @param host 所属子零件
     * @param name 探针名称
     * @param json 型号 JSON
     * @return 按型号配置解释目标的控制器
     */
    private static WeaponControllerSubsystem trackingProbe(ISubsystemHost host, String name, String json) {
        return trackingProbe(host, name, json, Map.of());
    }

    /**
     * 主线程建立指定输出接线的临时型号，供实际参考管的测距测试使用。
     *
     * @param host 所属子零件
     * @param name 探针名称
     * @param json 型号 JSON
     * @param outputs 真实执行器的控制接线
     * @return 按型号和接线构造的控制器
     */
    private static WeaponControllerSubsystem trackingProbe(ISubsystemHost host, String name, String json,
                                                          Map<String, List<String>> outputs) {
        var id = ResourceLocation.parse("machine_max:test_tracking_" + name);
        var model = WeaponControllerSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE,
                JsonParser.parseString(json)).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(id, model);
        try {
            var attr = new WeaponControllerSubsystemAttr(id, outputs, Map.of(), HudLayout.EMPTY, HudLayout.EMPTY, HudLayout.EMPTY);
            return new WeaponControllerSubsystem(host, name, attr);
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(id, model);
        }
    }

    /**
     * 主线程验证手瞄测距从参考管的发射点起算，持锁时预测和测距使用各自的点。
     * 物理线程只提供发射器位姿和实际控制权，输入来自非座椅发送者。
     *
     * @param helper 测试世界和断言入口
     */
    @GameTest(template = "part_foundation", batch = "mmViewpoints", timeoutTicks = 120)
    public static void manualRangeUsesReferenceMuzzleWhileLocked(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("k17:k17_turret"));
        RegularPart part = PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
        var main = part.subParts.get("sub_part.machine_max.main");
        var gun = part.subParts.get("sub_part.k17.gun");
        var tube = (LauncherSubsystem) gun.findOwnSubsystem("subsystem.machine_max.main_launcher");
        var rack = (RegenAmmoRackSubsystem) main.findOwnSubsystem("subsystem.machine_max.main_rack");
        var level = helper.getLevel();
        // 在模板石砖地基上方布置射线。先按物理挂点的单精度确定起点，再让射线从石块面中心穿过。
        var start = helper.absolutePos(new BlockPos(2, 8, 4));
        Vec3 muzzle = new Vec3((float) start.getX(), start.getY() + .5, (float) start.getZ());
        Vec3 hit = muzzle.add(.5, 0, -2);
        var wall = BlockPos.containing(hit.add(0, 0, -.5));
        helper.assertTrue(level.getBlockState(BlockPos.containing(muzzle)).isAir(), "测距夹具的发射点必须位于空气中");
        var launcher = new LauncherSubsystem(gun, "range_launcher", tube.attr) {
            @Override
            public Transform getMuzzleWorldTransform() {
                return new Transform(new Vector3f((float) muzzle.x, (float) muzzle.y, (float) muzzle.z), new Quaternion());
            }
        };
        var data = launcher.saveData(new CompoundTag());
        var spec = rack.getDeliverySpec();
        data.put("loaded_belt", spec.freshCopy(spec.length()).save());
        launcher.loadData(data);
        launcher.onTick();
        helper.assertTrue(launcher.isFireReady(), "测距前应已有可用于火控的待发弹");
        String channel = launcher.attr.staticAttribute.getControlInputs().getFirst();
        var controller = trackingProbe(gun, "manual_range", """
                {"track_locked_target":false,"fire_control":{"compensate_drop":true,"predict_lead":true,"max_range":16}}
                """, Map.of(channel, List.of(launcher.getName())));
        controller.getTargets().put(channel, Map.of(launcher.getName(), launcher));
        controller.onAttach();
        helper.assertTrue(controller.getLaunchers().containsKey(launcher), "参考管必须通过控制频道发现");
        var entity = EntityType.COW.create(level);
        if (entity == null) throw new AssertionError("目标创建失败");
        entity.setPos(muzzle.add(5, 0, 0));
        var target = EntityTarget.of(entity);
        var input = new AimInputSignal(muzzle.add(hit.subtract(muzzle).scale(50)), Vec2.ZERO,
                AimTargetState.Mode.WORLD, false, 0, target);
        controller.getSignalChannel("crew_gunner_control", SignalPins.AIM_FIRE).put(controller, input);
        var simulation = new SubsystemController(level);
        simulation.addSubsystems(List.of(launcher, controller));
        simulation.tick();
        var previous = level.getBlockState(wall);
        level.setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
        var result = physics(controller, () -> {
            simulation.prePhysicsTick();
            simulation.postPhysicsTick();
        }).thenApplyAsync(ignored -> {
            simulation.tick();
            return controller.fireControlFrame(controller);
        }, level.getServer());
        helper.succeedWhen(() -> {
            helper.assertTrue(result.isDone(), "等待参考管状态");
            try {
                var frame = result.join();
                helper.assertTrue(frame != null && muzzle.equals(frame.shot().origin()), "火控应采用实际发射点");
                helper.assertTrue(frame.target() != null && frame.target().distanceTo(hit) < 1e-5,
                        "手瞄测距应命中炮口前的近障碍 " + hit + "，实测 " + frame.target() + "，炮口 " + muzzle);
                helper.assertTrue(target.point(1).equals(frame.lockPoint()), "测距不能覆盖独立的锁定预测点");
            } finally {
                level.setBlockAndUpdate(wall, previous);
                part.discardUnattached();
            }
        });
    }

    /**
     * 主线程将火控指令分发到全部握手机构，物理线程校验各轴独立瞄准、空闲锁止与稳像前馈。
     *
     * @param helper 当前测试场景
     */
    @GameTest(template = "part_foundation", batch = "mmViewpoints", timeoutTicks = 200)
    public static void oneControllerDrivesEveryHandshakeAxis(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("k17:k17_turret"));
        RegularPart part = PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
        var main = part.subParts.get("sub_part.machine_max.main");
        var original = (WeaponControllerSubsystem) main.findOwnSubsystem("subsystem.machine_max.main_controller");
        var drivers = main.ownSubsystems().stream().filter(TurretDriverSubsystem.class::isInstance)
                .map(TurretDriverSubsystem.class::cast).toList();
        var names = drivers.stream().map(TurretDriverSubsystem::getName).toList();
        // 测试只填写已有 control_outputs，以普通名称寻址触发真实握手。
        var attr = new WeaponControllerSubsystemAttr(original.attr.getModelName(), Map.of("weapon_control", names),
                Map.of(), original.attr.firstHudLayout, original.attr.thirdHudLayout, original.attr.scopeHudLayout);
        var controller = new WeaponControllerSubsystem(original.getOwner(), "probe_weapon_controller", attr);
        controller.setTargetFromNames();
        controller.onAttach();
        helper.assertTrue(controller.getTurrets().size() == drivers.size() && drivers.size() >= 4,
                "单个 WC 必须握手发现全部方向机和多个高低机");
        // 驱动器先登记，同步下发的目标也应在同一步写入电机。
        var subsystems = new SubsystemController(helper.getLevel());
        subsystems.addSubsystems(new ArrayList<>(drivers));
        subsystems.addSubsystems(List.of(controller));
        var seatAttr = SeatSubsystemAttr.CODEC.codec().parse(com.mojang.serialization.JsonOps.INSTANCE,
                com.google.gson.JsonParser.parseString("{\"definition\":\"machine_max:default_3rd_seat\","
                        + "\"locator\":\"probe\",\"control_group_preset\":\"machine_max:default_gunner\"}")).getOrThrow();
        var insideSeat = new SeatSubsystem(main, "probe_inside_seat", seatAttr);
        var secondary = (WeaponControllerSubsystem) main.findOwnSubsystem("subsystem.machine_max.coax_controller");
        var gun = part.subParts.get("sub_part.k17.gun");
        // K17 的两台瞄具都是可转镜头；机构采样用一台挂在炮管上的探针固定炮镜验证。
        var fixedSight = new SightSubsystem(gun, "probe_fixed_sight",
                new SightSubsystemAttr(ResourceLocation.parse("machine_max:gunner_sight"), "gun_turret_lock"));
        // 不同宿主模拟座椅安装位置差异；发现列表包含主／副 WC，选择必须依据主武器频道。
        var otherSeat = new SeatSubsystem(fixedSight.getOwner(), "probe_other_seat", insideSeat.attr);
        for (SeatSubsystem seat : List.of(insideSeat, otherSeat)) {
            seat.getWeaponControllersByGroup().put("base", List.of(secondary, original));
            helper.assertTrue(seat.getActiveMainWeaponController() == original,
                    "座椅宿主不能改变主 WC 选择，也不能误选副武器控制器");
        }
        var server = helper.getLevel().getServer();
        Vec3 point = new Vec3(50, 30, -100);
        Vec2 relative = new Vec2(.1f, .2f);
        // 主炮只认岗位频道，这里用默认操作者的那条驱动第一段。
        controller.getSignalChannel("crew_gunner_control", SignalPins.AIM_FIRE).put(controller,
                new AimInputSignal(point, relative, AimTargetState.Mode.RELATIVE));
        subsystems.tick();
        CompletableFuture<Void> result = physics(controller, () -> {
            for (var driver : drivers) {
                if (driver.connector.joint != null) {
                    continue;
                }
                // 外部车体未入场时，用未入世界的独立刚体补足轴的 native 参考；不运行求解器。
                var support = new PhysicsRigidBody(new BoxCollisionShape(.1f), 0);
                support.setPhysicsTransform(driver.getSubPart().body.getTransform(null));
                driver.connector.joint = new New6Dof(driver.getSubPart().body, support, Vector3f.ZERO, Vector3f.ZERO,
                        Matrix3f.IDENTITY, Matrix3f.IDENTITY, RotationOrder.YXZ);
            }
            for (var subsystem : part.getAllSubsystems()) {
                if (!(subsystem instanceof SightSubsystem sight)) {
                    continue;
                }
                verifyFixedMount(helper, sight);
                var sample = controller.sampleAimGeometry(sight);
                helper.assertTrue(sample != null, "主 WC 必须从握手机构提供炮镜采样");
                AimPose rebuilt = sample.forward(sample.actualAngles());
                var mount = sight.getSubPart().getLocatorWorldTransform(sight.sightAttr.locator);
                helper.assertTrue(rebuilt.position().distanceTo(SparkMathKt.toVec3(mount.getTranslation())) < 1e-4,
                        "机构实际角的正解必须重建炮镜挂点位置");
                helper.assertTrue(rebuilt.forward().distanceTo(new AimPose(Vec3.ZERO, mount.getRotation()).forward()) < 1e-4,
                        "机构实际角的正解必须重建炮镜光轴");
            }
            for (int step = 0; step < 5; step++) {
                subsystems.prePhysicsTick();
                for (var driver : drivers) {
                    verifyServo(helper, driver,
                            new Vector3f(driver.hasYawAxis() && driver.hasPitchAxis() ? -relative.x : relative.x, -relative.y, 0));
                }
            }
        }).thenComposeAsync(ignored -> {
            // 目标采样只在主线程完成，非座椅来源也能携带目标和微调。
            var entity = EntityType.COW.create(helper.getLevel());
            if (entity == null) throw new AssertionError("目标创建失败");
            entity.setPos(point);
            var target = EntityTarget.of(entity);
            Vec3 sampled = target.point(1);
            controller.getSignalChannel("crew_commander_control", SignalPins.AIM_FIRE).put(drivers.getFirst(),
                    new AimInputSignal(Vec3.ZERO, relative, AimTargetState.Mode.WORLD, false, 1, target));
            subsystems.tick();
            entity.setPos(point.add(30, 0, 0));
            return physics(controller, () -> {
                subsystems.prePhysicsTick();
                helper.assertTrue(sampled.equals(controller.getTargetPosition()), "物理步不得重新读取移动后的目标");
                for (var driver : drivers) {
                    Vector3f expected = driver.computeAimAngles(sampled).add(driver.computeAimAngles(relative));
                    verifyServo(helper, driver, expected);
                }
            }).thenComposeAsync(done -> {
                Vec3 moved = target.point(1);
                subsystems.tick();
                return physics(controller, () -> {
                    subsystems.prePhysicsTick();
                    helper.assertTrue(!moved.equals(sampled) && moved.equals(controller.getTargetPosition()),
                            "没有新输入时，下一主线程刻必须重新采样同一目标");
                });
            }, server);
        }, server).thenComposeAsync(ignored -> {
            // 接管来源排在同一列表的第二档，压过第一档只能靠越级量。
            controller.getSignalChannel("crew_commander_control", SignalPins.AIM_FIRE).put(drivers.getFirst(),
                    new AimInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD, 1));
            subsystems.tick();
            return physics(controller, () -> {
                subsystems.prePhysicsTick();
                for (var driver : drivers) {
                    verifyServo(helper, driver, driver.computeAimAngles(point));
                }
            });
        }, server).thenComposeAsync(ignored -> {
            controller.getSignalChannel("crew_commander_control", SignalPins.AIM_FIRE).put(drivers.getFirst(),
                    new AimInputSignal(point, relative, AimTargetState.Mode.PITCH_STABLE, 1));
            subsystems.tick();
            return physics(controller, () -> verifyMixedAxes(helper, subsystems, drivers, point, relative, false));
        }, server).thenComposeAsync(ignored -> {
            controller.getSignalChannel("crew_commander_control", SignalPins.AIM_FIRE).put(drivers.getFirst(),
                    new AimInputSignal(point, relative, AimTargetState.Mode.YAW_STABLE, 1));
            subsystems.tick();
            return physics(controller, () -> verifyMixedAxes(helper, subsystems, drivers, point, relative, true));
        }, server).thenComposeAsync(ignored -> {
            controller.getSignalChannel("crew_commander_control", SignalPins.AIM_FIRE).put(drivers.getFirst(), EmptySignal.INSTANCE);
            subsystems.tick();
            return physics(controller, () -> {
                subsystems.prePhysicsTick();
                for (var driver : drivers) {
                    verifyServo(helper, driver,
                            new Vector3f(driver.hasYawAxis() && driver.hasPitchAxis() ? -relative.x : relative.x, -relative.y, 0));
                }
            });
        }, server).thenComposeAsync(ignored -> {
            controller.getSignalChannel("crew_gunner_control", SignalPins.AIM_FIRE).put(controller, EmptySignal.INSTANCE);
            subsystems.tick();
            return physics(controller, () -> {
                subsystems.prePhysicsTick();
                for (var driver : drivers) {
                    verifyServo(helper, driver, driver.getRelativeAngle());
                }
            });
        }, server).thenComposeAsync(ignored -> {
            var driver = drivers.getFirst();
            var command = new RotationSignal(.35f, .45f, 0);
            controller.sendSignalToTarget(controller.getTurrets().get(driver), SignalPins.TARGET_ROTATION, driver, command);
            return physics(controller, () -> {
                verifyServo(helper, driver, driver.getRelativeAngle());
                driver.onPrePhysicsTick();
                verifyServo(helper, driver, command.getValue());
            });
        }, server).thenComposeAsync(ignored -> {
            // 从零角预测下一步。稳像以步首为基准，单步 ERP 修正应完整产生指令角位移。
            var motion = new RotationSignal(new Vector3f(), 0.01f, -0.02f);
            for (var driver : drivers) {
                controller.sendSignalToTarget(controller.getTurrets().get(driver), SignalPins.TARGET_ROTATION, driver, motion);
            }
            return physics(controller, () -> {
                var level = controller.getPhysicsLevel();
                float time = 1f / (level.getTps() * level.getWorld().getSolverInfo().jointErp());
                var expected = new Vector3f(motion.pitchFeedforward * time, motion.yawFeedforward * time, 0);
                for (var driver : drivers) {
                    driver.onPrePhysicsTick();
                    verifyServo(helper, driver, expected);
                }
            });
        }, server);
        // 成功必须在 GameTest 自己的 tick 内报告，批次完成监听器才会推进下一批。
        helper.succeedWhen(() -> {
            helper.assertTrue(result.isDone(), "等待物理线程检查完成");
            try {
                result.join();
            } finally {
                part.discardUnattached();
            }
        });
    }

    /** 物理线程检查稳定轴各自反解世界点，另一轴接收操作者的绝对累计角。 */
    private static void verifyMixedAxes(GameTestHelper helper, SubsystemController subsystems,
                                        List<TurretDriverSubsystem> drivers, Vec3 point, Vec2 relative, boolean yawStable) {
        subsystems.prePhysicsTick();
        for (var driver : drivers) {
            Vector3f expected = driver.computeAimAngles(point);
            if (yawStable) {
                expected.x = driver.hasYawAxis() && driver.hasPitchAxis() ? -relative.x : relative.x;
            } else {
                expected.y = -relative.y;
            }
            verifyServo(helper, driver, expected);
        }
    }

    @GameTest(template = "part_foundation", batch = "mmViewpoints", timeoutTicks = 200)
    public static void sdkfzUnstableTargetUsesTheMainMechanism(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("sdkfz234:sdkfz234_turret"));
        RegularPart part = PartFactory.createRegular(type, "sdkfz234_2", helper.getLevel());
        var main = part.subParts.get("sub_part.machine_max.main");
        var original = (WeaponControllerSubsystem) main.findOwnSubsystem("subsystem.machine_max.main_controller");
        var drivers = main.ownSubsystems().stream().filter(TurretDriverSubsystem.class::isInstance)
                .map(TurretDriverSubsystem.class::cast).toList();
        var attr = new WeaponControllerSubsystemAttr(original.attr.getModelName(),
                Map.of("weapon_control", drivers.stream().map(TurretDriverSubsystem::getName).toList()),
                Map.of(), original.attr.firstHudLayout, original.attr.thirdHudLayout, original.attr.scopeHudLayout);
        var controller = new WeaponControllerSubsystem(main, "probe_sdkfz_controller", attr);
        controller.setTargetFromNames();
        controller.onAttach();
        var sight = (SightSubsystem) part.subParts.get("sub_part.sdkfz234.gun_shield")
                .findOwnSubsystem("subsystem.machine_max.gunner_sight");
        var seat = (SeatSubsystem) main.findOwnSubsystem("subsystem.machine_max.gunner_seat");
        seat.getWeaponControllersByGroup().put("base", List.of(controller));
        helper.assertTrue(seat.getActiveMainWeaponController() == controller, "SDKFZ 炮手必须选中主 WC");
        CompletableFuture<Void> result = physics(controller, () -> {
            for (var driver : drivers) {
                if (driver.connector.joint == null) {
                    var support = new PhysicsRigidBody(new BoxCollisionShape(.1f), 0);
                    support.setPhysicsTransform(driver.getSubPart().body.getTransform(null));
                    driver.connector.joint = new New6Dof(driver.getSubPart().body, support, Vector3f.ZERO, Vector3f.ZERO,
                            Matrix3f.IDENTITY, Matrix3f.IDENTITY, RotationOrder.YXZ);
                }
                driver.onPrePhysicsTick();
            }
            var sample = controller.sampleAimGeometry(sight);
            helper.assertTrue(sample != null, "SDKFZ 主 WC 必须提供机构参考");
            var mount = sight.getSubPart().getLocatorWorldTransform(sight.sightAttr.locator);
            AimPose actual = new AimPose(SparkMathKt.toVec3(mount.getTranslation()), mount.getRotation());
            AimPose rebuilt = sample.forward(sample.actualAngles());
            helper.assertTrue(rebuilt.position().distanceTo(actual.position()) < 1e-4
                            && rebuilt.forward().distanceTo(actual.forward()) < 1e-4,
                    "SDKFZ 实际机构角必须正解回炮镜光轴");
            var target = new AimTargetState(AimTargetState.Mode.RELATIVE, actual.position(), sample.actualAngles());
            Vec2 accepted = target.applyMouse(actual, sample, new Vec2(0, (float) Math.toRadians(150)));
            helper.assertTrue(Math.abs(accepted.y - Math.toRadians(60)) < 1e-5,
                    "SDKFZ 无稳偏航输入只能累计到 60°偏差");
            helper.assertTrue(target.getWorldPoint().distanceTo(target.relativePoint(sample)) < 1e-5,
                    "SDKFZ 全无稳瞄准圈与控制世界点必须来自同一累计目标");
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(result.isDone(), "等待 SDKFZ 物理采样验证完成");
            try {
                result.join();
            } finally {
                part.discardUnattached();
            }
        });
    }

    private static CompletableFuture<Void> physics(WeaponControllerSubsystem controller, Runnable work) {
        var result = new CompletableFuture<Void>();
        controller.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
            try {
                work.run();
                result.complete(null);
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
            return null;
        });
        return result;
    }

    @GameTest(template = "part_foundation", batch = "mmViewpoints", timeoutTicks = 200)
    public static void reticleGeometryUsesTheInterpolatedBaseAndOptic(GameTestHelper helper) {
        var turretType = PartDefinitions.regular(false).get(ResourceLocation.parse("sdkfz234:sdkfz234_turret"));
        var hullType = PartDefinitions.regular(false).get(ResourceLocation.parse("sdkfz234:sdkfz234_hull"));
        RegularPart turret = PartFactory.createRegular(turretType, "sdkfz234_2", helper.getLevel());
        RegularPart hull = PartFactory.createRegular(hullType, hullType.variants.keySet().iterator().next(), helper.getLevel());
        var main = turret.subParts.get("sub_part.machine_max.main");
        var original = (WeaponControllerSubsystem) main.findOwnSubsystem("subsystem.machine_max.main_controller");
        var drivers = main.ownSubsystems().stream().filter(TurretDriverSubsystem.class::isInstance)
                .map(TurretDriverSubsystem.class::cast).toList();
        var attr = new WeaponControllerSubsystemAttr(original.attr.getModelName(),
                Map.of("weapon_control", drivers.stream().map(TurretDriverSubsystem::getName).toList()),
                Map.of(), original.attr.firstHudLayout, original.attr.thirdHudLayout, original.attr.scopeHudLayout);
        var controller = new WeaponControllerSubsystem(main, "probe_render_controller", attr);
        controller.setTargetFromNames();
        controller.onAttach();
        var sight = (SightSubsystem) turret.subParts.get("sub_part.sdkfz234.gun_shield")
                .findOwnSubsystem("subsystem.machine_max.gunner_sight");
        sight.setAimController(controller);
        CompletableFuture<Void> result = physics(controller, () -> {
            var baseBody = hull.rootSubPart.body;
            for (var driver : drivers) {
                if (driver.connector.joint == null) {
                    driver.connector.joint = new New6Dof(driver.getSubPart().body, baseBody,
                            Vector3f.ZERO, Vector3f.ZERO, Matrix3f.IDENTITY, Matrix3f.IDENTITY, RotationOrder.YXZ);
                }
            }
            // 缓存端点供主线程式采样读取；测试不把刚体加入物理世界或运行求解器。
            for (var subPart : turret.subParts.values()) {
                PhysicsBodyExtensionKt.stateOf(subPart.body).update();
            }
            var baseState = PhysicsBodyExtensionKt.stateOf(baseBody);
            baseState.update();
            baseBody.setPhysicsRotation(new Quaternion().fromAngles(0, (float) Math.toRadians(1), 0)
                    .mult(baseBody.getPhysicsRotation(null)));
            baseState.update();
            sight.onPostPhysicsTick();
            var physical = sight.getAimGeometry();
            helper.assertTrue(physical != null, "测试须发布物理机构采样");
            Vec2 physicalAngles = physical.actualAngles();
            Vec2 first = controller.sampleAimGeometry(sight, 0).actualAngles();
            Vec2 last = controller.sampleAimGeometry(sight, 1).actualAngles();
            helper.assertTrue(Math.abs(first.y - last.y) > .005, "显示实际角必须随基座插值变化");
            for (float partial : new float[]{0, .25f, .5f, .75f, 1}) {
                var geometry = controller.sampleAimGeometry(sight, partial);
                AimPose optic = sight.samplePose(partial);
                helper.assertTrue(geometry != null && geometry.forward(geometry.actualAngles()).forward()
                        .distanceTo(optic.forward()) < 1e-4, "同一 partial 的机构角须重建可视光轴");
            }
            helper.assertTrue(physicalAngles.equals(physical.actualAngles()), "显示采样不能写物理实际角");
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(result.isDone(), "等待可视机构采样验证完成");
            try {
                result.join();
            } finally {
                turret.discardUnattached();
                hull.discardUnattached();
            }
        });
    }

    private static void verifyServo(GameTestHelper helper, TurretDriverSubsystem driver, Vector3f expected) {
        var joint = (New6Dof) driver.connector.joint;
        if (driver.hasPitchAxis()) {
            helper.assertTrue(Math.abs(joint.getRotationMotor(0).get(MotorParam.ServoTarget) - expected.x) < 1e-5,
                    "每个高低机必须独立收到角目标：" + driver.getName());
        }
        if (driver.hasYawAxis()) {
            helper.assertTrue(Math.abs(joint.getRotationMotor(1).get(MotorParam.ServoTarget) - expected.y) < 1e-5,
                    "每个方向机必须独立收到角目标：" + driver.getName());
        }
    }

    /**
     * 在物理线程移动并旋转挂载体，验证定位器原点、固定炮镜的位置、光轴和插值共同跟随宿主。
     *
     * @param helper 游戏测试断言上下文
     * @param sight 随刚体运动的固定炮镜
     */
    private static void verifyFixedMount(GameTestHelper helper, SightSubsystem sight) {
        var host = sight.getSubPart();
        var body = host.body;
        var state = PhysicsBodyExtensionKt.stateOf(body);
        var original = body.getTransform(null);
        state.update();
        AimPose before = sight.samplePose(1);
        try {
            var rotation = new Quaternion().fromAngles(.25f, .3f, .1f);
            var moved = original.clone();
            moved.setTranslation(original.getTranslation().add(2, .5f, -3));
            moved.setRotation(rotation.mult(original.getRotation()));
            body.setPhysicsTransform(moved);
            state.update();

            for (String name : new String[]{null, "", "__missing_locator__"}) {
                var origin = host.getLocatorWorldTransform(name);
                helper.assertTrue(host.getLocatorLocalPos(name).lengthSquared() == 0f
                                && host.getLocatorLocalTransform(name).getRotation().equals(Quaternion.IDENTITY),
                        "空或缺失的定位器必须使用刚体局部原点和单位旋转");
                helper.assertTrue(host.getLocatorWorldPos(name).distance(moved.getTranslation()) < 1e-5f
                                && origin.getTranslation().distance(moved.getTranslation()) < 1e-5f,
                        "空或缺失的定位器必须跟随刚体平移");
                for (var axis : List.of(Vector3f.UNIT_Z, Vector3f.UNIT_Y)) {
                    helper.assertTrue(MyQuaternion.rotate(origin.getRotation(), axis, null)
                                    .distance(MyQuaternion.rotate(moved.getRotation(), axis, null)) < 1e-5f,
                            "空或缺失的定位器必须跟随刚体旋转");
                }
            }
            var locator = host.getLocatorLocalTransform(sight.sightAttr.locator);
            var expected = MyMath.combine(locator, moved, null);
            AimPose actual = sight.samplePose(1);
            Vec3 expectedPosition = SparkMathKt.toVec3(expected.getTranslation());
            Vec3 expectedForward = new AimPose(expectedPosition, expected.getRotation()).forward();
            helper.assertTrue(actual.position().distanceTo(expectedPosition) < 1e-5,
                    "炮镜位置必须随宿主刚体和 locator 完整变换");
            helper.assertTrue(actual.forward().distanceTo(expectedForward) < 1e-5,
                    "炮镜光轴必须随同一宿主与 locator 旋转");
            helper.assertTrue(actual.forward().distanceTo(before.forward()) > .05,
                    "转动宿主必须改变实际光轴");
            var originalPose = MyMath.combine(locator, original, null);
            var expectedMidpoint = SparkMathKt.lerp(originalPose, expected, .5f);
            helper.assertTrue(sight.samplePose(.5f).position().distanceTo(
                    SparkMathKt.toVec3(expectedMidpoint.getTranslation())) < 1e-5,
                    "固定炮镜必须遵循 SubPart 的挂点世界变换插值规则");
        } finally {
            body.setPhysicsTransform(original);
            state.update();
            state.update();
        }
    }

    private static MovingCamera probeCamera(boolean yawStable, boolean pitchStable) {
        var attr = CameraSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"horizontal_stabilized\":" + yawStable + ",\"vertical_stabilized\":" + pitchStable
                        + ",\"yaw_limit\":30,\"min_pitch\":-15,\"max_pitch\":15,\"yaw_speed\":90,\"pitch_speed\":90}"
        )).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(CAMERA_PROBE_DEF, attr);
        try {
            return new MovingCamera(new CameraSubsystemAttr(CAMERA_PROBE_DEF, ""));
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(CAMERA_PROBE_DEF, attr);
        }
    }

    private static Vec2 deg(double pitch, double yaw) {
        return new Vec2((float) Math.toRadians(pitch), (float) Math.toRadians(yaw));
    }

    private static void assertNear(GameTestHelper helper, double expected, double actual, double tolerance) {
        helper.assertTrue(Double.isFinite(actual) && Math.abs(expected - actual) <= tolerance,
                "预期 " + expected + "，实际 " + actual + "，容差 " + tolerance);
    }

    private static void assertYaw(GameTestHelper helper, double degrees, AimPose pose) {
        assertNear(helper, degrees, Math.toDegrees(ViewMath.directionAngles(pose.forward()).y), 2e-4);
    }

    private static final class MovingCamera extends CameraSubsystem {
        private Quaternion previousMount = new Quaternion();
        private Quaternion mount = new Quaternion();

        private MovingCamera(CameraSubsystemAttr attr) {
            super(null, "test_camera", attr);
        }

        private void publishMount(Quaternion next) {
            previousMount = mount;
            mount = next;
        }

        @Override
        public Transform getLerpedLocatorWorldTransform(float partialTick) {
            return SparkMathKt.lerp(new Transform(Vector3f.ZERO, previousMount),
                    new Transform(Vector3f.ZERO, mount), partialTick);
        }
    }
}
