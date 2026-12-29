package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.FirePhase;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControlConfig;
import lombok.AccessLevel;
import lombok.Getter;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * 武器控制器子系统静态属性。<br>
 * 定义射击模式、瞄准容差、输入频道等硬件参数。
 */
@Getter
public class WeaponControllerSubsystemStaticAttr extends BasicSubsystemStaticAttr {

    /**
     * 射击模式：
     * SALVO — 齐射，所有发射器同时开火
     * RIPPLE — 轮射，发射器按顺序依次开火
     */
    public enum FireMode {
        SALVO,
        RIPPLE
    }

    public static final Codec<FireMode> FIRE_MODE_CODEC = WeaponFireMode.enumCodec(FireMode.class);

    /**
     * 武器站的基础跟瞄、自由瞄准和逻辑后坐。转速仅限制基础方向，半衰期均为有限正数。
     *
     * @param maxAngularVelocity 每秒最大转角，单位为度
     * @param recoilKickHalfLife 冲击角速度分量的半衰期（秒）
     * @param recoilRecoveryHalfLife 后坐偏角的回正半衰期（秒）
     * @param freeAimAngle 基础方向到后坐前指向的最大即时偏角（度，0 至 180），0 关闭自由瞄准
     */
    public record Aim(float maxAngularVelocity, float recoilKickHalfLife, float recoilRecoveryHalfLife,
                      float freeAimAngle) {
        private static final float DEFAULT_FREE_AIM_ANGLE = 2f;
        private static final Codec<Float> POSITIVE = Codec.floatRange(Float.MIN_VALUE, Float.MAX_VALUE);
        public static final Codec<Aim> CODEC = RecordCodecBuilder.create(i -> i.group(
                POSITIVE.fieldOf("max_angular_velocity").forGetter(Aim::maxAngularVelocity),
                POSITIVE.optionalFieldOf("recoil_kick_half_life", .015f).forGetter(Aim::recoilKickHalfLife),
                POSITIVE.optionalFieldOf("recoil_recovery_half_life", .12f).forGetter(Aim::recoilRecoveryHalfLife),
                Codec.floatRange(0f, 180f).optionalFieldOf("free_aim_angle", DEFAULT_FREE_AIM_ANGLE)
                        .forGetter(Aim::freeAimAngle)
        ).apply(i, Aim::new));
    }

    /** 缺省时执行点直接取期望点。 */
    @Nullable
    private final Aim aim;

    public static final String DEFAULT_MODE_ID = "fire_mode.machine_max.default";
    private final SequencedMap<String, WeaponFireMode> fireModes;
    private final String defaultFireModeId;
    @Getter(AccessLevel.NONE) private final boolean explicitModes;
    @Getter(AccessLevel.NONE) private final boolean mixedFields;

    public FireMode getDefaultFireMode() {
        return fireModes.get(defaultFireModeId).pattern();
    }

    public float getRippleInterval() {
        var mode = fireModes.get(defaultFireModeId);
        return mode.pattern() == FireMode.RIPPLE ? mode.rippleInterval() : .1f;
    }
    /** 单管目标 RPM，按声明顺序切换。缺省时由各管使用自己的额定值。 */
    private final List<Float> fireRates;
    /** 对准提示阈值（度），也供没有指定容差的扳机请求使用。<br>
     * 设为大于 180 的值（如 360）等效于禁用容差检查。 */
    private final float aimToleranceDeg;
    /** 控制输入频道列表，任一频道里的 {@link io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal}
     * 都是一次完整决策——指向哪里、是否开火、越级量多少。<br>
     * 列表顺序是默认归属：默认操作者在最前、接管方在后、{@code crew_any_control} 兜底；
     * 临时抢占靠信号自带的越级量。只瞄不开火的设备（CITV）在这里写一条 aim 频道，它的信号恒不带扳机位。 */
    private final List<String> controlInputs;
    /** 有效锁定是否接管本控制器的指向。默认手瞄，目标预测可独立启用。 */
    private final boolean trackLockedTarget;
    /** 火控能力与共用距离上限。 */
    private final FireControlConfig fireControl;

    private static final Codec<List<Float>> FIRE_RATES = Codec.FLOAT.listOf().validate(rates -> {
        if (rates.isEmpty()) return DataResult.error(() -> "fire_rates must contain at least one RPM");
        var seen = new HashSet<Float>();
        for (float rpm : rates) {
            if (FirePhase.intervalUFor(rpm) == 0)
                return DataResult.error(() -> "fire_rates contains an unusable RPM: " + rpm);
            if (!seen.add(rpm)) return DataResult.error(() -> "duplicate RPM in fire_rates: " + rpm);
        }
        return DataResult.success(rates);
    });

    private static final Codec<Map<String, WeaponFireMode>> MODES = Codec.unboundedMap(
            Codec.STRING.validate(id -> id.isBlank() ? DataResult.error(() -> "Blank fire mode id") : DataResult.success(id)),
            WeaponFireMode.CODEC).validate(modes -> modes.isEmpty()
            ? DataResult.error(() -> "fire_modes must not be empty") : DataResult.success(modes));

    public static final MapCodec<WeaponControllerSubsystemStaticAttr> CODEC = RecordCodecBuilder.<WeaponControllerSubsystemStaticAttr>mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            BasicParticleAttr.FIELD.forGetter(BasicSubsystemStaticAttr::getParticleAttr),
            FIRE_MODE_CODEC.optionalFieldOf("fire_mode").forGetter(a -> a.explicitModes ? Optional.empty() : Optional.of(a.getDefaultFireMode())),
            MODES.optionalFieldOf("fire_modes").forGetter(a -> a.explicitModes ? Optional.of(a.fireModes) : Optional.empty()),
            Codec.STRING.optionalFieldOf("default_fire_mode").forGetter(a -> a.explicitModes
                    ? Optional.of(a.defaultFireModeId) : Optional.empty()),
            FIRE_RATES.optionalFieldOf("fire_rates", List.of()).forGetter(WeaponControllerSubsystemStaticAttr::getFireRates),
            Codec.FLOAT.optionalFieldOf("ripple_interval").forGetter(a -> a.explicitModes ? Optional.empty() : Optional.of(a.getRippleInterval())),
            Codec.floatRange(0, Float.MAX_VALUE).optionalFieldOf("aim_tolerance_deg", 3.0f).forGetter(WeaponControllerSubsystemStaticAttr::getAimToleranceDeg),
            Codec.STRING.listOf().optionalFieldOf("control_inputs", List.of("crew_gunner_control", "crew_commander_control", "crew_any_control")).forGetter(WeaponControllerSubsystemStaticAttr::getControlInputs),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr),
            FireControlConfig.FIELD.forGetter(WeaponControllerSubsystemStaticAttr::getFireControl),
            Codec.BOOL.optionalFieldOf("track_locked_target", false).forGetter(WeaponControllerSubsystemStaticAttr::isTrackLockedTarget),
            Aim.CODEC.optionalFieldOf("aim").forGetter(WeaponControllerSubsystemStaticAttr::getAim)
    ).apply(instance, (basic, particleAttr, pattern, modes, id, rates, interval, tolerance, inputs, sounds, fireControl, trackLockedTarget, aim) ->
            new WeaponControllerSubsystemStaticAttr(basic, particleAttr, pattern, modes, id, rates, interval, tolerance, inputs, sounds,
                    fireControl, trackLockedTarget, aim.orElse(null))))
            .validate(a -> a.mixedFields ? DataResult.error(() -> "fire_modes conflicts with top-level fire_mode or ripple_interval")
                    : DataResult.success(a));

    /**
     * 供内容包编码和武器站初始化读取型号的瞄准配置，主线程与物理线程均可读取。
     *
     * @return 型号声明的跟瞄与后坐参数，省略 {@code aim} 时为空
     */
    public Optional<Aim> getAim() {
        return Optional.ofNullable(aim);
    }

    /**
     * 内容包加载时构造武器站的静态型号，主线程和物理线程只读。
     *
     * @param basicAttr 子系统通用属性
     * @param particleAttr 通用粒子配置
     * @param pattern 单模式型号的选管方式
     * @param modes 按声明顺序读取的模式表
     * @param id 默认模式翻译键
     * @param fireRates 单管射速档，首项为初始档
     * @param rippleInterval 轮射间隔，单位为秒
     * @param aimToleranceDeg 瞄准容差，单位为度，大于 180 时允许任意方向
     * @param controlInputs 按默认优先顺序排列的控制输入频道
     * @param sounds 子系统音效配置
     * @param fireControl 火控能力与共用距离上限
     * @param trackLockedTarget 有效目标是否接管本机瞄准
     * @param aim 站级跟瞄与后坐参数，为空时直接使用期望点
     */
    private WeaponControllerSubsystemStaticAttr(
            BasicAttr basicAttr, BasicParticleAttr particleAttr, Optional<FireMode> pattern, Optional<Map<String, WeaponFireMode>> modes,
            Optional<String> id, List<Float> fireRates, Optional<Float> rippleInterval, float aimToleranceDeg,
            List<String> controlInputs, BasicSoundAttr sounds, FireControlConfig fireControl, boolean trackLockedTarget,
            @Nullable Aim aim) {
        super(basicAttr, sounds, particleAttr);
        this.aim = aim;
        this.explicitModes = modes.isPresent();
        this.mixedFields = explicitModes && (pattern.isPresent() || rippleInterval.isPresent());
        this.fireModes = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(modes.orElseGet(() ->
                Map.of(DEFAULT_MODE_ID, WeaponFireMode.continuous(pattern.orElse(FireMode.SALVO), rippleInterval.orElse(.1f))))));
        String first = fireModes.firstEntry().getKey();
        this.defaultFireModeId = id.filter(fireModes::containsKey).orElse(first);
        if (id.isPresent() && !id.get().equals(defaultFireModeId)) {
            io.github.sweetzonzi.machine_max.MachineMax.LOGGER.warn(
                    "weapon_controller {} 的 default_fire_mode '{}' 无效，采用首项 '{}'", controlInputs, id.get(), first);
        }
        this.fireRates = List.copyOf(fireRates);
        this.aimToleranceDeg = aimToleranceDeg;
        this.controlInputs = controlInputs;
        this.trackLockedTarget = trackLockedTarget;
        this.fireControl = fireControl;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

}
