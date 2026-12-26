package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.List;

/**
 * 逻辑管的整发冲击，内容加载时解码，主线程在成功扣弹时取样。
 * 两轴幅度单位为度/秒，水平偏向以右为正。首发和持续值之间按连射进度插值。
 */
public record LauncherRecoilAttr(Strength vertical, Strength horizontal, float horizontalBias,
                                 int meanShotsPerDirection, RandomAmount randomAmount, int shotsToFull) {
    public record Strength(float first, float sustained) {
        private static final Strength ZERO = new Strength(0, 0);
        private static final Codec<Float> SPEED = Codec.floatRange(0, Float.MAX_VALUE);
        private static final Codec<Strength> CODEC = Codec.either(SPEED, SPEED.listOf(2, 2)).xmap(
                value -> value.map(v -> new Strength(v, v), pair -> new Strength(pair.get(0), pair.get(1))),
                v -> v.first == v.sustained ? Either.left(v.first) : Either.right(List.of(v.first, v.sustained)));

        /** 进度 0 为首发，1 为持续射击。 */
        public double at(double progress) {
            return first * (1 - progress) + sustained * progress;
        }
    }

    public record RandomAmount(float horizontal, float vertical) {
        private static final Codec<RandomAmount> CODEC = Codec.floatRange(0, 1).listOf(2, 2).xmap(
                pair -> new RandomAmount(pair.get(0), pair.get(1)), v -> List.of(v.horizontal, v.vertical));
    }

    // JsonOps 读取 int 会截断小数，先按数值验证再转换。
    private static final Codec<Integer> SHOTS = Codec.of(Codec.INT,
            Codec.doubleRange(2, Integer.MAX_VALUE).flatMap(n -> n == Math.rint(n)
                    ? DataResult.success(n.intValue()) : DataResult.error(() -> "发数必须为整数")));

    public static final Codec<LauncherRecoilAttr> CODEC = RecordCodecBuilder.create(i -> i.group(
            Strength.CODEC.optionalFieldOf("vertical", Strength.ZERO).forGetter(LauncherRecoilAttr::vertical),
            Strength.CODEC.optionalFieldOf("horizontal", Strength.ZERO).forGetter(LauncherRecoilAttr::horizontal),
            Codec.floatRange(-1, 1).optionalFieldOf("horizontal_bias", 0f).forGetter(LauncherRecoilAttr::horizontalBias),
            SHOTS.optionalFieldOf("mean_shots_per_direction", 2).forGetter(LauncherRecoilAttr::meanShotsPerDirection),
            RandomAmount.CODEC.optionalFieldOf("random_amount", new RandomAmount(1, .1f)).forGetter(LauncherRecoilAttr::randomAmount),
            SHOTS.optionalFieldOf("shots_to_full", 6).forGetter(LauncherRecoilAttr::shotsToFull)
    ).apply(i, LauncherRecoilAttr::new));
}
