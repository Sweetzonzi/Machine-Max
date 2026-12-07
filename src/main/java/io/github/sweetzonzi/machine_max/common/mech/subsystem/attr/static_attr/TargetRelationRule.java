package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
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

import java.util.Map;

/**
 * 一条目标关系规则：把「哪个目标」映射成「哪个关系」。
 * <p>
 * 规则是 {@code basic_ai} 型号定义或实例覆盖的 {@code orient.target_relations} 元素，构造后不可变。
 * 每条规则是一个平铺对象：{@code type} 判别按哪一项匹配，{@code relation} 给出命中的关系，
 * 该类型自己的参数也写在同一层（与伤害修改器的条件对象同一种写法）：
 * {@code {"type":"entity_type","relation":"hostile","id":"minecraft:villager"}}。
 * 选择器命中即按 {@link #relation()} 返回关系；同一份表内先写的规则优先，未命中任何规则的目标按未知处理。
 * <p>
 * 规则不缓存任何实体分类结果，也不把队伍对象、标签成员集存进属性：每次判别都读目标当前的
 * 队伍与注册类型，因此目标换队、标签在数据包重载后变化都能在下一次判别中生效。
 */
public record TargetRelationRule(TargetRelation relation, Selector selector) {

    /** 关系枚举与 JSON 小写取值之间的映射；公共枚举不带 JSON 形状。 */
    private static final Map<String, TargetRelation> RELATION_BY_KEY = Map.of(
            "friendly", TargetRelation.FRIENDLY,
            "neutral", TargetRelation.NEUTRAL,
            "hostile", TargetRelation.HOSTILE,
            "unknown", TargetRelation.UNKNOWN
    );

    /** {@code relation} 字段：只接受四个小写取值。 */
    private static final Codec<TargetRelation> RELATION_CODEC = Codec.STRING.comapFlatMap(text -> {
        TargetRelation relation = RELATION_BY_KEY.get(text);
        return relation != null ? DataResult.success(relation)
                : DataResult.error(() -> "relation 只能是 friendly / neutral / hostile / unknown，实际为 \""
                + text + "\"");
    }, TargetRelationRule::relationKey);

    /**
     * 单条规则的编解码器：{@code type}、{@code relation} 与该类型的参数写在同一层，协议里没有子对象
     * （{@code {"type":"team","relation":"hostile","name":"red"}}）。
     * <p>
     * {@code type} 由 {@link Selector#TYPE_CODEC} 判别，分派到该类型的 codec 后与 {@code relation} 拼成
     * 同一张 map 的字段：缺 {@code type}、未知 {@code type}、缺 {@code relation}、该类型缺参数都由对应
     * Codec 报出并指出失败字段；未知字段按 Codec 的默认口径忽略，拼错的字段名由 schema 的
     * {@code additionalProperties: false} 在编辑器里拦。外层 {@link BasicAiSubsystemStaticAttr.AiOrient}
     * 的数组解码器会补上 {@code orient.target_relations[索引]} 前缀，错误因此能定位到具体一行。
     */
    public static final Codec<TargetRelationRule> CODEC = Selector.TYPE_CODEC.dispatch(
            rule -> rule.selector().type(), TargetRelationRule::codecFor);

    /**
     * 取某类型的规则编解码器，供 {@link #CODEC} 分派。
     * <p>
     * {@code relation} 是全部类型共有的字段，只在这里解一次；该类型的参数由
     * {@link Selector#codecFor} 给出的 MapCodec 提供，两者都不带自己的键名外壳，因此字段落在规则对象上。
     *
     * @param type 已解析的选择器类型
     * @return 该类型的规则编解码器
     */
    private static MapCodec<TargetRelationRule> codecFor(Selector.Type type) {
        return RecordCodecBuilder.mapCodec(instance -> instance.group(
                RELATION_CODEC.fieldOf("relation").forGetter(TargetRelationRule::relation),
                Selector.codecFor(type).forGetter(TargetRelationRule::selector)
        ).apply(instance, TargetRelationRule::new));
    }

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
     * 规则选择器：列出本版支持的五种匹配依据，用 {@code type} 判别。
     * <p>
     * 每种类型是实现 {@link Selector} 的一个 record，各自声明一个 {@link MapCodec}；
     * {@link TargetRelationRule#CODEC} 用 {@code Codec.dispatch} 按 {@code type} 分派，与伤害修改器的
     * {@code DamageModifier.Condition} 同一种结构。实现只在主线程读目标的本端数据，
     * 不访问世界或注册表以外的状态。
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

        /**
         * 本选择器的判别类型，供 {@link TargetRelationRule#CODEC} 分派与编码。
         *
         * @return 与 JSON {@code type} 一一对应的枚举
         */
        Type type();

        /**
         * 选择器类型与 JSON {@code type} 取值之间的映射。
         */
        enum Type {
            TEAM("team"),
            ENTITY_TYPE("entity_type"),
            ENTITY_TYPE_TAG("entity_type_tag"),
            ANY("any"),
            HOSTILITY("hostility");

            private final String id;

            Type(String id) {
                this.id = id;
            }

            /**
             * JSON 里的 {@code type} 取值。
             *
             * @return 小写类型名
             */
            public String id() {
                return id;
            }
        }

        /** 完整资源 ID：必须自带命名空间，且不接受 {@code #} 前缀。 */
        Codec<ResourceLocation> FULL_ID_CODEC = Codec.STRING.comapFlatMap(
                TargetRelationRule::parseFullId, ResourceLocation::toString);

        /** 队伍名：非空且不能只含空白。 */
        Codec<String> TEAM_NAME_CODEC = Codec.STRING.validate(name -> name.isBlank()
                ? DataResult.error(() -> "name 不能为空或只有空白")
                : DataResult.success(name));

        MapCodec<TeamSelector> TEAM_CODEC =
                TEAM_NAME_CODEC.fieldOf("name").xmap(TeamSelector::new, TeamSelector::name);

        MapCodec<EntityTypeSelector> ENTITY_TYPE_CODEC =
                FULL_ID_CODEC.fieldOf("id").xmap(EntityTypeSelector::new, EntityTypeSelector::entityType);

        MapCodec<EntityTypeTagSelector> ENTITY_TYPE_TAG_CODEC =
                FULL_ID_CODEC.fieldOf("id").xmap(
                        id -> new EntityTypeTagSelector(TagKey.create(Registries.ENTITY_TYPE, id)),
                        selector -> selector.tag().location());

        MapCodec<AnySelector> ANY_CODEC = MapCodec.unit(new AnySelector());

        MapCodec<HostilitySelector> HOSTILITY_CODEC =
                Hostility.CODEC.fieldOf("value").xmap(HostilitySelector::new, HostilitySelector::hostility);

        /** {@code type} 字段：只接受五个小写取值。 */
        Codec<Type> TYPE_CODEC = Codec.STRING.comapFlatMap(Selector::parseType, Type::id);

        /**
         * 把 JSON 的 {@code type} 取值解析成枚举。
         *
         * @param text {@code type} 字段的字符串值
         * @return 对应类型；不在五个取值内时返回带允许列表的错误
         */
        private static DataResult<Type> parseType(String text) {
            for (Type type : Type.values()) {
                if (type.id.equals(text)) return DataResult.success(type);
            }
            return DataResult.error(() -> "type 只能是 team / entity_type / entity_type_tag / any / hostility，实际为 \""
                    + text + "\"");
        }

        /**
         * 取得某类型对应的 MapCodec，供 {@link TargetRelationRule#CODEC} 分派。
         * <p>
         * 各类型的 codec 只认自己的 record，分派表按 {@code type} 一一对应，因此这里把通配的
         * {@code MapCodec<? extends Selector>} 收窄成 {@code MapCodec<Selector>}：解码得到的实例与编码时
         * 传入的实例都由 {@code type} 决定，不会跨类型。
         *
         * @param type 已解析的选择器类型
         * @return 该类型的编解码器
         */
        @SuppressWarnings("unchecked")
        static MapCodec<Selector> codecFor(Type type) {
            MapCodec<? extends Selector> codec = switch (type) {
                case TEAM -> TEAM_CODEC;
                case ENTITY_TYPE -> ENTITY_TYPE_CODEC;
                case ENTITY_TYPE_TAG -> ENTITY_TYPE_TAG_CODEC;
                case ANY -> ANY_CODEC;
                case HOSTILITY -> HOSTILITY_CODEC;
            };
            return (MapCodec<Selector>) codec;
        }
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

        @Override
        public Type type() {
            return Type.TEAM;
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

        @Override
        public Type type() {
            return Type.ENTITY_TYPE;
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

        @Override
        public Type type() {
            return Type.ENTITY_TYPE_TAG;
        }
    }

    /**
     * 匹配任意活物。
     * <p>
     * 没有参数，规则里除 {@code type} 与 {@code relation} 之外不写别的字段（{@code {"type":"any","relation":"hostile"}}），
     * 用来在表里兜住「其余全部」；要留例外就把例外规则写在它前面，因为规则按数组顺序第一条命中即决定关系。
     */
    public record AnySelector() implements Selector {

        @Override
        public boolean matches(LivingEntity target) {
            return true;
        }

        @Override
        public Type type() {
            return Type.ANY;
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

        @Override
        public Type type() {
            return Type.HOSTILITY;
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
        ENEMY("enemy"),

        /** 原版 {@link NeutralMob}：只在被激怒后反击的狼、蜜蜂、铁傀儡、北极熊、僵尸猪灵与末影人。 */
        NEUTRAL("neutral"),

        /** 既不是 {@link Enemy} 也不是 {@link NeutralMob} 的被动活物：动物、村民、流浪商人等。 */
        PASSIVE("passive");

        private final String key;

        Hostility(String key) {
            this.key = key;
        }

        /**
         * {@code value} 字段的 JSON 取值。
         *
         * @return {@code enemy} / {@code neutral} / {@code passive}
         */
        public String key() {
            return key;
        }

        /** {@code value} 字段的编解码器：只接受三个小写取值。 */
        static final Codec<Hostility> CODEC = Codec.STRING.comapFlatMap(text -> {
            for (Hostility hostility : values()) {
                if (hostility.key.equals(text)) return DataResult.success(hostility);
            }
            return DataResult.error(() -> "hostility 只能是 enemy / neutral / passive，实际为 \"" + text + "\"");
        }, hostility -> hostility.key);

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

    /**
     * 解析必须自带命名空间的资源 ID。
     * <p>
     * {@link ResourceLocation#tryParse(String)} 会把缺命名空间的文本补成 {@code minecraft:}，这里先确认冒号
     * 存在且不在首位，ID 写法错误因此不会被静默补齐。
     *
     * @param text 待解析文本
     * @return 合法的命名空间 ID；缺命名空间或字符合法性不满足时为带原文的错误
     */
    private static DataResult<ResourceLocation> parseFullId(String text) {
        if (text.indexOf(':') <= 0) {
            return DataResult.error(() -> "必须是带命名空间的完整资源 ID（例如 minecraft:villager），实际为 \""
                    + text + "\"");
        }
        ResourceLocation id = ResourceLocation.tryParse(text);
        return id != null ? DataResult.success(id)
                : DataResult.error(() -> "资源 ID 写法非法：\"" + text + "\"");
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
}
