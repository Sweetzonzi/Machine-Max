package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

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
 * basic_ai 的安装属性：指定静态型号，用平铺的 {@code aim_outputs} 声明瞄准输出接线。
 * <p>
 * 输出按"发什么信号"命名而不是按岗位命名：同一份型号接上瞄准输出就是炮手，将来接上驾驶输出就是驾驶员，
 * 不需要换类型，也不需要给实例贴角色键。每个信号族占一个与族同名的字段，值直接是「频道 → 目标地址列表」
 * 的表：本版只有 {@code aim_outputs}，驾驶族与常规输入族落地时分别用 {@code move_outputs} 与
 * {@code regular_outputs}，与其它子系统的 {@code control_outputs}、{@code rotation_outputs} 同一种构形。
 * 目标关系表属于型号定义，安装侧只负责选型号与接线。
 */
public final class BasicAiSubsystemAttr extends BasicSubsystemDynamicAttr {

    public static final MapCodec<BasicAiSubsystemAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("definition")
                    .forGetter(AbstractSubsystemAttr::getModelName),
            SIGNAL_TARGETS_CODEC.optionalFieldOf("aim_outputs", Map.of())
                    .forGetter(BasicAiSubsystemAttr::getAimOutputs)
    ).apply(instance, BasicAiSubsystemAttr::new));

    private final BasicAiSubsystemStaticAttr staticAttribute;
    private final Map<String, List<String>> aimOutputs;

    /**
     * 在内容装载期解析型号并保存实例的输出接线。
     *
     * @param modelName 已登记的 basic_ai 静态型号 ID
     * @param aimOutputs 瞄准输出接线：频道到目标地址列表；不接线时为空表
     */
    public BasicAiSubsystemAttr(ResourceLocation modelName, Map<String, List<String>> aimOutputs) {
        super(modelName);
        this.staticAttribute = (BasicAiSubsystemStaticAttr) getStaticAttr();
        this.aimOutputs = aimOutputs;
    }

    /**
     * 读取安装时绑定的型号属性。
     *
     * @return 包含探测块、决策块与目标关系表的静态定义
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
}
