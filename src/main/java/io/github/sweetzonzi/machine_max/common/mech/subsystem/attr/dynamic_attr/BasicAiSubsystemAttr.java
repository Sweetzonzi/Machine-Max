package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Map;

/**
 * basic_ai 的安装属性：指定静态型号，并按信号族声明这台 AI 的输出接线。
 * <p>
 * 输出按"发什么信号"分组而不是按岗位分组：同一份型号接上瞄准族就是炮手，接上驾驶族就是驾驶员，
 * 不需要换类型，也不需要给实例贴角色键。
 */
public final class BasicAiSubsystemAttr extends BasicSubsystemDynamicAttr {

    public static final MapCodec<BasicAiSubsystemAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName),
            AiOutputs.CODEC.optionalFieldOf("outputs", AiOutputs.EMPTY)
                    .forGetter(BasicAiSubsystemAttr::getOutputs)
    ).apply(instance, BasicAiSubsystemAttr::new));

    private final BasicAiSubsystemStaticAttr staticAttribute;
    private final AiOutputs outputs;

    /**
     * 在内容装载期解析型号并保存实例的输出接线。
     *
     * @param modelName 已登记的 basic_ai 静态型号 ID
     * @param outputs 按信号族分组的输出接线，可为空
     */
    public BasicAiSubsystemAttr(ResourceLocation modelName, AiOutputs outputs) {
        super(modelName);
        this.staticAttribute = (BasicAiSubsystemStaticAttr) getStaticAttr();
        this.outputs = outputs;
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
     * 读取内容定义所声明的输出接线。
     *
     * @return 按信号族分组的输出接线；未配置时各族的表为空
     */
    public AiOutputs getOutputs() {
        return outputs;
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
     * 按信号族分组的输出接线，本版只有瞄准族 {@code aim}。
     * <p>
     * 每一族是一张独立的「频道 → 目标名列表」表，投递与清理都只遍历这台 AI 实际声明过的族。
     * 驾驶族（{@code move}）与常规输入族（{@code regular}）在同一张表上扩展字段，不新增类型、
     * 也不改变本族的含义。
     *
     * @param aim 瞄准族：频道到目标地址列表的映射，载荷为一条携带瞄准点与扳机位的复合信号
     */
    public record AiOutputs(Map<String, List<String>> aim) {

        /** 没有声明任何输出族的安装，投递与清理都找不到频道。 */
        public static final AiOutputs EMPTY = new AiOutputs(Map.of());

        public static final Codec<AiOutputs> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                AbstractSubsystemAttr.SIGNAL_TARGETS_CODEC.optionalFieldOf("aim", Map.of())
                        .forGetter(AiOutputs::aim)
        ).apply(instance, AiOutputs::new));
    }
}
