package io.github.sweetzonzi.machine_max.subsystem;

import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicAiSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.TargetRelationRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetRelation;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code basic_ai} 安装项 {@code orient.target_relations} 的编解码契约。
 *
 * <p>覆盖：旧安装项仍可读、空 {@code orient} 与空规则表往返不混淆、规则顺序与选择器往返保真、
 * 缺省/显式 null/错类型/未知字段/选择器数量/非法 ID 在完整安装项解码路径上被拒绝并带字段与行号。</p>
 *
 * <p>型号使用 {@code machine_max_test:} 命名空间的探针，只在用例内注册、退出时移除，不依赖真实内容包；
 * 行为侧的「先写先命中」「同型号两台不同表」等由 {@code BasicAiGameTest} 覆盖。</p>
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

    @BeforeEach
    void registerProbeDefinition() {
        AbstractSubsystemStaticAttr staticAttr = AbstractSubsystemStaticAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"type\":\"machine_max:basic_ai\",\"observe\":{\"scan_range\":16}}"))
                .getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(PROBE_DEFINITION, staticAttr);
    }

    @AfterEach
    void clearProbeDefinition() {
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(PROBE_DEFINITION);
    }

    @Test
    void installWithoutOrientKeepsOldBehaviourShape() {
        BasicAiSubsystemAttr attr = parseInstall(installJson(null));

        assertEquals(Optional.empty(), attr.getOrient().targetRelations(), "没写 orient 应表示没有规则表");
        String encoded = encodeInstall(attr);
        assertTrue(!JsonParser.parseString(encoded).getAsJsonObject().has("orient"),
                "没有规则表的安装项编码后不应凭空写出 orient：" + encoded);
    }

    @Test
    void emptyOrientObjectNormalizesToNoRules() {
        BasicAiSubsystemAttr attr = parseInstall(installJson("{}"));

        assertEquals(Optional.empty(), attr.getOrient().targetRelations(), "空 orient 块表示没有规则表");
    }

    @Test
    void ruleTableRoundTripsWithOrderRelationsAndSelectors() {
        BasicAiSubsystemAttr attr = parseInstall(installJson("""
                {"target_relations":[
                  {"team":"blue","relation":"friendly"},
                  {"team":"red","relation":"hostile"},
                  {"entity_type":"minecraft:villager","relation":"neutral"},
                  {"entity_type_tag":"minecraft:skeletons","relation":"hostile"}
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

        BasicAiSubsystemAttr reparsed = parseInstall(encodeInstall(attr));
        assertEquals(rules, reparsed.getOrient().targetRelations().orElseThrow(), "规则表必须原样往返");
    }

    @Test
    void emptyRuleTableSurvivesRoundTrip() {
        BasicAiSubsystemAttr attr = parseInstall(installJson("{\"target_relations\":[]}"));

        assertTrue(attr.getOrient().targetRelations().isPresent(), "显式空表不能折叠成缺省");
        assertTrue(attr.getOrient().targetRelations().orElseThrow().isEmpty(), "空表里没有规则");

        BasicAiSubsystemAttr reparsed = parseInstall(encodeInstall(attr));
        assertTrue(reparsed.getOrient().targetRelations().isPresent(), "空表重读后仍是显式空表");
        assertTrue(reparsed.getOrient().targetRelations().orElseThrow().isEmpty(), "空表重读后没有规则");
    }

    @Test
    void anyAndHostilitySelectorsRoundTrip() {
        BasicAiSubsystemAttr attr = parseInstall(installJson("""
                {"target_relations":[
                  {"team":"blue","relation":"friendly"},
                  {"hostility":"neutral","relation":"unknown"},
                  {"any":true,"relation":"hostile"}
                ]}"""));

        List<TargetRelationRule> rules = attr.getOrient().targetRelations().orElseThrow();
        assertEquals(3, rules.size(), "三条规则都应读入");
        assertInstanceOf(TargetRelationRule.AnySelector.class, rules.get(2).selector(),
                "any 应解成任意活物选择器");
        assertEquals(TargetRelationRule.Hostility.NEUTRAL,
                ((TargetRelationRule.HostilitySelector) rules.get(1).selector()).hostility(),
                "hostility 应解成对应的分类");

        BasicAiSubsystemAttr reparsed = parseInstall(encodeInstall(attr));
        assertEquals(rules, reparsed.getOrient().targetRelations().orElseThrow(),
                "任意活物与敌意分类选择器必须原样往返");
    }

    @Test
    void hostilityAcceptsEveryDocumentedClassification() {
        BasicAiSubsystemAttr attr = parseInstall(installJson("""
                {"target_relations":[
                  {"hostility":"enemy","relation":"hostile"},
                  {"hostility":"neutral","relation":"neutral"},
                  {"hostility":"passive","relation":"friendly"}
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
            "{\"target_relations\":[{\"team\":\"blue\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"team\":\"red\",\"entity_type\":\"minecraft:villager\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"team\":\"red\",\"extra\":1}]}",
            "{\"target_relations\":[{\"relation\":\"HOSTILE\",\"team\":\"red\"}]}",
            "{\"target_relations\":[{\"relation\":1,\"team\":\"red\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"team\":null}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"team\":\"\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"team\":\"   \"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"entity_type\":\"villager\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"entity_type\":\"#minecraft:skeletons\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"entity_type\":\"minecraft:NotALowercaseId\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"entity_type_tag\":\"#minecraft:skeletons\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"entity_type_tag\":\"skeletons\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"any\":false}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"any\":\"true\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"any\":1}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"any\":null}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"any\":true,\"team\":\"red\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"hostility\":\"ENEMY\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"hostility\":\"monster\"}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"hostility\":null}]}",
            "{\"target_relations\":[{\"relation\":\"hostile\",\"hostility\":\"enemy\",\"entity_type\":\"minecraft:zombie\"}]}"
    })
    void malformedOrientIsRejected(String orientJson) {
        DataResult<AbstractSubsystemAttr> result = tryParseInstall(installJson(orientJson));

        assertTrue(result.error().isPresent(), "应拒绝：" + orientJson);
        String message = result.error().orElseThrow().message();
        assertTrue(message != null && !message.isBlank(), "错误信息不能为空：" + orientJson);
    }

    @Test
    void ruleErrorsCarryTheArrayIndexAndField() {
        DataResult<AbstractSubsystemAttr> result = tryParseInstall(installJson("""
                {"target_relations":[
                  {"relation":"hostile","team":"red"},
                  {"relation":"hostile","entity_type":"villager"}
                ]}"""));

        String message = result.error().orElseThrow().message();
        assertTrue(message.contains("orient.target_relations[1]"),
                "规则内错误应带数组下标，实际为：" + message);
        assertTrue(message.contains("entity_type"),
                "规则内错误应指出失败字段，实际为：" + message);
    }

    @Test
    void unknownFieldsInsideOrientAreReportedByFieldName() {
        DataResult<AbstractSubsystemAttr> result = tryParseInstall(installJson("{\"targt_relations\":[]}"));

        String message = result.error().orElseThrow().message();
        assertTrue(message.contains("targt_relations"),
                "拼错的 orient 字段应被指名拒绝，实际为：" + message);
    }

    @Test
    void legalButAbsentIdsAndTeamNamesDecode() {
        BasicAiSubsystemAttr attr = parseInstall(installJson("""
                {"target_relations":[
                  {"team":"mm_absent_team","relation":"friendly"},
                  {"entity_type":"machine_max_test:absent_mob","relation":"hostile"},
                  {"entity_type_tag":"machine_max_test:absent_tag","relation":"hostile"}
                ]}"""));

        List<TargetRelationRule> rules = attr.getOrient().targetRelations().orElseThrow();
        assertEquals(3, rules.size(), "语法合法但当前不存在的 ID 与队伍名都应读入");
        assertEquals("mm_absent_team", ((TargetRelationRule.TeamSelector) rules.get(0).selector()).name());
        assertTrue(attr.getOrient().targetRelations().isPresent(),
                "有表时不得掉回旧行为");
    }

    @Test
    void explicitUnknownRuleStaysAheadOfLaterRules() {
        BasicAiSubsystemAttr attr = parseInstall(installJson("""
                {"target_relations":[
                  {"team":"blue","relation":"unknown"},
                  {"team":"blue","relation":"hostile"}
                ]}"""));

        List<TargetRelationRule> rules = attr.getOrient().targetRelations().orElseThrow();
        assertEquals(TargetRelation.UNKNOWN, rules.get(0).relation(), "显式 unknown 必须原样保留");
        assertEquals(TargetRelation.HOSTILE, rules.get(1).relation(), "后续规则不得被前一条吞掉");
    }

    private static String installJson(String orientJson) {
        return "{\"type\":\"machine_max:basic_ai\",\"definition\":\"" + PROBE_DEFINITION + "\""
                + (orientJson == null ? "" : ",\"orient\":" + orientJson) + "}";
    }

    private static BasicAiSubsystemAttr parseInstall(String json) {
        return assertInstanceOf(BasicAiSubsystemAttr.class, tryParseInstall(json).getOrThrow());
    }

    private static DataResult<AbstractSubsystemAttr> tryParseInstall(String json) {
        return AbstractSubsystemAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json));
    }

    private static String encodeInstall(BasicAiSubsystemAttr attr) {
        return AbstractSubsystemAttr.CODEC.encodeStart(JsonOps.INSTANCE, attr).getOrThrow().toString();
    }
}
