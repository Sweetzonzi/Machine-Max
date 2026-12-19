package io.github.sweetzonzi.machine_max.common.mech.trajectory;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.stream.Stream;

/**
 * 武器控制器型号中的 {@code fire_control}。内容包加载时构造，主线程和物理线程只读。
 *
 * @param predictImpact 是否提供首次接触预测
 * @param predictLead 是否在持锁且速度有效时预测同深度点
 * @param compensateDrop 是否按待发弹的重力自动补偿下坠
 * @param compensateTargetMotion 是否自动补偿目标运动
 * @param compensatePlatformMotion 是否自动补偿平台运动
 * @param maxRange 从炮口量起的共用距离上限，单位为格，必须为有限正数
 */
public record FireControlConfig(
        boolean predictImpact, boolean predictLead,
        boolean compensateDrop, boolean compensateTargetMotion, boolean compensatePlatformMotion,
        double maxRange
) {
    public static final FireControlConfig DISABLED = new FireControlConfig(false, false, false, false, false, 1000);

    /**
     * 客户端主线程据此决定是否准备场景查询。
     *
     * @return 预计落点和持锁提前量至少启用一项时为 true
     */
    public boolean predicts() { return predictImpact || predictLead; }

    /**
     * 主线程和物理线程据此决定是否需要自动修正的采样与解算。
     *
     * @return 三项自动补偿至少启用一项时为 true
     */
    public boolean compensates() { return compensateDrop || compensateTargetMotion || compensatePlatformMotion; }

    /**
     * 主线程据此决定是否为控制器创建火控状态。距离上限自身不启动火控。
     *
     * @return 预测或补偿至少启用一项时为 true
     */
    public boolean enabled() { return predicts() || compensates(); }

    private static final Codec<Double> RANGE = Codec.DOUBLE.validate(value ->
            Double.isFinite(value) && value > 0 ? DataResult.success(value)
                    : DataResult.error(() -> "fire_control.max_range 必须是有限正数"));
    private static final MapCodec<FireControlConfig> FIELDS = RecordCodecBuilder.mapCodec(i -> i.group(
            Codec.BOOL.optionalFieldOf("predict_impact", false).forGetter(FireControlConfig::predictImpact),
            Codec.BOOL.optionalFieldOf("predict_lead", false).forGetter(FireControlConfig::predictLead),
            Codec.BOOL.optionalFieldOf("compensate_drop", false).forGetter(FireControlConfig::compensateDrop),
            Codec.BOOL.optionalFieldOf("compensate_target_motion", false).forGetter(FireControlConfig::compensateTargetMotion),
            Codec.BOOL.optionalFieldOf("compensate_platform_motion", false).forGetter(FireControlConfig::compensatePlatformMotion),
            RANGE.optionalFieldOf("max_range", DISABLED.maxRange).forGetter(FireControlConfig::maxRange)
    ).apply(i, FireControlConfig::new));

    /**
     * 可选的型号字段。JsonOps 的按名读取会吞掉显式 null，数值也能被读成布尔值，
     * 因此在原始条目上检查字段。
     */
    public static final MapCodec<FireControlConfig> FIELD = new MapCodec<>() {
        /**
         * 内容包加载时校验字段名和 JSON 类型，再解码各项能力。与主线程和物理线程状态无关。
         *
         * @param <T> 序列化值类型
         * @param ops 输入格式操作集
         * @param input 武器控制器的静态型号对象
         * @return 省略字段时返回禁用配置，非法值返回含字段路径的错误
         */
        @Override
        public <T> DataResult<FireControlConfig> decode(DynamicOps<T> ops, MapLike<T> input) {
            T key = ops.createString("fire_control");
            T raw = input.get(key);
            if (raw == null) {
                if (input.entries().anyMatch(entry -> key.equals(entry.getFirst()))) {
                    return DataResult.error(() -> "fire_control 不能为 null");
                }
                return DataResult.success(DISABLED);
            }
            MapLike<T> fields = ops.getMap(raw).result().orElse(null);
            if (fields == null) return DataResult.error(() -> "fire_control 必须是对象");
            for (var entry : fields.entries().toList()) {
                String name = ops.getStringValue(entry.getFirst()).result().orElse("");
                if (FIELDS.keys(ops).noneMatch(entry.getFirst()::equals)) {
                    return DataResult.error(() -> "fire_control." + name + " 是未知字段");
                }
                T value = entry.getSecond();
                if (value == null || value.equals(ops.empty())) {
                    return DataResult.error(() -> "fire_control." + name + " 不能为 null");
                }
                if (value instanceof JsonElement json) {
                    boolean range = name.equals("max_range");
                    if (!(json instanceof JsonPrimitive p) || !(range ? p.isNumber() : p.isBoolean())) {
                        return DataResult.error(() -> "fire_control." + name + (range ? " 必须是数值" : " 必须是布尔值"));
                    }
                }
            }
            return FIELDS.decode(ops, fields);
        }

        /**
         * 将火控配置写入型号。纯序列化操作，无运行线程限制。
         *
         * @param <T> 序列化值类型
         * @param value 待编码的火控配置
         * @param ops 输出格式操作集
         * @param prefix 型号的字段构建器
         * @return 写入火控字段的构建器，缺省配置直接返回传入的构建器
         */
        @Override
        public <T> RecordBuilder<T> encode(FireControlConfig value, DynamicOps<T> ops, RecordBuilder<T> prefix) {
            if (DISABLED.equals(value)) return prefix;
            return prefix.add("fire_control", FIELDS.codec().encodeStart(ops, value));
        }

        /**
         * 给出此编解码器占用的型号字段，无运行线程限制。
         *
         * @param <T> 序列化值类型
         * @param ops 序列化格式操作集
         * @return 仅含 {@code fire_control} 的字段名流
         */
        @Override
        public <T> Stream<T> keys(DynamicOps<T> ops) {
            return Stream.of(ops.createString("fire_control"));
        }
    };
}
