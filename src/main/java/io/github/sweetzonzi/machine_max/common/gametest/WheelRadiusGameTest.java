package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.model.origin.*;
import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.SphereCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.math.Matrix3f;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.ConnectorAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.ConnectorStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.SimpleConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.*;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.*;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.*;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.*;
import java.util.concurrent.CompletableFuture;

/** 自建模型与定义验证分件轮组；所有刚体保持在物理世界外，原生查询在物理线程执行。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class WheelRadiusGameTest {
    private static final ResourceLocation MODEL = ResourceLocation.parse("machine_max:gametest_wheel_radius");
    private static final ResourceLocation CONNECTOR = ResourceLocation.parse("machine_max:gametest_wheel_connector");
    private static final ResourceLocation DRIVER = ResourceLocation.parse("machine_max:gametest_wheel_driver");
    private static final ResourceLocation BIKE = ResourceLocation.parse("machine_max:gametest_wheel_bike");

    /**
     * 主线程创建同一型号的两套轮组，物理线程验证命中框隔离、有效轮径和传动拓扑。
     *
     * @param helper 提供测试世界和异步断言的游戏测试上下文
     */
    @GameTest(template = "part_foundation", batch = "mmWheelRadius", timeoutTicks = 160)
    public static void splitWheelsFollowActiveSurfacesAndOneHopLimits(GameTestHelper helper) {
        var bones = new LinkedHashMap<String, OBone>();
        var children = new JsonObject();
        for (var entry : Map.of("chassis", 2f, "hub", .3f, "tire", .5f, "twin", .6f, "deep", .9f).entrySet()) {
            String name = entry.getKey();
            float radius = entry.getValue();
            var cube = new OCube(new Vec3(-.1, -radius, -radius), new Vec3(.2, 2 * radius, 2 * radius),
                    Vec3.ZERO, Vec3.ZERO, 0.0, new OUVUnion(Vec2.ZERO, null), false, 16, 16);
            bones.put(name, new OBone(name, null, Vec3.ZERO, Vec3.ZERO,
                    new LinkedHashMap<>(), List.of(cube), null));
            children.add(name, JsonParser.parseString("""
                    {"start_bone":"%s","mass":10,"hit_boxes":{"%s":
                    {"type":"wheel","condition":"1-local.get('%s_off')"}}}
                    """.formatted(name, name, name)));
        }
        OModel.getORIGINS().put(new ModelIndex("part", MODEL), new OModel(16, 16, bones));
        MMDynamicRes.CONNECTORS.put(CONNECTOR, ConnectorStaticAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"type\":\"advanced\",\"direction\":\"xp\"}")).getOrThrow());
        MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(DRIVER, WheelDriverSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString("{\"abs_enabled\":true}")).getOrThrow());
        MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(BIKE, MotorbikeControllerSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).getOrThrow());
        var variant = new JsonObject();
        variant.addProperty("model", MODEL.toString());
        variant.add("sub_parts", children);
        var definition = new JsonObject();
        definition.addProperty("share_durability", false);
        definition.add("variants", variant);
        var previousDefinitions = PartDefinitions.all(false);
        RegularPart part, peer;
        try {
            var type = RegularPartType.CODEC.parse(JsonOps.INSTANCE, definition).getOrThrow();
            type.setRegistryKey(MODEL);
            var candidates = new LinkedHashMap<>(previousDefinitions);
            candidates.put(MODEL, type);
            PartDefinitions.validateAndPublish(false, candidates);
            part = PartFactory.createRegular(type, "default", helper.getLevel());
            try {
                peer = PartFactory.createRegular(type, "default", helper.getLevel());
            } catch (Throwable error) {
                part.discardUnattached();
                throw error;
            }
        } catch (Throwable error) {
            clearDefinitions(previousDefinitions);
            throw error;
        }
        var result = new CompletableFuture<Void>();
        part.rootSubPart.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
            try {
                verifyContactIsolation(helper, part, peer);
                verify(helper, part);
                result.complete(null);
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
            return null;
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(result.isDone(), "等待轮组查询与 ABS 检查完成");
            try {
                result.join();
            } finally {
                peer.discardUnattached();
                part.discardUnattached();
                clearDefinitions(previousDefinitions);
            }
        });
    }

    /**
     * 物理线程验证同型号轮胎独立启停，球体负责地形接触，圆柱负责拾取。
     *
     * @param helper 游戏测试断言上下文
     * @param part 轮胎保持激活的轮组
     * @param peer 关闭轮胎命中框的另一套同型号轮组
     */
    private static void verifyContactIsolation(GameTestHelper helper, RegularPart part, RegularPart peer) {
        SubPart tire = part.subParts.get("tire");
        SubPart disabled = peer.subParts.get("tire");
        active(peer, "tire", false);
        var children = tire.collisionShape.listChildren();
        boolean hasSurface = false, hasCylinder = false;
        for (int i = 0; i < children.length; i++) {
            var child = children[i].getShape();
            boolean surface = child instanceof SphereCollisionShape;
            hasSurface |= surface;
            hasCylinder |= !surface;
            helper.assertTrue(tire.isWheel(i) && tire.isWheelSurface(i) == surface, "轮面分类须匹配物理子形状");
            near(helper, tire.getWheelRadius(i), surface ? .5f : 0f, "只有球形轮面提供滚阻力臂");
            helper.assertTrue(tire.getHitBox(i) == tire.hitBoxes.get("tire")
                    && disabled.getHitBox(i) == disabled.hitBoxes.get("tire"), "形状索引须解析到各自的命中框");
            helper.assertTrue(tire.isEffectiveContact(i) && !disabled.isEffectiveContact(i), "命中框启停不得影响同型号实例");
            helper.assertTrue(tire.findPickableHitBox(i) == (surface ? null : tire.getHitBox(i))
                    && disabled.findPickableHitBox(i) == null, "只有激活的拾取圆柱可被选中");
        }
        helper.assertTrue(hasSurface && hasCylinder, "轮胎须同时具有地形球体和拾取圆柱");
        for (int index : new int[]{-1, children.length}) {
            helper.assertTrue(!tire.isEffectiveContact(index) && tire.findPickableHitBox(index) == null,
                    "越界子形状不能参与接触或拾取");
        }
    }

    private static void verify(GameTestHelper helper, RegularPart part) {
        var codec = WheelDriverSubsystemStaticAttr.CODEC.codec();
        var legacy = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"abs_enabled\":true,\"abs_wheel_radius\":123}")).getOrThrow();
        var encoded = codec.encodeStart(JsonOps.INSTANCE, legacy).getOrThrow().getAsJsonObject();
        helper.assertTrue(legacy.isAbsEnabled() && !encoded.has("abs_wheel_radius"),
                "旧半径字段须可加载且不进入有效配置");
        SubPart chassis = part.subParts.get("chassis"), hub = part.subParts.get("hub");
        SubPart tire = part.subParts.get("tire"), twin = part.subParts.get("twin"), deep = part.subParts.get("deep");
        var drive = connect(chassis, hub, "drive");
        var driver = new WheelDriverSubsystem(chassis, "driver",
                new WheelDriverSubsystemAttr(DRIVER, drive.getName(), Map.of(), Map.of()));
        near(helper, driver.getRollingRadius(), .3f, "整轮自身半径且排除回到车身的连接");
        var mount = connect(hub, tire, "tire_mount");
        mount.joint.set(MotorParam.LowerLimit, 0, -.02f);
        mount.joint.set(MotorParam.UpperLimit, 0, .02f);
        mount.joint.set(MotorParam.LowerLimit, 3, -.1f);
        mount.joint.set(MotorParam.UpperLimit, 3, .1f);
        mount.joint.enableSpring(3, true);
        mount.joint.set(MotorParam.Stiffness, 3, 100f);
        mount.joint.set(MotorParam.Damping, 3, 1f);
        near(helper, driver.getRollingRadius(), .5f, "x 平移与 xr 弹簧允许识别外胎");
        for (int axis : new int[]{1, 2, 4, 5}) {
            mount.joint.set(MotorParam.UpperLimit, axis, .01f);
            near(helper, driver.getRollingRadius(), .3f, "有径向或摆动自由度的连接须排除：" + axis);
            mount.joint.set(MotorParam.UpperLimit, axis, 0f);
        }
        connect(tire, deep, "deep_mount");
        near(helper, driver.getRollingRadius(), .5f, "二跳轮面不参与");
        var twinMount = connect(hub, twin, "twin_mount");
        near(helper, driver.getRollingRadius(), .6f, "直接连接的双胎取最大值");
        active(part, "twin", false);
        near(helper, driver.getRollingRadius(), .5f, "条件关闭的轮面退出候选");

        var bikeAttr = new MotorbikeControllerSubsystemAttr(BIKE, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
        var bike = new TestBike(chassis, bikeAttr);
        bike.bind(driver);
        chassis.body.setAngularVelocity(Vector3f.ZERO);
        hub.body.setAngularVelocity(new Vector3f(-20, 0, 0));
        tire.body.setAngularVelocity(Vector3f.ZERO);
        bike.speed = 10f;
        near(helper, bike.brake(driver, .8f), .8f, "没有接地的轮组不触发 ABS");
        bike.sampleHeight();
        near(helper, (float) bike.getComputedSteeringCenter().y, -.5f, "平衡高度采用有效外胎半径");
        active(part, "tire", false);
        near(helper, driver.getRollingRadius(), .3f, "条件爆胎回到轮毂半径");
        bike.sampleHeight();
        near(helper, (float) bike.getComputedSteeringCenter().y, -.3f, "无拓扑变化时平衡高度响应条件爆胎");
        near(helper, bike.brake(driver, .8f), .8f, "无支撑时，即使轮毂半径变小也保留脚刹");
        active(part, "tire", true);
        mount.attachedConnector.attachedConnector = null;
        mount.attachedConnector = null;
        near(helper, driver.getRollingRadius(), .3f, "外胎脱落退出候选");
        active(part, "hub", false);
        near(helper, driver.getRollingRadius(), 0f, "不存在有效轮面时返回零");
        near(helper, bike.brake(driver, .8f), .8f, "无有效轮面时保留普通制动");
        active(part, "twin", true);
        twinMount.attachedConnector.attachedConnector = null;
        near(helper, driver.getRollingRadius(), 0f, "正在断开的一侧连接不参与");
        drive.attachedConnector = null;
        near(helper, driver.getRollingRadius(), 0f, "轮毂断开时没有半径");
    }

    private static AdvancedConnector connect(SubPart from, SubPart to, String name) {
        var attr = new ConnectorAttr("fixture", CONNECTOR, null, "", Map.of(), Map.of(), false);
        var a = new AdvancedConnector(name, attr, from, new Transform());
        var b = new SimpleConnector(name + "_other", attr, to, new Transform());
        var joint = new New6Dof(from.body, to.body, Vector3f.ZERO, Vector3f.ZERO,
                Matrix3f.IDENTITY, Matrix3f.IDENTITY, RotationOrder.XZY);
        for (int axis = 0; axis < 6; axis++) {
            joint.set(MotorParam.LowerLimit, axis, 0f);
            joint.set(MotorParam.UpperLimit, axis, 0f);
        }
        a.attachedConnector = b;
        b.attachedConnector = a;
        a.joint = b.joint = joint;
        from.connectors.put(a.getName(), a);
        to.connectors.put(b.getName(), b);
        return a;
    }

    private static void active(RegularPart part, String name, boolean active) {
        part.getVariables().put(name + "_off", active ? 0.0 : 1.0);
        part.subParts.get(name).hitBoxes.values().forEach(box -> box.updateActive());
    }

    private static void near(GameTestHelper helper, float actual, float expected, String message) {
        helper.assertTrue(Math.abs(actual - expected) < 1e-5f, message + "：" + actual + " != " + expected);
    }

    private static void clearDefinitions(Map<ResourceLocation, AbstractPartType> previousDefinitions) {
        PartDefinitions.validateAndPublish(false, previousDefinitions);
        OModel.getORIGINS().remove(new ModelIndex("part", MODEL));
        MMDynamicRes.CONNECTORS.remove(CONNECTOR);
        MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.remove(DRIVER);
        MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.remove(BIKE);
    }

    private static final class TestBike extends MotorbikeControllerSubsystem {
        TestBike(SubPart owner, MotorbikeControllerSubsystemAttr attr) { super(owner, "bike", attr); }
        void bind(WheelDriverSubsystem driver) { onActuatorDiscovered(driver, "car_control"); onHandShakeComplete(); }
        float brake(WheelDriverSubsystem driver, float raw) { return calculateEffectiveBrake(driver, raw); }
        void sampleHeight() { onGroundControlBegin(); }
    }
}
