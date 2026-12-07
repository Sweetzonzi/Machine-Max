package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule.AnySelector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule.EntityTypeSelector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule.EntityTypeTagSelector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule.Hostility;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule.HostilitySelector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule.Selector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule.TeamSelector;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 一条目标评分规则：在候选已经通过关系与可见性门禁之后，给候选加减分或乘上倍率。
 * <p>
 * 规则由三部分组成：{@code type} 选出数值来源（常量、距离、方向、接近速度、耐久上限），可选
 * {@code condition} 决定这条规则对哪些候选生效，{@code operation} 决定这条规则的产出是加法还是乘法。
 * 一条规则只产出一个有符号的 {@code delta}：加法把 {@code delta} 直接加进总和，乘法把 {@code 1 + delta}
 * 乘进总积。因此同一条连续型规则既能表达"加多少分"，也能表达"乘几倍"，不需要单独的倍率类型。
 * <p>
 * 规则只回答"给这个候选多少分"，不淘汰候选、不读世界、不发射线：条件不命中时整条规则跳过，候选仍在候选集里。
 * 评分表、规则与条件在解码后不可变；求值发生在主线程的选靶扫描内，见 {@link TargetScoreTable#score}。
 */
public record TargetScoreRule(Operation operation, Optional<Condition> condition, Term term) {

    /** 一条规则最多贡献的条件节点；整表另有 {@link TargetScoreTable#MAX_CONDITION_NODES} 的总预算。 */
    public static final int MAX_CONDITION_DEPTH = 6;
    /** 单个 {@code and} / {@code or} 的子条件数量范围。 */
    public static final int MIN_BRANCHES = 2;
    public static final int MAX_BRANCHES = 8;

    /**
     * 一次评分的候选观测输入，四个量都由选靶扫描各取一次后复用。
     * <p>
     * 不可用或无效的观测用 {@link Double#NaN} 表示：缺失的耐久样本不能当成读数 {@code 0} 去命中
     * {@code min: 0}，静止或重合也不能当成"横向运动"。
     *
     * @param distance 扫描原点到候选瞄准点的距离，单位格；无效时为 {@link Double#NaN}
     * @param direction 相对运动方向在连线上的投影，{@code -1} 为远离、{@code +1} 为接近；无效时为 {@link Double#NaN}
     * @param closingSpeed 接近速度，单位格/秒，正为接近、负为远离；无效时为 {@link Double#NaN}
     * @param maxHealth 候选的耐久上限（活物为最大生命、载具为整车耐久上限）；无样本时为 {@link Double#NaN}
     */
    public record Sample(double distance, double direction, double closingSpeed, double maxHealth) {

        /** 相对速度低于该值（格/秒）时不判别方向，避免静止目标被当成"横过"。 */
        public static final double MIN_MOTION = 0.01;
        /** 连线短于该值（格）时方向无定义。 */
        public static final double MIN_DISTANCE = 1.0e-6;

        /**
         * 由两份速度与一条连线算出观测，选靶扫描与单测共用同一套数学。
         * <p>
         * 空间基准是扫描原点到瞄准点的连线：{@code u} 为朝向目标的单位连线，{@code v = v_target − v_host}，
         * {@code closing_speed = −dot(v, u)}，{@code direction = clamp(closing_speed / |v|, −1, 1)}。这是三维
         * 相对运动，不读头部或实体朝向；两份速度同时平移不改变结果。相对速度不超过 {@link #MIN_MOTION}、
         * 距离不超过 {@link #MIN_DISTANCE} 或观测非有限时，方向与接近速度两项为 {@link Double#NaN}（无贡献）。
         *
         * @param origin 扫描原点，世界坐标（格）
         * @param aimPoint 候选瞄准点，世界坐标（格）
         * @param hostVelocity 宿主速度（格/秒）；不需要运动项或没有样本时为 {@code null}
         * @param targetVelocity 候选速度（格/秒）；不需要运动项或没有样本时为 {@code null}
         * @param maxHealth 候选耐久上限；不需要耐久项或没有样本时为 {@link Double#NaN}
         * @return 该候选的观测
         */
        public static Sample of(Vec3 origin, Vec3 aimPoint, @Nullable Vec3 hostVelocity,
                                @Nullable Vec3 targetVelocity, double maxHealth) {
            double distance = aimPoint.distanceTo(origin);
            double direction = Double.NaN;
            double closingSpeed = Double.NaN;
            if (hostVelocity != null && targetVelocity != null) {
                Vec3 relative = targetVelocity.subtract(hostVelocity);
                double length = relative.length();
                if (distance > MIN_DISTANCE && length > MIN_MOTION && finite(relative) != null) {
                    Vec3 line = aimPoint.subtract(origin).scale(1.0 / distance);
                    closingSpeed = -relative.dot(line);
                    direction = Math.clamp(closingSpeed / length, -1.0, 1.0);
                }
            }
            return new Sample(distance, direction, closingSpeed, maxHealth);
        }

        /**
         * 把速度向量折成可用样本：任何分量非有限时视为没有样本。
         *
         * @param velocity 待检查的速度向量；允许为 {@code null}
         * @return 原向量；非有限或为空时返回 {@code null}
         */
        @Nullable
        public static Vec3 finite(@Nullable Vec3 velocity) {
            if (velocity == null) return null;
            return Double.isFinite(velocity.x) && Double.isFinite(velocity.y) && Double.isFinite(velocity.z)
                    ? velocity : null;
        }
    }

    /**
     * 规则对总分的作用方式。
     */
    public enum Operation {
        /** 产出直接加进总分。 */
        ADD("add"),
        /** 产出 {@code 1 + delta} 乘进总积。 */
        MULTIPLY("multiply");

        private final String id;

        Operation(String id) {
            this.id = id;
        }

        /** JSON 里的 {@code operation} 取值。 */
        public String id() {
            return id;
        }

        /**
         * 把 JSON 取值解析成枚举。
         *
         * @param text {@code operation} 字段的字符串值
         * @return 对应枚举；不在两个取值内时为 {@code null}
         */
        public static Operation byId(String text) {
            for (Operation value : values()) {
                if (value.id.equals(text)) return value;
            }
            return null;
        }
    }

    /**
     * 数值来源类型，对应 JSON 的 {@code type}。
     */
    public enum Type {
        /** 固定分数。 */
        CONSTANT("constant"),
        /** 按距离线性给分。 */
        DISTANCE("distance"),
        /** 按相对运动方向给分。 */
        DIRECTION("direction"),
        /** 按接近速度给分。 */
        CLOSING_SPEED("closing_speed"),
        /** 按耐久上限给分。 */
        MAX_HEALTH("max_health");

        private final String id;

        Type(String id) {
            this.id = id;
        }

        /** JSON 里的 {@code type} 取值。 */
        public String id() {
            return id;
        }

        /**
         * 把 JSON 取值解析成枚举。
         *
         * @param text {@code type} 字段的字符串值
         * @return 对应枚举；不在五个取值内时为 {@code null}
         */
        public static Type byId(String text) {
            for (Type value : values()) {
                if (value.id.equals(text)) return value;
            }
            return null;
        }

        /** 本类型在规则对象上允许出现的专有字段名。 */
        private Set<String> parameterFields() {
            return switch (this) {
                case CONSTANT -> Set.of("value");
                case DISTANCE -> Set.of("start_at", "full_at", "value");
                case DIRECTION -> Set.of("approaching", "lateral", "receding");
                case CLOSING_SPEED -> Set.of("full_at", "approaching", "receding");
                case MAX_HEALTH -> Set.of("min", "value");
            };
        }
    }

    /**
     * 评分规则的数值来源：给定一份候选观测，产出一个有符号的 {@code delta}。
     * <p>
     * 插值只决定 {@code delta}，不决定操作：{@code delta} 最终是加进总和还是乘进总积由
     * {@link TargetScoreRule#operation()} 决定，数值为 0 时才在结算处成为"加 0"或"乘 1"。
     */
    public sealed interface Term permits ConstantTerm, DistanceTerm, DirectionTerm, ClosingSpeedTerm, MaxHealthTerm {

        /**
         * 读数值来源类型。
         *
         * @return 与 JSON {@code type} 一一对应的枚举
         */
        Type type();

        /**
         * 求本条规则的 {@code delta}。
         *
         * @param sample 候选观测；不可用的项为 {@link Double#NaN}
         * @return 有符号的规则产出；观测不可用时为 0
         */
        double delta(Sample sample);

        /**
         * 是否需要相对运动样本。
         *
         * @return 方向与接近速度两类返回 {@code true}
         */
        boolean needsMotion();

        /**
         * 是否需要耐久上限样本。
         *
         * @return 仅 {@code max_health} 返回 {@code true}
         */
        boolean needsMaxHealth();
    }

    /**
     * 固定分数：给指定类型、队伍或标签的目标固定加减分。
     *
     * @param value 产出的 {@code delta}，必须是有限数；正负号即加分或扣分
     */
    public record ConstantTerm(double value) implements Term {

        @Override
        public Type type() {
            return Type.CONSTANT;
        }

        @Override
        public double delta(Sample sample) {
            return value;
        }

        @Override
        public boolean needsMotion() {
            return false;
        }

        @Override
        public boolean needsMaxHealth() {
            return false;
        }
    }

    /**
     * 距离项：在 {@code start_at} 为 0、在 {@code full_at} 为 {@code value}，两端夹紧。
     * <p>
     * 两个端点允许任意顺序：写成 {@code start_at=32, full_at=8} 就是"越近分越高"。距离不随扫描半径或
     * 当前候选集合归一化，同一份配置在任何扫描范围内给出同一组读数。
     *
     * @param startAt 得 0 分的距离，单位格，0 至 4096
     * @param fullAt 得满分的距离，单位格，0 至 4096，且与 {@code startAt} 不相等
     * @param value 满分的 {@code delta}
     */
    public record DistanceTerm(double startAt, double fullAt, double value) implements Term {

        @Override
        public Type type() {
            return Type.DISTANCE;
        }

        @Override
        public double delta(Sample sample) {
            double distance = sample.distance();
            if (!Double.isFinite(distance)) return 0.0;
            double t = (distance - startAt) / (fullAt - startAt);
            return Math.clamp(t, 0.0, 1.0) * value;
        }

        @Override
        public boolean needsMotion() {
            return false;
        }

        @Override
        public boolean needsMaxHealth() {
            return false;
        }
    }

    /**
     * 方向项：按相对运动在连线上的投影给分，{@code -1} 为远离、{@code 0} 为横向、{@code +1} 为接近。
     * <p>
     * 两个半段各自从 {@code lateral} 线性插到符号对应端，因此接近与远离可以给不同的分。相对静止、位置重合
     * 或运动无效时给 0，不取 {@code lateral}：那些时刻没有可判别的方向，按横向计分会把"停住"当成"横过"。
     *
     * @param approaching 正对靠近时的 {@code delta}
     * @param lateral 垂直运动时的 {@code delta}
     * @param receding 正对远离时的 {@code delta}
     */
    public record DirectionTerm(double approaching, double lateral, double receding) implements Term {

        @Override
        public Type type() {
            return Type.DIRECTION;
        }

        @Override
        public double delta(Sample sample) {
            double direction = sample.direction();
            if (!Double.isFinite(direction)) return 0.0;
            double end = direction < 0.0 ? receding : approaching;
            return lateral + (end - lateral) * Math.abs(direction);
        }

        @Override
        public boolean needsMotion() {
            return true;
        }

        @Override
        public boolean needsMaxHealth() {
            return false;
        }
    }

    /**
     * 接近速度项：{@code full_at} 是满幅值的接近速度，两侧按 {@code |closing_speed| / full_at} 线性缩放并封顶。
     *
     * @param fullAt 达到满分的接近速度幅值，格/秒，有限且严格大于 0
     * @param approaching 满幅接近时的 {@code delta}
     * @param receding 满幅远离时的 {@code delta}
     */
    public record ClosingSpeedTerm(double fullAt, double approaching, double receding) implements Term {

        @Override
        public Type type() {
            return Type.CLOSING_SPEED;
        }

        @Override
        public double delta(Sample sample) {
            double closingSpeed = sample.closingSpeed();
            if (!Double.isFinite(closingSpeed)) return 0.0;
            double scale = Math.clamp(Math.abs(closingSpeed) / fullAt, 0.0, 1.0);
            return (closingSpeed < 0.0 ? receding : approaching) * scale;
        }

        @Override
        public boolean needsMotion() {
            return true;
        }

        @Override
        public boolean needsMaxHealth() {
            return false;
        }
    }

    /**
     * 耐久上限项：上限达到 {@code min} 时给 {@code value}，否则为 0。
     * <p>
     * 读的是上限而不是当前血量或剩余比例：这一项用来表达"优先打硬目标"，随着目标掉血而变化的读数会让
     * 锁定在同一目标上抖动。
     *
     * @param min 触发阈值，非负；活物为目标最大生命，载具为整车耐久上限
     * @param value 达到阈值时的 {@code delta}
     */
    public record MaxHealthTerm(double min, double value) implements Term {

        @Override
        public Type type() {
            return Type.MAX_HEALTH;
        }

        @Override
        public double delta(Sample sample) {
            double maxHealth = sample.maxHealth();
            if (!Double.isFinite(maxHealth)) return 0.0;
            return maxHealth >= min ? value : 0.0;
        }

        @Override
        public boolean needsMotion() {
            return false;
        }

        @Override
        public boolean needsMaxHealth() {
            return true;
        }
    }

    /**
     * 规则条件：决定这条规则对哪些候选生效。
     * <p>
     * 叶子复用目标关系表的 {@link Selector}（实体类型、实体类型标签、队伍、敌意分类、任意），组合节点提供
     * {@code and} / {@code or} 短路与 {@code not}。条件只在已经通过关系与可见性门禁的候选上求值，
     * 因此它表达的是"在敌对候选里更想要哪一种"，而不是"谁算敌对"。
     */
    public sealed interface Condition permits LeafCondition, AndCondition, OrCondition, NotCondition {

        /**
         * 判断候选是否命中本条件。
         *
         * @param target 已通过门禁的候选活物
         * @return 命中时为 {@code true}
         */
        boolean test(LivingEntity target);

        /**
         * 统计本子树的条件节点数，供解码期预算与编辑期限制复核。
         *
         * @return 节点数，至少为 1
         */
        int nodes();

        /**
         * 检查全部叶子选择器的参数是否落在实例覆盖的字节上限内。
         *
         * @return 全部叶子都合规时为 {@code true}
         */
        boolean fitsEditLimits();
    }

    /**
     * 叶子条件：直接复用目标关系表的选择器。
     *
     * @param selector 关系规则同款选择器，只在候选活物上求值
     */
    public record LeafCondition(Selector selector) implements Condition {

        @Override
        public boolean test(LivingEntity target) {
            return selector.matches(target);
        }

        @Override
        public int nodes() {
            return 1;
        }

        @Override
        public boolean fitsEditLimits() {
            return selectorValue(selector).getBytes(StandardCharsets.UTF_8).length <= TargetScoreTable.MAX_EDIT_VALUE_BYTES;
        }
    }

    /**
     * 全部子条件成立才成立，从左到右短路。
     *
     * @param conditions 2 至 8 个子条件，保持书写顺序
     */
    public record AndCondition(List<Condition> conditions) implements Condition {

        public AndCondition {
            conditions = List.copyOf(conditions);
        }

        @Override
        public boolean test(LivingEntity target) {
            for (Condition condition : conditions) {
                if (!condition.test(target)) return false;
            }
            return true;
        }

        @Override
        public int nodes() {
            int total = 1;
            for (Condition condition : conditions) total += condition.nodes();
            return total;
        }

        @Override
        public boolean fitsEditLimits() {
            for (Condition condition : conditions) {
                if (!condition.fitsEditLimits()) return false;
            }
            return true;
        }
    }

    /**
     * 任一子条件成立即成立，从左到右短路。
     *
     * @param conditions 2 至 8 个子条件，保持书写顺序
     */
    public record OrCondition(List<Condition> conditions) implements Condition {

        public OrCondition {
            conditions = List.copyOf(conditions);
        }

        @Override
        public boolean test(LivingEntity target) {
            for (Condition condition : conditions) {
                if (condition.test(target)) return true;
            }
            return false;
        }

        @Override
        public int nodes() {
            int total = 1;
            for (Condition condition : conditions) total += condition.nodes();
            return total;
        }

        @Override
        public boolean fitsEditLimits() {
            for (Condition condition : conditions) {
                if (!condition.fitsEditLimits()) return false;
            }
            return true;
        }
    }

    /**
     * 子条件不成立时才成立。
     *
     * @param condition 单个子条件
     */
    public record NotCondition(Condition condition) implements Condition {

        @Override
        public boolean test(LivingEntity target) {
            return !condition.test(target);
        }

        @Override
        public int nodes() {
            return 1 + condition.nodes();
        }

        @Override
        public boolean fitsEditLimits() {
            return condition.fitsEditLimits();
        }
    }

    /**
     * 整条规则的解码失败：内部用异常提前退出多层字段解析，入口处统一折成 {@link DataResult}。
     * <p>
     * 只在内容包的信任边界内使用，不向外传播。
     */
    private static final class DecodeFailure extends RuntimeException {

        private DecodeFailure(String message) {
            super(message, null, false, false);
        }
    }

    /**
     * 单条规则与条件的节点预算；整表共用一份，按解码顺序累计。
     */
    static final class ConditionBudget {

        private int nodes;

        /**
         * 在递归下钻前扣一个节点，超出整表预算立即失败。
         *
         * @param path 当前节点在配置里的路径，只用于错误信息
         * @throws DecodeFailure 预算已用尽时抛出
         */
        private void spend(String path) {
            if (nodes >= TargetScoreTable.MAX_CONDITION_NODES) {
                throw new DecodeFailure(path + " 超出整表条件节点预算（最多 "
                        + TargetScoreTable.MAX_CONDITION_NODES + " 个节点）");
            }
            nodes++;
        }
    }

    /**
     * 解码一条规则。
     * <p>
     * 严格解码：显式 {@code null}、未知字段或枚举、缺字段、非法值都返回带路径的错误，不跳过条目也不静默回落。
     * 条件树在递归下钻前检查深度与剩余节点，不会先解完一棵无界的树再报错。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param input 规则对象的原始值
     * @param path 规则在配置里的路径，用于错误信息，例如 {@code decide.target_scores[0]}
     * @param budget 整表共用的条件节点预算
     * @return 已冻结的规则；任一字段非法时返回带路径的错误
     */
    static <T> DataResult<TargetScoreRule> decode(DynamicOps<T> ops, T input, String path, ConditionBudget budget) {
        try {
            return DataResult.success(decodeOrThrow(ops, input, path, budget));
        } catch (DecodeFailure failure) {
            String message = failure.getMessage();
            return DataResult.error(() -> message == null ? path + " 无法解码" : message);
        }
    }

    private static <T> TargetScoreRule decodeOrThrow(DynamicOps<T> ops, T input, String path,
                                                     ConditionBudget budget) {
        MapLike<T> map = ops.getMap(input).result().orElse(null);
        if (map == null) throw new DecodeFailure(path + " 必须是 JSON 对象");

        Type type = Type.byId(requireString(ops, map, "type", path));
        if (type == null) {
            throw new DecodeFailure(path + ".type 只能是 constant / distance / direction / closing_speed / max_health");
        }
        Operation operation = Optional.ofNullable(raw(ops, map, "operation"))
                .map(raw -> {
                    if (isNull(ops, raw)) throw new DecodeFailure(path + ".operation 不能为 null");
                    return requireString(ops, map, "operation", path);
                })
                .map(text -> {
                    Operation value = Operation.byId(text);
                    if (value == null) throw new DecodeFailure(path + ".operation 只能是 add / multiply");
                    return value;
                })
                .orElse(Operation.ADD);

        Set<String> allowed = new HashSet<>(type.parameterFields());
        allowed.add("type");
        allowed.add("operation");
        allowed.add("condition");
        requireOnly(ops, map, path, allowed);

        Optional<Condition> condition = Optional.empty();
        T rawCondition = raw(ops, map, "condition");
        if (rawCondition != null) {
            if (isNull(ops, rawCondition)) throw new DecodeFailure(path + ".condition 不能为 null");
            condition = Optional.of(decodeCondition(ops, rawCondition, path + ".condition", 1, budget));
        }
        return new TargetScoreRule(operation, condition, decodeTerm(ops, map, type, path));
    }

    private static <T> Term decodeTerm(DynamicOps<T> ops, MapLike<T> map, Type type, String path) {
        return switch (type) {
            case CONSTANT -> new ConstantTerm(number(ops, map, "value", path));
            case DISTANCE -> {
                double startAt = endpoint(number(ops, map, "start_at", path), path + ".start_at");
                double fullAt = endpoint(number(ops, map, "full_at", path), path + ".full_at");
                if (startAt == fullAt) {
                    throw new DecodeFailure(path + ".start_at 与 .full_at 不得相等（两端相等时整条规则恒为常值）");
                }
                yield new DistanceTerm(startAt, fullAt, number(ops, map, "value", path));
            }
            case DIRECTION -> {
                Double approaching = optionalNumber(ops, map, "approaching", path);
                Double lateral = optionalNumber(ops, map, "lateral", path);
                Double receding = optionalNumber(ops, map, "receding", path);
                if (approaching == null && lateral == null && receding == null) {
                    throw new DecodeFailure(path + " 至少写一项 approaching / lateral / receding");
                }
                yield new DirectionTerm(
                        approaching == null ? 0.0 : approaching,
                        lateral == null ? 0.0 : lateral,
                        receding == null ? 0.0 : receding);
            }
            case CLOSING_SPEED -> {
                double fullAt = number(ops, map, "full_at", path);
                if (!Double.isFinite(fullAt) || fullAt <= 0.0) {
                    throw new DecodeFailure(path + ".full_at 必须是有限且大于 0 的速度幅值（格/秒）");
                }
                Double approaching = optionalNumber(ops, map, "approaching", path);
                Double receding = optionalNumber(ops, map, "receding", path);
                if (approaching == null && receding == null) {
                    throw new DecodeFailure(path + " 至少写一项 approaching / receding");
                }
                yield new ClosingSpeedTerm(fullAt,
                        approaching == null ? 0.0 : approaching,
                        receding == null ? 0.0 : receding);
            }
            case MAX_HEALTH -> {
                double min = number(ops, map, "min", path);
                if (!Double.isFinite(min) || min < 0.0) {
                    throw new DecodeFailure(path + ".min 必须是有限的非负数（耐久上限）");
                }
                yield new MaxHealthTerm(min, number(ops, map, "value", path));
            }
        };
    }

    /**
     * 解码一个条件节点。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param input 条件节点的原始值
     * @param path 节点在配置里的路径
     * @param depth 当前节点深度，根为 1
     * @param budget 整表共用的条件节点预算
     * @return 已冻结的条件
     */
    private static <T> Condition decodeCondition(DynamicOps<T> ops, T input, String path, int depth,
                                                 ConditionBudget budget) {
        if (depth > MAX_CONDITION_DEPTH) {
            throw new DecodeFailure(path + " 超过最大嵌套深度 " + MAX_CONDITION_DEPTH);
        }
        budget.spend(path);
        MapLike<T> map = ops.getMap(input).result().orElse(null);
        if (map == null) throw new DecodeFailure(path + " 必须是 JSON 对象");
        String typeName = requireString(ops, map, "type", path);
        return switch (typeName) {
            case "and", "or" -> decodeBranch(ops, map, path, depth, budget, "or".equals(typeName));
            case "not" -> {
                requireOnly(ops, map, path, Set.of("type", "condition"));
                T rawCondition = raw(ops, map, "condition");
                if (rawCondition == null) throw new DecodeFailure(path + " 缺少字段 condition");
                if (isNull(ops, rawCondition)) throw new DecodeFailure(path + ".condition 不能为 null");
                yield new NotCondition(decodeCondition(ops, rawCondition, path + ".condition", depth + 1, budget));
            }
            default -> decodeLeaf(ops, map, path, typeName);
        };
    }

    private static <T> Condition decodeBranch(DynamicOps<T> ops, MapLike<T> map, String path, int depth,
                                              ConditionBudget budget, boolean or) {
        requireOnly(ops, map, path, Set.of("type", "conditions"));
        T rawConditions = raw(ops, map, "conditions");
        if (rawConditions == null) throw new DecodeFailure(path + " 缺少字段 conditions");
        if (isNull(ops, rawConditions)) throw new DecodeFailure(path + ".conditions 不能为 null");
        var reader = ops.getList(rawConditions).result().orElse(null);
        if (reader == null) throw new DecodeFailure(path + ".conditions 必须是数组");
        List<T> elements = new ArrayList<>();
        reader.accept(elements::add);
        if (elements.size() < MIN_BRANCHES || elements.size() > MAX_BRANCHES) {
            throw new DecodeFailure(path + ".conditions 必须有 " + MIN_BRANCHES + " 至 " + MAX_BRANCHES + " 个子条件");
        }
        List<Condition> conditions = new ArrayList<>(elements.size());
        for (int index = 0; index < elements.size(); index++) {
            conditions.add(decodeCondition(ops, elements.get(index), path + ".conditions[" + index + "]",
                    depth + 1, budget));
        }
        return or ? new OrCondition(conditions) : new AndCondition(conditions);
    }

    private static <T> Condition decodeLeaf(DynamicOps<T> ops, MapLike<T> map, String path, String typeName) {
        Selector.Type type = Selector.TYPE_CODEC.parse(ops, ops.createString(typeName)).result().orElse(null);
        if (type == null) {
            throw new DecodeFailure(path + ".type 只能是 team / entity_type / entity_type_tag / any / hostility "
                    + "或组合节点 and / or / not");
        }
        Set<String> allowed = new HashSet<>();
        allowed.add("type");
        switch (type) {
            case TEAM -> {
                allowed.add("name");
                requireOnly(ops, map, path, allowed);
                String name = decodeValue(ops, map, "name", path, Selector.TEAM_NAME_CODEC);
                return new LeafCondition(new TeamSelector(name));
            }
            case ENTITY_TYPE -> {
                allowed.add("id");
                requireOnly(ops, map, path, allowed);
                ResourceLocation id = decodeValue(ops, map, "id", path, Selector.FULL_ID_CODEC);
                return new LeafCondition(new EntityTypeSelector(id));
            }
            case ENTITY_TYPE_TAG -> {
                allowed.add("id");
                requireOnly(ops, map, path, allowed);
                ResourceLocation id = decodeValue(ops, map, "id", path, Selector.FULL_ID_CODEC);
                return new LeafCondition(new EntityTypeTagSelector(TagKey.create(Registries.ENTITY_TYPE, id)));
            }
            case ANY -> {
                requireOnly(ops, map, path, allowed);
                return new LeafCondition(new AnySelector());
            }
            case HOSTILITY -> {
                allowed.add("value");
                requireOnly(ops, map, path, allowed);
                Hostility hostility = decodeValue(ops, map, "value", path, Hostility.CODEC);
                return new LeafCondition(new HostilitySelector(hostility));
            }
            default -> throw new DecodeFailure(path + ".type 不受支持：" + typeName);
        }
    }

    /**
     * 编码一条规则。
     * <p>
     * 只写非默认值：{@code operation} 为加法、没有条件、没有条目时不写对应字段，因此编码结果再解码得到同一条规则。
     *
     * @param ops 目标数据操作器
     * @param rule 待编码规则
     * @param prefix 记录构建器的起始值，通常为 {@code ops.empty()}
     * @return 编码结果的 {@link DataResult}；只在底层操作器拒绝时失败
     */
    static <T> DataResult<T> encode(DynamicOps<T> ops, TargetScoreRule rule, T prefix) {
        try {
            RecordBuilder<T> builder = ops.mapBuilder();
            Term term = rule.term();
            builder.add("type", ops.createString(term.type().id()));
            if (rule.operation() != Operation.ADD) {
                builder.add("operation", ops.createString(rule.operation().id()));
            }
            switch (term) {
                case ConstantTerm constant -> builder.add("value", ops.createDouble(constant.value()));
                case DistanceTerm distance -> {
                    builder.add("start_at", ops.createDouble(distance.startAt()));
                    builder.add("full_at", ops.createDouble(distance.fullAt()));
                    builder.add("value", ops.createDouble(distance.value()));
                }
                case DirectionTerm direction -> {
                    builder.add("approaching", ops.createDouble(direction.approaching()));
                    builder.add("lateral", ops.createDouble(direction.lateral()));
                    builder.add("receding", ops.createDouble(direction.receding()));
                }
                case ClosingSpeedTerm closing -> {
                    builder.add("full_at", ops.createDouble(closing.fullAt()));
                    builder.add("approaching", ops.createDouble(closing.approaching()));
                    builder.add("receding", ops.createDouble(closing.receding()));
                }
                case MaxHealthTerm health -> {
                    builder.add("min", ops.createDouble(health.min()));
                    builder.add("value", ops.createDouble(health.value()));
                }
            }
            if (rule.condition().isPresent()) {
                DataResult<T> encoded = encodeCondition(ops, rule.condition().get()).build(ops.empty());
                var error = encoded.error();
                if (error.isPresent()) return DataResult.error(() -> error.get().message());
                builder.add("condition", encoded.result().orElseThrow());
            }
            return builder.build(prefix);
        } catch (DecodeFailure failure) {
            String message = failure.getMessage();
            return DataResult.error(() -> message == null ? "评分规则无法编码" : message);
        }
    }

    private static <T> RecordBuilder<T> encodeCondition(DynamicOps<T> ops, Condition condition) {
        RecordBuilder<T> builder = ops.mapBuilder();
        switch (condition) {
            case AndCondition and -> {
                builder.add("type", ops.createString("and"));
                builder.add("conditions", encodeConditions(ops, and.conditions()));
            }
            case OrCondition or -> {
                builder.add("type", ops.createString("or"));
                builder.add("conditions", encodeConditions(ops, or.conditions()));
            }
            case NotCondition not -> {
                builder.add("type", ops.createString("not"));
                builder.add("condition", encodeCondition(ops, not.condition()).build(ops.empty()).getOrThrow());
            }
            case LeafCondition leaf -> {
                builder.add("type", ops.createString(leaf.selector().type().id()));
                switch (leaf.selector()) {
                    case TeamSelector team -> builder.add("name", ops.createString(team.name()));
                    case EntityTypeSelector entity ->
                            builder.add("id", ops.createString(entity.entityType().toString()));
                    case EntityTypeTagSelector tag ->
                            builder.add("id", ops.createString(tag.tag().location().toString()));
                    case HostilitySelector hostility ->
                            builder.add("value", ops.createString(hostility.hostility().key()));
                    case AnySelector ignored -> {
                    }
                }
            }
        }
        return builder;
    }

    private static <T> T encodeConditions(DynamicOps<T> ops, List<Condition> conditions) {
        List<T> encoded = new ArrayList<>(conditions.size());
        for (Condition condition : conditions) {
            encoded.add(encodeCondition(ops, condition).build(ops.empty()).getOrThrow());
        }
        return ops.createList(encoded.stream());
    }

    /**
     * 读出叶子选择器被当作字符串引用的参数，供编辑期字节上限复核。
     *
     * @param selector 叶子选择器
     * @return 参数文本；{@code any} 没有参数时为空串
     */
    public static String selectorValue(Selector selector) {
        return switch (selector) {
            case TeamSelector team -> team.name();
            case EntityTypeSelector entity -> entity.entityType().toString();
            case EntityTypeTagSelector tag -> tag.tag().location().toString();
            case HostilitySelector hostility -> hostility.hostility().key();
            case AnySelector ignored -> "";
        };
    }

    /** 读取一个可能不存在的数值字段；没写返回 {@code null}，写了 null 或非数字直接失败。 */
    private static <T> Double optionalNumber(DynamicOps<T> ops, MapLike<T> map, String name, String path) {
        T raw = raw(ops, map, name);
        if (raw == null) return null;
        return number(ops, map, name, path);
    }

    private static <T> double number(DynamicOps<T> ops, MapLike<T> map, String name, String path) {
        T raw = raw(ops, map, name);
        if (raw == null) throw new DecodeFailure(path + " 缺少字段 " + name);
        if (isNull(ops, raw)) throw new DecodeFailure(path + "." + name + " 不能为 null");
        double value = com.mojang.serialization.Codec.DOUBLE.parse(ops, raw).result()
                .orElseThrow(() -> new DecodeFailure(path + "." + name + " 必须是数字"));
        if (!Double.isFinite(value)) throw new DecodeFailure(path + "." + name + " 必须是有限数");
        return value;
    }

    private static double endpoint(double value, String path) {
        if (value < 0.0 || value > 4096.0) {
            throw new DecodeFailure(path + " 必须在 0 至 4096 之间（单位格）");
        }
        return value;
    }

    private static <T> String requireString(DynamicOps<T> ops, MapLike<T> map, String name, String path) {
        T raw = raw(ops, map, name);
        if (raw == null) throw new DecodeFailure(path + " 缺少字段 " + name);
        if (isNull(ops, raw)) throw new DecodeFailure(path + "." + name + " 不能为 null");
        return ops.getStringValue(raw).result()
                .orElseThrow(() -> new DecodeFailure(path + "." + name + " 必须是字符串"));
    }

    private static <T, V> V decodeValue(DynamicOps<T> ops, MapLike<T> map, String name, String path,
                                       com.mojang.serialization.Codec<V> codec) {
        T raw = raw(ops, map, name);
        if (raw == null) throw new DecodeFailure(path + " 缺少字段 " + name);
        if (isNull(ops, raw)) throw new DecodeFailure(path + "." + name + " 不能为 null");
        var parsed = codec.parse(ops, raw);
        var value = parsed.result();
        if (value.isPresent()) return value.get();
        String reason = parsed.error().map(DataResult.Error::message).orElse("取值非法");
        throw new DecodeFailure(path + "." + name + "：" + reason);
    }

    /**
     * 读取规则或条件对象里的原始字段，区分「没写」与「写了 null」。
     * <p>
     * {@code MapLike#get} 在 JSON 路径上把显式 {@code null} 折成"没写"，而严格检查正需要这两者不同，
     * 因此这里遍历原始条目而不是按名取值。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param map 当前对象
     * @param name 字段名
     * @return 字段存在时为字段原始值（含显式 {@code null}）；没写时为 {@code null}
     */
    private static <T> T raw(DynamicOps<T> ops, MapLike<T> map, String name) {
        for (Pair<T, T> entry : map.entries().toList()) {
            String key = ops.getStringValue(entry.getFirst()).result().orElse(null);
            if (name.equals(key)) return entry.getSecond();
        }
        return null;
    }

    private static <T> boolean isNull(DynamicOps<T> ops, T raw) {
        return raw.equals(ops.empty());
    }

    /**
     * 逐项核对字段名，未知字段直接失败而不是被忽略。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param map 当前对象
     * @param path 对象路径，只用于错误信息
     * @param allowed 允许出现的字段名
     */
    private static <T> void requireOnly(DynamicOps<T> ops, MapLike<T> map, String path, Set<String> allowed) {
        for (Pair<T, T> entry : map.entries().toList()) {
            String key = ops.getStringValue(entry.getFirst()).result().orElse(null);
            if (key == null) throw new DecodeFailure(path + " 的字段名必须是字符串");
            if (!allowed.contains(key)) {
                List<String> names = new ArrayList<>(allowed);
                names.sort(String::compareTo);
                throw new DecodeFailure(path + " 包含未知字段 \"" + key + "\"；只接受 "
                        + String.join(" / ", names));
            }
        }
    }

    /**
     * 本条规则的数值来源类型。
     *
     * @return 与 JSON {@code type} 对应的枚举
     */
    public Type type() {
        return term.type();
    }
}
