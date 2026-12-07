package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import net.minecraft.world.entity.LivingEntity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 一张不可变的目标评分表：有序的规则列表，加上整表共用的解码预算与编辑限制。
 * <p>
 * 结算公式是 {@code sum(命中的加法 delta) × product(命中的乘法 delta + 1)}。空表和为 0、空积为 1，
 * 因此没有隐含基础分；只有倍率项时总分为 0，{@code ×0} 也只是把总分变成 0。规则顺序不影响结果：
 * 加法项与乘法项各自收集后按数值升序折叠，从而让同一份配置在任何书写顺序下产生逐位相同的浮点结果。
 * <p>
 * 这里只做纯数学与编解码，不读世界、不发射线、不缓存跨 tick 结果。候选的观测由选靶扫描各取一次后传入，
 * 见 {@link TargetScoreRule.Sample}。{@link #needsMotion()} 与 {@link #needsMaxHealth()} 在构造时扫一遍
 * 规则算好，选靶扫描只读结果，不再逐次遍历。
 */
public final class TargetScoreTable {

    /** 没有评分规则。 */
    public static final TargetScoreTable EMPTY = new TargetScoreTable(List.of());
    /** 整表最多规则条数。 */
    public static final int MAX_RULES = 64;
    /** 整表全部规则的条件节点总预算。 */
    public static final int MAX_CONDITION_NODES = 256;
    /** 实例覆盖里单个选择器参数的 UTF-8 字节上限。 */
    public static final int MAX_EDIT_VALUE_BYTES = 256;
    /** 实例覆盖传输块的 NBT 解码上限，与关系表的 128 KiB 分开计。 */
    public static final int MAX_TRANSPORT_BYTES = 96 * 1024;

    private final List<TargetScoreRule> rules;
    /** 是否有规则需要相对运动样本。 */
    private final boolean needsMotion;
    /** 是否有规则需要耐久上限样本。 */
    private final boolean needsMaxHealth;

    /**
     * 冻结一份规则列表，并在同一趟里算好两项样本需求。
     *
     * @param rules 评分规则，按书写顺序保存；构造后不再改变
     */
    public TargetScoreTable(List<TargetScoreRule> rules) {
        this.rules = List.copyOf(rules);
        boolean motion = false;
        boolean health = false;
        for (TargetScoreRule rule : this.rules) {
            motion |= rule.term().needsMotion();
            health |= rule.term().needsMaxHealth();
        }
        this.needsMotion = motion;
        this.needsMaxHealth = health;
    }

    /**
     * 读取规则列表。
     *
     * @return 按书写顺序冻结的不可变列表
     */
    public List<TargetScoreRule> rules() {
        return rules;
    }

    @Override
    public boolean equals(Object other) {
        return this == other || (other instanceof TargetScoreTable table && rules.equals(table.rules));
    }

    @Override
    public int hashCode() {
        return rules.hashCode();
    }

    @Override
    public String toString() {
        return "TargetScoreTable" + rules;
    }

    /**
     * 通用编解码器：数组、条目与条件都严格解码，路径以 {@code target_scores} 开头。
     * <p>
     * 型号里的 {@code decide} 块与实例覆盖使用同一个解码入口，只是传入不同的路径前缀；编码始终保留书写顺序。
     */
    public static final Codec<TargetScoreTable> CODEC = new Codec<>() {

        @Override
        public <T> DataResult<Pair<TargetScoreTable, T>> decode(DynamicOps<T> ops, T input) {
            return TargetScoreTable.decode(ops, input, "target_scores").map(table -> Pair.of(table, ops.empty()));
        }

        @Override
        public <T> DataResult<T> encode(TargetScoreTable table, DynamicOps<T> ops, T prefix) {
            return TargetScoreTable.encode(ops, table, prefix);
        }
    };

    /**
     * 解码一张评分表。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param input 规则数组的原始值
     * @param path 数组在配置里的路径，用于错误信息
     * @return 已冻结的评分表；任一条失败时返回带下标的错误
     */
    public static <T> DataResult<TargetScoreTable> decode(DynamicOps<T> ops, T input, String path) {
        var reader = ops.getList(input).result().orElse(null);
        if (reader == null) return DataResult.error(() -> path + " 必须是数组");
        List<T> elements = new ArrayList<>();
        reader.accept(elements::add);
        if (elements.size() > MAX_RULES) {
            return DataResult.error(() -> path + " 最多 " + MAX_RULES + " 条，实际写了 " + elements.size() + " 条");
        }
        var budget = new TargetScoreRule.ConditionBudget();
        List<TargetScoreRule> rules = new ArrayList<>(elements.size());
        for (int index = 0; index < elements.size(); index++) {
            var parsed = TargetScoreRule.decode(ops, elements.get(index), path + "[" + index + "]", budget);
            var rule = parsed.result();
            if (rule.isEmpty()) {
                int failingIndex = index;
                String reason = parsed.error().map(DataResult.Error::message).orElse("规则无法解码");
                return DataResult.error(() -> path + "[" + failingIndex + "]: " + reason);
            }
            rules.add(rule.get());
        }
        return DataResult.success(new TargetScoreTable(rules));
    }

    /**
     * 编码一张评分表。
     *
     * @param ops 目标数据操作器
     * @param table 待编码的评分表
     * @param prefix 记录构建器的起始值，通常为 {@code ops.empty()}
     * @return 编码结果的 {@link DataResult}
     */
    public static <T> DataResult<T> encode(DynamicOps<T> ops, TargetScoreTable table, T prefix) {
        List<T> encoded = new ArrayList<>(table.rules.size());
        for (TargetScoreRule rule : table.rules) {
            var result = TargetScoreRule.encode(ops, rule, ops.empty());
            var value = result.result();
            if (value.isEmpty()) {
                String reason = result.error().map(DataResult.Error::message).orElse("规则无法编码");
                return DataResult.error(() -> "评分表无法编码：" + reason);
            }
            encoded.add(value.get());
        }
        return DataResult.success(ops.createList(encoded.stream()));
    }

    /**
     * 是否没有任何规则。
     *
     * @return 空表返回 {@code true}，选靶走就近快路径
     */
    public boolean isEmpty() {
        return rules.isEmpty();
    }

    /**
     * 是否需要相对运动样本。
     *
     * @return 任一规则的方向项或接近速度项需要运动数据时返回 {@code true}；构造时已算好
     */
    public boolean needsMotion() {
        return needsMotion;
    }

    /**
     * 是否需要耐久上限样本。
     *
     * @return 任一规则的耐久上限项需要耐久数据时返回 {@code true}；构造时已算好
     */
    public boolean needsMaxHealth() {
        return needsMaxHealth;
    }

    /**
     * 求一个候选的总分。
     * <p>
     * 条件不命中的规则跳过；命中的规则按操作方式分进加法和乘法两组，各自按数值升序折叠后相乘。
     * 结果把 {@code -0.0} 归为 {@code 0.0}，比较器因此不需要容差相等。
     *
     * @param target 已通过关系与可见性门禁的候选活物
     * @param sample 该候选的观测，扫描内只取一次
     * @return 总分；没有命中任何规则时为 0
     */
    public double score(LivingEntity target, TargetScoreRule.Sample sample) {
        if (rules.isEmpty()) return 0.0;
        double[] adds = new double[rules.size()];
        double[] multipliers = new double[rules.size()];
        int addCount = 0;
        int multiplyCount = 0;
        for (TargetScoreRule rule : rules) {
            if (rule.condition().isPresent() && !rule.condition().get().test(target)) continue;
            double delta = rule.term().delta(sample);
            if (rule.operation() == TargetScoreRule.Operation.MULTIPLY) {
                multipliers[multiplyCount++] = 1.0 + delta;
            } else {
                adds[addCount++] = delta;
            }
        }
        Arrays.sort(adds, 0, addCount);
        Arrays.sort(multipliers, 0, multiplyCount);
        double sum = 0.0;
        for (int index = 0; index < addCount; index++) sum += adds[index];
        double product = 1.0;
        for (int index = 0; index < multiplyCount; index++) product *= multipliers[index];
        double score = sum * product;
        return score == 0.0 ? 0.0 : score;
    }

    /**
     * 检查实例覆盖的编辑限制：条数、整表条件节点数与选择器参数字节数。
     * <p>
     * 型号默认不经过这道检查——内容作者写更长的表由整表 Codec 的严格预算兜住；这里只限制玩家通过维护面板
     * 提交的覆盖，避免一条会话塞进过大的配置。
     *
     * @return 全部限制成立时为 {@code true}
     */
    public boolean fitsEditLimits() {
        if (rules.size() > MAX_RULES) return false;
        int nodes = 0;
        for (TargetScoreRule rule : rules) {
            if (rule.condition().isPresent()) {
                TargetScoreRule.Condition condition = rule.condition().get();
                if (!condition.fitsEditLimits()) return false;
                nodes += condition.nodes();
            }
        }
        return nodes <= MAX_CONDITION_NODES;
    }
}
