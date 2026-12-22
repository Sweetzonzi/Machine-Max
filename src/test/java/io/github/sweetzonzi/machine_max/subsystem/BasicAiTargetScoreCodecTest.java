package io.github.sweetzonzi.machine_max.subsystem;

import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.DecideAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule.AnySelector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.Operation;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.Type;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreTable;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code basic_ai} 型号 {@code decide.target_scores} 与 {@code decide.retarget_interval_ticks} 的核心 DSL、路径报错与预算契约。
 */
class BasicAiTargetScoreCodecTest {

    @BeforeAll
    static void registerBus() {
        io.github.sweetzonzi.machine_max.MachineMax.REGISTER.register(
                net.neoforged.bus.api.BusBuilder.builder().build());
    }

    @Test
    void omittedEmptyAndExplicitDefaultDecideCollapseToDefault() {
        BasicAiSubsystemStaticAttr omitted = parseModel(modelJson(null));
        assertEquals(DecideAttr.DEFAULT, omitted.getDecide());
        assertEquals(DecideAttr.DEFAULT, parseModel(modelJson("{}")).getDecide());
        assertEquals(DecideAttr.DEFAULT, parseModel(modelJson("null")).getDecide());

        BasicAiSubsystemStaticAttr explicitDefault = parseModel(modelJson(
                "{\"retarget_interval_ticks\":-1,\"target_scores\":[]}"));
        assertEquals(DecideAttr.NO_RETARGET, explicitDefault.getRetargetIntervalTicks());
        assertTrue(explicitDefault.getTargetScores().isEmpty());
        assertFalse(JsonParser.parseString(encodeModel(explicitDefault)).getAsJsonObject().has("decide"));
    }

    @Test
    void scoreTableAndConditionTreesRoundTripAllKinds() {
        String decide = """
                {"retarget_interval_ticks":20,"target_scores":[
                  {"type":"constant","value":8},
                  {"type":"distance","start_at":32,"full_at":8,"value":12},
                  {"type":"direction","approaching":6,"lateral":0,"receding":-4},
                  {"type":"closing_speed","full_at":8,"approaching":0.5,"receding":-0.5,"operation":"multiply"},
                  {"type":"max_health","min":40,"value":5,"operation":"multiply"},
                  {"type":"constant","value":-100,"condition":{"type":"and","conditions":[
                    {"type":"team","name":"red"},
                    {"type":"entity_type","id":"minecraft:player"},
                    {"type":"hostility","value":"enemy"},
                    {"type":"any"},
                    {"type":"or","conditions":[
                      {"type":"entity_type_tag","id":"minecraft:skeletons"},
                      {"type":"not","condition":{"type":"team","name":"blue"}}
                    ]}
                  ]}}
                ]}""";
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson(decide));

        List<TargetScoreRule> rules = attr.getTargetScores().rules();
        assertEquals(List.of(Type.CONSTANT, Type.DISTANCE, Type.DIRECTION, Type.CLOSING_SPEED,
                        Type.MAX_HEALTH, Type.CONSTANT),
                rules.stream().map(TargetScoreRule::type).toList());
        assertEquals(Operation.MULTIPLY, rules.get(3).operation());
        var and = assertInstanceOf(TargetScoreRule.AndCondition.class, rules.get(5).condition().orElseThrow());
        assertInstanceOf(AnySelector.class,
                assertInstanceOf(TargetScoreRule.LeafCondition.class, and.conditions().get(3)).selector());
        assertInstanceOf(TargetScoreRule.OrCondition.class, and.conditions().get(4));

        assertEquals(attr.getDecide(), parseModel(encodeModel(attr)).getDecide());
    }

    @ParameterizedTest(name = "拒绝 decide {0}")
    @ValueSource(strings = {
            "{\"retarget_interval_ticks\":0}",
            "{\"retarget_interval_ticks\":1201}",
            "{\"retarget_interval_ticks\":2.5}",
            "{\"target_scores\":null}",
            "{\"target_scores\":[{\"type\":\"nope\"}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":8,\"extra\":1}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":8,\"operation\":\"pow\"}]}",
            "{\"target_scores\":[{\"type\":\"distance\",\"start_at\":8,\"full_at\":8,\"value\":1}]}",
            "{\"target_scores\":[{\"type\":\"distance\",\"start_at\":-1,\"full_at\":8,\"value\":1}]}",
            "{\"target_scores\":[{\"type\":\"closing_speed\",\"full_at\":0,\"approaching\":1}]}",
            "{\"target_scores\":[{\"type\":\"max_health\",\"value\":5}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":{\"type\":\"team\",\"name\":\"red\",\"id\":\"minecraft:zombie\"}}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":{\"type\":\"and\",\"conditions\":[{\"type\":\"any\"}]}}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":{\"type\":\"hostility\",\"value\":\"ENEMY\"}}]}"
    })
    void malformedDecideIsRejectedWithDecidePath(String decideJson) {
        DataResult<AbstractSubsystemStaticAttr> result = tryParseModel(modelJson(decideJson));
        assertTrue(result.error().isPresent(), "应拒绝：" + decideJson);
        assertTrue(result.error().orElseThrow().message().contains("decide."),
                result.error().orElseThrow().message());
    }

    @Test
    void errorsCarryRuleIndexFieldAndNestedConditionPath() {
        String ruleMsg = tryParseModel(modelJson("""
                {"target_scores":[
                  {"type":"constant","value":1},
                  {"type":"distance","start_at":8,"full_at":8,"value":1}
                ]}""")).error().orElseThrow().message();
        assertTrue(ruleMsg.contains("decide.target_scores[1]") && ruleMsg.contains("start_at"), ruleMsg);

        String condMsg = tryParseModel(modelJson("""
                {"target_scores":[{"type":"constant","value":1,"condition":
                  {"type":"and","conditions":[{"type":"any"},{"type":"team","name":""}]}}]}"""))
                .error().orElseThrow().message();
        assertTrue(condMsg.contains("decide.target_scores[0].condition") && condMsg.contains("conditions[1]"), condMsg);
    }

    @Test
    void enforcesRuleCountConditionDepthNodeBudgetAndFiniteNbtNumbers() {
        // 规则条数上限
        String tooManyRules = "{\"target_scores\":[" + "{\"type\":\"constant\",\"value\":1},"
                .repeat(TargetScoreTable.MAX_RULES) + "{\"type\":\"constant\",\"value\":1}]}";
        assertTrue(tryParseModel(modelJson(tooManyRules)).error().orElseThrow().message()
                .contains("最多 " + TargetScoreTable.MAX_RULES + " 条"));

        // 条件嵌套深度上限
        String nested = "{\"type\":\"any\"}";
        for (int depth = 1; depth < TargetScoreRule.MAX_CONDITION_DEPTH; depth++) {
            nested = "{\"type\":\"not\",\"condition\":" + nested + "}";
        }
        assertTrue(tryParseModel(modelJson(
                "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":" + nested + "}]}"))
                .error().isEmpty());
        String deeper = "{\"type\":\"not\",\"condition\":" + nested + "}";
        assertTrue(tryParseModel(modelJson(
                "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":" + deeper + "}]}"))
                .error().orElseThrow().message().contains("深度"));

        // 整表条件节点预算
        StringBuilder rules = new StringBuilder("[");
        for (int i = 0; i < TargetScoreTable.MAX_RULES; i++) {
            if (i > 0) rules.append(',');
            rules.append("{\"type\":\"constant\",\"value\":1,\"condition\":{\"type\":\"and\",\"conditions\":[")
                    .append("{\"type\":\"any\"},{\"type\":\"any\"},{\"type\":\"any\"},{\"type\":\"any\"}]}}");
        }
        rules.append(']');
        assertTrue(tryParseModel(modelJson("{\"target_scores\":" + rules + "}"))
                .error().orElseThrow().message().contains("条件节点预算"));

        // NBT 非有限数值拒绝
        CompoundTag model = new CompoundTag();
        model.putString("type", "machine_max:basic_ai");
        CompoundTag observe = new CompoundTag();
        observe.putFloat("scan_range", 48.0f);
        model.put("observe", observe);
        CompoundTag decide = new CompoundTag();
        CompoundTag rule = new CompoundTag();
        rule.putString("type", "constant");
        rule.putDouble("value", Double.NaN);
        ListTag list = new ListTag();
        list.add(rule);
        decide.put("target_scores", list);
        model.put("decide", decide);
        assertTrue(AbstractSubsystemStaticAttr.CODEC.parse(NbtOps.INSTANCE, model)
                .error().orElseThrow().message().contains("有限"));
    }

    private static String modelJson(String decideJson) {
        return "{\"type\":\"machine_max:basic_ai\",\"observe\":{\"scan_range\":48}"
                + (decideJson == null ? "" : ",\"decide\":" + decideJson) + "}";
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
