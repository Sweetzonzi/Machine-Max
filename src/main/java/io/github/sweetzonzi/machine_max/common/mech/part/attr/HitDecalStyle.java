package io.github.sweetzonzi.machine_max.common.mech.part.attr;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapDecoder;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 材料的一种命中结果对应的静态贴花。内容加载时解析，物理线程只查询留痕资格，客户端在首次投影时采样尺寸。
 * 纹理使用包含命名空间的 PNG 路径，染色按 Spark 的 0xRRGGBBAA 排列。
 */
public record HitDecalStyle(boolean enabled, Optional<ResourceLocation> texture, Optional<ResourceLocation> largeTexture,
                            double largeAt, double scale, double stretch, int tintRgba) {
    public static final HitDecalStyle DEFAULT = new HitDecalStyle(true, Optional.empty(), Optional.empty(), .25, 1, 1, -1);
    private static final double MAX_EXTENT = 1.25;
    private static final ResourceLocation SMALL_HOLE = builtin("penetration_8");
    private static final ResourceLocation LARGE_HOLE = builtin("penetration_16");
    private static final ResourceLocation SMALL_SCUFF = builtin("impact_8");
    private static final ResourceLocation LARGE_SCUFF = builtin("impact_16");

    private static final Codec<PenetrationResult> RESULT = Codec.STRING.comapFlatMap(name -> switch (name) {
        case "penetrated" -> DataResult.success(PenetrationResult.PENETRATED);
        case "blocked" -> DataResult.success(PenetrationResult.BLOCKED);
        case "ricochet" -> DataResult.success(PenetrationResult.RICOCHET);
        default -> DataResult.error(() -> "Unknown hit_decals result: " + name);
    }, result -> result.name().toLowerCase(Locale.ROOT));
    private static final Codec<ResourceLocation> TEXTURE = Codec.STRING.comapFlatMap(name -> {
        ResourceLocation id = ResourceLocation.tryParse(name);
        if (id != null && name.indexOf(':') > 0 && id.getPath().startsWith("textures/")
                && name.endsWith(".png") && !name.endsWith("/.png") && !name.contains("//")
                && !name.contains("/../") && !name.contains("/./")) return DataResult.success(id);
        return DataResult.error(() -> "Expected namespace:textures/...png for hit_decals, got " + name);
    }, ResourceLocation::toString);
    private static final Codec<Double> POSITIVE = Codec.DOUBLE.validate(value ->
            value > 0 && Double.isFinite(value) ? DataResult.success(value)
                    : DataResult.error(() -> "Expected a positive finite decal size"));
    private static final Codec<Integer> CHANNEL = Codec.DOUBLE.comapFlatMap(value ->
            value >= 0 && value <= 255 && value == Math.rint(value) ? DataResult.success(value.intValue())
                    : DataResult.error(() -> "tint channels must be integers in [0, 255]"), Integer::doubleValue);
    private static final Codec<Integer> TINT = CHANNEL.listOf(4, 4).xmap(
            c -> c.get(0) << 24 | c.get(1) << 16 | c.get(2) << 8 | c.get(3),
            c -> List.of(c >>> 24, c >>> 16 & 255, c >>> 8 & 255, c & 255));
    private static final MapCodec<HitDecalStyle> RULE = RecordCodecBuilder.mapCodec(i -> i.group(
            Codec.BOOL.optionalFieldOf("enabled", true).forGetter(HitDecalStyle::enabled),
            TEXTURE.optionalFieldOf("texture").forGetter(HitDecalStyle::texture),
            TEXTURE.optionalFieldOf("large_texture").forGetter(HitDecalStyle::largeTexture),
            POSITIVE.validate(v -> v <= MAX_EXTENT ? DataResult.success(v)
                    : DataResult.error(() -> "large_at exceeds maximum decal width"))
                    .optionalFieldOf("large_at", .25).forGetter(HitDecalStyle::largeAt),
            POSITIVE.optionalFieldOf("scale", 1.0).forGetter(HitDecalStyle::scale),
            Codec.DOUBLE.validate(v -> v >= 0 && Double.isFinite(v) ? DataResult.success(v)
                    : DataResult.error(() -> "stretch must be finite and nonnegative"))
                    .optionalFieldOf("stretch", 1.0).forGetter(HitDecalStyle::stretch),
            TINT.optionalFieldOf("tint", -1).forGetter(HitDecalStyle::tintRgba)
    ).apply(i, HitDecalStyle::new));
    private static final String KEY = "hit_decals";
    private static final Set<String> FIELDS = RULE.keys(JsonOps.INSTANCE)
            .map(JsonElement::getAsString).collect(Collectors.toUnmodifiableSet());
    private static final MapCodec<Map<PenetrationResult, HitDecalStyle>> RULES =
            Codec.unboundedMap(RESULT, RULE.codec()).optionalFieldOf(KEY, Map.of());

    // JsonOps 按名读取时把显式 null 当成缺省，RecordCodecBuilder 会忽略拼错的字段。
    // 先检查作者提供的原始键值，避免一处笔误让整条规则悄悄采用金属图案。
    static final MapCodec<Map<PenetrationResult, HitDecalStyle>> FIELD = MapCodec.of(RULES, new MapDecoder.Implementation<>() {
        /**
         * 内容加载时检查弹痕规则的字段名及空值，数值范围和结果枚举交给对应的 Codec。
         *
         * @param ops 当前数据格式的读写操作
         * @param input 材料或命中箱的视觉配置
         * @param <T> 当前数据格式的值类型
         * @return 按穿甲结果分组的规则，省略时为空表，非法字段报告所在路径
         */
        @Override
        public <T> DataResult<Map<PenetrationResult, HitDecalStyle>> decode(DynamicOps<T> ops, MapLike<T> input) {
            T raw = input.get(KEY);
            if (raw == null && input.entries().anyMatch(e -> ops.createString(KEY).equals(e.getFirst()))) {
                return DataResult.error(() -> KEY + " cannot be null");
            }
            if (raw instanceof JsonObject rules) {
                for (var entry : rules.entrySet()) {
                    if (!(entry.getValue() instanceof JsonObject rule)) continue;
                    for (var field : rule.entrySet()) {
                        if (!FIELDS.contains(field.getKey()) || field.getValue().isJsonNull()) {
                            return DataResult.error(() -> "Invalid field or null value at " + KEY + "."
                                    + entry.getKey() + "." + field.getKey());
                        }
                    }
                }
            }
            return RULES.decode(ops, input);
        }

        /**
         * 内容编解码时提供本组的顶层键，保持读写两侧的字段集一致。
         *
         * @param ops 当前数据格式的读写操作
         * @param <T> 当前数据格式的值类型
         * @return 弹痕规则的字段键流
         */
        @Override
        public <T> Stream<T> keys(DynamicOps<T> ops) {
            return RULES.keys(ops);
        }
    });

    /**
     * 类加载时建立缺省纹理引用，兼容没有碰撞箱身份的存档。
     *
     * @param name 内置图案的文件名，不含扩展名
     * @return MM 内容包中的完整 PNG 标识
     */
    private static ResourceLocation builtin(String name) {
        return ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "textures/decals/" + name + ".png");
    }

    /**
     * 物理线程与客户端共享的留痕条件，透明度为零的图案不占用部件名额。
     *
     * @return 样式已启用且染色有不透明分量时为真
     */
    public boolean visible() {
        return enabled && (tintRgba & 255) != 0;
    }

    /**
     * 客户端对口径基准短边应用材料倍率。投影范围限制在 1/1024 到 1.25 格内。
     *
     * @param caliberMm 投射物直径，单位为毫米，有限正数
     * @return 贴花短边，单位为方块
     */
    public double width(float caliberMm) {
        return Math.clamp(Math.clamp(caliberMm * .004, .09, .52) * scale, 1.0 / 1024, MAX_EXTENT);
    }

    /**
     * 客户端沿表面切向拉长图案。stretch 只缩放超出短边的部分，零表示保持方形。
     *
     * @param result 本次穿甲判定
     * @param width 已应用材料倍率的短边，单位为方块
     * @param tilt 入射方向在接收面内的投影长度，范围为 0 到 1
     * @return 投影长边，单位为方块，最大 1.25
     */
    public double height(PenetrationResult result, double width, double tilt) {
        double elongation = result == PenetrationResult.RICOCHET ? 1.2 + 1.6 * tilt : 1.2 * tilt * tilt;
        return Math.min(MAX_EXTENT, width * (1 + elongation * stretch));
    }

    /**
     * 客户端按实际投影短边分档。只配一张主纹理时两档共用，缺少主纹理时使用内置金属图案。
     *
     * @param result 本次穿甲判定
     * @param width 已应用材料倍率的短边，单位为方块
     * @return 纹理的资源路径
     */
    public ResourceLocation textureFor(PenetrationResult result, double width) {
        boolean large = width >= largeAt;
        if (large && largeTexture.isPresent()) return largeTexture.get();
        if (texture.isPresent()) return texture.get();
        if (result == PenetrationResult.PENETRATED) return large ? LARGE_HOLE : SMALL_HOLE;
        return large ? LARGE_SCUFF : SMALL_SCUFF;
    }
}
