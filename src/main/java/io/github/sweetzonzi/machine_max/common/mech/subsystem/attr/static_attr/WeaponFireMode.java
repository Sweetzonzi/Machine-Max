package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.FirePhase;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr.FireMode;

import java.util.Locale;
import java.util.Optional;

/** 站内一个射击模式。inputBuffer 用业务刻，其余间隔用秒。零发数只用于不限发数的持续扳机。 */
public record WeaponFireMode(Trigger trigger, FireMode pattern, int burstCount, float burstInterval,
                             float rippleInterval, float targetFireRate, int inputBuffer) {
    public enum Trigger { PRESS, HOLD, REPEAT }

    static <E extends Enum<E>> Codec<E> enumCodec(Class<E> type) {
        return Codec.STRING.comapFlatMap(key -> {
            try {
                return DataResult.success(Enum.valueOf(type, key.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ex) {
                return DataResult.error(() -> "Invalid " + type.getSimpleName() + ": " + key);
            }
        }, Enum::name);
    }

    private static final Codec<Integer> TICKS = Codec.DOUBLE.comapFlatMap(n ->
            n >= 0 && n <= Integer.MAX_VALUE && n == Math.rint(n)
                    ? DataResult.success(n.intValue()) : DataResult.error(() -> "Expected non-negative integer, got " + n),
            Integer::doubleValue);
    private static final Codec<Float> SECONDS = Codec.floatRange(0, Float.MAX_VALUE);
    private static final Codec<Float> RATE = Codec.FLOAT.validate(rpm -> FirePhase.intervalUFor(rpm) > 0
            ? DataResult.success(rpm) : DataResult.error(() -> "Invalid target_fire_rate: " + rpm));

    public static final Codec<WeaponFireMode> CODEC = RecordCodecBuilder.<WeaponFireMode>create(i -> i.group(
            enumCodec(Trigger.class).optionalFieldOf("trigger_mode", Trigger.HOLD).forGetter(WeaponFireMode::trigger),
            enumCodec(FireMode.class).optionalFieldOf("fire_pattern", FireMode.SALVO).forGetter(WeaponFireMode::pattern),
            TICKS.validate(n -> n > 0 ? DataResult.success(n) : DataResult.error(() -> "burst_count must be positive"))
                    .optionalFieldOf("burst_count").forGetter(m -> m.burstCount == 0 ? Optional.empty() : Optional.of(m.burstCount)),
            SECONDS.optionalFieldOf("burst_interval").forGetter(m -> m.trigger == Trigger.REPEAT
                    ? Optional.of(m.burstInterval) : Optional.empty()),
            SECONDS.optionalFieldOf("ripple_interval").forGetter(m -> m.pattern == FireMode.RIPPLE
                    ? Optional.of(m.rippleInterval) : Optional.empty()),
            RATE.optionalFieldOf("target_fire_rate", 0f).forGetter(WeaponFireMode::targetFireRate),
            TICKS.optionalFieldOf("input_buffer", 0).forGetter(WeaponFireMode::inputBuffer)
    ).apply(i, (trigger, pattern, count, pause, ripple, rate, buffer) -> new WeaponFireMode(trigger, pattern,
            count.orElse(trigger == Trigger.HOLD ? 0 : 1),
            pause.orElse(trigger == Trigger.REPEAT ? 0f : -1f),
            ripple.orElse(pattern == FireMode.RIPPLE ? .1f : -1f), rate, buffer)))
            .validate(m -> {
                if (m.trigger != Trigger.REPEAT && m.burstInterval >= 0)
                    return DataResult.error(() -> "burst_interval requires REPEAT");
                if (m.pattern != FireMode.RIPPLE && m.rippleInterval >= 0)
                    return DataResult.error(() -> "ripple_interval requires RIPPLE");
                return DataResult.success(m);
            });

    public static WeaponFireMode continuous(FireMode pattern, float rippleInterval) {
        return new WeaponFireMode(Trigger.HOLD, pattern, 0, -1, pattern == FireMode.RIPPLE ? rippleInterval : -1, 0, 0);
    }

    public boolean fixedRate() { return targetFireRate > 0; }
}
