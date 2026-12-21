package io.github.sweetzonzi.machine_max.subsystem;

import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.SubsystemKinds;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicSubsystemDynamicAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.JointDriverAxisAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.JointDriverSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SeatSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.JointDriverSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.SeatSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 子系统类型登记与分派 Codec 的契约。
 *
 * <p>覆盖：内置登记两侧配对、类型身份从登记表派生、未知类型与非法 {@code type} 在解码入口
 * 被拒绝、型号缺失与型号类型不匹配在解码构造期被拒绝、编码回写权威类型 ID。</p>
 *
 * <p>断言只统计 {@code machine_max:} 命名空间的内置 ID；探针型号使用
 * {@code machine_max_test:}，不依赖真实内容包。</p>
 */
class SubsystemKindDispatchTest {

    /** 已开放的内置类型 ID，用于核对登记集合而不是内容构成。 */
    static final List<String> BUILTIN_IDS = List.of(
            "basic", "seat", "item_storage", "engine", "motor", "car_controller",
            "motorbike_controller", "track_controller", "track_driver", "gearbox", "transmission",
            "joint_driver", "wheel_driver", "turret_driver", "light",
            "launcher", "ammo_loader", "ammo_rack", "weapon_controller", "camera", "sight",
            "regen_ammo_rack", "reactive_armor");

    /** 字段契约未定稿、因此没有登记的开发中类型。 */
    static final List<String> WIP_IDS = List.of("scriptable", "battery");

    static final ResourceLocation PROBE_DEFINITION = ResourceLocation.parse("machine_max_test:probe");

    /**
     * 纯 JUnit 不经过模组构造，Spark 的 ObjectRegister 没有总线；子系统类型表的静态初始化需要它。
     */
    @org.junit.jupiter.api.BeforeAll
    static void registerBus() {
        io.github.sweetzonzi.machine_max.MachineMax.REGISTER.register(
                net.neoforged.bus.api.BusBuilder.builder().build());
    }

    @AfterEach
    void clearProbeDefinition() {
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(PROBE_DEFINITION);
    }

    @Test
    void builtinTypesAreRegisteredOnBothCodecSlots() {
        assertEquals(BUILTIN_IDS.size(), new HashSet<>(BUILTIN_IDS).size(), "内置类型 ID 不应重复");
        for (String name : BUILTIN_IDS) {
            ResourceLocation id = ResourceLocation.parse("machine_max:" + name);
            SubsystemKinds.Kind kind = SubsystemKinds.get(id, SubsystemKinds.Slot.INSTALL);
            assertNotNull(kind.installCodec(), name);
            assertNotNull(kind.staticCodec(), name);
            assertEquals(id, SubsystemKinds.nameOf(kind.installCodec(), SubsystemKinds.Slot.INSTALL), name);
            assertEquals(id, SubsystemKinds.nameOf(kind.staticCodec(), SubsystemKinds.Slot.STATIC), name);
        }
    }

    @Test
    void wipTypesAreNotRegistered() {
        for (String name : WIP_IDS) {
            ResourceLocation id = ResourceLocation.parse("machine_max:" + name);
            assertThrows(PackContentException.class,
                    () -> SubsystemKinds.get(id, SubsystemKinds.Slot.INSTALL), name);
            assertThrows(PackContentException.class,
                    () -> parseInstall("{\"type\":\"" + id + "\"}"), name);
        }
    }

    @Test
    void legacyTrackDriveIdDecodesAsCanonicalTrackDriver() {
        ResourceLocation legacy = ResourceLocation.parse("machine_max:track_drive");
        ResourceLocation canonical = ResourceLocation.parse("machine_max:track_driver");
        SubsystemKinds.Kind kind = SubsystemKinds.get(legacy, SubsystemKinds.Slot.INSTALL);
        assertSame(SubsystemKinds.get(canonical, SubsystemKinds.Slot.INSTALL), kind);
        assertSame(kind, SubsystemKinds.get(legacy, SubsystemKinds.Slot.STATIC));
        assertEquals(canonical, SubsystemKinds.nameOf(kind.installCodec(), SubsystemKinds.Slot.INSTALL));
        assertEquals(canonical, SubsystemKinds.nameOf(kind.staticCodec(), SubsystemKinds.Slot.STATIC));

        AbstractSubsystemStaticAttr staticAttr = parseStatic("{\"type\":\"machine_max:track_drive\"}");
        assertEquals(canonical, staticAttr.getType());
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(PROBE_DEFINITION, staticAttr);
        AbstractSubsystemAttr install = parseInstall("{\"type\":\"machine_max:track_drive\"," +
                "\"definition\":\"machine_max_test:probe\",\"connector\":\"probe_connector\"}");
        assertEquals(canonical, install.getType());
    }

    @Test
    void unknownTypeIsAContentError() {
        PackContentException failure = assertThrows(PackContentException.class,
                () -> parseInstall("{\"type\":\"machine_max:not_a_type\"}"));
        assertTrue(failure.getUserMessage().getString().contains("machine_max:not_a_type"),
                failure.getUserMessage().getString());
    }

    @Test
    void typeFieldMustBePresentAndNonEmptyString() {
        for (String json : List.of("{}", "{\"type\":null}", "{\"type\":\"\"}", "{\"type\":42}", "[]")) {
            assertThrows(PackContentException.class, () -> parseInstall(json), "install: " + json);
            assertThrows(PackContentException.class, () -> parseStatic(json), "static: " + json);
        }
    }

    @Test
    void codecMustBeRegisteredInItsOwnSlot() {
        assertThrows(PackContentException.class,
                () -> SubsystemKinds.nameOf(BasicSubsystemDynamicAttr.CODEC, SubsystemKinds.Slot.STATIC));
    }

    @Test
    void installAttributeBindsDefinitionAndRoundTrips() {
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(PROBE_DEFINITION,
                parseStatic("{\"type\":\"machine_max:basic\",\"basic_durability\":12}"));

        AbstractSubsystemAttr attr = parseInstall(
                "{\"type\":\"machine_max:basic\",\"definition\":\"" + PROBE_DEFINITION + "\"}");

        assertInstanceOf(BasicSubsystemDynamicAttr.class, attr);
        assertEquals(ResourceLocation.parse("machine_max:basic"), attr.getType());
        assertEquals(12.0f, attr.getBasicDurability());

        var encoded = AbstractSubsystemAttr.CODEC.encodeStart(JsonOps.INSTANCE, attr).getOrThrow().getAsJsonObject();
        assertEquals("machine_max:basic", encoded.get("type").getAsString());
        assertEquals(PROBE_DEFINITION.toString(), encoded.get("definition").getAsString());
    }

    @Test
    void seatInstallationTargetingOverridesModelAndInheritsWhenOmitted() {
        ViewpointTargeting modelCapability = new ViewpointTargeting(64f, 32f, null, 0f);
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(PROBE_DEFINITION,
                SeatSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE,
                        JsonParser.parseString("{\"targeting\":{\"search_range\":64,\"identify_range\":32}}"))
                        .getOrThrow());

        SeatSubsystemAttr inherited = assertInstanceOf(SeatSubsystemAttr.class, parseInstall(
                "{\"type\":\"machine_max:seat\",\"definition\":\"" + PROBE_DEFINITION
                        + "\",\"locator\":\"probe_seat\"}"));
        assertEquals(modelCapability, inherited.getTargeting());

        ViewpointTargeting installationCapability = new ViewpointTargeting(128f, 64f, 128f, 0.25f);
        SeatSubsystemAttr overridden = assertInstanceOf(SeatSubsystemAttr.class, parseInstall(
                "{\"type\":\"machine_max:seat\",\"definition\":\"" + PROBE_DEFINITION
                        + "\",\"locator\":\"probe_seat\",\"targeting\":"
                        + "{\"search_range\":128,\"identify_range\":64,\"lock_range\":128,\"night_vision\":0.25}}"));
        assertEquals(installationCapability, overridden.getTargeting());
        assertNotEquals(inherited.getTargeting(), overridden.getTargeting());

        DataResult<AbstractSubsystemAttr> invalid = AbstractSubsystemAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"type\":\"machine_max:seat\",\"definition\":\"" + PROBE_DEFINITION
                        + "\",\"locator\":\"probe_seat\",\"targeting\":{\"search_range\":64,\"lock_range\":96}}"));
        assertTrue(invalid.error().isPresent());
        assertTrue(invalid.error().get().message().contains("lock_range"));
    }

    @Test
    void jointDriverDefinitionAndInstallDecodeThroughRegisteredCodecs() {
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(PROBE_DEFINITION,
                parseStatic("""
                        {"type":"machine_max:joint_driver",
                         "axes":{"YR":{"max_force":1200,"max_speed":90}}}
                        """));

        AbstractSubsystemStaticAttr staticAttr = MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.get(PROBE_DEFINITION);
        assertInstanceOf(JointDriverSubsystemStaticAttr.class, staticAttr);
        JointDriverSubsystemStaticAttr jointStatic = (JointDriverSubsystemStaticAttr) staticAttr;
        assertEquals("XYZ", jointStatic.getRotationOrder());
        var explicit = assertInstanceOf(JointDriverSubsystemStaticAttr.class, parseStatic("""
                {"type":"machine_max:joint_driver","rotation_order":"ZYX",
                 "axes":{"YR":{"max_force":1200,"max_speed":90}}}
                """));
        assertEquals("ZYX", explicit.getRotationOrder());
        assertEquals(1200f, jointStatic.getAxes().get(Axis.YR).maxForce());
        assertEquals(90f, jointStatic.getAxes().get(Axis.YR).maxSpeed());
        assertFalse(jointStatic.getAxes().get(Axis.YR).spring());

        AbstractSubsystemAttr install = parseInstall("""
                {"type":"machine_max:joint_driver","definition":"machine_max_test:probe",
                 "connector":"door_hinge"}
                """);

        assertInstanceOf(JointDriverSubsystemAttr.class, install);
        assertEquals("door_hinge", ((JointDriverSubsystemAttr) install).getControlledConnector());
    }

    @Test
    void springAxesCanInheritOverrideAndCombineWithServo() {
        var definition = assertInstanceOf(JointDriverSubsystemStaticAttr.class, parseStatic("""
                {"type":"machine_max:joint_driver","axes":{
                    "X":{"spring":true},
                    "XR":{"stiffness":0.8,"damping":0},
                    "YR":{"max_force":5,"max_speed":900,"damping":0.066}
                }}
                """));
        var inherited = definition.axes.get(Axis.X);
        assertTrue(inherited.spring());
        assertTrue(inherited.stiffness().isEmpty() && inherited.damping().isEmpty());
        var spring = definition.axes.get(Axis.XR);
        assertTrue(spring.spring());
        assertEquals(0f, spring.maxForce());
        assertEquals(0.8f, spring.stiffness().orElseThrow());
        assertEquals(0f, spring.damping().orElseThrow());
        var mixed = definition.axes.get(Axis.YR);
        assertTrue(mixed.spring());
        assertEquals(5f, mixed.maxForce());
        assertEquals(0.066f, mixed.damping().orElseThrow());
        for (var axis : definition.axes.values()) {
            var json = JointDriverAxisAttr.CODEC.encodeStart(JsonOps.INSTANCE, axis).getOrThrow();
            assertEquals(axis, JointDriverAxisAttr.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow());
        }
    }

    @Test
    void jointDriverMergesOnlyDeclaredAxesBeforeValidating() {
        var definition = assertInstanceOf(JointDriverSubsystemStaticAttr.class, parseStatic("""
                {"type":"machine_max:joint_driver",
                 "linear":{"max_force":1600,"max_feedforward":300},
                 "angular":{"spring":true,"stiffness":0.8,"damping":0.066,
                            "max_force":8,"max_speed":900,"max_feedforward":15},
                 "axes":{"X":{"max_speed":0.12},"Z":{"max_speed":0.8,"max_feedforward":0},
                         "XR":{},"YR":{"max_force":2,"damping":0,"max_feedforward":5},
                         "ZR":{"spring":false}}}
                """));
        assertEquals(java.util.Set.of(Axis.X, Axis.Z, Axis.XR, Axis.YR, Axis.ZR), definition.axes.keySet());
        var x = definition.axes.get(Axis.X);
        assertEquals(1600f, x.maxForce());
        assertEquals(0.12f, x.maxSpeed());
        assertFalse(x.spring());
        assertEquals(300f, x.maxFeedforward());
        assertEquals(0f, definition.axes.get(Axis.Z).maxFeedforward());
        var xr = definition.axes.get(Axis.XR);
        assertEquals(8f, xr.maxForce());
        assertEquals(15f, xr.maxFeedforward());
        assertEquals(0.066f, xr.damping().orElseThrow());
        var yr = definition.axes.get(Axis.YR);
        assertEquals(900f, yr.maxSpeed());
        assertEquals(2f, yr.maxForce());
        assertEquals(0.8f, yr.stiffness().orElseThrow());
        assertEquals(0f, yr.damping().orElseThrow());
        assertEquals(5f, yr.maxFeedforward());
        var zr = definition.axes.get(Axis.ZR);
        assertFalse(zr.spring());
        assertTrue(zr.stiffness().isEmpty() && zr.damping().isEmpty());

        var saved = AbstractSubsystemStaticAttr.CODEC.encodeStart(JsonOps.INSTANCE, definition).getOrThrow();
        var restored = assertInstanceOf(JointDriverSubsystemStaticAttr.class, parseStatic(saved.toString()));
        assertEquals(definition.axes, restored.axes);
    }

    @Test
    void jointDriverRejectsIncompleteOrInvalidEffectiveAxes() {
        for (String json : List.of(
                """
                {"angular":{"spring":true},"axes":{}}
                """, """
                {"linear":{"max_force":2},"axes":{"X":{"spring":true}}}
                """, """
                {"angular":{"max_speed":30},"axes":{"X":{"max_force":5}}}
                """, """
                {"angular":{"max_feedforward":2},"axes":{"XR":{}}}
                """, """
                {"linear":{"spring":true,"max_feedforward":-1},"axes":{"Y":{}}}
                """, """
                {"angular":{"spring":true},"axes":{"XR":{"max_feedforward":-1}}}
                """, """
                {"angular":{"spring":true},"axes":{"YR":{"spring":false}}}
                """, """
                {"linear":{"spring":true},"axes":{"XN":{}}}
                """)) {
            assertTrue(JointDriverSubsystemStaticAttr.CODEC.codec()
                    .parse(JsonOps.INSTANCE, JsonParser.parseString(json)).isError(), json);
        }
    }

    @Test
    void jointDriveRejectsEmptyAxesUnpairedServoAndInvalidCoefficients() {
        for (String json : List.of("{}", "{\"spring\":false}", "{\"max_speed\":3}",
                "{\"spring\":true,\"max_force\":2}", "{\"spring\":true,\"stiffness\":-1}",
                "{\"stiffness\":3,\"damping\":-1}", "{\"max_speed\":900,\"max_force\":0}")) {
            assertTrue(JointDriverAxisAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json))
                    .error().isPresent(), json);
        }
    }

    @Test
    void definitionOfAnotherTypeIsAContentError() {
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(PROBE_DEFINITION,
                parseStatic("{\"type\":\"machine_max:item_storage\"}"));

        PackContentException failure = assertThrows(PackContentException.class, () -> parseInstall(
                "{\"type\":\"machine_max:basic\",\"definition\":\"" + PROBE_DEFINITION + "\"}"));
        assertTrue(failure.getUserMessage().getString().contains(PROBE_DEFINITION.toString()),
                failure.getUserMessage().getString());
    }

    @Test
    void missingDefinitionIsAContentError() {
        PackContentException failure = assertThrows(PackContentException.class, () -> parseInstall(
                "{\"type\":\"machine_max:basic\",\"definition\":\"machine_max_test:absent\"}"));
        assertTrue(failure.getUserMessage().getString().contains("machine_max_test:absent"),
                failure.getUserMessage().getString());
    }

    private static AbstractSubsystemAttr parseInstall(String json) {
        return AbstractSubsystemAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
    }

    private static AbstractSubsystemStaticAttr parseStatic(String json) {
        return AbstractSubsystemStaticAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
    }
}
