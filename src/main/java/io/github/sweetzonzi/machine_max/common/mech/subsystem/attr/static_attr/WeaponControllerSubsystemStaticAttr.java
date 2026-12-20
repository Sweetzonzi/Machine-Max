package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControlConfig;
import lombok.Getter;

import java.util.List;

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

    /** 默认射击模式（齐射） */
    private final FireMode defaultFireMode;
    /** 轮射模式下每两次发射之间的间隔（秒） */
    private final float rippleInterval;
    /** 瞄准容差角度（度），发射器指向与目标方向偏差小于此值时允许开火。<br>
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
            Codec.FLOAT.optionalFieldOf("aim_tolerance_deg", 3.0f).forGetter(WeaponControllerSubsystemStaticAttr::getAimToleranceDeg),
            Codec.STRING.listOf().optionalFieldOf("control_inputs", List.of("crew_gunner_control", "crew_commander_control", "crew_any_control")).forGetter(WeaponControllerSubsystemStaticAttr::getControlInputs),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr),
            FireControlConfig.FIELD.forGetter(WeaponControllerSubsystemStaticAttr::getFireControl),
            Codec.BOOL.optionalFieldOf("track_locked_target", false).forGetter(WeaponControllerSubsystemStaticAttr::isTrackLockedTarget)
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
        super(basicAttr, sounds);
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
