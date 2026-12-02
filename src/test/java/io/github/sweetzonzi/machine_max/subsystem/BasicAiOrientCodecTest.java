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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code basic_ai} 型号 {@code orient.target_relations} 的编解码契约。
 *
 * <p>覆盖：没写 {@code orient} 的型号保持旧行为、空 {@code orient} 与空规则表往返不混淆、规则顺序与选择器往返保真、
 * 缺省/显式 null/错类型/未知字段/缺 {@code type} 或 {@code relation}/非法 ID 在完整型号解码路径上被拒绝
 * 并带字段与行号，以及规则按 {@code type} + {@code relation} + 参数平铺编码。</p>
 *
 * <p>型号使用 {@code machine_max_test:} 命名空间的探针，只在用例内注册、退出时移除，不依赖真实内容包；
 * 行为侧的「先写先命中」「不同型号各带一张表」等由 {@code BasicAiGameTest} 覆盖。</p>
 */
class BasicAiOrientCodecTest {

    private static final ResourceLocation PROBE_DEFINITION = ResourceLocation.parse("machine_max_test:probe_ai");

    /**
     * 纯 JUnit 不经过模组构造，Spark 的 ObjectRegister 还没有总线；子系统的类型表静态初始化需要它。
     * 先给注册中枢装一个空总线，型号解码与类型分派才能在没有游戏主循环的进程里跑通。
     */
    @BeforeAll
    static void registerBus() {
        io.github.sweetzonzi.machine_max.MachineMax.REGISTER.register(
                net.neoforged.bus.api.BusBuilder.builder().build());
    }

    @Test
    void modelWithoutOrientKeepsOldBehaviourShape() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson(null));

        assertEquals(Optional.empty(), attr.getOrient().targetRelations(), "没写 orient 应表示没有规则表");
        String encoded = encodeModel(attr);
        assertTrue(!JsonParser.parseString(encoded).getAsJsonObject().has("orient"),
                "没有规则表的型号编码后不应凭空写出 orient：" + encoded);
    }

    @Test
    void emptyOrientObjectNormalizesToNoRules() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("{}"));

        assertEquals(Optional.empty(), attr.getOrient().targetRelations(), "空 orient 块表示没有规则表");
    }

    @Test
    void ruleTableRoundTripsWithOrderRelationsAndSelectors() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("""
                {"target_relations":[
                  {"type":"team","relation":"friendly","name":"blue"},
                  {"type":"team","relation":"hostile","name":"red"},
                  {"type":"entity_type","relation":"neutral","id":"minecraft:villager"},
                  {"type":"entity_type_tag","relation":"hostile","id":"minecraft:skeletons"}
                ]}"""));

        List<TargetRelationRule> rules = attr.getOrient().targetRelations().orElseThrow();
        assertEquals(4, rules.size(), "四条规则都应读入");
        assertEquals(TargetRelation.FRIENDLY, rules.get(0).relation());
        assertInstanceOf(TargetRelationRule.TeamSelector.class, rules.get(0).selector());
        assertEquals("blue", ((TargetRelationRule.TeamSelector) rules.get(0).selector()).name());
        assertEquals(TargetRelation.HOSTILE, rules.get(1).relation());
        assertEquals("red", ((TargetRelationRule.TeamSelector) rules.get(1).selector()).name());
        assertEquals(TargetRelation.NEUTRAL, rules.get(2).relation());
        assertEquals(ResourceLocation.parse("minecraft:villager"),
                ((TargetRelationRule.EntityTypeSelector) rules.get(2).selector()).entityType());
        assertEquals(TargetRelation.HOSTILE, rules.get(3).relation());
        assertEquals(ResourceLocation.parse("minecraft:skeletons"),
                ((TargetRelationRule.EntityTypeTagSelector) rules.get(3).selector()).tag().location());

        BasicAiSubsystemStaticAttr reparsed = parseModel(encodeModel(attr));
        assertEquals(rules, reparsed.getOrient().targetRelations().orElseThrow(), "规则表必须原样往返");
    }

    @Test
    void rulesEncodeAsFlatObjects() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("""
                {"target_relations":[
                  {"type":"team","relation":"friendly","name":"blue"},
                  {"type":"any","relation":"hostile"}
                ]}"""));

        JsonObject rule = JsonParser.parseString(encodeModel(attr)).getAsJsonObject()
                .getAsJsonObject("orient").getAsJsonArray("target_relations").get(0).getAsJsonObject();

        assertTrue(rule.has("type") && rule.has("relation") && rule.has("name"),
                "type、relation 与参数应平铺在规则对象上：" + rule);
        assertTrue(!rule.has("selector"), "规则不应再包一层 selector：" + rule);
    }

    @Test
    void emptyRuleTableSurvivesRoundTrip() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("{\"target_relations\":[]}"));

        assertTrue(attr.getOrient().targetRelations().isPresent(), "显式空表不能折叠成缺省");
        assertTrue(attr.getOrient().targetRelations().orElseThrow().isEmpty(), "空表里没有规则");

        BasicAiSubsystemStaticAttr reparsed = parseModel(encodeModel(attr));
        assertTrue(reparsed.getOrient().targetRelations().isPresent(), "空表重读后仍是显式空表");
        assertTrue(reparsed.getOrient().targetRelations().orElseThrow().isEmpty(), "空表重读后没有规则");
    }

    @Test
    void anyAndHostilitySelectorsRoundTrip() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("""
                {"target_relations":[
                  {"type":"team","relation":"friendly","name":"blue"},
                  {"type":"hostility","relation":"unknown","value":"neutral"},
                  {"type":"any","relation":"hostile"}
                ]}"""));

        List<TargetRelationRule> rules = attr.getOrient().targetRelations().orElseThrow();
        assertEquals(3, rules.size(), "三条规则都应读入");
        assertInstanceOf(TargetRelationRule.AnySelector.class, rules.get(2).selector(),
                "any 应解成任意活物选择器");
        assertEquals(TargetRelationRule.Hostility.NEUTRAL,
                ((TargetRelationRule.HostilitySelector) rules.get(1).selector()).hostility(),
                "hostility 应解成对应的分类");

        BasicAiSubsystemStaticAttr reparsed = parseModel(encodeModel(attr));
        assertEquals(rules, reparsed.getOrient().targetRelations().orElseThrow(),
                "任意活物与敌意分类选择器必须原样往返");
    }

    @Test
    void hostilityAcceptsEveryDocumentedClassification() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("""
                {"target_relations":[
                  {"type":"hostility","relation":"hostile","value":"enemy"},
                  {"type":"hostility","relation":"neutral","value":"neutral"},
                  {"type":"hostility","relation":"friendly","value":"passive"}
                ]}"""));

        List<TargetRelationRule> rules = attr.getOrient().targetRelations().orElseThrow();
        assertEquals(List.of(TargetRelationRule.Hostility.ENEMY,
                        TargetRelationRule.Hostility.NEUTRAL,
                        TargetRelationRule.Hostility.PASSIVE),
                rules.stream()
                        .map(rule -> ((TargetRelationRule.HostilitySelector) rule.selector()).hostility())
                        .toList(),
                "三个分类按书写顺序读入");
    }

    @ParameterizedTest(name = "拒绝 {0}")
    @ValueSource(strings = {
            "null",
            "5",
            "[]",
            "{\"target_relations\":null}",
            "{\"target_relations\":{}}",
            "{\"target_relations\":\"hostile\"}",
            "{\"unknown\":1}",
            "{\"target_relations\":[null]}",
            "{\"target_relations\":[{\"relation\":\"hostile\"}]}",
            "{\"target_relations\":[{\"type\":\"team\"}]}",
            "{\"target_relations\":[{\"type\":\"nope\",\"relation\":\"hostile\"}]}",
            "{\"target_relations\":[{\"type\":\"team\",\"relation\":\"hostile\"}]}",
            "{\"target_relations\":[{\"type\":\"team\",\"relation\":\"hostile\",\"name\":null}]}",
            "{\"target_relations\":[{\"type\":\"team\",\"relation\":\"hostile\",\"name\":\"\"}]}",
            "{\"target_relations\":[{\"type\":\"team\",\"relation\":\"hostile\",\"name\":\"   \"}]}",
            "{\"target_relations\":[{\"type\":\"entity_type\",\"relation\":\"hostile\"}]}",
            "{\"target_relations\":[{\"type\":\"entity_type\",\"relation\":\"hostile\",\"id\":\"villager\"}]}",
            "{\"target_relations\":[{\"type\":\"entity_type\",\"relation\":\"hostile\",\"id\":\"#minecraft:skeletons\"}]}",
            "{\"target_relations\":[{\"type\":\"entity_type\",\"relation\":\"hostile\",\"id\":\"minecraft:NotALowercaseId\"}]}",
            "{\"target_relations\":[{\"type\":\"entity_type_tag\",\"relation\":\"hostile\",\"id\":\"#minecraft:skeletons\"}]}",
            "{\"target_relations\":[{\"type\":\"entity_type_tag\",\"relation\":\"hostile\",\"id\":\"skeletons\"}]}",
            "{\"target_relations\":[{\"type\":\"hostility\",\"relation\":\"hostile\"}]}",
            "{\"target_relations\":[{\"type\":\"hostility\",\"relation\":\"hostile\",\"value\":\"ENEMY\"}]}",
            "{\"target_relations\":[{\"type\":\"hostility\",\"relation\":\"hostile\",\"value\":\"monster\"}]}",
            "{\"target_relations\":[{\"type\":\"hostility\",\"relation\":\"hostile\",\"value\":null}]}",
            "{\"target_relations\":[{\"type\":\"team\",\"relation\":\"HOSTILE\",\"name\":\"red\"}]}",
            "{\"target_relations\":[{\"type\":\"team\",\"relation\":1,\"name\":\"red\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"selector\":{\"type\":\"team\",\"name\":\"red\"}}]}"
    })
    void malformedOrientIsRejected(String orientJson) {
        DataResult<AbstractSubsystemStaticAttr> result = tryParseModel(modelJson(orientJson));

        assertTrue(result.error().isPresent(), "应拒绝：" + orientJson);
        String message = result.error().orElseThrow().message();
        assertTrue(message != null && !message.isBlank(), "错误信息不能为空：" + orientJson);
    }

    @Test
    void ruleErrorsCarryTheArrayIndexAndField() {
        DataResult<AbstractSubsystemStaticAttr> result = tryParseModel(modelJson("""
                {"target_relations":[
                  {"type":"team","relation":"hostile","name":"red"},
                  {"type":"entity_typ","relation":"hostile","id":"minecraft:zombie"}
                ]}"""));

        String message = result.error().orElseThrow().message();
        assertTrue(message.contains("orient.target_relations[1]"),
                "规则内错误应带数组下标，实际为：" + message);
        assertTrue(message.contains("entity_type"),
                "规则内错误应指出失败的类型名，实际为：" + message);
    }

    @Test
    void unknownFieldsInsideOrientAreReportedByFieldName() {
        DataResult<AbstractSubsystemStaticAttr> result = tryParseModel(modelJson("{\"targt_relations\":[]}"));

        String message = result.error().orElseThrow().message();
        assertTrue(message.contains("targt_relations"),
                "拼错的 orient 字段应被指名拒绝，实际为：" + message);
    }

    @Test
    void legalButAbsentIdsAndTeamNamesDecode() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("""
                {"target_relations":[
                  {"type":"team","relation":"friendly","name":"mm_absent_team"},
                  {"type":"entity_type","relation":"hostile","id":"machine_max_test:absent_mob"},
                  {"type":"entity_type_tag","relation":"hostile","id":"machine_max_test:absent_tag"}
                ]}"""));

        List<TargetRelationRule> rules = attr.getOrient().targetRelations().orElseThrow();
        assertEquals(3, rules.size(), "语法合法但当前不存在的 ID 与队伍名都应读入");
        assertEquals("mm_absent_team", ((TargetRelationRule.TeamSelector) rules.get(0).selector()).name());
        assertTrue(attr.getOrient().targetRelations().isPresent(),
                "有表时不得掉回旧行为");
    }

    @Test
    void explicitUnknownRuleStaysAheadOfLaterRules() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("""
                {"target_relations":[
                  {"type":"team","relation":"unknown","name":"blue"},
                  {"type":"team","relation":"hostile","name":"blue"}
                ]}"""));

        List<TargetRelationRule> rules = attr.getOrient().targetRelations().orElseThrow();
        assertEquals(TargetRelation.UNKNOWN, rules.get(0).relation(), "显式 unknown 必须原样保留");
        assertEquals(TargetRelation.HOSTILE, rules.get(1).relation(), "后续规则不得被前一条吞掉");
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

            assertEquals(1, install.getStaticAttribute().getOrient().targetRelations().orElseThrow().size(),
                    "安装项通过型号读取目标关系表");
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
