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
 * <p>一盏灯的全部可配置量都在这里。光型与光质字段位于顶层；随时间变化的亮度包络统一收在
 * 可选的 {@code light_animation} 对象块内，没有单独的“体积光”或“屏幕空间”子块。
 * {@code intensity} 是唯一的物理亮度峰值口径，表面光、空气散射光晕与锥形光柱都由它派生；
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
 *   <li>{@code near_radius}：近场半径（米，{@code [0, 64]}），缺省 0.5。距离小于它的像素拿到的是
 *       {@code I / r²} 而不是继续升高的 {@code I / d²}，也就是"灯的自身尺寸"这一段按平台取平。它同时是
 *       屏幕空间遮挡在光心一端的排除长度，因此贴灯的灯罩、车体不会被自己的光算成受光面。</li>
 *   <li>{@code light_animation}：可选发光包络块，整块缺省为常亮、无开关渐变。模式、周期、相位、
 *       亮度上下限、闪烁占空比与淡入淡出都在块内，字段口径见 {@link LightAnimation}。</li>
 * </ul>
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
    public final float nearRadius;
    public final LightAnimation animation;

    /**
     * {@code near_radius} 的缺省值（米）：光源自身的球半径。
     *
     * <p>0.5 m 是"光心会贴到表面上"的通用值（投射物曳光、枪口火光都取它）。车灯应显式写灯罩的外接半径
     * （通常 0.1–0.2 m）：给大了，灯罩周围半米内的引擎盖与侧板会一并被划进 S3 的免遮挡区，于是被
     * 自己的灯按 {@code I / d²} 打成亮面；给小了，透镜与灯壳自己写在深度里的那层会挡在受光点到光心的
     * 线段上，整盏灯被判死。</p>
     */
    public static final float DEFAULT_NEAR_RADIUS = 0.5f;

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
            BasicParticleAttr.FIELD.forGetter(BasicSubsystemStaticAttr::getParticleAttr),
            LightType.CODEC.optionalFieldOf("light_type", LightType.BEAM).forGetter(LightingSubsystemStaticAttr::getLightType),
            Codec.FLOAT.optionalFieldOf("range", 16f).forGetter(LightingSubsystemStaticAttr::getRange),
            COLOR_CODEC.optionalFieldOf("color", Color.WHITE).forGetter(LightingSubsystemStaticAttr::getColor),
            Codec.FLOAT.fieldOf("intensity").forGetter(LightingSubsystemStaticAttr::getIntensity),
            Codec.FLOAT.optionalFieldOf("beam_angle", 24f).forGetter(LightingSubsystemStaticAttr::getBeamAngle),
            Codec.FLOAT.optionalFieldOf("glow", 1f).forGetter(LightingSubsystemStaticAttr::getGlow),
            Codec.FLOAT.optionalFieldOf("glare", 1f).forGetter(LightingSubsystemStaticAttr::getGlare),
            Codec.FLOAT.optionalFieldOf("near_radius", DEFAULT_NEAR_RADIUS).forGetter(LightingSubsystemStaticAttr::getNearRadius),
            LightAnimation.CODEC.optionalFieldOf("light_animation", LightAnimation.DEFAULT).forGetter(LightingSubsystemStaticAttr::getAnimation),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr)
    ).apply(instance, LightingSubsystemStaticAttr::new));

    public LightingSubsystemStaticAttr(
            BasicSubsystemStaticAttr.BasicAttr basicAttr,
            BasicParticleAttr particleAttr,
            LightType lightType,
            float range,
            Color color,
            float intensity,
            float beamAngle,
            float glow,
            float glare,
            float nearRadius,
            LightAnimation animation,
            BasicSoundAttr sounds
    ) {
        super(basicAttr, sounds, particleAttr);
        this.lightType = lightType;
        this.range = Math.max(0f, range);
        this.color = color;
        this.intensity = Math.clamp(intensity, 0f, 4096f);
        this.beamAngle = Math.clamp(beamAngle, 0f, 179f);
        this.glow = Math.max(0f, glow);
        this.glare = Math.max(0f, glare);
        this.nearRadius = Math.clamp(nearRadius, 0f, 64f);
        this.animation = animation;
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
