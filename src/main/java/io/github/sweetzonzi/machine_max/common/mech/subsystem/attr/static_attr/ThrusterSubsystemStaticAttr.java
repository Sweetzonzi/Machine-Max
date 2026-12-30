package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;

import java.awt.Color;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** 固定轴推进器型号。资源加载时校验整条曲线，所有安装实例共享不可变的能力与表现配置。 */
@Getter
public final class ThrusterSubsystemStaticAttr extends BasicSubsystemStaticAttr {
    /** 每段恒推力按物理步的实际重叠秒数积分。 */
    public record Stage(float thrust, double duration) {
        private static final Codec<Stage> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.FLOAT.fieldOf("thrust").forGetter(Stage::thrust),
                Codec.DOUBLE.fieldOf("duration").forGetter(Stage::duration)
        ).apply(instance, Stage::new));
    }

    /** 首次接受时支付整笔 energy（J），起步 impulse（N·s）仅在首步交付。 */
    public record Ignition(float impulse, float energy, List<Stage> stages) {
        private static final Codec<Ignition> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.FLOAT.optionalFieldOf("impulse", 0f).forGetter(Ignition::impulse),
                Codec.FLOAT.optionalFieldOf("energy", 0f).forGetter(Ignition::energy),
                Stage.CODEC.listOf().optionalFieldOf("stages", List.of()).forGetter(Ignition::stages)
        ).apply(instance, Ignition::new));

        public Ignition {
            stages = List.copyOf(stages);
        }
    }

    /** 主挂点每次接受播放一声，实际推力大于零时维持一个工作循环。 */
    public record ThrusterSoundAttr(BasicSoundAttr basicSounds, SoundEvent onIgnite, SoundEvent working) {
        public static final ThrusterSoundAttr DEFAULT =
                new ThrusterSoundAttr(BasicSoundAttr.DEFAULT, BasicSoundAttr.SILENT, BasicSoundAttr.SILENT);
        private static final Codec<ThrusterSoundAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BasicSoundAttr.basicSounds(ThrusterSoundAttr::basicSounds),
                SoundEvent.DIRECT_CODEC.optionalFieldOf("on_ignite", BasicSoundAttr.SILENT).forGetter(ThrusterSoundAttr::onIgnite),
                SoundEvent.DIRECT_CODEC.optionalFieldOf("working", BasicSoundAttr.SILENT).forGetter(ThrusterSoundAttr::working)
        ).apply(instance, ThrusterSoundAttr::new));
    }

    /** 点火与工作效果按挂点复制，通用摧毁效果由宿主命中箱独立持有。 */
    public record ThrusterParticleAttr(BasicParticleAttr basicParticles, List<ResourceLocation> onIgnite,
                                       List<ResourceLocation> working) {
        public static final ThrusterParticleAttr DEFAULT =
                new ThrusterParticleAttr(BasicParticleAttr.DEFAULT, List.of(), List.of());
        private static final Codec<ThrusterParticleAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BasicParticleAttr.basicParticles(ThrusterParticleAttr::basicParticles),
                ResourceLocation.CODEC.listOf().optionalFieldOf("on_ignite", List.of()).forGetter(ThrusterParticleAttr::onIgnite),
                ResourceLocation.CODEC.listOf().optionalFieldOf("working", List.of()).forGetter(ThrusterParticleAttr::working)
        ).apply(instance, ThrusterParticleAttr::new));

        public ThrusterParticleAttr {
            onIgnite = List.copyOf(onIgnite);
            working = List.copyOf(working);
        }
    }

    /** 推进器屏幕空间光形状：点光或沿排气方向发射的锥光。 */
    public enum LightType {
        POINT,
        SPOT;

        private static final Codec<LightType> CODEC = Codec.STRING.comapFlatMap(
                value -> switch (value.toLowerCase(Locale.ROOT)) {
                    case "point" -> DataResult.success(POINT);
                    case "spot" -> DataResult.success(SPOT);
                    default -> DataResult.error(() -> "light_type 必须是 point 或 spot，实际为 " + value);
                },
                value -> value.name().toLowerCase(Locale.ROOT)
        );

        private static final Codec<Color> COLOR_CODEC = Codec.INT.listOf().comapFlatMap(
                values -> {
                    if (values.size() != 3) {
                        return DataResult.error(() -> "color 须包含三个 0-255 整数");
                    }
                    int r = values.get(0);
                    int g = values.get(1);
                    int b = values.get(2);
                    if (r < 0 || r > 255 || g < 0 || g > 255 || b < 0 || b > 255) {
                        return DataResult.error(() -> "color 通道须在 0-255 范围内");
                    }
                    return DataResult.success(new Color(r, g, b));
                },
                color -> List.of(color.getRed(), color.getGreen(), color.getBlue())
        );
    }

    public static final float MAX_LIGHT_INTENSITY = 4096f;
    public static final float DEFAULT_WORKING_LIGHT_RANGE = 12f;
    public static final float DEFAULT_IGNITION_LIGHT_RANGE = 16f;
    public static final float DEFAULT_LIGHT_BEAM_ANGLE = 120f;
    public static final float DEFAULT_WORKING_NEAR_RADIUS = 0.35f;
    public static final float DEFAULT_IGNITION_NEAR_RADIUS = 0.4f;
    public static final float DEFAULT_IGNITION_LIGHT_DURATION = 0.2f;
    public static final float MAX_IGNITION_LIGHT_DURATION = 10f;
    public static final float MAX_LIGHT_OFFSET = 16f;
    public static final float MAX_LIGHT_NEAR_RADIUS = 64f;

    /**
     * 推进器持续推力期间的屏幕空间光配置。
     *
     * <p>强度与有效范围随实时推力负载缩放，应用到主挂点及全部附加挂点。
     * {@code spot} 沿对齐后的排气方向（局部 {@code -Z}）照射。</p>
     */
    public record WorkingLight(
            LightType lightType,
            Color color,
            float intensity,
            float range,
            float beamAngle,
            float nearRadius,
            float offset,
            float glow,
            float glare
    ) {
        private static final Codec<WorkingLight> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                LightType.CODEC.optionalFieldOf("light_type", LightType.POINT).forGetter(WorkingLight::lightType),
                LightType.COLOR_CODEC.optionalFieldOf("color", Color.WHITE).forGetter(WorkingLight::color),
                Codec.FLOAT.fieldOf("intensity").forGetter(WorkingLight::intensity),
                Codec.FLOAT.optionalFieldOf("range", DEFAULT_WORKING_LIGHT_RANGE).forGetter(WorkingLight::range),
                Codec.FLOAT.optionalFieldOf("beam_angle", DEFAULT_LIGHT_BEAM_ANGLE).forGetter(WorkingLight::beamAngle),
                Codec.FLOAT.optionalFieldOf("near_radius", DEFAULT_WORKING_NEAR_RADIUS).forGetter(WorkingLight::nearRadius),
                Codec.FLOAT.optionalFieldOf("offset", 0f).forGetter(WorkingLight::offset),
                Codec.FLOAT.optionalFieldOf("glow", 1.0f).forGetter(WorkingLight::glow),
                Codec.FLOAT.optionalFieldOf("glare", 0.5f).forGetter(WorkingLight::glare)
        ).apply(instance, WorkingLight::new));
    }

    /**
     * 推进器单次成功点火的瞬态屏幕空间光配置。
     *
     * <p>每次成功点火在主挂点及全部附加挂点触发一次，强度在 {@code duration} 秒内按二次包络衰减至零。</p>
     */
    public record IgnitionLight(
            LightType lightType,
            Color color,
            float intensity,
            float range,
            float beamAngle,
            float duration,
            float nearRadius,
            float offset,
            float glow,
            float glare
    ) {
        private static final Codec<IgnitionLight> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                LightType.CODEC.optionalFieldOf("light_type", LightType.POINT).forGetter(IgnitionLight::lightType),
                LightType.COLOR_CODEC.optionalFieldOf("color", Color.WHITE).forGetter(IgnitionLight::color),
                Codec.FLOAT.fieldOf("intensity").forGetter(IgnitionLight::intensity),
                Codec.FLOAT.optionalFieldOf("range", DEFAULT_IGNITION_LIGHT_RANGE).forGetter(IgnitionLight::range),
                Codec.FLOAT.optionalFieldOf("beam_angle", DEFAULT_LIGHT_BEAM_ANGLE).forGetter(IgnitionLight::beamAngle),
                Codec.FLOAT.optionalFieldOf("duration", DEFAULT_IGNITION_LIGHT_DURATION).forGetter(IgnitionLight::duration),
                Codec.FLOAT.optionalFieldOf("near_radius", DEFAULT_IGNITION_NEAR_RADIUS).forGetter(IgnitionLight::nearRadius),
                Codec.FLOAT.optionalFieldOf("offset", 0f).forGetter(IgnitionLight::offset),
                Codec.FLOAT.optionalFieldOf("glow", 1.0f).forGetter(IgnitionLight::glow),
                Codec.FLOAT.optionalFieldOf("glare", 1.0f).forGetter(IgnitionLight::glare)
        ).apply(instance, IgnitionLight::new));
    }

    /** 推进器屏幕空间光配置；未配置对应子块时不产生对应光源。 */
    public record ThrusterLightAttr(Optional<WorkingLight> working, Optional<IgnitionLight> onIgnite) {
        public static final ThrusterLightAttr DEFAULT = new ThrusterLightAttr(Optional.empty(), Optional.empty());
        private static final Codec<ThrusterLightAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                WorkingLight.CODEC.optionalFieldOf("working").forGetter(ThrusterLightAttr::working),
                IgnitionLight.CODEC.optionalFieldOf("on_ignite").forGetter(ThrusterLightAttr::onIgnite)
        ).apply(instance, ThrusterLightAttr::new));
    }

    public static final MapCodec<ThrusterSubsystemStaticAttr> CODEC =
            RecordCodecBuilder.<ThrusterSubsystemStaticAttr>mapCodec(instance -> instance.group(
                    BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
                    Codec.FLOAT.optionalFieldOf("max_thrust", 0f).forGetter(ThrusterSubsystemStaticAttr::getMaxThrust),
                    Codec.DOUBLE.optionalFieldOf("response_time", 0d).forGetter(ThrusterSubsystemStaticAttr::getResponseTime),
                    Codec.FLOAT.optionalFieldOf("max_power", 0f).forGetter(ThrusterSubsystemStaticAttr::getMaxPower),
                    Codec.STRING.listOf().optionalFieldOf("control_inputs", List.of("thruster_control"))
                            .forGetter(ThrusterSubsystemStaticAttr::getControlInputs),
                    Ignition.CODEC.optionalFieldOf("ignition").forGetter(ThrusterSubsystemStaticAttr::getIgnition),
                    ThrusterSoundAttr.CODEC.optionalFieldOf("sounds", ThrusterSoundAttr.DEFAULT)
                            .forGetter(ThrusterSubsystemStaticAttr::getSounds),
                    ThrusterParticleAttr.CODEC.optionalFieldOf("particles", ThrusterParticleAttr.DEFAULT)
                            .forGetter(ThrusterSubsystemStaticAttr::getParticles),
                    ThrusterLightAttr.CODEC.optionalFieldOf("lights", ThrusterLightAttr.DEFAULT)
                            .forGetter(ThrusterSubsystemStaticAttr::getLights)
            ).apply(instance, ThrusterSubsystemStaticAttr::new)).validate(ThrusterSubsystemStaticAttr::validate);

    private final float maxThrust;
    private final double responseTime;
    private final float maxPower;
    private final List<String> controlInputs;
    private final Optional<Ignition> ignition;
    private final ThrusterSoundAttr sounds;
    private final ThrusterParticleAttr particles;
    private final ThrusterLightAttr lights;
    /** 负载归一化参考，N。纯冲量型号没有持续读数。 */
    private final float referenceThrust;

    private ThrusterSubsystemStaticAttr(BasicAttr basic, float maxThrust, double responseTime, float maxPower,
                                       List<String> inputs, Optional<Ignition> ignition,
                                       ThrusterSoundAttr sounds, ThrusterParticleAttr particles,
                                       ThrusterLightAttr lights) {
        super(basic, sounds.basicSounds(), particles.basicParticles());
        this.maxThrust = maxThrust;
        this.responseTime = responseTime;
        this.maxPower = maxPower;
        this.controlInputs = List.copyOf(inputs);
        this.ignition = ignition;
        this.sounds = sounds;
        this.particles = particles;
        this.lights = lights;
        float peak = maxThrust;
        if (maxThrust == 0 && ignition.isPresent()) {
            for (Stage stage : ignition.get().stages()) peak = Math.max(peak, stage.thrust());
        }
        this.referenceThrust = peak;
    }

    /**
     * 加载时同时校验字段和累计量。曲线按双精度计时，向 Bullet 和电网交付的量要能用单精度表示。
     *
     * @param a 完整型号
     * @return 通过的型号或指向具体字段的诊断
     */
    private static DataResult<ThrusterSubsystemStaticAttr> validate(ThrusterSubsystemStaticAttr a) {
        if (!Float.isFinite(a.basicDurability)) return invalid("basic_durability", "必须有限");
        if (!nonnegative(a.maxThrust)) return invalid("max_thrust", "必须是有限非负数");
        if (!nonnegative(a.maxPower)) return invalid("max_power", "必须是有限非负数");
        if (!(a.responseTime >= 0) || !Double.isFinite(a.responseTime)) return invalid("response_time", "必须是有限非负数");
        if (!nonnegative(a.maxPower * a.responseTime) || !nonnegative(a.maxThrust * a.responseTime)) {
            return invalid("response_time", "响应期间的 max_power 或 max_thrust 积分溢出");
        }
        if (a.maxThrust == 0 && (a.maxPower != 0 || a.responseTime != 0)) {
            return invalid("max_power / response_time", "无连续推力时须为零");
        }
        var seen = new HashSet<String>();
        for (int i = 0; i < a.controlInputs.size(); i++) {
            String channel = a.controlInputs.get(i);
            if (channel.isBlank() || !seen.add(channel)) return invalid("control_inputs[" + i + "]", "频道不能为空或重复");
        }
        if (!validEffects(a.particles.onIgnite)) return invalid("particles.on_ignite", "最多四项且不能重复");
        if (!validEffects(a.particles.working)) return invalid("particles.working", "最多四项且不能重复");
        BasicSoundAttr basic = a.sounds.basicSounds;
        if (!nonnegative(basic.onActivated().getRange(1))) return invalid("sounds.on_activate.range", "必须是有限非负数");
        if (!nonnegative(basic.onDeactivated().getRange(1))) return invalid("sounds.on_deactivate.range", "必须是有限非负数");
        if (!nonnegative(basic.onDestroyed().getRange(1))) return invalid("sounds.on_destroyed.range", "必须是有限非负数");
        if (!nonnegative(a.sounds.onIgnite.getRange(1))) return invalid("sounds.on_ignite.range", "必须是有限非负数");
        if (!nonnegative(a.sounds.working.getRange(1))) return invalid("sounds.working.range", "必须是有限非负数");
        if (a.lights.working.isPresent()) {
            WorkingLight w = a.lights.working.get();
            DataResult<ThrusterSubsystemStaticAttr> error = validateLightFields(
                    "lights.working", w.intensity, w.range, w.beamAngle, w.nearRadius, w.offset, w.glow, w.glare);
            if (error != null) return error;
        }
        if (a.lights.onIgnite.isPresent()) {
            IgnitionLight f = a.lights.onIgnite.get();
            DataResult<ThrusterSubsystemStaticAttr> error = validateLightFields(
                    "lights.on_ignite", f.intensity, f.range, f.beamAngle, f.nearRadius, f.offset, f.glow, f.glare);
            if (error != null) return error;
            if (!Float.isFinite(f.duration) || !(f.duration > 0f) || f.duration > MAX_IGNITION_LIGHT_DURATION) {
                return invalid("lights.on_ignite.duration", "必须是 (0, " + MAX_IGNITION_LIGHT_DURATION + "] 内的有限正数");
            }
        }
        if (a.ignition.isEmpty()) {
            if (a.maxThrust == 0) return invalid("max_thrust", "须提供正推力或有效 ignition");
            if (a.sounds.onIgnite != BasicSoundAttr.SILENT) return invalid("sounds.on_ignite", "需要 ignition");
            if (!a.particles.onIgnite.isEmpty()) return invalid("particles.on_ignite", "需要 ignition");
            if (a.lights.onIgnite.isPresent()) return invalid("lights.on_ignite", "需要 ignition");
            return DataResult.success(a);
        }
        Ignition ignition = a.ignition.get();
        if (!nonnegative(ignition.energy)) return invalid("ignition.energy", "必须是有限非负数");
        if (!nonnegative(ignition.impulse)) return invalid("ignition.impulse", "必须是有限非负数");
        if (ignition.impulse == 0 && ignition.stages.isEmpty()) return invalid("ignition", "需要正 impulse 或非空 stages");
        double time = 0, total = ignition.impulse;
        for (int i = 0; i < ignition.stages.size(); i++) {
            Stage stage = ignition.stages.get(i);
            String path = "ignition.stages[" + i + "]";
            if (!(stage.thrust > 0) || !Float.isFinite(stage.thrust)) return invalid(path + ".thrust", "必须是有限正数");
            if (!(stage.duration > 0) || !Double.isFinite(stage.duration)) return invalid(path + ".duration", "必须是有限正数");
            time += stage.duration;
            total += stage.duration * stage.thrust;
            if (!Double.isFinite(time) || !nonnegative(total)) return invalid(path, "总时长或总冲量溢出");
        }
        return DataResult.success(a);
    }

    /**
     * 双端由同一时刻的实际推力推导动画与音效负载，固定段可超过连续额定推力。
     *
     * @param thrust 实际推力，N
     * @return 归一化负载，纯冲量型号为零
     */
    public float load(float thrust) {
        return referenceThrust > 0 && Float.isFinite(thrust) ? Math.clamp(thrust / referenceThrust, 0f, 1f) : 0;
    }

    private static boolean nonnegative(double value) {
        return value >= 0 && value <= Float.MAX_VALUE;
    }

    private static boolean validEffects(List<ResourceLocation> ids) {
        return ids.size() <= BasicParticleAttr.MAX_ON_DESTROYED && new HashSet<>(ids).size() == ids.size();
    }

    private static DataResult<ThrusterSubsystemStaticAttr> validateLightFields(
            String prefix, float intensity, float range, float beamAngle,
            float nearRadius, float offset, float glow, float glare) {
        if (!Float.isFinite(intensity) || !(intensity > 0f) || intensity > MAX_LIGHT_INTENSITY) {
            return invalid(prefix + ".intensity", "必须是 (0, " + MAX_LIGHT_INTENSITY + "] 内的有限正数");
        }
        if (!Float.isFinite(range) || !(range > 0f)) {
            return invalid(prefix + ".range", "必须是有限正数");
        }
        if (!Float.isFinite(beamAngle) || beamAngle < 1f || beamAngle > 179f) {
            return invalid(prefix + ".beam_angle", "必须在 [1, 179] 范围内");
        }
        if (!Float.isFinite(nearRadius) || nearRadius < 0f || nearRadius > MAX_LIGHT_NEAR_RADIUS) {
            return invalid(prefix + ".near_radius", "必须在 [0, " + MAX_LIGHT_NEAR_RADIUS + "] 范围内");
        }
        if (!Float.isFinite(offset) || offset < 0f || offset > MAX_LIGHT_OFFSET) {
            return invalid(prefix + ".offset", "必须在 [0, " + MAX_LIGHT_OFFSET + "] 范围内");
        }
        if (!Float.isFinite(glow) || glow < 0f) {
            return invalid(prefix + ".glow", "必须是有限非负数");
        }
        if (!Float.isFinite(glare) || glare < 0f) {
            return invalid(prefix + ".glare", "必须是有限非负数");
        }
        return null;
    }

    private static DataResult<ThrusterSubsystemStaticAttr> invalid(String path, String reason) {
        return DataResult.error(() -> path + " " + reason);
    }

    @Override
    public MapCodec<ThrusterSubsystemStaticAttr> codec() {
        return CODEC;
    }
}
