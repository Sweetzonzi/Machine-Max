package io.github.sweetzonzi.machine_max.common.mech.vehicle.data;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import net.minecraft.util.RandomSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 结构车位声明的磨损抽样区间：耐久与侵蚀各一条可选区间。
 *
 * <p>两条区间互相独立，省掉的那一条表示"该轴保持模板值"，因此只写 {@code durability}
 * 表达"破但不算旧"，只写 {@code staleness} 表达"旧但机械完好"。两条都省掉是非法配置，
 * 由 {@link #CODEC} 拒绝——写了 {@code wear} 却什么都不改没有意义，而它会让作者误以为
 * 某个拼错的键生效了。</p>
 *
 * <p>区间端点是绝对值而非相对模板的倍率：写了区间的那条轴由抽样结果决定，模板里的对应
 * 数值不参与计算。这与 {@code VehicleData} 里所有耐久、陈旧度字段都以比例持久化的口径一致，
 * 因此内容包调整耐久上限不会让同一份结构配置抽到不同的相对状态。</p>
 *
 * <p>本类只描述区间与抽样，不持有世界、不读写模板。真正的字段写入见
 * {@link VehicleData#withWear(net.minecraft.world.level.Level, WearSpec, RandomSource)}。</p>
 *
 * @param durability 耐久区间；空表示该轴保持模板值
 * @param staleness  侵蚀（陈旧度）区间；空表示该轴保持模板值
 */
public record WearSpec(Optional<Range> durability, Optional<Range> staleness) {
    /** {@code wear.durability} 的键名，抽样与编解码共用同一份字面量。 */
    public static final String KEY_DURABILITY = "durability";
    /** {@code wear.staleness} 的键名。 */
    public static final String KEY_STALENESS = "staleness";

    /**
     * 件级抖动幅度：同一辆车的各零件在车辆级抽样值附近最多偏移这么多。
     *
     * <p>固定在代码里，不开放配置。抖动只让同车的零件不呈现完全一致的数值，取值始终被
     * 夹回作者给的区间内，因此它不会改变"作者声明的范围就是全部约束"这条前提。</p>
     */
    public static final float PART_JITTER = 0.1f;

    /**
     * 单条抽样区间，端点都在 {@code [0, 1]} 内且下限不大于上限。
     *
     * @param min 区间下限，含
     * @param max 区间上限，含
     */
    public record Range(float min, float max) {
        /** 区间的 JSON / NBT 形态：恰好两个数值的数组 {@code [min, max]}。 */
        public static final Codec<Range> CODEC = Codec.FLOAT.listOf().comapFlatMap(values -> {
            if (values.size() != 2) {
                return DataResult.error(() -> "区间必须恰好包含两个数值（下限与上限），实际为 " + values.size() + " 个");
            }
            float min = values.get(0);
            float max = values.get(1);
            if (!Float.isFinite(min) || !Float.isFinite(max)) {
                return DataResult.error(() -> "区间端点必须为有限数值，实际为 " + min + " 与 " + max);
            }
            if (min < 0f || max > 1f) {
                return DataResult.error(() -> "区间端点必须落在 [0, 1]，实际为 " + min + " 与 " + max);
            }
            if (min > max) {
                return DataResult.error(() -> "区间下限 " + min + " 不能大于上限 " + max);
            }
            return DataResult.success(new Range(min, max));
        }, range -> List.of(range.min(), range.max()));

        /**
         * 车辆级抽样：在区间内均匀取一个值。
         *
         * <p>无论区间是否退化成一个点都恰好消耗一个随机数，抽样序列因此只取决于区间的条数，
         * 不取决于区间的具体取值。</p>
         *
         * @param random 抽样源
         * @return 落在 {@code [min, max]} 内的数值
         */
        public float sample(RandomSource random) {
            return min + random.nextFloat() * (max - min);
        }

        /**
         * 件级抖动：以车辆级抽样值为中心偏移，再夹回本区间。
         *
         * @param base   车辆级抽样值，可落在区间外（夹取后仍然合法）
         * @param random 抽样源
         * @return 落在 {@code [min, max]} 内的数值
         */
        public float jitter(float base, RandomSource random) {
            float offset = (random.nextFloat() * 2f - 1f) * PART_JITTER;
            return Math.clamp(base + offset, min, max);
        }
    }

    private static final Codec<Map<String, Range>> RANGE_MAP_CODEC = Codec.unboundedMap(Codec.STRING, Range.CODEC);

    /**
     * 结构车位 {@code wear} 段的编解码。
     *
     * <p>解码期拒绝：非有限端点、越界、下限大于上限、区间不是恰好两项、空对象、未知键。
     * 空对象与未知键在这里拦，是因为两种拼写错误都表现为"配置写了但没生效"，而结构 JSON
     * 不在 {@code checkContent} 的扫描范围内，进游戏后没有第二条提示路径。</p>
     */
    public static final Codec<WearSpec> CODEC = RANGE_MAP_CODEC.flatXmap(WearSpec::fromMap, WearSpec::toMap);

    /**
     * 解码期校验入口：只接受 {@code durability} 与 {@code staleness} 两个键，且至少一个。
     *
     * @param map 已解码的键值对
     * @return 校验通过的规格；键非法或为空时返回错误
     */
    private static DataResult<WearSpec> fromMap(Map<String, Range> map) {
        if (map.isEmpty()) {
            return DataResult.error(() -> "wear 不能为空对象，至少给出 " + KEY_DURABILITY + " 或 " + KEY_STALENESS + " 之一");
        }
        for (String key : map.keySet()) {
            if (!KEY_DURABILITY.equals(key) && !KEY_STALENESS.equals(key)) {
                return DataResult.error(() -> "wear 含未知键 " + key + "，只接受 " + KEY_DURABILITY + " 与 " + KEY_STALENESS);
            }
        }
        return DataResult.success(new WearSpec(
                Optional.ofNullable(map.get(KEY_DURABILITY)),
                Optional.ofNullable(map.get(KEY_STALENESS))));
    }

    /**
     * 编码入口：只写出已声明的轴，保持 {@code durability} 在 {@code staleness} 之前的稳定顺序。
     *
     * @param spec 待编码规格
     * @return 键值对；两条轴都为空时返回错误（这样的规格解码不回来）
     */
    private static DataResult<Map<String, Range>> toMap(WearSpec spec) {
        Map<String, Range> map = new LinkedHashMap<>(2);
        spec.durability().ifPresent(range -> map.put(KEY_DURABILITY, range));
        spec.staleness().ifPresent(range -> map.put(KEY_STALENESS, range));
        if (map.isEmpty()) {
            return DataResult.error(() -> "wear 不能为空对象，至少给出 " + KEY_DURABILITY + " 或 " + KEY_STALENESS + " 之一");
        }
        return DataResult.success(map);
    }
}
