package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.effect.WorldEffect;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractModuleAttr;

/**
 * 装药模块属性——持有引爆时执行的那一个世界效果。
 *
 * <p>装药归零即失效（引信完好但没东西可炸），因此 {@code critical=true} 硬编码。
 * 与引信的分工是"打引信是哑弹、打装药是失效"，两者的耐久权重与命中面都由内容包分开配置。</p>
 *
 * <p>字段只有一个 {@code warhead}，类型由 JSON 的 {@code type} 分派（{@link WorldEffect#CODEC}）。
 * 它是单个对象而不是列表：<b>多弹头就写多个子系统</b>，不为同一零件上的多份装药引入第二个容器层级。
 * 将来加燃烧、电磁等效果只是往效果注册表加一个实现，本类的字段形状不变。</p>
 */
public class ChargeModuleAttr extends AbstractModuleAttr {

    public static final MapCodec<ChargeModuleAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            Codec.FLOAT.optionalFieldOf("durability_weight", 0.7f)
                    .forGetter(AbstractModuleAttr::durabilityWeight),
            WorldEffect.CODEC.fieldOf("warhead").forGetter(ChargeModuleAttr::warhead)
    ).apply(instance, ChargeModuleAttr::new));

    /** 引爆时执行的世界效果；必填，没有"空装药"这种型号。 */
    private final WorldEffect warhead;

    public ChargeModuleAttr(float durabilityWeight, WorldEffect warhead) {
        super(durabilityWeight, true);
        this.warhead = warhead;
    }

    /** 引爆时执行的世界效果。 */
    public WorldEffect warhead() {
        return warhead;
    }
}
