package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.google.gson.JsonObject;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CarControllerSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.MotorbikeControllerSubsystemStaticAttr;
import jme3utilities.math.MyQuaternion;
import net.neoforged.bus.api.BusBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.github.sweetzonzi.machine_max.util.control.SteeringAssist.calculateForce;
import static org.junit.jupiter.api.Assertions.*;

class CarSteeringAssistTest {
    private static final String MULTIPLIER = "steering_assist_multiplier";

    @BeforeAll
    static void registerBus() {
        MachineMax.REGISTER.register(BusBuilder.builder().build());
    }

    @Test
    void carSettingRoundTripsAboveOne() {
        var codec = CarControllerSubsystemStaticAttr.CODEC.codec();
        var input = new JsonObject();
        input.addProperty(MULTIPLIER, 1.5f);
        var attr = codec.parse(JsonOps.INSTANCE, input).getOrThrow();
        assertEquals(1.5f, attr.steeringAssistMultiplier);
        assertEquals(1.5f, codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow()
                .getAsJsonObject().get(MULTIPLIER).getAsFloat());
    }

    @Test
    void carSettingRejectsNegativeAndNonFiniteValues() {
        var codec = CarControllerSubsystemStaticAttr.CODEC.codec();
        var input = new JsonObject();
        for (float value : new float[]{-1f, Float.NaN, Float.POSITIVE_INFINITY}) {
            input.addProperty(MULTIPLIER, value);
            assertTrue(codec.parse(JsonOps.INSTANCE, input).error().isPresent(), "accepted " + value);
        }
    }

    @Test
    void motorbikeDoesNotExposeTheCarSetting() {
        var codec = MotorbikeControllerSubsystemStaticAttr.CODEC.codec();
        var input = new JsonObject();
        input.addProperty(MULTIPLIER, 2f);
        var attr = codec.parse(JsonOps.INSTANCE, input).getOrThrow();
        assertEquals(0f, attr.steeringAssistMultiplier);
        assertFalse(codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow().getAsJsonObject().has(MULTIPLIER));
    }

    @Test
    void multiplierOneSuppliesTheChassisDemandAndDirectionIsStableInReverse() {
        for (float speed : new float[]{10f, -10f}) {
            var force = new Vector3f();
            assertTrue(calculateForce(1f, 600f, speed, 25f, new Quaternion(), force));
            assertEquals(-2400f, force.x, 1e-4f);
            assertTrue(calculateForce(1.5f, 600f, speed, -25f, new Quaternion(), force));
            assertEquals(3600f, force.x, 1e-4f);
        }
    }

    @Test
    void forceFollowsTheRotatedBodySideAxis() {
        Quaternion bodyRotation = new Quaternion().fromAngles(0f, (float) (Math.PI / 2), 0f);
        var force = new Vector3f();
        assertTrue(calculateForce(1f, 600f, 5f, 25f, bodyRotation, force));
        assertEquals(600f, force.length(), 1e-4f);

        Vector3f localForce = MyQuaternion.rotate(bodyRotation.inverse(), force, null);
        assertEquals(-600f, localForce.x, 1e-4f);
        assertEquals(0f, localForce.y, 1e-4f);
        assertEquals(0f, localForce.z, 1e-4f);
    }

    @Test
    void disabledOrDegenerateInputsDoNotApplyForce() {
        var force = new Vector3f();
        Quaternion bodyRotation = new Quaternion();
        assertFalse(calculateForce(0f, 600f, 10f, 25f, bodyRotation, force));
        assertFalse(calculateForce(1f, 0f, 10f, 25f, bodyRotation, force));
        assertFalse(calculateForce(1f, 600f, 0f, 25f, bodyRotation, force));
        assertFalse(calculateForce(1f, 600f, 10f, Float.POSITIVE_INFINITY, bodyRotation, force));
        assertFalse(calculateForce(1f, 600f, 10f, 0f, bodyRotation, force));
        assertFalse(calculateForce(Float.MAX_VALUE, 600f, 10f, 25f, bodyRotation, force));
    }
}
