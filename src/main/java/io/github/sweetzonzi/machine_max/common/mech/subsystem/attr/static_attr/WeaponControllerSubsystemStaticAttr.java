package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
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

    public static final MapCodec<WeaponControllerSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            FIRE_MODE_CODEC.optionalFieldOf("fire_mode", FireMode.SALVO).forGetter(WeaponControllerSubsystemStaticAttr::getDefaultFireMode),
            Codec.FLOAT.optionalFieldOf("ripple_interval", 0.1f).forGetter(WeaponControllerSubsystemStaticAttr::getRippleInterval),
            Codec.FLOAT.optionalFieldOf("aim_tolerance_deg", 3.0f).forGetter(WeaponControllerSubsystemStaticAttr::getAimToleranceDeg),
            Codec.STRING.listOf().optionalFieldOf("control_inputs", List.of("crew_gunner_control", "crew_commander_control", "crew_any_control")).forGetter(WeaponControllerSubsystemStaticAttr::getControlInputs),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr)
    ).apply(instance, WeaponControllerSubsystemStaticAttr::new));

    public WeaponControllerSubsystemStaticAttr(
            BasicAttr basicAttr,
            FireMode defaultFireMode,
            float rippleInterval,
            float aimToleranceDeg,
            List<String> controlInputs,
            BasicSoundAttr sounds) {
        super(basicAttr, sounds);
        this.defaultFireMode = defaultFireMode;
        this.rippleInterval = rippleInterval;
        this.aimToleranceDeg = aimToleranceDeg;
        this.controlInputs = controlInputs;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

}
