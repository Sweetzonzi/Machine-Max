package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetAcquisition;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;

/**
 * 视点对目标的获取能力配置，属于内容包型号的静态属性。
 *
 * <p>发现、识别与锁定是三个独立能力：{@code search_range} 必填；{@code identify_range}
 * 与 {@code lock_range} 缺省分别表示永不识别、不能锁定。识别与锁定都必须以发现为前提，
 * 因此两条上限都不得超过 {@code search_range}，两者彼此没有大小关系。字段关闭能力只靠
 * 缺省表达，不使用 {@code 0} 作哨兵。</p>
 *
 * <p>三个距离均以本观察者自己的参考目标（视觉系数为 {@code 1}）、白天且达到各自标定倍率为准，
 * 单位为格。实际获取距离会按目标视觉尺寸、倍率与照明继续缩放；本对象只保存型号标定值。</p>
 *
 * <p>参考投影面积属于观察者而不是目标：同一目标在不同参考面积下得到不同的视觉系数和有效距离。
 * 字段缺省为 {@link TargetAcquisition#DEFAULT_REFERENCE_SILHOUETTE_AREA} 格²，存在时必须有限且大于 0。</p>
 *
 * @param searchRange              发现距离上限，必须有限且大于 {@code 0}
 * @param identifyRange            识别距离上限；可为 {@code null} 表示没有识别能力。存在时必须在
 *                                 {@code (0, search_range]} 内
 * @param lockRange                锁定获取距离上限；可为 {@code null} 表示没有锁定能力。存在时必须在
 *                                 {@code (0, search_range]} 内
 * @param nightVision              低光补偿比例，有限且位于 {@code [0, 1]}；{@code 1} 完全抵消可见光暗度惩罚
 * @param referenceSilhouetteArea  本观察者距离标定所用的参考投影面积，单位格²，有限且大于 {@code 0}
 */
public record ViewpointTargeting(
        float searchRange,
        @Nullable Float identifyRange,
        @Nullable Float lockRange,
        float nightVision,
        float referenceSilhouetteArea
) {
    private static final double NIGHT_VISION_MIN = 0.0;
    private static final double NIGHT_VISION_MAX = 1.0;

    private static final Codec<Float> DISTANCE_CODEC = rangeCodec("search_range");
    private static final Codec<Float> IDENTIFY_CODEC = rangeCodec("identify_range");
    private static final Codec<Float> LOCK_CODEC = rangeCodec("lock_range");
    private static final Codec<Float> REFERENCE_AREA_CODEC = Codec.FLOAT.validate(value ->
            Float.isFinite(value) && value > 0.0f
                    ? DataResult.success(value)
                    : DataResult.error(() -> "targeting.reference_silhouette_area 必须是有限正数，实际为 " + value));
    private static final Codec<Float> NIGHT_VISION_CODEC = Codec.FLOAT.validate(value ->
            Float.isFinite(value) && value >= NIGHT_VISION_MIN && value <= NIGHT_VISION_MAX
                    ? DataResult.success(value)
                    : DataResult.error(() -> "targeting.night_vision 必须是 [" + NIGHT_VISION_MIN + ", "
                    + NIGHT_VISION_MAX + "] 内的有限数，实际为 " + value));

    /**
     * 解码用的原始字段集合，保留可选能力缺省与字段级校验结果，不承担跨字段语义。
     */
    private record Raw(
            float searchRange,
            Optional<Float> identifyRange,
            Optional<Float> lockRange,
            float nightVision,
            float referenceSilhouetteArea
    ) {
    }

    private static final Codec<Raw> RAW_CODEC = RecordCodecBuilder.create(instance -> instance.group(
            DISTANCE_CODEC.fieldOf("search_range").forGetter(Raw::searchRange),
            IDENTIFY_CODEC.optionalFieldOf("identify_range").forGetter(Raw::identifyRange),
            LOCK_CODEC.optionalFieldOf("lock_range").forGetter(Raw::lockRange),
            NIGHT_VISION_CODEC.optionalFieldOf("night_vision", 0.0f).forGetter(Raw::nightVision),
            REFERENCE_AREA_CODEC.optionalFieldOf("reference_silhouette_area",
                    (float) TargetAcquisition.DEFAULT_REFERENCE_SILHOUETTE_AREA)
                    .forGetter(Raw::referenceSilhouetteArea)
    ).apply(instance, Raw::new));

    /**
     * 配置编解码器；解码失败会指出具体字段，跨字段上限在构造前以错误结果返回。
     */
    public static final Codec<ViewpointTargeting> CODEC = RAW_CODEC.flatXmap(
            ViewpointTargeting::fromRaw,
            target -> DataResult.success(new Raw(
                    target.searchRange,
                    Optional.ofNullable(target.identifyRange),
                    Optional.ofNullable(target.lockRange),
                    target.nightVision,
                    target.referenceSilhouetteArea
            ))
    );

    /**
     * 未指定参考投影面积时使用公共缺省值的便捷构造。
     *
     * @param searchRange   发现距离上限，必须有限且大于 {@code 0}
     * @param identifyRange 识别距离上限；可为 {@code null}
     * @param lockRange     锁定距离上限；可为 {@code null}
     * @param nightVision   低光补偿比例，位于 {@code [0, 1]}
     */
    public ViewpointTargeting(float searchRange, @Nullable Float identifyRange,
                              @Nullable Float lockRange, float nightVision) {
        this(searchRange, identifyRange, lockRange, nightVision,
                (float) TargetAcquisition.DEFAULT_REFERENCE_SILHOUETTE_AREA);
    }

    /**
     * 校验并建立不可变的视点目标获取能力配置。
     *
     * @throws IllegalArgumentException 任一字段非有限、越界，或识别／锁定距离超过发现距离时抛出
     */
    public ViewpointTargeting {
        requirePositiveFinite("targeting.search_range", searchRange);
        if (identifyRange != null) {
            requirePositiveFinite("targeting.identify_range", identifyRange);
            if (identifyRange > searchRange) {
                throw new IllegalArgumentException("targeting.identify_range 不得大于 search_range，实际为 "
                        + identifyRange + " > " + searchRange);
            }
        }
        if (lockRange != null) {
            requirePositiveFinite("targeting.lock_range", lockRange);
            if (lockRange > searchRange) {
                throw new IllegalArgumentException("targeting.lock_range 不得大于 search_range，实际为 "
                        + lockRange + " > " + searchRange);
            }
        }
        if (!Float.isFinite(nightVision) || nightVision < NIGHT_VISION_MIN || nightVision > NIGHT_VISION_MAX) {
            throw new IllegalArgumentException("targeting.night_vision 必须是 [0, 1] 内的有限数，实际为 "
                    + nightVision);
        }
        requirePositiveFinite("targeting.reference_silhouette_area", referenceSilhouetteArea);
    }

    /**
     * 本型号是否能识别目标。
     *
     * @return {@code identify_range} 存在时为 {@code true}
     */
    public boolean canIdentify() {
        return identifyRange != null;
    }

    /**
     * 本型号是否能获取锁定。
     *
     * @return {@code lock_range} 存在时为 {@code true}
     */
    public boolean canLock() {
        return lockRange != null;
    }

    private static Codec<Float> rangeCodec(String field) {
        return Codec.FLOAT.validate(value -> Float.isFinite(value) && value > 0.0f
                ? DataResult.success(value)
                : DataResult.error(() -> "targeting." + field + " 必须是有限正数，实际为 " + value));
    }

    private static void requirePositiveFinite(String name, float value) {
        if (!Float.isFinite(value) || value <= 0.0f) {
            throw new IllegalArgumentException(name + " 必须是有限正数，实际为 " + value);
        }
    }

    private static DataResult<ViewpointTargeting> fromRaw(Raw raw) {
        Float identify = raw.identifyRange.orElse(null);
        Float lock = raw.lockRange.orElse(null);
        if (identify != null && identify > raw.searchRange) {
            return DataResult.error(() -> "targeting.identify_range 不得大于 search_range，实际为 "
                    + identify + " > " + raw.searchRange);
        }
        if (lock != null && lock > raw.searchRange) {
            return DataResult.error(() -> "targeting.lock_range 不得大于 search_range，实际为 "
                    + lock + " > " + raw.searchRange);
        }
        try {
            return DataResult.success(new ViewpointTargeting(raw.searchRange, identify, lock,
                    raw.nightVision, raw.referenceSilhouetteArea));
        } catch (IllegalArgumentException invalid) {
            return DataResult.error(invalid::getMessage);
        }
    }
}
