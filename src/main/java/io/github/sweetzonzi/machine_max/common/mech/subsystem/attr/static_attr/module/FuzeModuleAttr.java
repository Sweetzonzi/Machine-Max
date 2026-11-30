package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractModuleAttr;

/**
 * 引信模块属性——定义"什么算一次有效撞击"的两个门槛。
 *
 * <p>引信是弹头子系统里的一个模块而不是独立子系统类型：它只描述触发灵敏度，
 * 没有自己的几何、库存或接线。归零即哑弹（装药完好但不再有触发），因此
 * {@code critical=true} 硬编码，不接受 JSON 配置（与 {@code BreechModuleAttr} 同风格）。</p>
 *
 * <p>两个门槛是"或"的关系，各自服务不同的物理场景，语义不重叠：</p>
 * <ul>
 *   <li>{@code min_impact_speed} 管"撞得多狠"：投射物与自由落体靠接近速度过门。</li>
 *   <li>{@code trigger_load} 管"压得多重"：车轮碾过时接触点法向速度往往只有 1–2 m/s，
 *       撞击门压不响，改看接触点本步的载荷。</li>
 * </ul>
 */
public class FuzeModuleAttr extends AbstractModuleAttr {

    public static final MapCodec<FuzeModuleAttr> CODEC =
            RecordCodecBuilder.<FuzeModuleAttr>mapCodec(instance -> instance.group(
            Codec.FLOAT.optionalFieldOf("durability_weight", 0.3f)
                    .forGetter(AbstractModuleAttr::durabilityWeight),
            Codec.FLOAT.optionalFieldOf("min_impact_speed", 4.0f).forGetter(FuzeModuleAttr::minImpactSpeed),
            Codec.FLOAT.optionalFieldOf("trigger_load", 0f).forGetter(FuzeModuleAttr::triggerLoad)
    ).apply(instance, FuzeModuleAttr::new)).validate(FuzeModuleAttr::validate);

    /**
     * 缺省引信：权重 0.3、撞击门 4 m/s、压力门关闭。
     * <p>
     * 型号 JSON 不写 {@code fuze} 块时取本实例——压力门缺省关闭是刻意的：挂载炸弹不该被人踩一下就炸，
     * 需要碾压起爆的地雷样件显式写 {@code trigger_load}。
     */
    public static final FuzeModuleAttr DEFAULT = new FuzeModuleAttr(0.3f, 4.0f, 0f);

    /** 撞击门所需的接近速度门槛（m/s），与服务端噪声地板取较大者。 */
    private final float minImpactSpeed;

    /** 压力门门槛，单位是宿主自身重量的倍数；0 表示关闭压力门。 */
    private final float triggerLoad;

    public FuzeModuleAttr(float durabilityWeight, float minImpactSpeed, float triggerLoad) {
        super(durabilityWeight, true);
        this.minImpactSpeed = minImpactSpeed;
        this.triggerLoad = triggerLoad;
    }

    /**
     * 解码期校验：两个门槛都必须是有限非负数。
     *
     * <p>负门槛会让"任何接触都过门"，非有限值则让比较结果恒假或恒真，两者都是配置错误而不是玩法选择，
     * 因此在解码入口拒绝，运行期不再重复判定。</p>
     */
    private static DataResult<FuzeModuleAttr> validate(FuzeModuleAttr attr) {
        if (!Float.isFinite(attr.minImpactSpeed) || attr.minImpactSpeed < 0f) {
            return DataResult.error(() ->
                    "fuze.min_impact_speed 必须是有限非负数，实际为 " + attr.minImpactSpeed);
        }
        if (!Float.isFinite(attr.triggerLoad) || attr.triggerLoad < 0f) {
            return DataResult.error(() ->
                    "fuze.trigger_load 必须是有限非负数（0 表示关闭压力门），实际为 " + attr.triggerLoad);
        }
        return DataResult.success(attr);
    }

    /** 撞击门所需的接近速度门槛（m/s）。 */
    public float minImpactSpeed() {
        return minImpactSpeed;
    }

    /** 压力门门槛，单位是宿主自身重量的倍数；0 表示关闭压力门。 */
    public float triggerLoad() {
        return triggerLoad;
    }
}
