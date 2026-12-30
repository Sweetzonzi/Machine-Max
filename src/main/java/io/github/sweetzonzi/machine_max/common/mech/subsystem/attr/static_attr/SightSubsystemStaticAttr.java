package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import lombok.Getter;

/** 固定炮镜配置；稳定标志控制武器期望目标的保持方式，设备没有独立观察转轴。 */
@Getter
public class SightSubsystemStaticAttr extends AbstractViewpointSubsystemStaticAttr {
    /** 俯仰目标使用世界点保持；false 时采用绝对相对角。 */
    public final boolean verticalStabilized;
    /** 偏航目标使用世界点保持；false 时采用绝对相对角。 */
    public final boolean horizontalStabilized;

    public static final MapCodec<SightSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT)
                    .forGetter(BasicSubsystemStaticAttr::getSoundAttr),
            BasicParticleAttr.FIELD.forGetter(BasicSubsystemStaticAttr::getParticleAttr),
            Viewpoint.CODEC.forGetter(AbstractViewpointSubsystemStaticAttr::viewpoint),
            Codec.BOOL.optionalFieldOf("vertical_stabilized", false)
                    .forGetter(SightSubsystemStaticAttr::isVerticalStabilized),
            Codec.BOOL.optionalFieldOf("horizontal_stabilized", false)
                    .forGetter(SightSubsystemStaticAttr::isHorizontalStabilized)
    ).apply(instance, SightSubsystemStaticAttr::new));

    public SightSubsystemStaticAttr(BasicAttr basic, BasicSoundAttr sounds, BasicParticleAttr particles,
                                    Viewpoint viewpoint, boolean verticalStabilized, boolean horizontalStabilized) {
        super(basic, sounds, particles, viewpoint);
        this.verticalStabilized = verticalStabilized;
        this.horizontalStabilized = horizontalStabilized;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

}
