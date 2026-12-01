package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapLike;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetRelation;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.scores.Team;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一条目标关系规则：把「哪个目标」映射成「哪个关系」。
 * <p>
 * 规则是 {@code basic_ai} 安装项 {@code orient.target_relations} 的一个元素，只在内容解码期构造，
 * 运行时只读。每条规则恰好带一个选择器（队伍名、实体注册类型、实体类型标签、任意活物或原版敌意分类），
 * 选择器命中即按 {@link #relation()} 返回关系；同一份表内先写的规则优先，未命中任何规则的目标按未知处理。
 * <p>
 * 规则不缓存任何实体分类结果，也不把队伍对象、标签成员集存进属性：每次判别都读目标当前的
 * 队伍与注册类型，因此目标换队、标签在数据包重载后变化都能在下一次判别中生效。
 */
public record TargetRelationRule(TargetRelation relation, Selector selector) {

    /**
     * 判断目标是否命中本规则的选择器。
     *
     * @param target 待判别的活物目标，来自本端世界的实体查询
     * @return 选择器命中时为 {@code true}
     */
    public boolean matches(LivingEntity target) {
        return selector.matches(target);
    }

    /**
     * 规则选择器：列出本版支持的五种匹配依据。
     * <p>
     * 五者互斥，由规则解码器保证恰好出现一个；实现只在主线程读目标的本端数据，不访问世界或注册表以外
     * 的状态。
     */
    public sealed interface Selector
            permits TeamSelector, EntityTypeSelector, EntityTypeTagSelector, AnySelector, HostilitySelector {

        /**
         * 判断目标是否命中本选择器。
         *
         * @param target 待判别的活物目标，来自本端世界的实体查询
         * @return 命中时为 {@code true}
         */
        boolean matches(LivingEntity target);
    }

    /**
     * 按目标当前的原版计分板队伍名匹配。
     *
     * @param name 队伍的内部名称，非空且不止空白；与显示名无关，区分大小写
     */
    public record TeamSelector(String name) implements Selector {

        @Override
        public boolean matches(LivingEntity target) {
            Team team = target.getTeam();
            return team != null && name.equals(team.getName());
        }
    }

    /**
     * 按目标实体的注册类型 ID 匹配。
     *
     * @param entityType 实体类型的完整资源 ID，例如 {@code minecraft:villager}
     */
    public record EntityTypeSelector(ResourceLocation entityType) implements Selector {

        @Override
        public boolean matches(LivingEntity target) {
            return entityType.equals(BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()));
        }
    }

    /**
     * 按目标实体类型所属的原版实体类型标签匹配。
     *
     * @param tag 实体类型标签键；没有成员或尚未加载时一律不命中
     */
    public record EntityTypeTagSelector(TagKey<EntityType<?>> tag) implements Selector {

        @Override
        public boolean matches(LivingEntity target) {
            return target.getType().is(tag);
        }
    }

    /**
     * 匹配任意活物。
     * <p>
     * 只认 {@code "any": true} 这一种写法，用来在表里兜住「其余全部」；要留例外就把例外规则写在它前面，
     * 因为规则按数组顺序第一条命中即决定关系。
     */
    public record AnySelector() implements Selector {

        @Override
        public boolean matches(LivingEntity target) {
            return true;
        }
    }

    /**
     * 按目标在原版代码里的敌意分类匹配。
     *
     * @param hostility 期望的分类，见 {@link Hostility}
     */
    public record HostilitySelector(Hostility hostility) implements Selector {

        @Override
        public boolean matches(LivingEntity target) {
            return hostility.matches(target);
        }
    }

    /**
     * 原版代码给出的三类活物，供 {@link HostilitySelector} 使用。
     * <p>
     * 三类按类型判定、不读激怒状态：同时实现 {@link Enemy} 与 {@link NeutralMob} 的僵尸猪灵、末影人算
     * {@link #ENEMY}；没被激怒的狼、铁傀儡仍算 {@link #NEUTRAL}。原版没有对应的实体类型标签，这套分类
     * 只能读代码判据。
     */
    public enum Hostility {

        /** 原版 {@link Enemy} 标记：怪物体系，以及史莱姆、恶魂、幻翼、潜影贝、疣猪兽、末影龙等直接实现者。 */
        ENEMY,

        /** 原版 {@link NeutralMob}：只在被激怒后反击的狼、蜜蜂、铁傀儡、北极熊、僵尸猪灵与末影人。 */
        NEUTRAL,

        /** 既不是 {@link Enemy} 也不是 {@link NeutralMob} 的被动活物：动物、村民、流浪商人等。 */
        PASSIVE;

        /**
         * 判断目标是否属于本分类。
         *
         * @param target 待判别的活物目标，来自本端世界的实体查询
         * @return 目标属于本分类时为 {@code true}
         */
        public boolean matches(LivingEntity target) {
            return switch (this) {
                case ENEMY -> target instanceof Enemy;
                case NEUTRAL -> target instanceof NeutralMob;
                case PASSIVE -> !(target instanceof Enemy) && !(target instanceof NeutralMob);
            };
        }
    }

    /** 关系枚举与 JSON 小写取值之间的映射；公共枚举不带 JSON 形状。 */
    private static final Map<String, TargetRelation> RELATION_BY_KEY = Map.of(
            "friendly", TargetRelation.FRIENDLY,
            "neutral", TargetRelation.NEUTRAL,
            "hostile", TargetRelation.HOSTILE,
            "unknown", TargetRelation.UNKNOWN
    );

    /** 敌意分类与 JSON 小写取值之间的映射；分类枚举不带 JSON 形状。 */
    private static final Map<String, Hostility> HOSTILITY_BY_KEY = Map.of(
            "enemy", Hostility.ENEMY,
            "neutral", Hostility.NEUTRAL,
            "passive", Hostility.PASSIVE
    );

    /** 规则对象允许的字段：{@code relation} 加恰好一个选择器。 */
    private static final List<String> SELECTOR_FIELDS =
            List.of("team", "entity_type", "entity_type_tag", "any", "hostility");

    /**
     * 单条规则的编解码器：严格核对键集合与选择器数量，拒绝未知字段。
     * <p>
     * 解码错误只描述规则内部的问题（字段名、非法取值）；外层 {@link BasicAiSubsystemAttr.AiOrient}
     * 的数组解码器会补上 {@code orient.target_relations[索引]} 前缀，错误因此能定位到具体一行。
     */
    public static final Codec<TargetRelationRule> CODEC = new Codec<>() {

        @Override
        public <T> DataResult<Pair<TargetRelationRule, T>> decode(DynamicOps<T> ops, T input) {
            return readFields(ops, input)
                    .flatMap(fields -> decodeFields(ops, fields))
                    .map(rule -> Pair.of(rule, ops.empty()));
        }

        @Override
        public <T> DataResult<T> encode(TargetRelationRule rule, DynamicOps<T> ops, T prefix) {
            var builder = ops.mapBuilder();
            builder.add("relation", ops.createString(relationKey(rule.relation())));
            switch (rule.selector()) {
                case TeamSelector team -> builder.add("team", ops.createString(team.name()));
                case EntityTypeSelector type ->
                        builder.add("entity_type", ops.createString(type.entityType().toString()));
                case EntityTypeTagSelector tag ->
                        builder.add("entity_type_tag", ops.createString(tag.tag().location().toString()));
                case AnySelector ignored -> builder.add("any", ops.createBoolean(true));
                case HostilitySelector hostility ->
                        builder.add("hostility", ops.createString(hostilityKey(hostility.hostility())));
            }
            return builder.build(prefix);
        }
    };

    /**
     * 把规则对象读成「字段名 → 原始值」，键不是字符串时直接报错。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param input 待解码的规则对象
     * @return 保持 JSON 书写顺序的字段表
     */
    private static <T> DataResult<Map<String, T>> readFields(DynamicOps<T> ops, T input) {
        MapLike<T> map = ops.getMap(input).result().orElse(null);
        if (map == null) return DataResult.error(() -> "目标关系规则必须是 JSON 对象");
        Map<String, T> fields = new LinkedHashMap<>();
        for (Pair<T, T> entry : map.entries().toList()) {
            DataResult<String> key = ops.getStringValue(entry.getFirst());
            if (key.result().isEmpty()) return DataResult.error(() -> "目标关系规则的字段名必须是字符串");
            fields.put(key.result().orElseThrow(), entry.getSecond());
        }
        return DataResult.success(fields);
    }

    /**
     * 按严格字段契约解码一条规则：关系必填，五个选择器恰好写一个，未知字段报错。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param fields 规则对象的字段表
     * @return 解码后的不可变规则
     */
    private static <T> DataResult<TargetRelationRule> decodeFields(DynamicOps<T> ops, Map<String, T> fields) {
        for (String field : fields.keySet()) {
            if (!"relation".equals(field) && !SELECTOR_FIELDS.contains(field)) {
                return DataResult.error(() -> "目标关系规则包含未知字段 \"" + field
                        + "\"；只接受 relation 与 team / entity_type / entity_type_tag / any / hostility 中的一个选择器");
            }
        }
        List<String> selectors = SELECTOR_FIELDS.stream().filter(fields::containsKey).toList();
        if (selectors.isEmpty()) {
            return DataResult.error(() -> "目标关系规则缺少选择器："
                    + "team、entity_type、entity_type_tag、any、hostility 必须且只能写一个");
        }
        if (selectors.size() > 1) {
            return DataResult.error(() -> "目标关系规则必须且只能写一个选择器，当前同时写了 "
                    + String.join("、", selectors));
        }
        DataResult<TargetRelation> relation = readRelation(ops, fields);
        return relation.flatMap(value -> readSelector(ops, selectors.getFirst(), fields.get(selectors.getFirst()))
                .map(selector -> new TargetRelationRule(value, selector)));
    }

    /**
     * 读取并校验 {@code relation} 字段。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param fields 规则对象的字段表
     * @return 四种关系之一
     */
    private static <T> DataResult<TargetRelation> readRelation(DynamicOps<T> ops, Map<String, T> fields) {
        if (!fields.containsKey("relation")) {
            return DataResult.error(() -> "目标关系规则缺少 relation");
        }
        return readString(ops, fields.get("relation"), "relation").flatMap(text -> {
            TargetRelation relation = RELATION_BY_KEY.get(text);
            return relation != null ? DataResult.success(relation)
                    : DataResult.error(() -> "relation 只能是 friendly / neutral / hostile / unknown，实际为 \""
                    + text + "\"");
        });
    }

    /**
     * 解码唯一的选择器。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param field 选择器字段名，已确认是五个之一
     * @param input 该字段的原始值
     * @return 解出的选择器
     */
    private static <T> DataResult<Selector> readSelector(DynamicOps<T> ops, String field, T input) {
        if ("any".equals(field)) return readAny(ops, input);
        return readString(ops, input, field).flatMap(text -> switch (field) {
            case "team" -> readTeam(text);
            case "entity_type" -> readEntityType(text);
            case "entity_type_tag" -> readEntityTypeTag(text);
            default -> readHostility(text);
        });
    }

    /**
     * 把字段值读成字符串，显式 {@code null} 与非字符串都报错。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param input 字段原始值
     * @param field 字段名，只用于错误信息
     * @return 字段的字符串值
     */
    private static <T> DataResult<String> readString(DynamicOps<T> ops, T input, String field) {
        if (input == null || input.equals(ops.empty())) {
            return DataResult.error(() -> field + " 不能为 null");
        }
        return ops.getStringValue(input).mapError(reason -> field + " 必须是字符串（" + reason + "）");
    }

    /**
     * 校验队伍名：非空且不能只含空白。
     *
     * @param text {@code team} 字段的值
     * @return 队伍选择器
     */
    private static DataResult<Selector> readTeam(String text) {
        if (text.isBlank()) {
            return DataResult.error(() -> "team 不能为空或只有空白");
        }
        return DataResult.success(new TeamSelector(text));
    }

    /**
     * 校验实体类型 ID：必须是带命名空间的完整资源 ID，不接受 {@code #} 前缀。
     *
     * @param text {@code entity_type} 字段的值
     * @return 实体类型选择器
     */
    private static DataResult<Selector> readEntityType(String text) {
        if (text.startsWith("#")) {
            return DataResult.error(() -> "entity_type 不能带 # 前缀；实体类型标签请写 entity_type_tag");
        }
        ResourceLocation id = parseFullId(text);
        if (id == null) {
            return DataResult.error(() -> "entity_type 必须是带命名空间的完整资源 ID（例如 minecraft:villager），实际为 \""
                    + text + "\"");
        }
        return DataResult.success(new EntityTypeSelector(id));
    }

    /**
     * 校验实体类型标签 ID：必须是带命名空间的完整资源 ID，不加 {@code #}。
     *
     * @param text {@code entity_type_tag} 字段的值
     * @return 实体类型标签选择器
     */
    private static DataResult<Selector> readEntityTypeTag(String text) {
        if (text.startsWith("#")) {
            return DataResult.error(() -> "entity_type_tag 不加 # 前缀，直接写资源 ID");
        }
        ResourceLocation id = parseFullId(text);
        if (id == null) {
            return DataResult.error(() -> "entity_type_tag 必须是带命名空间的完整资源 ID（例如 minecraft:skeletons），实际为 \""
                    + text + "\"");
        }
        return DataResult.success(new EntityTypeTagSelector(TagKey.create(Registries.ENTITY_TYPE, id)));
    }

    /**
     * 校验任意活物选择器：只接受布尔 {@code true}。
     * <p>
     * 写 {@code false} 与不写这个字段是同一件事，留着它只会让「五个选择器恰好一个」的判定变得含糊，
     * 因此在解码期直接拒绝。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param input {@code any} 字段的原始值
     * @return 任意活物选择器
     */
    private static <T> DataResult<Selector> readAny(DynamicOps<T> ops, T input) {
        if (input == null || input.equals(ops.empty())) {
            return DataResult.error(() -> "any 不能为 null");
        }
        DataResult<Boolean> value = ops.getBooleanValue(input);
        if (value.result().isEmpty()) {
            return DataResult.error(() -> "any 必须是布尔值 true");
        }
        if (!value.result().orElseThrow()) {
            return DataResult.error(() -> "any 只能写 true；不想匹配任意活物就不写这个字段");
        }
        return DataResult.success(new AnySelector());
    }

    /**
     * 校验敌意分类：只接受 {@code enemy} / {@code neutral} / {@code passive}。
     *
     * @param text {@code hostility} 字段的值
     * @return 敌意分类选择器
     */
    private static DataResult<Selector> readHostility(String text) {
        Hostility hostility = HOSTILITY_BY_KEY.get(text);
        return hostility != null
                ? DataResult.success(new HostilitySelector(hostility))
                : DataResult.error(() -> "hostility 只能是 enemy / neutral / passive，实际为 \"" + text + "\"");
    }

    /**
     * 解析必须自带命名空间的资源 ID。
     * <p>
     * {@link ResourceLocation#tryParse(String)} 会把缺命名空间的文本补成 {@code minecraft:}，这里先确认冒号
     * 存在且不在首位，ID 写法错误因此不会被静默补齐。
     *
     * @param text 待解析文本
     * @return 合法的命名空间 ID；缺命名空间或字符合法性不满足时为 {@code null}
     */
    @Nullable
    private static ResourceLocation parseFullId(String text) {
        return text.indexOf(':') <= 0 ? null : ResourceLocation.tryParse(text);
    }

    /**
     * 把关系枚举写成 JSON 小写取值。
     *
     * @param relation 关系枚举
     * @return {@code friendly} / {@code neutral} / {@code hostile} / {@code unknown}
     */
    private static String relationKey(TargetRelation relation) {
        return switch (relation) {
            case FRIENDLY -> "friendly";
            case NEUTRAL -> "neutral";
            case HOSTILE -> "hostile";
            case UNKNOWN -> "unknown";
        };
    }

    /**
     * 把敌意分类写成 JSON 小写取值。
     *
     * @param hostility 敌意分类
     * @return {@code enemy} / {@code neutral} / {@code passive}
     */
    private static String hostilityKey(Hostility hostility) {
        return switch (hostility) {
            case ENEMY -> "enemy";
            case NEUTRAL -> "neutral";
            case PASSIVE -> "passive";
        };
    }
}
