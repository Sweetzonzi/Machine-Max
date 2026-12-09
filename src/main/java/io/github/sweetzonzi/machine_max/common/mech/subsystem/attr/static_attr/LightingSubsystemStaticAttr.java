package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import lombok.Getter;

import java.awt.Color;
import java.util.List;

/**
 * 照明子系统的型号属性。
 *
 * <p>一盏灯的全部可配置量都在这里，且都是顶层字段：没有单独的“体积光”或“屏幕空间”子块。
 * {@code intensity} 是唯一的物理亮度口径，表面光、空气散射光晕与锥形光柱都由它派生；
 * {@code color} 同时供这三条通路使用。</p>
 *
 * <p>单位与取值：</p>
 * <ul>
 *   <li>{@code intensity}：光源在 1 米处的辐照度，范围 {@code [0, 4096]}；{@code 0} 表示不发光。
 *       数值越大只是在同一距离上更亮，全局倍率由客户端配置在光源表里统一乘一次。</li>
 *   <li>{@code range}：{@code point} 为径向照射距离，{@code beam} 为轴向长度（米，{@code >= 0}）。</li>
 *   <li>{@code beam_angle}：{@code beam} 的完整外锥角（度，{@code [0, 179]}）；内锥角固定为外角的 0.8 倍。</li>
 *   <li>{@code glow} / {@code glare}：空气散射光晕与镜头星芒的逐灯倍率，{@code >= 0}，缺省 1；
 *       {@code 0} 关闭对应的加法项，不影响表面光。</li>
 * </ul>
 *
 * <p>设计文档：{@code docs/plan/进行中/渲染-屏幕空间光照通用化设计.md} §9。</p>
 */
@Getter
public class LightingSubsystemStaticAttr extends BasicSubsystemStaticAttr {
    public final LightType lightType;
    public final float range;
    public final Color color;
    public final float intensity;
    public final float beamAngle;
    public final float glow;
    public final float glare;

    public static final Codec<Color> COLOR_CODEC = Codec.INT.listOf().xmap(
            values -> {
                int red = !values.isEmpty() ? values.get(0) : 255;
                int green = values.size() > 1 ? values.get(1) : 255;
                int blue = values.size() > 2 ? values.get(2) : 255;
                return new Color(clampColor(red), clampColor(green), clampColor(blue));
            },
            color -> List.of(color.getRed(), color.getGreen(), color.getBlue())
    );

    public static final MapCodec<LightingSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            LightType.CODEC.optionalFieldOf("light_type", LightType.BEAM).forGetter(LightingSubsystemStaticAttr::getLightType),
            Codec.FLOAT.optionalFieldOf("range", 16f).forGetter(LightingSubsystemStaticAttr::getRange),
            COLOR_CODEC.optionalFieldOf("color", Color.WHITE).forGetter(LightingSubsystemStaticAttr::getColor),
            Codec.FLOAT.fieldOf("intensity").forGetter(LightingSubsystemStaticAttr::getIntensity),
            Codec.FLOAT.optionalFieldOf("beam_angle", 24f).forGetter(LightingSubsystemStaticAttr::getBeamAngle),
            Codec.FLOAT.optionalFieldOf("glow", 1f).forGetter(LightingSubsystemStaticAttr::getGlow),
            Codec.FLOAT.optionalFieldOf("glare", 1f).forGetter(LightingSubsystemStaticAttr::getGlare),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr)
    ).apply(instance, LightingSubsystemStaticAttr::new));

    public LightingSubsystemStaticAttr(
            BasicSubsystemStaticAttr.BasicAttr basicAttr,
            LightType lightType,
            float range,
            Color color,
            float intensity,
            float beamAngle,
            float glow,
            float glare,
            BasicSoundAttr sounds
    ) {
        super(basicAttr, sounds);
        this.lightType = lightType;
        this.range = Math.max(0f, range);
        this.color = color;
        this.intensity = Math.clamp(intensity, 0f, 4096f);
        this.beamAngle = Math.clamp(beamAngle, 0f, 179f);
        this.glow = Math.max(0f, glow);
        this.glare = Math.max(0f, glare);
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

    private static int clampColor(int value) {
        return Math.clamp(value, 0, 255);
    }

    public enum LightType {
        BEAM,
        POINT;

        public static final Codec<LightType> CODEC = Codec.STRING.xmap(
                value -> switch (value.toLowerCase()) {
                    case "point" -> POINT;
                    case "beam" -> BEAM;
                    default -> throw new IllegalArgumentException("Unknown lighting type: " + value);
                },
                value -> value.name().toLowerCase()
        );
    }
}
