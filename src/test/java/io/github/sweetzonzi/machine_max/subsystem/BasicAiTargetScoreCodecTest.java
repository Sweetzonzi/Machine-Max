package io.github.sweetzonzi.machine_max.subsystem;

import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.DecideAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule.AnySelector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule.Condition;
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
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code basic_ai} 型号 {@code decide.target_scores} 与 {@code decide.retarget_interval_ticks} 的编解码契约。
 *
 * <p>覆盖：重选间隔的缺省与显式 {@code -1} 归一到同一值、{@code 1} 与 {@code 1200} 往返、越界与非整数被拒绝；
 * 空评分表与缺省的关系；五种评分项与加乘两种操作往返保真；组合条件（and / or / not）往返保真；
 * 显式 null、未知字段或枚举、缺字段、端点相等、非有限值、行数与条件预算超限都带 {@code decide.} 路径报错。</p>
 *
 * <p>型号使用 {@code machine_max:basic_ai} 本身，不依赖真实内容包；选靶行为由 GameTest 覆盖。</p>
 */
class BasicAiTargetScoreCodecTest {

    /**
     * 纯 JUnit 不经过模组构造，Spark 的 ObjectRegister 还没有总线；子系统的类型表静态初始化需要它。
     */
    @BeforeAll
    static void registerBus() {
        io.github.sweetzonzi.machine_max.MachineMax.REGISTER.register(
                net.neoforged.bus.api.BusBuilder.builder().build());
    }

    @Test
    void omittedDecideUsesNoRetargetAndNoScores() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson(null));

        assertEquals(0.0f, attr.getDecide().engageRange(), "省略 decide 时交战门为 0（跟随扫描半径）");
        assertEquals(DecideAttr.NO_RETARGET, attr.getRetargetIntervalTicks(), "省略 decide 时不周期复评");
        assertTrue(attr.getTargetScores().isEmpty(), "省略 decide 时评分表为空");
    }

    @Test
    void emptyDecideObjectEncodesBackToNoDecideBlock() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("{}"));

        assertEquals(DecideAttr.DEFAULT, attr.getDecide(), "空 decide 块等于全默认");
        String encoded = encodeModel(attr);
        assertFalse(JsonParser.parseString(encoded).getAsJsonObject().has("decide"),
                "全默认的 decide 块编码时省略：" + encoded);
    }

    @Test
    void explicitDefaultsCollapseToOmittedFields() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("""
                {"retarget_interval_ticks":-1,"target_scores":[]}"""));

        assertEquals(DecideAttr.NO_RETARGET, attr.getRetargetIntervalTicks(), "显式 -1 等于缺省");
        assertTrue(attr.getTargetScores().isEmpty(), "显式空表解码为空表");
        String encoded = encodeModel(attr);
        var decide = JsonParser.parseString(encoded).getAsJsonObject().getAsJsonObject("decide");
        assertTrue(decide == null || (!decide.has("retarget_interval_ticks") && !decide.has("target_scores")),
                "默认值与空表编码时省略：" + encoded);
    }

    @ParameterizedTest(name = "重选间隔往返 {0}")
    @ValueSource(strings = {"1", "1200"})
    void retargetIntervalRoundTrips(String ticks) {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("{\"retarget_interval_ticks\":" + ticks + "}"));

        assertEquals(Integer.parseInt(ticks), attr.getRetargetIntervalTicks());
        assertEquals(attr.getDecide(), parseModel(encodeModel(attr)).getDecide(), "重选间隔必须原样往返");
    }

    @Test
    void scoreTableRoundTripsAllTypesOperationsAndConditions() {
        String decide = """
                {"retarget_interval_ticks":20,"target_scores":[
                  {"type":"constant","value":8},
                  {"type":"distance","start_at":32,"full_at":8,"value":12},
                  {"type":"direction","approaching":6,"lateral":0,"receding":-4},
                  {"type":"closing_speed","full_at":8,"approaching":0.5,"receding":-0.5,"operation":"multiply"},
                  {"type":"max_health","min":40,"value":5,"operation":"multiply"},
                  {"type":"distance","start_at":8,"full_at":32,"value":-100,"operation":"add",
                   "condition":{"type":"or","conditions":[
                     {"type":"team","name":"red"},
                     {"type":"not","condition":{"type":"entity_type_tag","id":"minecraft:skeletons"}}
                   ]}}
                ]}""";
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson(decide));

        List<TargetScoreRule> rules = attr.getTargetScores().rules();
        assertEquals(6, rules.size(), "六条规则都应读入");
        assertEquals(List.of(Type.CONSTANT, Type.DISTANCE, Type.DIRECTION, Type.CLOSING_SPEED,
                        Type.MAX_HEALTH, Type.DISTANCE),
                rules.stream().map(TargetScoreRule::type).toList(), "类型按书写顺序保留");
        assertEquals(Operation.MULTIPLY, rules.get(3).operation(), "乘法项按 operation 读入");
        assertEquals(Operation.ADD, rules.get(5).operation(), "缺省 operation 为加法");
        assertEquals(Optional.empty(), rules.get(0).condition(), "无条件规则不凭空写出条件");
        assertInstanceOf(TargetScoreRule.OrCondition.class, rules.get(5).condition().orElseThrow(),
                "组合条件应解成 or 节点");

        BasicAiSubsystemStaticAttr reparsed = parseModel(encodeModel(attr));
        assertEquals(attr.getDecide(), reparsed.getDecide(), "评分表与重选间隔必须原样往返");
    }

    @Test
    void conditionTreesRoundTripEveryNodeKind() {
        String decide = """
                {"target_scores":[
                  {"type":"constant","value":1,"condition":{"type":"and","conditions":[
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

        Condition root = attr.getTargetScores().rules().get(0).condition().orElseThrow();
        TargetScoreRule.AndCondition and = assertInstanceOf(TargetScoreRule.AndCondition.class, root);
        assertEquals(5, and.conditions().size(), "and 的五个子条件都应保留");
        assertInstanceOf(AnySelector.class,
                assertInstanceOf(TargetScoreRule.LeafCondition.class, and.conditions().get(3)).selector(),
                "any 叶子应解成任意活物选择器");
        assertInstanceOf(TargetScoreRule.OrCondition.class, and.conditions().get(4), "嵌套 or 应保留");

        assertEquals(attr.getDecide(), parseModel(encodeModel(attr)).getDecide(), "条件树必须原样往返");
    }

    @Test
    void sameContinuousTermSupportsBothOperations() {
        String decide = """
                {"target_scores":[
                  {"type":"distance","start_at":32,"full_at":8,"value":4},
                  {"type":"distance","start_at":32,"full_at":8,"value":0.25,"operation":"multiply"}
                ]}""";
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson(decide));

        assertEquals(Operation.ADD, attr.getTargetScores().rules().get(0).operation());
        assertEquals(Operation.MULTIPLY, attr.getTargetScores().rules().get(1).operation());
        assertEquals(attr.getDecide(), parseModel(encodeModel(attr)).getDecide());
    }

    @ParameterizedTest(name = "拒绝 decide {0}")
    @ValueSource(strings = {
            "{\"retarget_interval_ticks\":null}",
            "{\"retarget_interval_ticks\":0}",
            "{\"retarget_interval_ticks\":-2}",
            "{\"retarget_interval_ticks\":1201}",
            "{\"retarget_interval_ticks\":2.5}",
            "{\"retarget_interval_ticks\":\"5\"}",
            "{\"retarget_interval_ticks\":true}",
            "{\"target_scores\":null}",
            "{\"target_scores\":{}}",
            "{\"target_scores\":\"distance\"}",
            "{\"target_scores\":[null]}",
            "{\"target_scores\":[{}]}",
            "{\"target_scores\":[{\"type\":\"nope\"}]}",
            "{\"target_scores\":[{\"type\":\"constant\"}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":8,\"extra\":1}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":8,\"operation\":\"pow\"}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":8,\"operation\":null}]}",
            "{\"target_scores\":[{\"type\":\"distance\",\"start_at\":8,\"full_at\":8,\"value\":1}]}",
            "{\"target_scores\":[{\"type\":\"distance\",\"start_at\":-1,\"full_at\":8,\"value\":1}]}",
            "{\"target_scores\":[{\"type\":\"distance\",\"start_at\":8,\"full_at\":4097,\"value\":1}]}",
            "{\"target_scores\":[{\"type\":\"distance\",\"start_at\":8,\"full_at\":32}]}",
            "{\"target_scores\":[{\"type\":\"direction\"}]}",
            "{\"target_scores\":[{\"type\":\"closing_speed\",\"approaching\":1}]}",
            "{\"target_scores\":[{\"type\":\"closing_speed\",\"full_at\":0,\"approaching\":1}]}",
            "{\"target_scores\":[{\"type\":\"closing_speed\",\"full_at\":8}]}",
            "{\"target_scores\":[{\"type\":\"max_health\",\"min\":-1,\"value\":5}]}",
            "{\"target_scores\":[{\"type\":\"max_health\",\"value\":5}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":null}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":{}}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":{\"type\":\"team\"}}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":{\"type\":\"team\",\"name\":\"red\",\"id\":\"minecraft:zombie\"}}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":{\"type\":\"nope\"}}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":{\"type\":\"and\",\"conditions\":[{\"type\":\"any\"}]}}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":{\"type\":\"and\",\"conditions\":[]}}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":{\"type\":\"not\"}}]}",
            "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":{\"type\":\"hostility\",\"value\":\"ENEMY\"}}]}"
    })
    void malformedDecideIsRejected(String decideJson) {
        DataResult<AbstractSubsystemStaticAttr> result = tryParseModel(modelJson(decideJson));

        assertTrue(result.error().isPresent(), "应拒绝：" + decideJson);
        String message = result.error().orElseThrow().message();
        assertTrue(message != null && message.contains("decide."),
                "错误应指出 decide 路径，实际为：" + message);
    }

    @Test
    void finiteDeltasAreNotRangeLimited() {
        BasicAiSubsystemStaticAttr attr = parseModel(modelJson("""
                {"target_scores":[
                  {"type":"constant","value":1000000},
                  {"type":"constant","value":-250000},
                  {"type":"constant","value":100,"operation":"multiply"},
                  {"type":"constant","value":-2.5,"operation":"multiply"},
                  {"type":"direction","approaching":50000,"lateral":-50000,
                   "receding":0.25,"operation":"multiply"}]}"""));
        List<TargetScoreRule> rules = attr.getTargetScores().rules();

        assertEquals(5, rules.size(), "加法项与乘法项都不限制数值区间");
        assertEquals(new TargetScoreRule.ConstantTerm(1000000), rules.get(0).term());
        assertEquals(new TargetScoreRule.ConstantTerm(-250000), rules.get(1).term());
        assertEquals(new TargetScoreRule.ConstantTerm(100), rules.get(2).term());
        assertEquals(new TargetScoreRule.ConstantTerm(-2.5), rules.get(3).term());
        assertEquals(new TargetScoreRule.DirectionTerm(50000, -50000, 0.25), rules.get(4).term());
    }

    @Test
    void nonObjectDecideBlockIsRejected() {
        for (String decideJson : List.of("5", "[]")) {
            assertTrue(tryParseModel(modelJson(decideJson)).error().isPresent(),
                    "decide 必须是对象：" + decideJson);
        }
    }

    @Test
    void explicitNullDecideBlockIsFoldedToOmitted() {
        // JSON 的 MapLike 把显式 null 折成"没写"，与既有 optionalFieldOf 语义一致：整块写 null 等于没写。
        // decide 内部的字段写 null 仍被严格拒绝，见上面的参数化用例。
        assertEquals(DecideAttr.DEFAULT, parseModel(modelJson("null")).getDecide());
    }

    @Test
    void scoreErrorsCarryRuleIndexAndField() {
        DataResult<AbstractSubsystemStaticAttr> result = tryParseModel(modelJson("""
                {"target_scores":[
                  {"type":"constant","value":1},
                  {"type":"distance","start_at":8,"full_at":8,"value":1}
                ]}"""));

        String message = result.error().orElseThrow().message();
        assertTrue(message.contains("decide.target_scores[1]"),
                "规则内错误应带数组下标，实际为：" + message);
        assertTrue(message.contains("start_at"),
                "规则内错误应指出失败字段，实际为：" + message);
    }

    @Test
    void conditionErrorsCarryNestedPath() {
        DataResult<AbstractSubsystemStaticAttr> result = tryParseModel(modelJson("""
                {"target_scores":[{"type":"constant","value":1,"condition":
                  {"type":"and","conditions":[
                    {"type":"any"},
                    {"type":"team","name":""}
                  ]}}]}"""));

        String message = result.error().orElseThrow().message();
        assertTrue(message.contains("decide.target_scores[0].condition"), "条件错误应带条件路径：" + message);
        assertTrue(message.contains("conditions[1]"), "组合条件错误应带子条件下标：" + message);
    }

    @Test
    void rejectsMoreRulesThanTheTableBudget() {
        String decide = "{\"target_scores\":[" + "{\"type\":\"constant\",\"value\":1},"
                .repeat(TargetScoreTable.MAX_RULES) + "{\"type\":\"constant\",\"value\":1}]}";

        DataResult<AbstractSubsystemStaticAttr> result = tryParseModel(modelJson(decide));

        assertTrue(result.error().orElseThrow().message().contains("最多 " + TargetScoreTable.MAX_RULES + " 条"),
                "超出条数应被拒绝");
    }

    @Test
    void rejectsConditionDeeperThanTheLimit() {
        String leaf = "{\"type\":\"any\"}";
        String nested = leaf;
        for (int depth = 1; depth < TargetScoreRule.MAX_CONDITION_DEPTH; depth++) {
            nested = "{\"type\":\"not\",\"condition\":" + nested + "}";
        }
        String decide = "{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":" + nested + "}]}";
        assertTrue(tryParseModel(modelJson(decide)).error().isEmpty(),
                "恰好 " + TargetScoreRule.MAX_CONDITION_DEPTH + " 层应被接受");

        String deeper = "{\"type\":\"not\",\"condition\":" + nested + "}";
        DataResult<AbstractSubsystemStaticAttr> result = tryParseModel(
                modelJson("{\"target_scores\":[{\"type\":\"constant\",\"value\":1,\"condition\":" + deeper + "}]}"));

        assertTrue(result.error().orElseThrow().message().contains("深度"),
                "超过最大嵌套深度应被拒绝");
    }

    @Test
    void rejectsConditionNodeBudgetOverflow() {
        StringBuilder rules = new StringBuilder("[");
        for (int index = 0; index < TargetScoreTable.MAX_RULES; index++) {
            if (index > 0) rules.append(',');
            rules.append("{\"type\":\"constant\",\"value\":1,\"condition\":{\"type\":\"and\",\"conditions\":[");
            for (int leaf = 0; leaf < 4; leaf++) {
                if (leaf > 0) rules.append(',');
                rules.append("{\"type\":\"any\"}");
            }
            rules.append("]}}");
        }
        rules.append(']');

        DataResult<AbstractSubsystemStaticAttr> result = tryParseModel(
                modelJson("{\"target_scores\":" + rules + "}"));

        assertTrue(result.error().orElseThrow().message().contains("条件节点预算"),
                "整表条件节点超预算应被拒绝");
    }

    @Test
    void rejectsNonFiniteNumbersFromNbt() {
        CompoundTag model = new CompoundTag();
        model.putString("type", "machine_max:basic_ai");
        CompoundTag observe = new CompoundTag();
        observe.putFloat("scan_range", 48.0f);
        model.put("observe", observe);
        CompoundTag decide = new CompoundTag();
        CompoundTag rule = new CompoundTag();
        rule.putString("type", "constant");
        rule.putDouble("value", Double.NaN);
        ListTag rules = new ListTag();
        rules.add(rule);
        decide.put("target_scores", rules);
        model.put("decide", decide);

        DataResult<AbstractSubsystemStaticAttr> result = AbstractSubsystemStaticAttr.CODEC.parse(NbtOps.INSTANCE, model);

        assertTrue(result.error().orElseThrow().message().contains("有限"),
                "非有限数值应被拒绝：" + result.error().orElseThrow().message());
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
