package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.List;

/** 快捷储物架型号。容量固定为一槽，展示位由部件的安装属性指定。 */
public final class FastItemStorageSubsystemStaticAttr extends BasicSubsystemStaticAttr {
    public static final MapCodec<FastItemStorageSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            BasicParticleAttr.FIELD.forGetter(BasicSubsystemStaticAttr::getParticleAttr),
            Codec.STRING.listOf().optionalFieldOf("interact_inputs", List.of("interact")).forGetter(attr -> attr.interactInputs),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr)
    ).apply(instance, FastItemStorageSubsystemStaticAttr::new));

    public final List<String> interactInputs;

    /**
     * 内容包加载时构造型号，固定交互区可投递的频道。
     *
     * @param basicAttr 耐久及伤害传递配置
     * @param particleAttr 通用粒子配置
     * @param interactInputs 接受的交互频道，缺省为 interact
     * @param sounds 启用、停用和摧毁音效
     */
    private FastItemStorageSubsystemStaticAttr(BasicAttr basicAttr, BasicParticleAttr particleAttr,
                                                List<String> interactInputs, BasicSoundAttr sounds) {
        super(basicAttr, sounds, particleAttr);
        this.interactInputs = List.copyOf(interactInputs);
    }

    /**
     * 内容包编解码时提供登记表使用的型号标识。
     *
     * @return 快捷储物型号的共享编解码器
     */
    @Override
    public MapCodec<FastItemStorageSubsystemStaticAttr> codec() {
        return CODEC;
    }
}
