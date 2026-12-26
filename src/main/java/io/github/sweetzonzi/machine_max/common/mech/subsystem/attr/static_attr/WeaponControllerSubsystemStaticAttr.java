package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControlConfig;
import lombok.Getter;

import java.util.List;
import java.util.Optional;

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

    public static final Codec<FireMode> FIRE_MODE_CODEC = Codec.STRING.xmap(
            s -> FireMode.valueOf(s.toUpperCase()),
            FireMode::name
    );

    /**
     * 武器站的转向和逻辑后坐。转速仅限制主动跟随，半衰期均为有限正数。
     *
     * @param maxAngularVelocity 每秒最大转角，单位为度
     * @param recoilKickHalfLife 冲击角速度分量的半衰期（秒）
     * @param recoilRecoveryHalfLife 后坐偏角的回正半衰期（秒）
     */
    public record Aim(float maxAngularVelocity, float recoilKickHalfLife, float recoilRecoveryHalfLife) {
        private static final Codec<Float> POSITIVE = Codec.floatRange(Float.MIN_VALUE, Float.MAX_VALUE);
        public static final Codec<Aim> CODEC = RecordCodecBuilder.create(i -> i.group(
                POSITIVE.fieldOf("max_angular_velocity").forGetter(Aim::maxAngularVelocity),
                POSITIVE.optionalFieldOf("recoil_kick_half_life", .015f).forGetter(Aim::recoilKickHalfLife),
                POSITIVE.optionalFieldOf("recoil_recovery_half_life", .12f).forGetter(Aim::recoilRecoveryHalfLife)
        ).apply(i, Aim::new));

        public Aim(float maxAngularVelocity) {
            this(maxAngularVelocity, .015f, .12f);
        }
    }

    /** 缺省时执行点直接取期望点。 */
    private final Optional<Aim> aim;

    /** 默认射击模式（齐射） */
    private final FireMode defaultFireMode;
    /** 轮射模式下每两次发射之间的间隔（秒） */
    private final float rippleInterval;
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

    public static final MapCodec<WeaponControllerSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            FIRE_MODE_CODEC.optionalFieldOf("fire_mode", FireMode.SALVO).forGetter(WeaponControllerSubsystemStaticAttr::getDefaultFireMode),
            Codec.FLOAT.optionalFieldOf("ripple_interval", 0.1f).forGetter(WeaponControllerSubsystemStaticAttr::getRippleInterval),
            Codec.floatRange(0, Float.MAX_VALUE).optionalFieldOf("aim_tolerance_deg", 3.0f).forGetter(WeaponControllerSubsystemStaticAttr::getAimToleranceDeg),
            Codec.STRING.listOf().optionalFieldOf("control_inputs", List.of("crew_gunner_control", "crew_commander_control", "crew_any_control")).forGetter(WeaponControllerSubsystemStaticAttr::getControlInputs),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr),
            FireControlConfig.FIELD.forGetter(WeaponControllerSubsystemStaticAttr::getFireControl),
            Codec.BOOL.optionalFieldOf("track_locked_target", false).forGetter(WeaponControllerSubsystemStaticAttr::isTrackLockedTarget),
            Aim.CODEC.optionalFieldOf("aim").forGetter(WeaponControllerSubsystemStaticAttr::getAim)
    ).apply(instance, WeaponControllerSubsystemStaticAttr::new));

    /**
     * 内容包加载时构造未启用火控的型号，主线程和物理线程只读。
     *
     * @param basicAttr 子系统通用属性
     * @param defaultFireMode 默认射击模式
     * @param rippleInterval 轮射间隔，单位为秒
     * @param aimToleranceDeg 瞄准容差，单位为度，大于 180 时允许任意方向
     * @param controlInputs 按默认优先顺序排列的控制输入频道
     * @param sounds 子系统音效配置
     */
    public WeaponControllerSubsystemStaticAttr(
            BasicAttr basicAttr,
            FireMode defaultFireMode,
            float rippleInterval,
            float aimToleranceDeg,
            List<String> controlInputs,
            BasicSoundAttr sounds) {
        this(basicAttr, defaultFireMode, rippleInterval, aimToleranceDeg, controlInputs, sounds, FireControlConfig.DISABLED);
    }

    /**
     * 内容包加载时构造包含火控配置的型号，主线程和物理线程只读。
     *
     * @param basicAttr 子系统通用属性
     * @param defaultFireMode 默认射击模式
     * @param rippleInterval 轮射间隔，单位为秒
     * @param aimToleranceDeg 瞄准容差，单位为度，大于 180 时允许任意方向
     * @param controlInputs 按默认优先顺序排列的控制输入频道
     * @param sounds 子系统音效配置
     * @param fireControl 火控能力与共用距离上限，未启用时为 {@link FireControlConfig#DISABLED}
     */
    public WeaponControllerSubsystemStaticAttr(
            BasicAttr basicAttr,
            FireMode defaultFireMode,
            float rippleInterval,
            float aimToleranceDeg,
            List<String> controlInputs,
            BasicSoundAttr sounds,
            FireControlConfig fireControl) {
        this(basicAttr, defaultFireMode, rippleInterval, aimToleranceDeg, controlInputs, sounds, fireControl, false);
    }

    /**
     * 内容加载时指定武器控制器的跟踪能力，独立于弹道预测与修正。
     *
     * @param basicAttr 子系统通用属性
     * @param defaultFireMode 射击模式
     * @param rippleInterval 轮射间隔，单位为秒
     * @param aimToleranceDeg 瞄准容差，单位为度
     * @param controlInputs 从高到低的输入频道
     * @param sounds 音效配置
     * @param fireControl 火控能力与共用距离上限
     * @param trackLockedTarget 有效目标是否接管本机瞄准
     */
    public WeaponControllerSubsystemStaticAttr(
            BasicAttr basicAttr, FireMode defaultFireMode, float rippleInterval, float aimToleranceDeg,
            List<String> controlInputs, BasicSoundAttr sounds, FireControlConfig fireControl, boolean trackLockedTarget) {
        this(basicAttr, defaultFireMode, rippleInterval, aimToleranceDeg, controlInputs, sounds, fireControl,
                trackLockedTarget, Optional.empty());
    }

    /** 静态型号解码时保留可选的站级转向限制。 */
    private WeaponControllerSubsystemStaticAttr(
            BasicAttr basicAttr, FireMode defaultFireMode, float rippleInterval, float aimToleranceDeg,
            List<String> controlInputs, BasicSoundAttr sounds, FireControlConfig fireControl, boolean trackLockedTarget,
            Optional<Aim> aim) {
        super(basicAttr, sounds);
        this.aim = aim;
        this.defaultFireMode = defaultFireMode;
        this.rippleInterval = rippleInterval;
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
