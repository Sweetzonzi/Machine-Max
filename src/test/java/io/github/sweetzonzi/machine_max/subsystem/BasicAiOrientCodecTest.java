package io.github.sweetzonzi.machine_max.subsystem;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicAiSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetRelation;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code basic_ai} 型号 {@code orient.target_relations} 的核心编解码与路径报错契约。
 */
class BasicAiOrientCodecTest {

    private static final ResourceLocation PROBE_DEFINITION = ResourceLocation.parse("machine_max_test:probe_ai");

    @BeforeAll
    static void registerBus() {
        io.github.sweetzonzi.machine_max.MachineMax.REGISTER.register(
                net.neoforged.bus.api.BusBuilder.builder().build());
    }

    @Test
    void omittedAndEmptyOrientNormalizeWhileExplicitEmptyTableSurvivesRoundTrip() {
        BasicAiSubsystemStaticAttr omitted = parseModel(modelJson(null));
        assertEquals(Optional.empty(), omitted.getOrient().targetRelations());
        assertFalse(JsonParser.parseString(encodeModel(omitted)).getAsJsonObject().has("orient"));

        assertEquals(Optional.empty(), parseModel(modelJson("{}")).getOrient().targetRelations());

        BasicAiSubsystemStaticAttr emptyTable = parseModel(modelJson("{\"target_relations\":[]}"));
        assertTrue(emptyTable.getOrient().targetRelations().isPresent());
        assertTrue(emptyTable.getOrient().targetRelations().orElseThrow().isEmpty());
        BasicAiSubsystemStaticAttr reparsed = parseModel(encodeModel(emptyTable));
        assertTrue(reparsed.getOrient().targetRelations().orElseThrow().isEmpty());
    }

    @Test
    void ruleTableRoundTripsAllSelectorsInOrderAndEncodesFlatObjects() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("""
                {"target_relations":[
                  {"type":"team","relation":"unknown","name":"blue"},
                  {"type":"entity_type","relation":"neutral","id":"minecraft:villager"},
                  {"type":"entity_type_tag","relation":"hostile","id":"minecraft:skeletons"},
                  {"type":"hostility","relation":"friendly","value":"passive"},
                  {"type":"any","relation":"hostile"}
                ]}"""));

        List<TargetRelationRule> rules = attr.getOrient().targetRelations().orElseThrow();
        assertEquals(5, rules.size());
        assertEquals(TargetRelation.UNKNOWN, rules.get(0).relation());
        assertEquals("blue", assertInstanceOf(TargetRelationRule.TeamSelector.class, rules.get(0).selector()).name());
        assertEquals(ResourceLocation.parse("minecraft:villager"),
                assertInstanceOf(TargetRelationRule.EntityTypeSelector.class, rules.get(1).selector()).entityType());
        assertEquals(ResourceLocation.parse("minecraft:skeletons"),
                assertInstanceOf(TargetRelationRule.EntityTypeTagSelector.class, rules.get(2).selector()).tag().location());
        assertEquals(TargetRelationRule.Hostility.PASSIVE,
                assertInstanceOf(TargetRelationRule.HostilitySelector.class, rules.get(3).selector()).hostility());
        assertInstanceOf(TargetRelationRule.AnySelector.class, rules.get(4).selector());

        String encoded = encodeModel(attr);
        JsonObject firstRule = JsonParser.parseString(encoded).getAsJsonObject()
                .getAsJsonObject("orient").getAsJsonArray("target_relations").get(0).getAsJsonObject();
        assertTrue(firstRule.has("type") && firstRule.has("relation") && firstRule.has("name"));
        assertFalse(firstRule.has("selector"));
        assertEquals(rules, parseModel(encoded).getOrient().targetRelations().orElseThrow());
    }

    @ParameterizedTest(name = "拒绝 {0}")
    @ValueSource(strings = {
            "null",
            "[]",
            "{\"target_relations\":null}",
            "{\"unknown\":1}",
            "{\"target_relations\":[{\"relation\":\"hostile\"}]}",
            "{\"target_relations\":[{\"type\":\"nope\",\"relation\":\"hostile\"}]}",
            "{\"target_relations\":[{\"type\":\"team\",\"relation\":\"hostile\",\"name\":\"   \"}]}",
            "{\"target_relations\":[{\"type\":\"entity_type\",\"relation\":\"hostile\",\"id\":\"villager\"}]}",
            "{\"target_relations\":[{\"type\":\"entity_type_tag\",\"relation\":\"hostile\",\"id\":\"#minecraft:skeletons\"}]}",
            "{\"target_relations\":[{\"type\":\"hostility\",\"relation\":\"hostile\",\"value\":\"ENEMY\"}]}",
            "{\"target_relations\":[{\"type\":\"team\",\"relation\":\"HOSTILE\",\"name\":\"red\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"selector\":{\"type\":\"team\",\"name\":\"red\"}}]}"
    })
    void malformedOrientIsRejected(String orientJson) {
        DataResult<AbstractSubsystemStaticAttr> result = tryParseModel(modelJson(orientJson));
        assertTrue(result.error().isPresent(), "应拒绝：" + orientJson);
    }

    @Test
    void ruleAndUnknownFieldErrorsReportPathAndFieldName() {
        DataResult<AbstractSubsystemStaticAttr> ruleError = tryParseModel(modelJson("""
                {"target_relations":[
                  {"type":"team","relation":"hostile","name":"red"},
                  {"type":"entity_typ","relation":"hostile","id":"minecraft:zombie"}
                ]}"""));
        String ruleMessage = ruleError.error().orElseThrow().message();
        assertTrue(ruleMessage.contains("orient.target_relations[1]"), ruleMessage);
        assertTrue(ruleMessage.contains("entity_type"), ruleMessage);

        DataResult<AbstractSubsystemStaticAttr> fieldError = tryParseModel(modelJson("{\"targt_relations\":[]}"));
        assertTrue(fieldError.error().orElseThrow().message().contains("targt_relations"));
    }

    @Test
    void installItemTakesRulesFromItsModelDefinition() {
        AbstractSubsystemStaticAttr model = tryParseModel(modelJson("""
                {"target_relations":[{"type":"team","relation":"hostile","name":"red"}]}""")).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(PROBE_DEFINITION, model);
        try {
            var install = assertInstanceOf(BasicAiSubsystemAttr.class,
                    AbstractSubsystemAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(
                            "{\"type\":\"machine_max:basic_ai\",\"definition\":\"" + PROBE_DEFINITION
                                    + "\",\"aim_outputs\":{}}")).getOrThrow());
            assertEquals(1, install.getStaticAttribute().getOrient().targetRelations().orElseThrow().size());
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(PROBE_DEFINITION);
        }
    }

    private static String modelJson(String orientJson) {
        return "{\"type\":\"machine_max:basic_ai\",\"observe\":{\"scan_range\":16}"
                + (orientJson == null ? "" : ",\"orient\":" + orientJson) + "}";
    }

    private static BasicAiSubsystemStaticAttr parseModel(String json) {
        return assertInstanceOf(BasicAiSubsystemStaticAttr.class, tryParseModel(json).getOrThrow());
    }

    private static DataResult<AbstractSubsystemStaticAttr> tryParseModel(String json) {
        return AbstractSubsystemStaticAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json));
    }

    private static String encodeModel(BasicAiSubsystemStaticAttr attr) {
        return AbstractSubsystemStaticAttr.CODEC.encodeStart(JsonOps.INSTANCE, attr).getOrThrow().toString();
    }
}
