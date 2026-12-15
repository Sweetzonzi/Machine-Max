package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.anim.KeyAnimData;
import cn.solarmoon.spark_core.animation.anim.origin.Loop;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OLocator;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import com.google.gson.JsonPrimitive;
import com.jme3.bullet.RotationOrder;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JointTargetSamplerTest {
    private static final float EPSILON = 1e-5f;
    private static final Vec3 UNIT_SCALE = new Vec3(1, 1, 1);

    @Test
    void kneeTargetOnlyUsesTheDrivingSubPartAtEveryVariantScale() {
        OLocator socket = new OLocator(new Vec3(0, 1, 0), Vec3.ZERO);
        var bones = new LinkedHashMap<String, OBone>();
        bones.put("hip", new OBone("hip", null, Vec3.ZERO, new Vec3(0, 0, 0.3), new LinkedHashMap<>(), List.of(), null));
        bones.put("thigh", new OBone("thigh", "hip", Vec3.ZERO, Vec3.ZERO, new LinkedHashMap<>(), List.of(), null));
        bones.put("knee", new OBone("knee", "thigh", socket.getOffset(), Vec3.ZERO,
                new LinkedHashMap<>(Map.of("socket", socket)), List.of(), null));
        new OModel(16, 16, bones);
        var chain = JointTargetSampler.locatorBoneChain(socket, "thigh");
        assertEquals(List.of("knee", "thigh"), chain.stream().map(OBone::getName).toList());
        assertTrue(JointTargetSampler.locatorBoneChain(socket, "other").isEmpty());
        assertEquals(3, JointTargetSampler.locatorBoneChain(socket, "").size());

        float knee = (float) Math.toRadians(-12.5);
        Quaternion connectorFrame = new Quaternion().fromAngles(0f, (float) Math.PI, 0f);
        for (float scale : new float[]{0.7f, 1f, 1.5f}) {
            Transform rest = new Transform(new Vector3f(0, scale, 0), new Quaternion());
            for (double hip : new double[]{32.5, 0, -32.5}) {
                var pose = Map.of("hip", new KeyAnimData(Vec3.ZERO, new Vec3(Math.toRadians(hip), 0, 0), UNIT_SCALE),
                        "knee", new KeyAnimData(Vec3.ZERO, new Vec3(knee, 0, 0), UNIT_SCALE));
                Transform animated = JointTargetSampler.animatedLocator(socket, chain, pose::get, scale, new Transform());
                var target = JointTargetSampler.sample(rest, animated, connectorFrame, RotationOrder.XYZ);
                assertVectorEquals(Vector3f.ZERO, target.translation());
                assertEquals(knee, JointTargetSampler.servoTarget(target, Axis.XR), EPSILON);
            }
        }
    }

    @Test
    void startBoneRetainsItsPivotAnimationAndSocketPreRotationInBodySpace() {
        float angle = (float) Math.toRadians(18);
        OLocator socket = new OLocator(new Vec3(1, 2, 0), new Vec3(0, 0, angle));
        new OBone("arm", null, new Vec3(1, 1, 0), new Vec3(0, 0, -angle),
                new LinkedHashMap<>(Map.of("socket", socket)), List.of(), null);
        var chain = JointTargetSampler.locatorBoneChain(socket, "arm");
        Transform center = new Transform(new Vector3f(0.5f, 1f, 0f),
                new Quaternion().fromAngles(0f, 0f, (float) Math.PI / 2));
        Transform rest = JointTargetSampler.animatedLocator(socket, chain, name -> null, 0.7f, center);
        assertVectorEquals(new Vector3f(0.7f * (1 + (float) Math.cos(angle)) - 1,
                0.5f - 0.7f * (1 + (float) Math.sin(angle)), 0), rest.getTranslation());
        assertVectorEquals(new Vector3f(0, -1, 0),
                rest.getRotation().toRotationMatrix().mult(Vector3f.UNIT_X, new Vector3f()));

        var pose = new KeyAnimData(Vec3.ZERO, new Vec3(0, 0, angle), UNIT_SCALE);
        Transform animated = JointTargetSampler.animatedLocator(socket, chain, name -> pose, 0.7f, center);
        assertVectorEquals(new Vector3f(0.4f, -0.2f, 0), animated.getTranslation());
        var target = JointTargetSampler.sample(rest, animated, rest.getRotation(), RotationOrder.XYZ);
        assertVectorEquals(new Vector3f(0, 0, angle), target.rotation());
    }

    @Test
    void wholeModelSliderScalesTravelOnceAndKeepsOrientationWhenAnAxisCollapses() {
        OLocator socket = new OLocator(new Vec3(0, 1, 0), Vec3.ZERO);
        new OBone("door", null, Vec3.ZERO, Vec3.ZERO, new LinkedHashMap<>(Map.of("socket", socket)), List.of(), null);
        var chain = JointTargetSampler.locatorBoneChain(socket, "");
        var slide = new KeyAnimData(new Vec3(0.4, 0, 0), Vec3.ZERO, new Vec3(0, 2, 1));
        for (float scale : new float[]{0.7f, 1f, 1.5f}) {
            Transform rest = new Transform(new Vector3f(0, scale, 0), new Quaternion());
            Transform animated = JointTargetSampler.animatedLocator(socket, chain, name -> slide, scale, new Transform());
            var target = JointTargetSampler.sample(rest, animated, new Quaternion(), RotationOrder.XYZ);
            assertVectorEquals(new Vector3f(0.4f * scale, scale, 0), target.translation());
            assertVectorEquals(Vector3f.ZERO, target.rotation());
        }
    }

    @Test
    void onlyOnceReleasesAtTheEndOfTheClip() {
        assertDriveWindow(new JsonPrimitive(false), Loop.ONCE, false);
        assertDriveWindow(new JsonPrimitive("once"), Loop.ONCE, false);
        assertDriveWindow(new JsonPrimitive("hold_on_last_frame"), Loop.HOLD_ON_LAST_FRAME, true);
        assertDriveWindow(new JsonPrimitive(true), Loop.TRUE, true);
    }

    private static void assertDriveWindow(JsonPrimitive json, Loop expectedMode, boolean drivesAtEnd) {
        Loop mode = Loop.getCODEC().parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(expectedMode, mode);
        assertTrue(JointTargetSampler.hasDriveTarget(mode, 0.9f, 1f, 1f));
        assertEquals(drivesAtEnd, JointTargetSampler.hasDriveTarget(mode, 1f, 1f, 1f));
        assertEquals(drivesAtEnd, JointTargetSampler.hasDriveTarget(mode, 1.1f, 1f, 1f));
        assertFalse(JointTargetSampler.hasDriveTarget(mode, 0.9f, 1f, 0f));
    }

    @Test
    void unchangedLocatorProducesZeroTarget() {
        Transform locator = new Transform(new Vector3f(1f, 2f, 3f), new Quaternion());

        JointTargetSampler.Target target = JointTargetSampler.sample(
                locator, locator.clone(), new Quaternion(), RotationOrder.XYZ);

        assertVectorEquals(Vector3f.ZERO, target.translation());
        assertVectorEquals(Vector3f.ZERO, target.rotation());
    }

    @Test
    void translationDeltaIsExpressedInTheJointFrame() {
        Transform rest = new Transform(new Vector3f(1f, 2f, 3f), new Quaternion());
        Transform animated = new Transform(new Vector3f(2f, 2f, 3f), new Quaternion());
        Quaternion jointFrame = new Quaternion().fromAngles(0f, 0f, (float) Math.PI / 2f);

        JointTargetSampler.Target target = JointTargetSampler.sample(
                rest, animated, jointFrame, RotationOrder.XYZ);

        assertVectorEquals(new Vector3f(0f, -1f, 0f), target.translation());
        assertVectorEquals(Vector3f.ZERO, target.rotation());
    }

    @Test
    void rotationDeltaIsExpressedInTheJointFrame() {
        Quaternion jointFrame = new Quaternion().fromAngles(0f, 0f, (float) Math.PI / 2f);
        Quaternion localDelta = new Quaternion().fromAngles(0.3f, 0f, 0f);
        Transform rest = new Transform(Vector3f.ZERO, jointFrame);
        Transform animated = new Transform(Vector3f.ZERO, jointFrame.mult(localDelta));

        JointTargetSampler.Target target = JointTargetSampler.sample(
                rest, animated, jointFrame, RotationOrder.XYZ);

        assertVectorEquals(Vector3f.ZERO, target.translation());
        assertEquals(0.3f, target.rotation().x, EPSILON);
        assertEquals(0f, target.rotation().y, EPSILON);
        assertEquals(0f, target.rotation().z, EPSILON);
    }

    @Test
    void eulerExtractionMatchesEverySupportedRotationOrder() {
        Vector3f expected = new Vector3f(0.2f, -0.35f, 0.4f);
        for (RotationOrder order : RotationOrder.values()) {
            Quaternion combined = new Quaternion();
            for (char axis : order.name().toCharArray()) {
                Quaternion step = switch (axis) {
                    case 'X' -> new Quaternion().fromAngles(expected.x, 0f, 0f);
                    case 'Y' -> new Quaternion().fromAngles(0f, expected.y, 0f);
                    case 'Z' -> new Quaternion().fromAngles(0f, 0f, expected.z);
                    default -> throw new IllegalStateException("Unexpected rotation axis: " + axis);
                };
                combined = step.mult(combined);
            }

            JointTargetSampler.Target target = JointTargetSampler.sample(
                    new Transform(), new Transform(Vector3f.ZERO, combined), new Quaternion(), order);

            assertVectorEquals(expected, target.rotation());
        }
    }

    @Test
    void bulletXyzPreservesBlockbenchIntrinsicZyxAnglesOnAlignedMount() {
        OLocator socket = new OLocator(Vec3.ZERO, Vec3.ZERO);
        new OBone("hip", null, Vec3.ZERO, Vec3.ZERO, new LinkedHashMap<>(Map.of("socket", socket)), List.of(), null);
        Vec3 angles = new Vec3(Math.toRadians(30), Math.toRadians(20), Math.toRadians(10));
        var pose = new KeyAnimData(Vec3.ZERO, angles, UNIT_SCALE);
        var animated = JointTargetSampler.animatedLocator(socket, JointTargetSampler.locatorBoneChain(socket, "hip"),
                name -> pose, 0.7f, new Transform());
        Quaternion frame = new Quaternion().fromAngles(0f, (float) Math.PI, 0f);
        var target = JointTargetSampler.sample(new Transform(), animated, frame, RotationOrder.XYZ);
        assertEquals(angles.x, JointTargetSampler.servoTarget(target, Axis.XR), EPSILON);
        assertEquals(-angles.y, JointTargetSampler.servoTarget(target, Axis.YR), EPSILON);
        assertEquals(angles.z, JointTargetSampler.servoTarget(target, Axis.ZR), EPSILON);
    }

    @Test
    void connectorYawFollowsTheEditorForBothDoorDirections() {
        Quaternion frame = new Quaternion().fromAngles(0f, (float) Math.PI, 0f);
        for (float degrees : new float[]{-80, -75, 30, 75, 80}) {
            float yaw = (float) Math.toRadians(degrees);
            var animated = new Transform(Vector3f.ZERO, new Quaternion().fromAngles(0, yaw, 0));
            for (var order : List.of(RotationOrder.ZYX, RotationOrder.XYZ)) {
                var target = JointTargetSampler.sample(new Transform(), animated, frame, order);
                assertEquals(-yaw, JointTargetSampler.servoTarget(target, Axis.YR), EPSILON);
                assertEquals(0, JointTargetSampler.servoTarget(target, Axis.XR), EPSILON);
                assertEquals(0, JointTargetSampler.servoTarget(target, Axis.ZR), EPSILON);
            }
        }
    }

    @Test
    void servoTargetsNegateAllJointAnglesAndPreserveTranslation() {
        JointTargetSampler.Target target = new JointTargetSampler.Target(
                new Vector3f(1f, -2f, 3f), new Vector3f(0.1f, -0.2f, 0.3f));

        assertEquals(1f, JointTargetSampler.servoTarget(target, Axis.X));
        assertEquals(-2f, JointTargetSampler.servoTarget(target, Axis.Y));
        assertEquals(0.2f, JointTargetSampler.servoTarget(target, Axis.YR));
        assertEquals(-0.2f, JointTargetSampler.servoTarget(
                new JointTargetSampler.Target(Vector3f.ZERO, new Vector3f(0f, 0.2f, 0f)), Axis.YR));
        assertEquals(-0.1f, JointTargetSampler.servoTarget(target, Axis.XR));
        assertEquals(-0.3f, JointTargetSampler.servoTarget(target, Axis.ZR));
    }

    private static void assertVectorEquals(Vector3f expected, Vector3f actual) {
        assertEquals(expected.x, actual.x, EPSILON);
        assertEquals(expected.y, actual.y, EPSILON);
        assertEquals(expected.z, actual.z, EPSILON);
    }
}
