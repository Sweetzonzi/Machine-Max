package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AiGunnerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AiGunnerSubsystemStaticAttr;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Map;

/**
 * 无人炮手的安装属性，指定静态型号与瞄准、开火信号的接收地址。
 */
public final class AiGunnerSubsystemAttr extends BasicSubsystemDynamicAttr {

    public static final MapCodec<AiGunnerSubsystemAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName),
            AbstractSubsystemAttr.SIGNAL_TARGETS_CODEC.optionalFieldOf("control_outputs", Map.of())
                    .forGetter(AiGunnerSubsystemAttr::getControlOutputTargets)
    ).apply(instance, AiGunnerSubsystemAttr::new));

    private final AiGunnerSubsystemStaticAttr staticAttribute;
    private final Map<String, List<String>> controlOutputTargets;

    /**
     * 在内容装载期解析型号并保存实例的信号接线。
     *
     * @param modelName 已登记的无人炮手静态型号 ID
     * @param controlOutputTargets 输出频道到目标地址列表的映射，可为空映射
     */
    public AiGunnerSubsystemAttr(ResourceLocation modelName, Map<String, List<String>> controlOutputTargets) {
        super(modelName);
        this.staticAttribute = (AiGunnerSubsystemStaticAttr) getStaticAttr();
        this.controlOutputTargets = controlOutputTargets;
    }

    /**
     * 读取安装时绑定的型号属性。
     *
     * @return 包含探测距离与扫描间隔的静态定义
     */
    public AiGunnerSubsystemStaticAttr getStaticAttribute() {
        return staticAttribute;
    }

    /**
     * 读取内容定义所声明的火控输出接线。
     *
     * @return 频道到目标地址列表的映射；未配置时为空映射
     */
    public Map<String, List<String>> getControlOutputTargets() {
        return controlOutputTargets;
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
     * 在主线程创建待安装的无人炮手，独立持有扫描状态和目标引用。
     *
     * @param owner 安装此子系统的宿主
     * @param name 子系统名称，也是信号寻址名
     * @return 使用本安装属性的无人炮手实例
     */
    @Override
    public AbstractSubsystem createSubsystem(ISubsystemHost owner, String name) {
        return new AiGunnerSubsystem(owner, name, this);
    }
}
