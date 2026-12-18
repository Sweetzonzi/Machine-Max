package io.github.sweetzonzi.machine_max.common.mech.part;

import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import lombok.Getter;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import java.util.*;

/**
 * 部件静态定义的公共基础，保存图标、变体及共享耐久配置。
 *
 * <p>具体种类继承此类，在自身 Codec 中声明专属字段，并由 {@link #kindId()} 对应到
 * {@link PartKinds} 的注册项。定义对象描述型号，不持有实例进度、库存或装配体归属。</p>
 * <p>构造时复制变体映射的结构；嵌套属性不作深复制。注册名在解码后设置一次，发布后定义及
 * 嵌套属性应保持只读。运行时查找必须经过 {@link PartDefinitions}，不能直接使用装载候选。</p>
 */
@Getter
public abstract class AbstractPartType {
    /** 部件刚体未配置重力倍率时使用世界重力原值。 */
    public static final float DEFAULT_GRAVITY_FACTOR = 1.0f;

    /**
     * 重力倍率的输入约束：只接受有限浮点数，不钳制数值区间。
     * <p>0 表示失重，大于 1 放大重力；非有限值交给 Bullet 会破坏整个物理世界。</p>
     */
    public static final Codec<Float> GRAVITY_FACTOR_CODEC = Codec.FLOAT.validate(value ->
            Float.isFinite(value) ? DataResult.success(value)
                    : DataResult.error(() -> "gravity_factor must be finite: " + value));

    /**
     * 内容包提供的部件图标资源名；缺省图标是否需要回退由调用方决定。
     */
    public final ResourceLocation icon;
    /**
     * 部件刚体的世界重力倍率。
     * <p>该倍率与具体零件的状态折减相乘，只校验有限性，不钳制到 [0, 1]。
     * 0 为失重，大于 1 放大重力。</p>
     */
    public final float gravityFactor;
    /**
     * 是否由全部子零件共用一个耐久池；池上限为各子零件的共享耐久贡献之和。
     */
    public final boolean shareDurability;
    /**
     * 变体名到配置的只读映射；每个实例精确选择其中一个变体。
     */
    public final Map<String, VariantAttr> variants;
    /**
     * 普通部件物品使用的最大堆叠数；解码时检查其允许范围，越界即拒绝当前文件。
     */
    public final int maxStackSize;
    /**
     * 解码后由装载器赋值一次的注册名；与定义 JSON 的种类标识相互独立。
     */
    private ResourceLocation registryKey;

    /**
     * 兼容两种变体写法：单个配置视为 {@code default}，映射写法保留显式名称。
     *
     * <p>编码时，只有一个 {@code default} 变体的映射输出为单配置，其他情况输出名称映射。
     * 解码时拒绝空映射：没有变体的定义无法实例化，这一形状错误在读取该文件时即报出，
     * 使非法定义不进入候选表。编码方向不做此检查。</p>
     */
    public static final Codec<Map<String, VariantAttr>> VARIANT_MAP_CODEC = Codec.either(
            VariantAttr.CODEC,
            Codec.unboundedMap(Codec.STRING, VariantAttr.CODEC)
    ).xmap(
            either -> either.map(
                    variant -> Map.of("default", variant),
                    map -> map
            ),
            map -> {
                if (map.size() == 1 && map.containsKey("default")) {
                    return Either.left(map.get("default"));
                } else {
                    return Either.right(map);
                }
            }
    ).validate(map -> {
        if (map.isEmpty()) throw new PackContentException(MMLanguageRegistry.ERROR_PART_EMPTY_VARIANTS.component());
        return DataResult.success(map);
    });

    /**
     * 保存种类共用的静态字段并复制变体映射结构。
     *
     * <p>构造器不设置注册名，也不执行内容检查：变体为空的定义在 Codec 解码阶段即被拒绝，
     * 其余检查由 {@link #validate(Map)} 在整批候选就绪后执行。子类完成自身字段初始化后，
     * 由装载流程设置注册名并进入该批次校验。</p>
     */
    protected AbstractPartType(ResourceLocation icon, boolean shareDurability, int maxStackSize,
                               Map<String, VariantAttr> variants) {
        this(icon, shareDurability, maxStackSize, DEFAULT_GRAVITY_FACTOR, variants);
    }

    /**
     * 保存种类共用的静态字段、重力倍率并复制变体映射结构。
     *
     * @param gravityFactor 部件刚体的世界重力倍率，必须为有限浮点数
     */
    protected AbstractPartType(ResourceLocation icon, boolean shareDurability, int maxStackSize,
                               float gravityFactor, Map<String, VariantAttr> variants) {
        if (!Float.isFinite(gravityFactor)) {
            throw new PackContentException(Component.translatableWithFallback(
                    "error.machine_max.part.invalid_gravity_factor",
                    "Part gravity_factor must be finite: %1$s", gravityFactor));
        }
        this.icon = icon;
        this.gravityFactor = gravityFactor;
        this.shareDurability = shareDurability;
        this.maxStackSize = maxStackSize;
        this.variants = Collections.unmodifiableMap(new LinkedHashMap<>(variants));
    }

    /**
     * 返回在 {@link PartKinds} 注册的种类标识，用于选择定义 Codec、存档 Codec 和实例工厂。
     *
     * <p>它标识 Java 部件种类；具体型号的内容包注册名由 {@link #registryKey} 表示。</p>
     */
    public abstract String kindId();
    /**
     * 精确查询指定变体；名称未定义时返回 {@code null}，不自动选择默认变体。
     */
    public VariantAttr getVariant(String name) {
        return variants.get(name);
    }

    /**
     * 遍历构造时保存的变体名称顺序；只读映射的迭代器不支持删除。
     */
    public Iterator<String> getVariantIterator() {
        return variants.keySet().iterator();
    }

    /**
     * 返回定义声明的默认图标，供物品和预览入口使用。
     */
    public ResourceLocation getDefaultIcon() {
        return icon;
    }

    /**
     * 取得内容包型号注册名。
     *
     * @throws NullPointerException 装载器尚未设置注册名时抛出
     */
    public ResourceLocation getRegistryKey() {
        return Objects.requireNonNull(registryKey, "Unregistered part definition");
    }

    /**
     * 在解码完成后绑定型号注册名，只能赋值一次。
     *
     * @param id 该定义的内容包资源名，不能为 {@code null}
     * @throws IllegalStateException 已经绑定过注册名时抛出
     */
    public void setRegistryKey(ResourceLocation id) {
        if (registryKey != null) throw new IllegalStateException("Already registered: " + registryKey);
        registryKey = Objects.requireNonNull(id);
    }

    /**
     * 校验整批候选就绪后的定义内容。
     *
     * <p>由装载器在全部模块的文件读取完成后调用，因此同一轮的其他定义都能通过 {@code candidates}
     * 查到，引用别的定义的检查可以在这里做。默认实现检查本定义的变体与子零件
     * （{@link VariantAttr#validate(String)}）；持有跨定义引用的种类重写本方法，追加引用检查后
     * 调用 {@code super}。</p>
     * <p>{@code candidates} 是只读幸存集：已判定失败的定义不在其中，所以对它的存在性检查
     * 会把引用了失效定义的候选一并判为失败。首个错误即中止当前定义。</p>
     *
     * @param candidates 本轮仍有效、可被引用的定义，键为定义注册名
     * @throws PackContentException 任一配置检查失败时抛出；其中的消息组件由装载器原样上报
     */
    public void validate(Map<ResourceLocation, AbstractPartType> candidates) {
        for (Map.Entry<String, VariantAttr> variantEntry : variants.entrySet()) {
            variantEntry.getValue().validate(registryKey, variantEntry.getKey());
        }
    }
}
