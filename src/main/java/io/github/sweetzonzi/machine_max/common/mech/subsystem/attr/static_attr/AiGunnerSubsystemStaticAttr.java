package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import lombok.Getter;

/**
 * 无人炮手的静态型号属性，定义扫描半径、没有目标时的扫描间隔与交战时的点射节奏。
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
    private static final Codec<Integer> BURST_TICKS_CODEC = tickCountCodec("burst_ticks");
    private static final Codec<Integer> BURST_PAUSE_CODEC = tickCountCodec("burst_pause_ticks");

    private final float scanRange;
    private final int scanIntervalTicks;
    private final int burstTicks;
    private final int burstPauseTicks;

    public static final MapCodec<AiGunnerSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            SCAN_RANGE_CODEC.fieldOf("scan_range").forGetter(AiGunnerSubsystemStaticAttr::getScanRange),
            SCAN_INTERVAL_CODEC.optionalFieldOf("scan_interval_ticks", 5)
                    .forGetter(AiGunnerSubsystemStaticAttr::getScanIntervalTicks),
            BURST_TICKS_CODEC.optionalFieldOf("burst_ticks", 0)
                    .forGetter(AiGunnerSubsystemStaticAttr::getBurstTicks),
            BURST_PAUSE_CODEC.optionalFieldOf("burst_pause_ticks", 0)
                    .forGetter(AiGunnerSubsystemStaticAttr::getBurstPauseTicks),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT)
                    .forGetter(BasicSubsystemStaticAttr::getSoundAttr)
    ).apply(instance, AiGunnerSubsystemStaticAttr::new));

    /**
     * 构造一个描述点射节奏的 tick 计数编解码器。
     * <p>
     * 0 是该字段的关闭值：{@code burst_ticks} 为 0 表示持续射击，{@code burst_pause_ticks} 为 0
     * 表示两轮之间没有停火。上限取一分钟，避免内容写成事实上永不结束的连打或永不恢复的停火。
     *
     * @param field 字段名，只用于解码失败时的错误信息
     * @return 接受 0 至 1200 的整数编解码器
     */
    private static Codec<Integer> tickCountCodec(String field) {
        return Codec.INT.validate(value -> value >= 0 && value <= 1200
                ? DataResult.success(value)
                : DataResult.error(() -> field + " must be between 0 and 1200"));
    }

    /**
     * 保存型号的基础属性、探测参数、点射节奏和生命周期音效。内容值由编解码器校验。
     *
     * @param basicAttr 耐久与伤害传递等基础属性
     * @param scanRange 扫描半径（格），有限且大于 0，最大为 4096
     * @param scanIntervalTicks 没有目标时两次扫描的间隔（游戏 tick），范围为 1 至 1200
     * @param burstTicks 有目标时每轮连打持续的游戏 tick 数，0 表示持续射击
     * @param burstPauseTicks 两轮连打之间的停火游戏 tick 数，0 表示不停火；{@code burstTicks} 为 0 时不生效
     * @param sounds 激活、停用和损毁等生命周期音效
     */
    public AiGunnerSubsystemStaticAttr(
            BasicAttr basicAttr,
            float scanRange,
            int scanIntervalTicks,
            int burstTicks,
            int burstPauseTicks,
            BasicSoundAttr sounds) {
        super(basicAttr, sounds);
        this.scanRange = scanRange;
        this.scanIntervalTicks = scanIntervalTicks;
        this.burstTicks = burstTicks;
        this.burstPauseTicks = burstPauseTicks;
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
