package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractModuleAttr;

/**
 * 引信模块属性——定义"什么算一次有效撞击"，以及触发之后什么时候起爆。
 *
 * <p>引信是弹头子系统里的一个模块而不是独立子系统类型：它只描述触发灵敏度与延时，
 * 没有自己的几何、库存或接线。归零即哑弹（装药完好但不再有触发），因此
 * {@code critical=true} 硬编码，不接受 JSON 配置（与 {@code BreechModuleAttr} 同风格）。</p>
 *
 * <p>两个触发门槛是"或"的关系，各自服务不同的物理场景，语义不重叠：</p>
 * <ul>
 *   <li>{@code min_impact_speed} 管"撞得多狠"：投射物与自由落体靠接近速度过门。</li>
 *   <li>{@code trigger_load} 管"压得多重"：车轮碾过时接触点法向速度往往只有 1–2 m/s，
 *       撞击门压不响，改看接触点本步的载荷。</li>
 * </ul>
 *
 * <p>{@code delay} 是触发之后的倒计时，与两个门槛正交：门槛决定"什么时候触发"，
 * 延时决定"触发之后过多久炸"。见 {@link #delay()}。这段倒计时的提示音不在这里，
 * 属型号音效块（{@code WarheadSubsystemStaticAttr.CountdownBeep}）。</p>
 */
public class FuzeModuleAttr extends AbstractModuleAttr {

    public static final MapCodec<FuzeModuleAttr> CODEC =
            RecordCodecBuilder.<FuzeModuleAttr>mapCodec(instance -> instance.group(
            Codec.FLOAT.optionalFieldOf("durability_weight", 0.3f)
                    .forGetter(AbstractModuleAttr::durabilityWeight),
            Codec.FLOAT.optionalFieldOf("min_impact_speed", 4.0f).forGetter(FuzeModuleAttr::minImpactSpeed),
            Codec.FLOAT.optionalFieldOf("trigger_load", 0f).forGetter(FuzeModuleAttr::triggerLoad),
            Codec.FLOAT.optionalFieldOf("delay", 0f).forGetter(FuzeModuleAttr::delay)
    ).apply(instance, FuzeModuleAttr::new)).validate(FuzeModuleAttr::validate);

    /**
     * 缺省引信：权重 0.3、撞击门 4 m/s、压力门关闭、无延时。
     * <p>
     * 型号 JSON 不写 {@code fuze} 块时取本实例——压力门缺省关闭是刻意的：挂载炸弹不该被人踩一下就炸，
     * 需要碾压起爆的地雷样件显式写 {@code trigger_load}。无延时意味着没有倒计时，因此倒计时提示音
     * 在这份缺省配置下不会响。
     */
    public static final FuzeModuleAttr DEFAULT =
            new FuzeModuleAttr(0.3f, 4.0f, 0f, 0f);

    /** 撞击门所需的接近速度门槛（m/s），与服务端噪声地板取较大者。 */
    private final float minImpactSpeed;

    /** 压力门门槛，单位是宿主自身重量的倍数；0 表示关闭压力门。 */
    private final float triggerLoad;

    /** 触发之后的起爆倒计时（秒）；0 表示触发即炸。 */
    private final float delay;

    public FuzeModuleAttr(float durabilityWeight, float minImpactSpeed, float triggerLoad, float delay) {
        super(durabilityWeight, true);
        this.minImpactSpeed = minImpactSpeed;
        this.triggerLoad = triggerLoad;
        this.delay = delay;
    }

    /**
     * 解码期校验：两个门槛与延时都必须是有限非负数。
     *
     * <p>负门槛会让"任何接触都过门"，非有限值则让比较结果恒假或恒真；负延时会变成"比触发还早起爆"。
     * 三者都是配置错误而不是玩法选择，因此在解码入口拒绝，运行期不再重复判定。</p>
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
        if (!Float.isFinite(attr.delay) || attr.delay < 0f) {
            return DataResult.error(() ->
                    "fuze.delay 必须是有限非负数（0 表示触发即炸），实际为 " + attr.delay);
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

    /**
     * 触发之后的起爆倒计时（秒）；0 表示触发即炸。
     *
     * <p>倒计时按主线程的游戏 tick 推进，因此有效分辨率是 50 ms：写成 0.03 与写成 0
     * 得到同一个行为，差别只落在起爆点的速度外推上（见 {@code WarheadSubsystem}）。
     * 倒计时期间引信被毁则立即起爆、装药被毁则转为殉爆。这段时间的提示音由型号音效块的
     * {@code countdown_beep} 排程（{@code WarheadSubsystemStaticAttr.CountdownBeep}）。</p>
     */
    public float delay() {
        return delay;
    }
}
