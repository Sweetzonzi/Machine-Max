package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalLane;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.ThrusterSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ThrusterSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.BusBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.awt.Color;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ThrusterCodecTest {
    private static final ResourceLocation TYPE = ResourceLocation.parse("machine_max:thruster");
    private static final ResourceLocation MODEL = ResourceLocation.parse("test:jet_probe");

    @BeforeAll
    static void registerBus() {
        MachineMax.REGISTER.register(BusBuilder.builder().build());
    }

    private static JsonObject definition(String fields) {
        var input = JsonParser.parseString("{" + fields + "}").getAsJsonObject();
        input.addProperty("type", TYPE.toString());
        return input;
    }

    static ThrusterSubsystemStaticAttr model(String fields) {
        var codec = AbstractSubsystemStaticAttr.CODEC;
        var result = codec.parse(JsonOps.INSTANCE, definition(fields)).getOrThrow();
        assertSame(ThrusterSubsystemStaticAttr.CODEC, result.codec());
        assertEquals(TYPE, result.getType());
        return (ThrusterSubsystemStaticAttr) result;
    }

    @Test
    void bothDispatchTablesAndEffectsRoundTrip() {
        var input = definition("""
                "max_thrust":1000,"max_power":2000,"response_time":0.1,"control_inputs":[],
                "ignition":{"impulse":600,"energy":1200,"stages":[{"thrust":1600,"duration":0.1}]},
                "particles":{"on_destroyed":["test:smoke"],"on_ignite":["test:flash"],"working":["test:plume"]},
                "sounds":{"on_activate":{"sound_id":"test:wake"},"on_ignite":{"sound_id":"test:start","range":24},
                          "working":{"sound_id":"test:loop","range":48}}
                """);
        var codec = AbstractSubsystemStaticAttr.CODEC;
        var model = assertInstanceOf(ThrusterSubsystemStaticAttr.class, codec.parse(JsonOps.INSTANCE, input).getOrThrow());
        var output = codec.encodeStart(JsonOps.INSTANCE, model).getOrThrow().getAsJsonObject();
        assertEquals(input, output);
        assertEquals(model.getParticles(), ((ThrusterSubsystemStaticAttr) codec.parse(JsonOps.INSTANCE, output)
                .getOrThrow()).getParticles());
        assertTrue(model.getControlInputs().isEmpty());
        assertEquals(0.8, model.load(800), 1e-6);
        assertEquals(1, model.load(1600));
        assertThrows(UnsupportedOperationException.class, () -> model.getParticles().working().clear());
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(MODEL, model);
        try {
            var left = install("""
                    "locator":"left","extra_locators":["aux"],"direction":[0,3,4],
                    "apply_to":"sub_part","force_at":"locator"
                    """);
            var right = install("\"locator\":\"right\"");
            assertSame(left.getStaticAttribute(), right.getStaticAttribute());
            assertEquals(ThrusterSubsystemAttr.ApplyTo.ASSEMBLY, right.getApplyTo());
            assertEquals(ThrusterSubsystemAttr.ForceAt.CENTER, right.getForceAt());
            assertEquals(1f, right.getDirection().z());
            assertEquals(.6f, left.getDirection().y());
            assertEquals(.8f, left.getDirection().z());
            for (String scale : List.of("5e-324", "1.7e308")) {
                var axis = install("\"locator\":\"left\",\"direction\":[" + scale + "," + scale + ",0]").getDirection();
                assertEquals(Math.sqrt(.5), axis.x(), 1e-6);
                assertEquals(axis.x(), axis.y());
            }
            assertEquals(List.of(ResourceLocation.parse("test:smoke")), left.getDestroyedParticles());
            var encoded = AbstractSubsystemAttr.CODEC.encodeStart(JsonOps.INSTANCE, left).getOrThrow();
            var decoded = (ThrusterSubsystemAttr) AbstractSubsystemAttr.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
            assertEquals(left.getDirection(), decoded.getDirection());
            assertEquals(left.getExtraLocators(), decoded.getExtraLocators());
            assertEquals(ThrusterSubsystemAttr.ForceAt.LOCATOR, decoded.getForceAt());
            assertEquals(ThrusterSubsystemAttr.ApplyTo.SUB_PART, decoded.getApplyTo());
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(MODEL);
        }
    }

    private static ThrusterSubsystemAttr install(String fields) {
        var input = definition(fields);
        input.addProperty("definition", MODEL.toString());
        var attr = AbstractSubsystemAttr.CODEC.parse(JsonOps.INSTANCE, input).getOrThrow();
        assertSame(ThrusterSubsystemAttr.CODEC, attr.codec());
        assertEquals(TYPE, attr.getType());
        return (ThrusterSubsystemAttr) attr;
    }

    @Test
    void missingOrWrongDefinitionCannotBind() {
        assertThrows(PackContentException.class, () -> install("\"locator\":\"main\""));
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(MODEL, AbstractSubsystemStaticAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"type\":\"machine_max:basic\"}")).getOrThrow());
        try {
            assertThrows(PackContentException.class, () -> install("\"locator\":\"main\""));
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(MODEL);
        }
    }

    @Test
    void lightsRoundTripAndDefaults() {
        var minimal = model("\"max_thrust\":1000,\"lights\":{}");
        assertEquals(ThrusterSubsystemStaticAttr.ThrusterLightAttr.DEFAULT, minimal.getLights());
        assertTrue(minimal.getLights().working().isEmpty());
        assertTrue(minimal.getLights().onIgnite().isEmpty());

        var defaultsOnly = model("""
                "max_thrust":1000,"ignition":{"impulse":200},
                "lights":{"working":{"intensity":18},"on_ignite":{"intensity":45}}
                """);
        var w = defaultsOnly.getLights().working().orElseThrow();
        assertEquals(ThrusterSubsystemStaticAttr.LightType.POINT, w.lightType());
        assertEquals(Color.WHITE, w.color());
        assertEquals(18f, w.intensity());
        assertEquals(ThrusterSubsystemStaticAttr.DEFAULT_WORKING_LIGHT_RANGE, w.range());
        assertEquals(ThrusterSubsystemStaticAttr.DEFAULT_LIGHT_BEAM_ANGLE, w.beamAngle());
        assertEquals(ThrusterSubsystemStaticAttr.DEFAULT_WORKING_NEAR_RADIUS, w.nearRadius());
        assertEquals(0f, w.offset());
        assertEquals(1.0f, w.glow());
        assertEquals(0.5f, w.glare());

        var f = defaultsOnly.getLights().onIgnite().orElseThrow();
        assertEquals(ThrusterSubsystemStaticAttr.LightType.POINT, f.lightType());
        assertEquals(Color.WHITE, f.color());
        assertEquals(45f, f.intensity());
        assertEquals(ThrusterSubsystemStaticAttr.DEFAULT_IGNITION_LIGHT_RANGE, f.range());
        assertEquals(ThrusterSubsystemStaticAttr.DEFAULT_IGNITION_LIGHT_DURATION, f.duration());
        assertEquals(ThrusterSubsystemStaticAttr.DEFAULT_IGNITION_NEAR_RADIUS, f.nearRadius());
        assertEquals(0f, f.offset());
        assertEquals(1.0f, f.glow());
        assertEquals(1.0f, f.glare());

        var input = definition("""
                "max_thrust":1000,"ignition":{"impulse":600},
                "lights":{
                  "working":{"light_type":"spot","color":[80,190,255],"intensity":18,"range":10,
                             "beam_angle":135,"near_radius":0.25,"offset":0.5,"glow":1.25,"glare":0.75},
                  "on_ignite":{"light_type":"spot","color":[255,175,70],"intensity":45,"range":20,
                               "beam_angle":110,"duration":0.25,"near_radius":0.5,"offset":0.25,"glow":1.5,"glare":0.75}
                }
                """);
        var codec = AbstractSubsystemStaticAttr.CODEC;
        var parsed = assertInstanceOf(ThrusterSubsystemStaticAttr.class, codec.parse(JsonOps.INSTANCE, input).getOrThrow());
        var encoded = codec.encodeStart(JsonOps.INSTANCE, parsed).getOrThrow().getAsJsonObject();
        assertEquals(input, encoded);
        var reparsed = assertInstanceOf(ThrusterSubsystemStaticAttr.class, codec.parse(JsonOps.INSTANCE, encoded).getOrThrow());
        assertEquals(parsed.getLights(), reparsed.getLights());

        var decimal = model("""
                "max_thrust":1000,"ignition":{"impulse":600},
                "lights":{
                  "working":{"color":[80,190,255],"intensity":18,"range":10,"near_radius":0.3,"offset":0.15,"glow":1.2,"glare":0.4},
                  "on_ignite":{"color":[255,175,70],"intensity":45,"range":16,"duration":0.25,"near_radius":0.4,"offset":0.15,"glow":1.4,"glare":0.9}
                }
                """);
        var decimalEncoded = codec.encodeStart(JsonOps.INSTANCE, decimal).getOrThrow();
        var decimalReparsed = assertInstanceOf(ThrusterSubsystemStaticAttr.class, codec.parse(JsonOps.INSTANCE, decimalEncoded).getOrThrow());
        assertEquals(decimal.getLights(), decimalReparsed.getLights());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "max_thrust|", "ignition|'ignition':{}", "ignition.energy|'ignition':{'energy':-1,'impulse':1}",
            "ignition.impulse|'ignition':{'impulse':-1}", "response_time|'response_time':-1,'max_thrust':1",
            "max_thrust|'max_thrust':1e100", "max_power|'max_power':-1,'max_thrust':1",
            "max_power|'max_power':1,'ignition':{'impulse':1}",
            "response_time|'response_time':1,'ignition':{'impulse':1}",
            "ignition.stages[0].duration|'ignition':{'stages':[{'thrust':2,'duration':0}]}",
            "ignition.stages[0].thrust|'ignition':{'stages':[{'thrust':0,'duration':0.5}]}",
            "ignition.stages[0]|'ignition':{'stages':[{'thrust':1e38,'duration':10}]}",
            "control_inputs|'max_thrust':1,'control_inputs':[' ']",
            "control_inputs|'max_thrust':1,'control_inputs':['jet','jet']",
            "particles.working|'max_thrust':1,'particles':{'working':['a','b','c','d','e']}",
            "particles.on_ignite|'ignition':{'impulse':1},'particles':{'on_ignite':['a','b','c','d','e']}",
            "particles.working|'max_thrust':1,'particles':{'working':['a','a']}",
            "particles.on_ignite|'max_thrust':1,'particles':{'on_ignite':['test:flash']}",
            "sounds.working.range|'max_thrust':1,'sounds':{'working':{'sound_id':'test:loop','range':-1}}",
            "sounds.on_destroyed.range|'max_thrust':1,'sounds':{'on_destroyed':{'sound_id':'test:end','range':1e90}}",
            "sounds.on_ignite|'max_thrust':1,'sounds':{'on_ignite':{'sound_id':'test:bang'}}",
            "lights.working.intensity|'max_thrust':1,'lights':{'working':{'intensity':0}}",
            "lights.working.intensity|'max_thrust':1,'lights':{'working':{'intensity':5000}}",
            "lights.working.range|'max_thrust':1,'lights':{'working':{'intensity':10,'range':0}}",
            "lights.working.beam_angle|'max_thrust':1,'lights':{'working':{'intensity':10,'beam_angle':0.5}}",
            "lights.working.beam_angle|'max_thrust':1,'lights':{'working':{'intensity':10,'beam_angle':180}}",
            "lights.working.near_radius|'max_thrust':1,'lights':{'working':{'intensity':10,'near_radius':-0.1}}",
            "lights.working.near_radius|'max_thrust':1,'lights':{'working':{'intensity':10,'near_radius':65}}",
            "lights.working.offset|'max_thrust':1,'lights':{'working':{'intensity':10,'offset':-0.1}}",
            "lights.working.offset|'max_thrust':1,'lights':{'working':{'intensity':10,'offset':17}}",
            "lights.working.glow|'max_thrust':1,'lights':{'working':{'intensity':10,'glow':-1}}",
            "lights.working.glare|'max_thrust':1,'lights':{'working':{'intensity':10,'glare':-1}}",
            "color|'max_thrust':1,'lights':{'working':{'intensity':10,'color':[255,0]}}",
            "color|'max_thrust':1,'lights':{'working':{'intensity':10,'color':[256,0,0]}}",
            "light_type|'max_thrust':1,'lights':{'working':{'intensity':10,'light_type':'beam'}}",
            "lights.on_ignite|'max_thrust':1,'lights':{'on_ignite':{'intensity':20}}",
            "lights.on_ignite.duration|'ignition':{'impulse':1},'lights':{'on_ignite':{'intensity':20,'duration':0}}",
            "lights.on_ignite.duration|'ignition':{'impulse':1},'lights':{'on_ignite':{'intensity':20,'duration':12}}"
    })
    void rejectsInvalidDefinitionWithPath(String probe) {
        var fields = probe.split("\\|", -1);
        var error = AbstractSubsystemStaticAttr.CODEC.parse(JsonOps.INSTANCE, definition(fields[1])).error().orElseThrow();
        assertTrue(error.message().contains(fields[0]), error::message);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "direction|'direction':[0,0,0]", "direction|'direction':[1,2]", "direction|'direction':[0,1e999,1]",
            "apply_to|'apply_to':'all'", "force_at|'force_at':'root'", "extra_locators|'extra_locators':['jet']",
            "extra_locators|'extra_locators':[' ']", "extra_locators|'extra_locators':['b','b']"
    })
    void rejectsInvalidInstallationWithPath(String probe) {
        var fields = probe.split("\\|");
        var input = definition(fields[1]);
        input.addProperty("definition", MODEL.toString());
        input.addProperty("locator", "jet");
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(MODEL, model("'max_thrust':1"));
        try {
            var error = AbstractSubsystemAttr.CODEC.parse(JsonOps.INSTANCE, input).error().orElseThrow();
            assertTrue(error.message().contains(fields[0]), error::message);
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(MODEL);
        }
    }

    @Test
    void priorityThenChannelThenMaximumAndSourceRelease() {
        assertSame(SignalPins.IGNITE, SignalPins.byId("ignite"));
        assertTrue(SignalPins.IGNITE.playerControllable());
        assertEquals(SignalLane.EVENT, SignalPins.IGNITE.lane());
        assertTrue(SignalPins.IGNITE.acceptsValue(null));
        assertFalse(SignalPins.IGNITE.acceptsValue(1f));
        var slots = SignalPins.THROTTLE.slotKeys(List.of("manual", "auto"));
        var manual = new SignalChannel(SignalPins.THROTTLE);
        var auto = new SignalChannel(SignalPins.THROTTLE);
        var channels = Map.of(slots[0], manual, slots[1], auto);
        var a = new Sender();
        var b = new Sender();
        manual.put(a, .25f);
        manual.put(b, .5f);
        auto.put(a, .75f);
        assertEquals(.5f, ThrusterInputs.selectThrottle(channels, slots));
        auto.put(a, 1.5f, 1);
        assertEquals(1f, ThrusterInputs.selectThrottle(channels, slots));
        auto.put(a, Float.NaN, 9);
        manual.put(b, EmptySignal.INSTANCE);
        assertEquals(.25f, ThrusterInputs.selectThrottle(channels, slots));
        manual.remove(a);
        assertEquals(0, ThrusterInputs.selectThrottle(channels, slots));
    }

    @Test
    void directZeroExpiresAfterOneStepAndPendingPulsesDoNotSurviveRemoval() {
        var inputs = new ThrusterInputs(List.of("auto"));
        var channel = new SignalChannel(SignalPins.THROTTLE);
        var source = new Sender();
        channel.put(source, 1f);
        var channels = Map.of(SignalPins.THROTTLE.slotKey("auto"), channel);
        inputs.request(false);
        inputs.request(false);
        inputs.begin();
        assertTrue(inputs.requested);
        inputs.direct = 0;
        assertEquals(0, inputs.throttle(channels));
        inputs.begin();
        assertFalse(inputs.requested);
        assertEquals(1f, inputs.throttle(channels));
        inputs.request(true);
        assertTrue(inputs.requested);
        inputs.request(false);
        inputs.clear();
        inputs.begin();
        assertFalse(inputs.requested);
    }

    private static final class Sender implements ISignalSender {
        public Map<String, List<String>> getTargetNames() { return Map.of(); }
        public Map<String, Map<String, ISignalReceiver>> getTargets() { return Map.of(); }
    }
}
