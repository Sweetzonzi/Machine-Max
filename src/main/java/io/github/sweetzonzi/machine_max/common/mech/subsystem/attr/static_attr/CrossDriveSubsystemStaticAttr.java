package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import lombok.Getter;

import java.util.List;

/** 行驶、转向减速比与两根输入轴的保持制动容量（N·m）。 */
public final class CrossDriveSubsystemStaticAttr extends BasicSubsystemStaticAttr {
    public final double driveRatio, steeringRatio, driveHoldTorque, steeringHoldTorque;
    public final List<String> controlInputs;

    private static final Codec<Double> RATIO = Codec.doubleRange(Double.MIN_VALUE, Double.MAX_VALUE);
    private static final Codec<Double> HOLD = Codec.doubleRange(0, Double.MAX_VALUE);

    public static final MapCodec<CrossDriveSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            BasicParticleAttr.FIELD.forGetter(BasicSubsystemStaticAttr::getParticleAttr),
            RATIO.optionalFieldOf("drive_ratio", 1d).forGetter(a -> a.driveRatio),
            RATIO.optionalFieldOf("steering_ratio", 1d).forGetter(a -> a.steeringRatio),
            HOLD.optionalFieldOf("drive_hold_torque", 0d).forGetter(a -> a.driveHoldTorque),
            HOLD.optionalFieldOf("steering_hold_torque", 0d).forGetter(a -> a.steeringHoldTorque),
            SignalPins.PLAIN.listOf().optionalFieldOf("control_inputs", List.of("cross_control")).forGetter(a -> a.controlInputs),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr)
    ).apply(i, CrossDriveSubsystemStaticAttr::new));

    private CrossDriveSubsystemStaticAttr(BasicAttr basic, BasicParticleAttr particles, double drive, double steering,
            double driveHold, double steeringHold, List<String> inputs, BasicSoundAttr sounds) {
        super(basic, sounds, particles);
        driveRatio = drive;
        steeringRatio = steering;
        driveHoldTorque = driveHold;
        steeringHoldTorque = steeringHold;
        controlInputs = inputs;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() { return CODEC; }
}
