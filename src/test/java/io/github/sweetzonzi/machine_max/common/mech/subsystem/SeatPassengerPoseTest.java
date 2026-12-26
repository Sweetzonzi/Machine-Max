package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimController;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.animation.model.ModelController;
import cn.solarmoon.spark_core.animation.model.ModelIndex;
import com.google.gson.JsonParser;
import com.jme3.math.Quaternion;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SeatSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.SeatSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

class SeatPassengerPoseTest {

    @BeforeAll
    static void registerBus() {
        io.github.sweetzonzi.machine_max.MachineMax.REGISTER.register(
                net.neoforged.bus.api.BusBuilder.builder().build());
    }

    @Test
    void trackNameAppliesPrefixAndSuffix() {
        assertEquals("AllBody", SeatPassengerBones.trackName("AllBody", "", ""));
        assertEquals("AllBody2", SeatPassengerBones.trackName("AllBody", "", "2"));
        assertEquals("p_AllBody_s", SeatPassengerBones.trackName("AllBody", "p_", "_s"));
        assertEquals("LeftLeg", SeatPassengerBones.trackName("LeftLeg", null, null));
    }

    @Test
    void viewAttrCodecDefaultsAndRoundTripsFollowSeatAnimationRotation() {
        var defaults = SeatSubsystemStaticAttr.ViewAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{}")).getOrThrow();
        assertTrue(defaults.followSeatAnimationRotation());

        var disabled = SeatSubsystemStaticAttr.ViewAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"follow_seat_animation_rotation\": false}")).getOrThrow();
        assertFalse(disabled.followSeatAnimationRotation());

        var encoded = SeatSubsystemStaticAttr.ViewAttr.CODEC.encodeStart(JsonOps.INSTANCE, disabled)
                .getOrThrow().getAsJsonObject();
        assertFalse(encoded.get("follow_seat_animation_rotation").getAsBoolean());
    }

    @Test
    void sampleExtractsOnlyMatchingTracksAndScalesAllBody() {
        DummyAnimatable host = new DummyAnimatable();
        OAnimation clip = OAnimation.getCODEC().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {
                  "loop": true,
                  "animation_length": 1.0,
                  "bones": {
                    "AllBody": { "position": [0, 16, -8] },
                    "LeftArm": { "rotation": [30, 0, 0] },
                    "AllBody_2": { "position": [0, -16, 0] },
                    "LeftArm_2": { "rotation": [-45, 0, 0] },
                    "UnrelatedBone": { "position": [1, 2, 3] }
                  }
                }
                """)).getOrThrow();
        AnimInstance instance = new AnimInstance(host, clip);
        instance.setInTransitionTime(0f);
        instance.enter();
        host.animController.physTick();

        SeatPassengerPose empty = SeatPassengerPose.sample(host.animController, "", "_missing", 1f, new Vec3(1, 1, 1));
        assertFalse(empty.hasTracks());
        assertSame(SeatPassengerPose.EMPTY, empty);

        SeatPassengerPose seat1 = SeatPassengerPose.sample(host.animController, "", "", 0.5f, new Vec3(2.0, 1.0, 0.5));
        assertTrue(seat1.hasTracks());
        assertEquals(2, seat1.bones().size());
        assertTrue(seat1.hasAllBodyPosition());
        assertNotNull(seat1.bone("LeftArm"));
        assertNull(seat1.bone("UnrelatedBone"));
        // OBoneAnimation#getAnimPosAt 将 Y/Z 按 +1/16 转米
        assertEquals(0.0, seat1.allBodyPositionSeatMeters().x, 1e-4);
        assertEquals(1.0 * 0.5 * 1.0, seat1.allBodyPositionSeatMeters().y, 1e-4);
        assertEquals(-0.5 * 0.5 * 0.5, seat1.allBodyPositionSeatMeters().z, 1e-4);

        SeatPassengerPose seat2 = SeatPassengerPose.sample(host.animController, "", "_2", 1.0f, new Vec3(1.0, 1.0, 1.0));
        assertTrue(seat2.hasTracks());
        assertEquals(2, seat2.bones().size());
        assertEquals(-1.0, seat2.allBodyPositionSeatMeters().y, 1e-4);
        // OBoneAnimation#getAnimRotAt 取 (-x, -y, z) 转弧度
        assertEquals(Math.toRadians(45.0), seat2.bone("LeftArm").getRotation().x, 1e-4);
    }

    @Test
    void defaultPassengerAnimationMatchesControllerSampleAndWrapsLoopTime() {
        DummyAnimatable host = new DummyAnimatable();
        OAnimation clip = OAnimation.getCODEC().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {
                  "loop": true,
                  "animation_length": 0.5,
                  "bones": {
                    "AllBody": { "position": [0, 8, 3] },
                    "LeftArm": { "rotation": [-22, 8, -8] },
                    "RightLeg": { "rotation": [-84, 12, -1] }
                  }
                }
                """)).getOrThrow();

        AnimInstance controllerAnim = new AnimInstance(host, clip);
        controllerAnim.setInTransitionTime(0f);
        controllerAnim.enter();
        host.animController.physTick();
        SeatPassengerPose viaController = SeatPassengerPose.sample(
                host.animController, "", "", 0.75f, new Vec3(1.0, 0.9, 1.0));

        AnimInstance evalOnly = new AnimInstance(host, clip);
        SeatPassengerPose viaDirect = SeatPassengerPose.sampleFromAnimation(
                clip, evalOnly, 1.0f, 0.75f, new Vec3(1.0, 0.9, 1.0));

        assertTrue(viaDirect.hasTracks());
        assertEquals(viaController.bones().keySet(), viaDirect.bones().keySet());
        assertEquals(viaController.allBodyPositionSeatMeters().x, viaDirect.allBodyPositionSeatMeters().x, 1e-4);
        assertEquals(viaController.allBodyPositionSeatMeters().y, viaDirect.allBodyPositionSeatMeters().y, 1e-4);
        assertEquals(viaController.allBodyPositionSeatMeters().z, viaDirect.allBodyPositionSeatMeters().z, 1e-4);
        for (String name : viaController.bones().keySet()) {
            Vec3 expectedRot = viaController.bone(name).getRotation();
            Vec3 actualRot = viaDirect.bone(name).getRotation();
            assertEquals(expectedRot.x, actualRot.x, 1e-4, name + " rot.x");
            assertEquals(expectedRot.y, actualRot.y, 1e-4, name + " rot.y");
            assertEquals(expectedRot.z, actualRot.z, 1e-4, name + " rot.z");
        }
    }

    @Test
    void defaultPassengerAnimationCodecAndOverrideSemantics() {
        var defaultStatic = SeatSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"type\": \"machine_max:seat\"}")).getOrThrow();
        assertEquals(VariantAttr.EMPTY_ANIM, defaultStatic.getDefaultPassengerAnimation());

        ResourceLocation seatDrive = ResourceLocation.parse("machine_max:seat_drive");
        ResourceLocation seatSit = ResourceLocation.parse("machine_max:seat_sit");
        var driveStatic = SeatSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"type\": \"machine_max:seat\", \"default_passenger_animation\": \"machine_max:seat_drive\"}")).getOrThrow();
        assertEquals(seatDrive, driveStatic.getDefaultPassengerAnimation());

        var encodedStatic = SeatSubsystemStaticAttr.CODEC.codec().encodeStart(JsonOps.INSTANCE, driveStatic)
                .getOrThrow().getAsJsonObject();
        assertEquals("machine_max:seat_drive", encodedStatic.get("default_passenger_animation").getAsString());

        ResourceLocation testDefId = ResourceLocation.parse("machine_max_test:seat_default_anim_override");
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(testDefId, driveStatic);
        try {
            // 缺省沿用型号默认
            var inherited = SeatSubsystemAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                    {
                      "type": "machine_max:seat",
                      "definition": "machine_max_test:seat_default_anim_override",
                      "locator": "SeatPoint"
                    }
                    """)).getOrThrow();
            assertEquals(seatDrive, inherited.getDefaultPassengerAnimation());
            assertTrue(inherited.hasDefaultPassengerAnimation());

            // 安装级覆写为其他动画
            var overridden = SeatSubsystemAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                    {
                      "type": "machine_max:seat",
                      "definition": "machine_max_test:seat_default_anim_override",
                      "locator": "SeatPoint",
                      "default_passenger_animation": "machine_max:seat_sit"
                    }
                    """)).getOrThrow();
            assertEquals(seatSit, overridden.getDefaultPassengerAnimation());
            assertTrue(overridden.hasDefaultPassengerAnimation());

            // 显式写 machine_max:empty 禁用非空型号默认
            var disabled = SeatSubsystemAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                    {
                      "type": "machine_max:seat",
                      "definition": "machine_max_test:seat_default_anim_override",
                      "locator": "SeatPoint",
                      "default_passenger_animation": "machine_max:empty"
                    }
                    """)).getOrThrow();
            assertEquals(VariantAttr.EMPTY_ANIM, disabled.getDefaultPassengerAnimation());
            assertFalse(disabled.hasDefaultPassengerAnimation());
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(testDefId);
        }
    }

    @Test
    void sampleExtractsBothYsmAndVanillaBonesIndependently() {
        DummyAnimatable host = new DummyAnimatable();
        OAnimation clip = OAnimation.getCODEC().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {
                  "loop": true,
                  "animation_length": 1.0,
                  "bones": {
                    "AllBody": { "position": [0, 8, 3] },
                    "LeftArm": { "rotation": [-58, 6, 4] },
                    "root": { "position": [0, -1.2, 3] },
                    "body": { "rotation": [6, 0, 0] },
                    "left_arm": { "rotation": [-68, 10, 4] },
                    "right_leg": { "rotation": [-68, 10, 2] }
                  }
                }
                """)).getOrThrow();
        AnimInstance inst = new AnimInstance(host, clip);
        inst.setInTransitionTime(0f);
        inst.enter();
        host.animController.physTick();

        SeatPassengerPose pose = SeatPassengerPose.sample(host.animController, "", "", 1f, new Vec3(1, 1, 1));
        assertTrue(pose.hasTracks());
        assertTrue(pose.hasVanillaTracks());
        assertTrue(pose.hasAnyTracks());
        assertEquals(2, pose.bones().size());
        assertEquals(4, pose.vanillaBones().size());
        assertNotNull(pose.bone("LeftArm"));
        assertNull(pose.bone("left_arm"));
        assertNotNull(pose.vanillaBone("left_arm"));
        assertNull(pose.vanillaBone("LeftArm"));

        // 显式原版骨优先直采（OBoneAnimation 取 (-x,-y,z) 转弧度，SeatHumanoidPose 再取 (-x,-y,z) 还原原版角度）
        SeatHumanoidPose resolved = SeatHumanoidPose.resolve(pose);
        assertNotNull(resolved);
        assertEquals(1.2f, resolved.rootDy(), 1e-3f);
        assertEquals(3.0f, resolved.rootDz(), 1e-3f);
        assertEquals(Math.toRadians(6.0), resolved.body().xRot(), 1e-4);
        assertEquals(Math.toRadians(-68.0), resolved.leftArm().xRot(), 1e-4);
        assertEquals(Math.toRadians(10.0), resolved.leftArm().yRot(), 1e-4);
        assertEquals(Math.toRadians(-68.0), resolved.rightLeg().xRot(), 1e-4);
    }

    @Test
    void humanoidPoseProjectsYsmBonesWhenNoVanillaTracksExist() {
        DummyAnimatable host = new DummyAnimatable();
        OAnimation ysmOnly = OAnimation.getCODEC().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {
                  "loop": true,
                  "animation_length": 1.0,
                  "bones": {
                    "AllBody": { "position": [0, 0, 3] },
                    "UpBody": { "rotation": [10, 0, 0] },
                    "UpperBody": { "rotation": [15, 0, 0] },
                    "Head": { "rotation": [-25, 0, 0] },
                    "LeftArm": { "rotation": [-70, 0, 0] },
                    "LeftForeArm": { "rotation": [-20, 0, 0] },
                    "LeftLeg": { "rotation": [-80, -10, 0] },
                    "LeftLowerLeg": { "rotation": [50, 0, 0] }
                  }
                }
                """)).getOrThrow();
        AnimInstance eval = new AnimInstance(host, ysmOnly);
        SeatPassengerPose pose = SeatPassengerPose.sampleFromAnimation(
                ysmOnly, eval, 0f, 1f, new Vec3(1, 1, 1));
        assertTrue(pose.hasTracks());
        assertFalse(pose.hasVanillaTracks());

        SeatHumanoidPose projected = SeatHumanoidPose.resolve(pose);
        assertNotNull(projected);
        assertEquals(3.0f, projected.rootDz(), 1e-3f);
        assertEquals(Math.toRadians(25.0), projected.body().xRot(), 1e-3);
        assertEquals(0.0, projected.head().xRot(), 1e-3);
        assertNotNull(projected.leftArm());
        assertNotNull(projected.leftLeg());
        assertTrue(projected.leftArm().xRot() < -0.5f, "Forward-raised arm should have negative xRot");
        assertTrue(projected.leftLeg().xRot() < -0.5f, "Forward-extended leg should have negative xRot");
    }

    @Test
    void hipPivotDeltaKeepsHipAnchoredWhenBodyTilts() {
        float xRot = (float) Math.toRadians(30.0);
        // 胯部 (0, 12, 0) 不动
        Vector3f hip = SeatHumanoidPose.hipPivotDelta(0f, 12f, 0f, xRot, 0f, 0f);
        assertEquals(0f, hip.x, 1e-4f);
        assertEquals(0f, hip.y, 1e-4f);
        assertEquals(0f, hip.z, 1e-4f);

        // 躯干顶/头 (0, 0, 0) 前倾 30° 后向前（-Z）移 12*sin(30°)=6 px
        Vector3f shoulder = SeatHumanoidPose.hipPivotDelta(0f, 0f, 0f, xRot, 0f, 0f);
        assertEquals(0f, shoulder.x, 1e-4f);
        assertEquals(6f, Math.abs(shoulder.z), 1e-3f);
        assertTrue(shoulder.y > 0f, "Tilting torso forward lowers shoulder (+Y in vanilla ModelPart)");
    }

    /** 原版应用 180° 减身体偏航。锁定坐姿时模型鼻尖沿定位器 -Z，自由转身保留世界朝向。 */
    @Test
    void seatedBodyUsesNegativeZAndFreeBodyKeepsWorldHeading() {
        var seat = new Quaternionf().rotationYXZ(.73f, -.21f, .17f);
        var facing = new Vector3f(0, 0, -1);
        float locked = SeatHumanoidPose.renderBodyYaw(30, seat, true);
        var model = new Quaternionf(seat).rotateY((float) Math.toRadians(180 - locked));
        assertTrue(model.transform(new Vector3f(facing)).equals(seat.transform(new Vector3f(facing)), 1e-5f));

        var side = new Quaternionf().rotationY((float) Math.PI / 2);
        float free = SeatHumanoidPose.renderBodyYaw(0, side, false);
        var world = new Quaternionf(side).rotateY((float) Math.toRadians(180 - free));
        assertTrue(world.transform(new Vector3f(facing)).equals(new Vector3f(0, 0, 1), 1e-5f));
        assertEquals(0, SeatHumanoidPose.renderBodyYaw(0, new Quaternionf().rotationX((float) Math.PI / 2), false));
    }

    @Test
    void headLookClampsAndFollowsRightHandSigns() {
        // 座椅面向世界北（-Z），玩家面向北（yaw=180°, pitch=0°）→ 相对偏航/俯仰均为 0
        Vec2 forward = SeatHumanoidPose.computeHeadLookRadians(
                Quaternion.IDENTITY, 180f, 0f, 270f, -70f, 45f);
        assertEquals(0f, forward.x, 1e-4f);
        assertEquals(0f, forward.y, 1e-4f);

        // 玩家抬头（MC pitch=-30°）→ 模型右手系 +X 抬头为正
        Vec2 up = SeatHumanoidPose.computeHeadLookRadians(
                Quaternion.IDENTITY, 180f, -30f, 270f, -70f, 45f);
        assertEquals(Math.toRadians(30.0), up.x, 1e-4);
        assertEquals(0f, up.y, 1e-4f);

        // 玩家向左看（MC yaw 从 180° 减到 150°）→ 模型右手系 +Y 左转为正
        Vec2 left = SeatHumanoidPose.computeHeadLookRadians(
                Quaternion.IDENTITY, 150f, 0f, 270f, -70f, 45f);
        assertEquals(0f, left.x, 1e-4f);
        assertEquals(Math.toRadians(30.0), left.y, 1e-4);

        // 超限位裁剪：yaw_limit=90° → ±45°；max_pitch=20° → 上限 20°
        Vec2 clamped = SeatHumanoidPose.computeHeadLookRadians(
                Quaternion.IDENTITY, 90f, -60f, 90f, -70f, 20f);
        assertEquals(Math.toRadians(20.0), clamped.x, 1e-4);
        assertEquals(Math.toRadians(45.0), clamped.y, 1e-4);
    }

    private static final class DummyAnimatable implements IAnimatable<DummyAnimatable> {
        final ModelController modelController = new ModelController(this);
        final AnimController animController = new AnimController(this);
        final Map<String, Object> variables = new ConcurrentHashMap<>();

        @Override public DummyAnimatable getAnimatable() { return this; }
        @Override public @Nullable Level getAnimLevel() { return null; }
        @Override public Vec3 getRenderPosition(Number partialTick) { return Vec3.ZERO; }
        @Override public ModelIndex getDefaultModelIndex() {
            return new ModelIndex("entity", ResourceLocation.withDefaultNamespace("empty"));
        }
        @Override public ModelController getModelController() { return modelController; }
        @Override public AnimController getAnimController() { return animController; }
        @Override public Map<String, Object> getVariables() { return variables; }
        @Override public Matrix4f getWorldPositionMatrix(Number partialTick) { return new Matrix4f(); }
    }
}
