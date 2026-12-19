package io.github.sweetzonzi.machine_max.common.mech.vehicle.attr;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.world.phys.Vec3;

import java.util.Map;

/**
 * 显式排水体积。键是骨骼名，条件独立于碰撞和交互。
 * 密度单位为每米每轴划分数，最少点数作用于每个直属 Cube，阻尼单位为每秒。
 */
public record BuoyancyBoxAttr(String condition, double sampleDensity, int minSamples,
                              double volumeRatio, Vec3 linearDamping) {
    public static final int MAX_POINTS = 1024;
    private static final Vec3 DEFAULT_DAMPING = new Vec3(3, 3, 3);

    /**
     * 内容加载时用单个系数构造各向同性浮力盒。
     * @param condition 独立启用条件
     * @param sampleDensity 每米每轴的采样密度
     * @param minSamples 每个立方体的点数下限
     * @param volumeRatio 有效排水体积占比
     * @param linearDamping 三轴共用的非负阻尼，单位 s⁻¹
     */
    public BuoyancyBoxAttr(String condition, double sampleDensity, int minSamples,
                           double volumeRatio, double linearDamping) {
        this(condition, sampleDensity, minSamples, volumeRatio, new Vec3(linearDamping, linearDamping, linearDamping));
    }

    // 写回时等值三轴折叠为标量，向量顺序始终是宿主刚体局部 X、Y、Z。
    private static final Codec<Vec3> DAMPING = Codec.either(Codec.DOUBLE, Vec3.CODEC)
            .xmap(value -> value.map(d -> new Vec3(d, d, d), v -> v),
                    v -> v.x == v.y && v.x == v.z ? Either.left(v.x) : Either.right(v))
            .validate(v -> v.x >= 0 && v.y >= 0 && v.z >= 0
                    && Double.isFinite(v.x) && Double.isFinite(v.y) && Double.isFinite(v.z)
                    ? DataResult.success(v) : DataResult.error(() -> "linear_damping requires finite non-negative values"));

    // DFU 的 INT 会截断小数，点数必须在转换前校验。
    private static final Codec<Integer> MIN_SAMPLES = Codec.DOUBLE.validate(n ->
            n >= 1 && n <= MAX_POINTS && n == Math.rint(n) ? DataResult.success(n)
                    : DataResult.error(() -> "min_samples must be an integer in [1, " + MAX_POINTS + "]"))
            .xmap(Double::intValue, Integer::doubleValue);
    private static final Codec<Double> DENSITY = Codec.DOUBLE.validate(d ->
            Double.isFinite(d) && d > 0 ? DataResult.success(d)
                    : DataResult.error(() -> "sample_density must be positive and finite"));
    public static final Codec<BuoyancyBoxAttr> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.STRING.optionalFieldOf("condition", "true").forGetter(BuoyancyBoxAttr::condition),
            DENSITY.optionalFieldOf("sample_density", 1d).forGetter(BuoyancyBoxAttr::sampleDensity),
            MIN_SAMPLES.optionalFieldOf("min_samples", 4).forGetter(BuoyancyBoxAttr::minSamples),
            Codec.doubleRange(0, 1).optionalFieldOf("volume_ratio", 1d).forGetter(BuoyancyBoxAttr::volumeRatio),
            DAMPING.optionalFieldOf("linear_damping", DEFAULT_DAMPING)
                    .forGetter(BuoyancyBoxAttr::linearDamping)
    ).apply(i, BuoyancyBoxAttr::new));

    public static final Codec<Map<String, BuoyancyBoxAttr>> MAP_CODEC = Codec.unboundedMap(Codec.STRING, CODEC);
}
