package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;

import java.util.HashSet;
import java.util.List;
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
                            .forGetter(ThrusterSubsystemStaticAttr::getParticles)
            ).apply(instance, ThrusterSubsystemStaticAttr::new)).validate(ThrusterSubsystemStaticAttr::validate);

    private final float maxThrust;
    private final double responseTime;
    private final float maxPower;
    private final List<String> controlInputs;
    private final Optional<Ignition> ignition;
    private final ThrusterSoundAttr sounds;
    private final ThrusterParticleAttr particles;
    /** 负载归一化参考，N。纯冲量型号没有持续读数。 */
    private final float referenceThrust;

    private ThrusterSubsystemStaticAttr(BasicAttr basic, float maxThrust, double responseTime, float maxPower,
                                       List<String> inputs, Optional<Ignition> ignition,
                                       ThrusterSoundAttr sounds, ThrusterParticleAttr particles) {
        super(basic, sounds.basicSounds(), particles.basicParticles());
        this.maxThrust = maxThrust;
        this.responseTime = responseTime;
        this.maxPower = maxPower;
        this.controlInputs = List.copyOf(inputs);
        this.ignition = ignition;
        this.sounds = sounds;
        this.particles = particles;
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
        if (a.ignition.isEmpty()) {
            if (a.maxThrust == 0) return invalid("max_thrust", "须提供正推力或有效 ignition");
            if (a.sounds.onIgnite != BasicSoundAttr.SILENT) return invalid("sounds.on_ignite", "需要 ignition");
            if (!a.particles.onIgnite.isEmpty()) return invalid("particles.on_ignite", "需要 ignition");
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

    private static DataResult<ThrusterSubsystemStaticAttr> invalid(String path, String reason) {
        return DataResult.error(() -> path + " " + reason);
    }

    @Override
    public MapCodec<ThrusterSubsystemStaticAttr> codec() {
        return CODEC;
    }
}
