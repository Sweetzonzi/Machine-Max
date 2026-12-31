package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import lombok.Getter;

import java.util.List;
import java.util.Optional;
import com.mojang.serialization.DataResult;

/** 共轴输入分动箱。扭矩容量按折算后的输入轴计，单位 N·m。 */
public final class TransmissionSubsystemStaticAttr extends BasicSubsystemStaticAttr {
    public enum Mode { OPEN, LIMITED_SLIP, RIGID }
    public final Mode mode;
    public final double limitedSlipTorque, lockTorque;
    public final boolean lockable;
    public final List<String> controlInputs;

    private static final Codec<Mode> MODE = Codec.STRING.comapFlatMap(name -> switch (name) {
        case "open" -> DataResult.success(Mode.OPEN);
        case "limited_slip" -> DataResult.success(Mode.LIMITED_SLIP);
        case "rigid" -> DataResult.success(Mode.RIGID);
        default -> DataResult.error(() -> "Unknown transmission mode " + name);
    }, mode -> mode.name().toLowerCase(java.util.Locale.ROOT));

    private static final Codec<Double> TORQUE = Codec.doubleRange(Double.MIN_VALUE, Double.MAX_VALUE);

    /** 加载线程拒绝不具备明确容量语义的字段。
     * @param field 字段名
     * @return 只允许缺省的字段
     */
    private static MapCodec<Optional<com.mojang.serialization.Dynamic<?>>> reject(String field) {
        return Codec.PASSTHROUGH.validate(v -> DataResult.error(() ->
                field + ": select mode open, limited_slip or rigid")).optionalFieldOf(field);
    }

    public static final MapCodec<TransmissionSubsystemStaticAttr> CODEC =
            RecordCodecBuilder.<TransmissionSubsystemStaticAttr>mapCodec(i -> i.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            BasicParticleAttr.FIELD.forGetter(BasicSubsystemStaticAttr::getParticleAttr),
            MODE.optionalFieldOf("mode", Mode.OPEN).forGetter(a -> a.mode),
            TORQUE.optionalFieldOf("limited_slip_torque").forGetter(a -> a.limitedSlipTorque == 0
                    ? Optional.empty() : Optional.of(a.limitedSlipTorque)),
            Codec.BOOL.optionalFieldOf("lockable", false).forGetter(a -> a.lockable),
            TORQUE.optionalFieldOf("lock_torque").forGetter(a -> a.lockable ? Optional.of(a.lockTorque) : Optional.empty()),
            SignalPins.PLAIN.listOf().optionalFieldOf("control_inputs", List.of("car_control")).forGetter(a -> a.controlInputs),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr),
            reject("diff_lock").forGetter(a -> Optional.empty()),
            reject("diff_lock_sensitivity").forGetter(a -> Optional.empty()),
            reject("auto_diff_lock_threshold").forGetter(a -> Optional.empty())
    ).apply(i, (basic, particles, mode, lsd, enabled, lock, inputs, sounds, x, y, z) ->
            new TransmissionSubsystemStaticAttr(basic, particles, mode, lsd.orElse(0d), enabled,
                    lock.orElse(enabled ? 10000d : 0d), inputs, sounds))).validate(a -> {
        if ((a.mode == Mode.LIMITED_SLIP) != (a.limitedSlipTorque > 0))
            return DataResult.error(() -> "limited_slip_torque required exclusively for limited_slip");
        if (a.lockable ? a.mode == Mode.RIGID || a.lockTorque < a.limitedSlipTorque : a.lockTorque != 0)
            return DataResult.error(() -> "Invalid mode, lockable or lock_torque");
        return DataResult.success(a);
    });

    private TransmissionSubsystemStaticAttr(BasicAttr basic, BasicParticleAttr particles, Mode mode,
            double lsd, boolean enabled, double lock, List<String> inputs, BasicSoundAttr sounds) {
        super(basic, sounds, particles);
        this.mode = mode;
        limitedSlipTorque = lsd;
        lockable = enabled;
        lockTorque = lock;
        controlInputs = inputs;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() { return CODEC; }
}
