package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonParser;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.TrackControlSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.WheelControlSignal;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.*;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** 在物理线程检查差速锁控制、关节轴速、制动以及履带离合。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PowertrainDriveGameTest {
    private static final ResourceLocation OPEN = id("gametest_drive_open");
    private static final ResourceLocation LOCK = id("gametest_drive_lock");
    private static final ResourceLocation LSD = id("gametest_drive_lsd");
    private static final ResourceLocation MANUAL = id("gametest_drive_manual");
    private static final ResourceLocation TRACK = id("gametest_drive_track");

    /**
     * 主线程准备临时子系统定义，等待物理线程完成各项控制检查后清理。
     * @param helper 当前测试场景
     */
    @GameTest(template = "part_foundation", batch = "mmPowertrainDrive", timeoutTicks = 160)
    public static void differentialAndAxleControls(GameTestHelper helper) {
        for (String invalid : List.of("{\"diff_lock\":\"auto\"}", "{\"mode\":\"limited_slip\"}",
                "{\"mode\":\"rigid\",\"lockable\":true}", "{\"lock_torque\":20}",
                "{\"mode\":\"open\",\"limited_slip_torque\":2}",
                "{\"mode\":\"limited_slip\",\"limited_slip_torque\":10,\"lockable\":true,\"lock_torque\":8}")) {
            helper.assertTrue(TransmissionSubsystemStaticAttr.CODEC.codec()
                    .parse(JsonOps.INSTANCE, JsonParser.parseString(invalid)).error().isPresent(),
                    "非法分动参数应拒绝 " + invalid);
        }
        MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(OPEN, TransmissionSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString("{\"mode\":\"open\"}")).getOrThrow());
        MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(LOCK, TransmissionSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString("{\"mode\":\"rigid\"}")).getOrThrow());
        MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(LSD, TransmissionSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString("""
                        {"mode":"limited_slip","limited_slip_torque":4000,"lockable":true}
                        """)).getOrThrow());
        MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(MANUAL, TransmissionSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString("{\"lockable\":true}")).getOrThrow());
        MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(TRACK, TrackDriverSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).getOrThrow());
        RegularPart chassis = createPart(helper, "r700_chassis");
        RegularPart wheel = createPart(helper, "r700_wheel");
        var result = new CompletableFuture<Void>();
        chassis.rootSubPart.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
            try {
                verifyDetachedMotor(helper, chassis.rootSubPart);
                verifyTransmission(helper, chassis.rootSubPart);
                verifyEndDrives(helper, chassis.rootSubPart, wheel.rootSubPart);
                result.complete(null);
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
            return null;
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(result.isDone(), "等待动力链物理线程检查完成");
            try {
                try {
                    result.join();
                } catch (CompletionException error) {
                    helper.fail(error.getCause().toString());
                }
            } finally {
                chassis.discardUnattached();
                wheel.discardUnattached();
                for (var definition : List.of(OPEN, LOCK, LSD, MANUAL, TRACK)) {
                    MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.remove(definition);
                }
            }
        });
    }

    private static RegularPart createPart(GameTestHelper helper, String name) {
        var type = PartDefinitions.regular(false).get(id(name));
        return PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
    }

    /**
     * 物理线程检查散件电机在有电门输入但没有车载供电时仅受机械内阻影响。
     * @param helper 当前测试场景
     * @param host 未安装到载具的子零件
     */
    private static void verifyDetachedMotor(GameTestHelper helper, SubPart host) {
        var motor = new MotorSubsystem(host, "free_motor", new MotorSubsystemAttr(id("small_motor"), "out", Map.of()));
        var tag = new CompoundTag();
        tag.putDouble("shaft_omega", -Math.PI);
        motor.loadData(tag);
        motor.getSignalChannel("car_control", SignalPins.THROTTLE).put(motor, 1f);
        motor.onPrePhysicsTick();
        helper.assertTrue(motor.getRotSpeed() > -Math.PI && motor.getRotSpeed() < 0, "散件电机应保持旋向并减速");
        helper.assertTrue(motor.shaftWork() == 0 && motor.getPresentationValue("load") == 0, "散件电机产生电磁功或负载");
    }

    /**
     * 物理线程检查三种分动模式以及锁止与释放时的容量。
     * @param helper 当前测试场景
     * @param host 测试传动装置的安装点
     */
    private static void verifyTransmission(GameTestHelper helper, SubPart host) {
        var outputs = Map.of("left", 2f, "right", -2f);
        var open = new TransmissionSubsystem(host, "open", new TransmissionSubsystemAttr(OPEN, outputs));
        var locked = new TransmissionSubsystem(host, "locked", new TransmissionSubsystemAttr(LOCK, outputs));
        var lsd = new TransmissionSubsystem(host, "lsd", new TransmissionSubsystemAttr(LSD, outputs));
        var manual = new TransmissionSubsystem(host, "manual", new TransmissionSubsystemAttr(MANUAL, outputs));
        open.sampleLock();
        helper.assertTrue(!open.rigid() && open.lockCapacity() == 0, "开差不施加锁止扭矩");
        helper.assertTrue(locked.rigid(), "固定锁止需要刚性连接");
        lsd.sampleLock();
        near(helper, (float) lsd.lockCapacity(), 4000, "基础限滑容量");
        var channel = manual.getSignalChannel("car_control", SignalPins.DIFF_LOCK);
        channel.put(manual, true);
        manual.sampleLock();
        near(helper, (float) manual.lockCapacity(), 10000, "手动锁止信号");
        channel.put(manual, false);
        manual.sampleLock();
        near(helper, (float) manual.lockCapacity(), 0, "手动解锁信号");
        var lock = lsd.getSignalChannel("car_control", SignalPins.DIFF_LOCK);
        lock.put(manual, true, 10);
        lock.put(lsd, false, 2);
        lsd.sampleLock();
        near(helper, (float) lsd.lockCapacity(), 10000, "锁止覆盖基础容量");
        lock.remove(manual);
        lsd.sampleLock();
        near(helper, (float) lsd.lockCapacity(), 4000, "高优先级释放");
    }

    /**
     * 物理线程挂接倾斜的滚动关节，核对轮端实测速率与独立制动。
     * @param helper 当前测试场景
     * @param host 带主动轮连接器的车体
     * @param wheel 轮端子零件
     */
    private static void verifyEndDrives(GameTestHelper helper, SubPart host, SubPart wheel) {
        var driver = (WheelDriverSubsystem) host.findOwnSubsystem("subsystem.machine_max.back_wheel_driver");
        AdvancedConnector connector = driver.connector;
        var other = wheel.connectors.values().iterator().next();
        Matrix3f frame = new Quaternion().fromAngles(0f, .6f, .2f).toRotationMatrix(new Matrix3f());
        var joint = new New6Dof(host.body, wheel.body, Vector3f.ZERO, Vector3f.ZERO,
                frame, frame, RotationOrder.XZY);
        connector.attachedConnector = other;
        other.attachedConnector = connector;
        connector.joint = other.joint = joint;
        joint.set(MotorParam.LowerLimit, 3, 1f);
        joint.set(MotorParam.UpperLimit, 3, -1f);
        var motor = joint.getRotationMotor(0);
        var track = new TrackDriverSubsystem(host, "track",
                new TrackDriverSubsystemAttr(TRACK, connector.getName(), Map.of(), Map.of()));
        var rolling = driver.attr.staticAttribute.rollingAxis;
        var limits = track.attr.staticAttribute;
        for (float direction : new float[]{1f, -1f}) {
            Vector3f axis = joint.getAxis(0, null);
            host.body.setAngularVelocity(axis.mult(direction * 3f));
            wheel.body.setAngularVelocity(axis.mult(direction * 7f));
            driver.getSignalChannel("car_control", SignalPins.WHEEL_CONTROL).put(driver,
                    new WheelControlSignal(.5f, .25f, 0f));
            motor.setMotorEnabled(true);
            driver.onPrePhysicsTick();
            near(helper, (float) driver.updateSteeringAndBrakes(), .5f * rolling.maxBrakeForce()
                    + .25f * rolling.maxHandBrakeForce(), "轮端制动扭矩");
            helper.assertFalse(motor.isMotorEnabled(), "轮端速度电机会与动力图重复施力");
            near(helper, driver.getRollingSpeed(), direction * 4f, "轮速应沿真实关节轴读取");
            helper.assertTrue(joint.getRotationMotor(1).isMotorEnabled(), "转向伺服应保持工作");

            var channel = track.getSignalChannel("car_control", SignalPins.TRACK_CONTROL);
            channel.put(track, new TrackControlSignal(.5f, .25f, true));
            motor.setMotorEnabled(true);
            track.onPrePhysicsTick();
            track.sampleDriveControl();
            helper.assertTrue(track.steeringEngaged(), "履带离合应接合");
            helper.assertFalse(motor.isMotorEnabled(), "履带主动轮速度电机会与动力图重复施力");
            near(helper, (float) track.brakeDemand(), .5f * limits.maxBrakeTorque
                    + .25f * limits.maxHandBrakeTorque, "履带制动扭矩");
            track.reportDrive(direction * 50);
            track.onPostPhysicsTick();
            near(helper, track.getDriveTorque(), direction * 50, "履带应报告求解器交付的扭矩");
            near(helper, track.inputSpeed(), direction * 4f, "履带轴速按关节轴投影");
            channel.put(track, new TrackControlSignal(0f, 0f, false));
            track.sampleDriveControl();
            helper.assertFalse(track.steeringEngaged(), "履带离合应分离");
            near(helper, track.inputSpeed(), 0, "离合分离时不能把主动轮转速当成输入轴速");
            near(helper, track.linearSpeed(), direction * 4f * track.radius(), "离合分离时带速仍可测");
        }
        connector.joint = other.joint = null;
        track.onPostPhysicsTick();
        near(helper, driver.getRollingSpeed(), 0, "拆轮后轮速应归零");
        near(helper, track.linearSpeed(), 0, "拆轮后带速应归零");
    }

    private static ResourceLocation id(String name) { return ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, name); }

    private static void near(GameTestHelper helper, float actual, float expected, String message) {
        helper.assertTrue(Math.abs(actual - expected) < 1e-3f, message + ": " + actual + " != " + expected);
    }

}
