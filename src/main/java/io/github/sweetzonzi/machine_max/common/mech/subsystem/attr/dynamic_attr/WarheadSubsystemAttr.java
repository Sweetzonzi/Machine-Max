package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WarheadSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WarheadSubsystemStaticAttr;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;

/**
 * 零件弹头的安装属性：只有一条型号引用。
 *
 * <p>弹头不需要接线、不需要控制组、也不需要额外的运行期配置——触发门槛与效果都在型号里，
 * 是否起爆只由物理接触与命中箱的 {@code condition} 决定。因此本类的字段形状与
 * {@link BasicSubsystemDynamicAttr} 相同，区别只在 {@link #createSubsystem} 建出的是弹头。</p>
 */
@Getter
public class WarheadSubsystemAttr extends BasicSubsystemDynamicAttr {

    public static final MapCodec<WarheadSubsystemAttr> CODEC =
            RecordCodecBuilder.mapCodec(instance -> instance.group(
                    ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName)
            ).apply(instance, WarheadSubsystemAttr::new));

    /** 本型号的静态属性，窄化到 {@link WarheadSubsystemStaticAttr} 以便直接取两个模块。 */
    public final WarheadSubsystemStaticAttr staticAttribute;

    public WarheadSubsystemAttr(ResourceLocation modelName) {
        super(modelName);
        this.staticAttribute = (WarheadSubsystemStaticAttr) getStaticAttr();
    }

    @Override
    public MapCodec<? extends AbstractSubsystemAttr> codec() {
        return CODEC;
    }

    @Override
    public AbstractSubsystem createSubsystem(ISubsystemHost owner, String name) {
        return new WarheadSubsystem(owner, name, this);
    }
}
