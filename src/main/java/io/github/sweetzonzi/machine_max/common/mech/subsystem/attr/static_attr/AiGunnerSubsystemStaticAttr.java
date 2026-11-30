package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import lombok.Getter;

/**
 * 无人炮手的静态型号属性，定义扫描半径与没有目标时的扫描间隔。
 */
@Getter
public final class AiGunnerSubsystemStaticAttr extends BasicSubsystemStaticAttr {

    private static final Codec<Float> SCAN_RANGE_CODEC = Codec.FLOAT.validate(value ->
            Float.isFinite(value) && value > 0.0f && value <= 4096.0f
                    ? DataResult.success(value)
                    : DataResult.error(() -> "scan_range must be finite, positive, and at most 4096"));
    private static final Codec<Integer> SCAN_INTERVAL_CODEC = Codec.INT.validate(value ->
            value > 0 && value <= 1200
                    ? DataResult.success(value)
                    : DataResult.error(() -> "scan_interval_ticks must be between 1 and 1200"));

    private final float scanRange;
    private final int scanIntervalTicks;

    public static final MapCodec<AiGunnerSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            SCAN_RANGE_CODEC.fieldOf("scan_range").forGetter(AiGunnerSubsystemStaticAttr::getScanRange),
            SCAN_INTERVAL_CODEC.optionalFieldOf("scan_interval_ticks", 5)
                    .forGetter(AiGunnerSubsystemStaticAttr::getScanIntervalTicks),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT)
                    .forGetter(BasicSubsystemStaticAttr::getSoundAttr)
    ).apply(instance, AiGunnerSubsystemStaticAttr::new));

    /**
     * 保存型号的基础属性、探测参数和生命周期音效。内容值由编解码器校验。
     *
     * @param basicAttr 耐久与伤害传递等基础属性
     * @param scanRange 扫描半径（格），有限且大于 0，最大为 4096
     * @param scanIntervalTicks 没有目标时两次扫描的间隔（游戏 tick），范围为 1 至 1200
     * @param sounds 激活、停用和损毁等生命周期音效
     */
    public AiGunnerSubsystemStaticAttr(
            BasicAttr basicAttr,
            float scanRange,
            int scanIntervalTicks,
            BasicSoundAttr sounds) {
        super(basicAttr, sounds);
        this.scanRange = scanRange;
        this.scanIntervalTicks = scanIntervalTicks;
    }

    /**
     * 提供静态型号的编解码器，供类型登记表分派。
     *
     * @return 本类型的编解码器单例
     */
    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }
}
