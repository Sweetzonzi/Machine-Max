package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LightingSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LightingSubsystem;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;

@Getter
public class LightingSubsystemAttr extends BasicSubsystemDynamicAttr {
    public final LightingSubsystemStaticAttr staticAttribute;
    public final String lightLocator;
    /**
     * 是否让光源跟随骨骼动画。缺省 {@code false}：光源挂在定位器的绑定姿态上，只随刚体运动。
     * <p>开启后按画出来的那一帧骨骼采样（与实体绘制同一个 {@code partialTick}），动画灯因此贴住
     * 灯具本体；灯具所在的刚体由关节带动时不会再叠一次同样的骨骼运动。</p>
     */
    public final boolean followAnimation;

    public static final MapCodec<LightingSubsystemAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName),
            Codec.STRING.optionalFieldOf("locator", "").forGetter(LightingSubsystemAttr::getLightLocator),
            Codec.BOOL.optionalFieldOf("follow_animation", false).forGetter(LightingSubsystemAttr::isFollowAnimation)
    ).apply(instance, LightingSubsystemAttr::new));

    public LightingSubsystemAttr(ResourceLocation modelName, String lightLocator, boolean followAnimation) {
        super(modelName);
        this.staticAttribute = (LightingSubsystemStaticAttr) getStaticAttr();
        this.lightLocator = lightLocator == null ? "" : lightLocator;
        this.followAnimation = followAnimation;
    }

    /**
     * 只有会实际发光的型号才要求定位器：范围为 0 或强度为 0 的定义（如 dummy_light）本身不渲染，
     * 缺定位器不会造成观感错误。会发光的型号没有回退，名字解析不到时灯光整盏不出现。
     */
    @Override
    public void validate(VariantAttr variant, String subPartName, String subsystemName) {
        if (staticAttribute.getRange() <= 0f || staticAttribute.getIntensity() <= 0f) return;
        if (!hasLocator(variant, subPartName, lightLocator)) {
            throw locatorNotFound(variant, subPartName, subsystemName, lightLocator);
        }
    }

    @Override
    public MapCodec<? extends AbstractSubsystemAttr> codec() {
        return CODEC;
    }

    @Override
    public AbstractSubsystem createSubsystem(ISubsystemHost owner, String name) {
        return new LightingSubsystem(owner, name, this);
    }
}
