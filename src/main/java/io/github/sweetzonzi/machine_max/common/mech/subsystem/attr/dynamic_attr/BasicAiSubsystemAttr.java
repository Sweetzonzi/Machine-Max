package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr;
import io.netty.buffer.ByteBuf;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * basic_ai 的安装属性：指定静态型号，用平铺的 {@code aim_outputs} 声明瞄准输出接线，并可选地给出目标关系表。
 * <p>
 * 输出按"发什么信号"命名而不是按岗位命名：同一份型号接上瞄准输出就是炮手，将来接上驾驶输出就是驾驶员，
 * 不需要换类型，也不需要给实例贴角色键。每个信号族占一个与族同名的字段，值直接是「频道 → 目标地址列表」
 * 的表：本版只有 {@code aim_outputs}，驾驶族与常规输入族落地时分别用 {@code move_outputs} 与
 * {@code regular_outputs}，与其它子系统的 {@code control_outputs}、{@code rotation_outputs} 同一种构形。
 * 目标关系表只在安装侧声明，型号不参与，因此同一型号的两台 AI 可以把同一个目标判成不同关系。
 */
public final class BasicAiSubsystemAttr extends BasicSubsystemDynamicAttr {

    /**
     * 安装项的编解码器：顶层沿用型号与输出接线的宽松校验，只对新增的 {@code orient} 块做严格检查。
     * <p>
     * {@code orient} 缺省与 {@code {}} 都表示没有规则表；显式 {@code null}、错类型或拼错的字段在这里报错，
     * 不会退化成"没有规则表"。规则表内部的错误由 {@link AiOrient} 补上具体行号。
     */
    public static final MapCodec<BasicAiSubsystemAttr> CODEC = new MapCodec<>() {

        @Override
        public <T> DataResult<BasicAiSubsystemAttr> decode(DynamicOps<T> ops, MapLike<T> input) {
            return BASE_CODEC.decode(ops, input).flatMap(base ->
                    decodeOrient(ops, input).map(orient ->
                            new BasicAiSubsystemAttr(base.definition(), base.aimOutputs(), orient)));
        }

        @Override
        public <T> RecordBuilder<T> encode(BasicAiSubsystemAttr attr, DynamicOps<T> ops, RecordBuilder<T> prefix) {
            DataResult<T> definition = ResourceLocation.CODEC.encodeStart(ops, attr.getModelName());
            prefix.withErrorsFrom(definition);
            definition.result().ifPresent(value -> prefix.add("definition", value));
            DataResult<T> outputs = SIGNAL_TARGETS_CODEC.encodeStart(ops, attr.aimOutputs);
            prefix.withErrorsFrom(outputs);
            outputs.result().ifPresent(value -> prefix.add("aim_outputs", value));
            if (attr.orient.targetRelations().isEmpty()) return prefix;
            DataResult<T> encoded = AiOrient.CODEC.encodeStart(ops, attr.orient);
            prefix.withErrorsFrom(encoded);
            encoded.result().ifPresent(value -> prefix.add("orient", value));
            return prefix;
        }

        @Override
        public <T> Stream<T> keys(DynamicOps<T> ops) {
            return Stream.of(ops.createString("definition"), ops.createString("aim_outputs"), ops.createString("orient"));
        }
    };

    /** 安装项里与 {@code orient} 无关的字段；保持原有的可选性与校验方式。 */
    private static final MapCodec<Base> BASE_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("definition").forGetter(Base::definition),
            SIGNAL_TARGETS_CODEC.optionalFieldOf("aim_outputs", Map.of()).forGetter(Base::aimOutputs)
    ).apply(instance, Base::new));

    private final BasicAiSubsystemStaticAttr staticAttribute;
    private final Map<String, List<String>> aimOutputs;
    private final AiOrient orient;

    /**
     * 构造一份不声明目标关系表的安装属性，委托到带规则表的构造入口。
     *
     * @param modelName 已登记的 basic_ai 静态型号 ID
     * @param aimOutputs 瞄准输出接线：频道到目标地址列表；不接线时为空表
     */
    public BasicAiSubsystemAttr(ResourceLocation modelName, Map<String, List<String>> aimOutputs) {
        this(modelName, aimOutputs, AiOrient.EMPTY);
    }

    /**
     * 在内容装载期解析型号并保存实例的输出接线与目标关系表。
     *
     * @param modelName 已登记的 basic_ai 静态型号 ID
     * @param aimOutputs 瞄准输出接线：频道到目标地址列表；不接线时为空表
     * @param orient 目标关系表；{@link AiOrient#EMPTY} 表示沿用旧判别行为
     */
    public BasicAiSubsystemAttr(ResourceLocation modelName, Map<String, List<String>> aimOutputs, AiOrient orient) {
        super(modelName);
        this.staticAttribute = (BasicAiSubsystemStaticAttr) getStaticAttr();
        this.aimOutputs = aimOutputs;
        this.orient = orient;
    }

    /**
     * 读取安装时绑定的型号属性。
     *
     * @return 包含探测块与决策块的静态定义
     */
    public BasicAiSubsystemStaticAttr getStaticAttribute() {
        return staticAttribute;
    }

    /**
     * 读取内容定义所声明的瞄准输出接线。
     *
     * @return 频道到目标地址列表的映射；未配置时为空表
     */
    public Map<String, List<String>> getAimOutputs() {
        return aimOutputs;
    }

    /**
     * 读取安装时声明的目标关系表。
     *
     * @return 目标关系表配置；没有声明规则时 {@link AiOrient#targetRelations()} 为 {@link Optional#empty()}
     */
    public AiOrient getOrient() {
        return orient;
    }

    /**
     * 提供安装属性的编解码器，供类型登记表分派。
     *
     * @return 本类型的编解码器单例
     */
    @Override
    public MapCodec<? extends AbstractSubsystemAttr> codec() {
        return CODEC;
    }

    /**
     * 在主线程创建待安装的 basic_ai，独立持有扫描状态和目标引用。
     *
     * @param owner 安装此子系统的宿主
     * @param name 子系统名称，也是信号寻址名
     * @return 使用本安装属性的 basic_ai 实例
     */
    @Override
    public AbstractSubsystem createSubsystem(ISubsystemHost owner, String name) {
        return new BasicAiSubsystem(owner, name, this);
    }

    /**
     * 读取安装项里的 {@code orient} 块。
     * <p>
     * 先看原始键是否存在，因此"没写"与"写了 null"是两种结果：没写得到空配置，写了 null 交给
     * {@link AiOrient} 的编解码器报错。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param input 安装项对象
     * @return 目标关系表配置
     */
    private static <T> DataResult<AiOrient> decodeOrient(DynamicOps<T> ops, MapLike<T> input) {
        Optional<T> raw = rawField(ops, input, "orient");
        return raw.isEmpty() ? DataResult.success(AiOrient.EMPTY) : AiOrient.CODEC.parse(ops, raw.get());
    }

    /**
     * 遍历原始键取字段值，区分「没写」与「写了 {@code null}」。
     * <p>
     * {@code JsonOps} 的 {@code MapLike#get} 把显式 {@code null} 折成"没写"，而安装项的严格检查正需要
     * 这两者不同，因此这里读原始条目而不是按名取值。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param input 待读取的对象
     * @param name 字段名
     * @return 字段存在时为字段原始值（含显式 {@code null}）；没写时为 {@link Optional#empty()}
     */
    private static <T> Optional<T> rawField(DynamicOps<T> ops, MapLike<T> input, String name) {
        for (Pair<T, T> entry : input.entries().toList()) {
            String key = ops.getStringValue(entry.getFirst()).result().orElse(null);
            if (name.equals(key)) return Optional.ofNullable(entry.getSecond());
        }
        return Optional.empty();
    }

    /**
     * 安装项里的 {@code orient} 块：本版只有一张可选的目标关系规则表。
     * <p>
     * {@link Optional#empty()} 表示没声明规则，沿用旧判别行为；{@code Optional.of(List.of())} 表示明确写了
     * 空表，此时任何目标都按未知处理。两者在解码与编码上都不互相折叠，只有"没写"与"写了 {@code {}}"
     * 归一化成同一种空配置。
     *
     * @param targetRelations 有序的目标关系规则表；{@code Optional.empty()} 表示没有规则表
     */
    public record AiOrient(Optional<List<TargetRelationRule>> targetRelations) {

        /** 没有声明任何规则，安装项里也没有 {@code orient} 块。 */
        public static final AiOrient EMPTY = new AiOrient(Optional.empty());
        public static final int MAX_EDIT_ROWS = 64;
        private static final int MAX_EDIT_VALUE_BYTES = 256;

        /**
         * 冻结规则表：保留书写顺序，不允许之后修改；空表与缺省保持区分。
         */
        public AiOrient {
            targetRelations = targetRelations.map(List::copyOf);
        }

        /** 仅限制玩家覆盖，不限制内容包的安装默认。 */
        public boolean fitsEditLimits() {
            var rules = targetRelations.orElse(List.of());
            if (rules.size() > MAX_EDIT_ROWS) return false;
            for (var rule : rules) {
                String value = switch (rule.selector()) {
                    case TargetRelationRule.TeamSelector team -> team.name();
                    case TargetRelationRule.EntityTypeSelector entity -> entity.entityType().toString();
                    case TargetRelationRule.EntityTypeTagSelector tag -> tag.tag().location().toString();
                    default -> "";
                };
                if (value.getBytes(StandardCharsets.UTF_8).length > MAX_EDIT_VALUE_BYTES) return false;
            }
            return true;
        }

        /**
         * {@code orient} 块的严格编解码器：只接受 {@code target_relations}，显式 {@code null} 与
         * 未知字段都报错；数组内逐条解码，错误带元素下标。
         */
        public static final Codec<AiOrient> CODEC = new Codec<>() {

            @Override
            public <T> DataResult<Pair<AiOrient, T>> decode(DynamicOps<T> ops, T input) {
                MapLike<T> map = ops.getMap(input).result().orElse(null);
                if (map == null) return DataResult.error(() -> "orient 必须是 JSON 对象");
                for (Pair<T, T> entry : map.entries().toList()) {
                    DataResult<String> key = ops.getStringValue(entry.getFirst());
                    if (key.result().isEmpty()) return DataResult.error(() -> "orient 的字段名必须是字符串");
                    String field = key.result().orElseThrow();
                    if (!"target_relations".equals(field)) {
                        return DataResult.error(() -> "orient 包含未知字段 \"" + field
                                + "\"；只接受 target_relations");
                    }
                }
                Optional<T> rawRules = rawField(ops, map, "target_relations");
                if (rawRules.isEmpty()) return DataResult.success(Pair.of(AiOrient.EMPTY, ops.empty()));
                T rulesInput = rawRules.get();
                if (rulesInput.equals(ops.empty())) {
                    return DataResult.error(() -> "orient.target_relations 不能为 null");
                }
                return decodeRules(ops, rulesInput)
                        .map(rules -> Pair.of(new AiOrient(Optional.of(rules)), ops.empty()));
            }

            @Override
            public <T> DataResult<T> encode(AiOrient orient, DynamicOps<T> ops, T prefix) {
                var builder = ops.mapBuilder();
                if (orient.targetRelations().isEmpty()) return builder.build(prefix);
                DataResult<T> encoded = RULES_CODEC.encodeStart(ops, orient.targetRelations().get());
                return encoded.flatMap(value -> builder.add("target_relations", value).build(prefix));
            }
        };

        public static final StreamCodec<ByteBuf, AiOrient> STREAM_CODEC =
                ByteBufCodecs.fromCodec(CODEC, () -> NbtAccounter.create(128 * 1024));

        /** 规则表的编码入口；解码走 {@link #decodeRules}，以便错误带下标。 */
        private static final Codec<List<TargetRelationRule>> RULES_CODEC = TargetRelationRule.CODEC.listOf();

        /**
         * 整表解码，不跳过任何一条坏规则。
         *
         * @param ops 内容加载路径使用的数据操作器
         * @param input {@code target_relations} 的原始值
         * @return 保持书写顺序的不可变规则表；任一条失败时返回带下标的错误
         */
        private static <T> DataResult<List<TargetRelationRule>> decodeRules(DynamicOps<T> ops, T input) {
            var listReader = ops.getList(input).result().orElse(null);
            if (listReader == null) {
                return DataResult.error(() -> "orient.target_relations 必须是数组");
            }
            List<T> elements = new ArrayList<>();
            listReader.accept(elements::add);
            List<TargetRelationRule> rules = new ArrayList<>(elements.size());
            for (int index = 0; index < elements.size(); index++) {
                DataResult<TargetRelationRule> parsed = TargetRelationRule.CODEC.parse(ops, elements.get(index));
                var rule = parsed.result();
                if (rule.isEmpty()) {
                    int failingIndex = index;
                    String reason = parsed.error().map(DataResult.Error::message).orElse("规则无法解码");
                    return DataResult.error(() -> "orient.target_relations[" + failingIndex + "]: " + reason);
                }
                rules.add(rule.get());
            }
            return DataResult.success(List.copyOf(rules));
        }
    }

    /** 安装项里 {@code orient} 之外的字段，只在解码/编码时成对搬运。 */
    private record Base(ResourceLocation definition, Map<String, List<String>> aimOutputs) {
    }
}
