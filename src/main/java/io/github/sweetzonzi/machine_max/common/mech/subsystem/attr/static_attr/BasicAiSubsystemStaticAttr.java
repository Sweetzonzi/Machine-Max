package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import lombok.Getter;

/**
 * basic_ai 的静态型号属性，按 OODA 环节分块：{@code observe} 决定看多远、多久重扫一次，
 * {@code decide} 里的 {@code engage_range} 决定进到多近才开火，{@code fire_allocation} 决定交战时的点射节奏。
 * <p>
 * 分块只表达"这个旋钮属于哪个环节"，不承担行为：一台 AI 做炮手还是做驾驶员由内容侧的实例名与
 * 接线表达，类型本身不带角色键。整块 {@code decide} 可缺省：缺省即发现即开火（交战门等于扫描半径）、
 * 持续射击（各点射项取 0）。
 * <p>
 * 三处距离各司其职：扫描半径管"能不能发现、还能不能跟住"，交战门管"现在该不该扣扳机"，
 * 武器射程与弹道归武器侧，AI 不重复配置。
 */
@Getter
public final class BasicAiSubsystemStaticAttr extends BasicSubsystemStaticAttr {

    private final ObserveAttr observe;
    private final DecideAttr decide;

    public static final MapCodec<BasicAiSubsystemStaticAttr> CODEC =
            RecordCodecBuilder.<BasicAiSubsystemStaticAttr>mapCodec(instance -> instance.group(
                    BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
                    ObserveAttr.CODEC.fieldOf("observe").forGetter(BasicAiSubsystemStaticAttr::getObserve),
                    DecideAttr.CODEC.optionalFieldOf("decide", DecideAttr.DEFAULT)
                            .forGetter(BasicAiSubsystemStaticAttr::getDecide),
                    BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT)
                            .forGetter(BasicSubsystemStaticAttr::getSoundAttr)
            ).apply(instance, BasicAiSubsystemStaticAttr::new))
                    .validate(BasicAiSubsystemStaticAttr::validateEngagement);

    /**
     * 保存型号的基础属性、探测块、决策块和生命周期音效。内容值由编解码器校验。
     *
     * @param basicAttr 耐久与伤害传递等基础属性
     * @param observe 探测块，给出扫描半径与重扫间隔
     * @param decide 决策块，缺省时按持续射击处理
     * @param sounds 激活、停用和损毁等生命周期音效
     */
    public BasicAiSubsystemStaticAttr(BasicAttr basicAttr, ObserveAttr observe, DecideAttr decide, BasicSoundAttr sounds) {
        super(basicAttr, sounds);
        this.observe = observe;
        this.decide = decide;
    }

    /**
     * 读取扫描半径，转发到探测块。
     *
     * @return 扫描半径（格），有限且大于 0，最大为 4096
     */
    public float getScanRange() {
        return observe.scanRange();
    }

    /**
     * 读取没有目标时的重扫间隔，转发到探测块。
     *
     * @return 两次扫描之间的游戏 tick 数，范围为 1 至 1200
     */
    public int getScanIntervalTicks() {
        return observe.scanIntervalTicks();
    }

    /**
     * 读取交战距离，转发到决策块的 {@code engage_range}。
     * <p>
     * 缺省（或写 0）时等于扫描半径，即发现即可开火，与只配 {@code observe} 的型号行为一致。
     *
     * @return 请求开火的最大距离（格）；不大于扫描半径
     */
    public float getEngageRange() {
        float engageRange = decide.engageRange();
        return engageRange > 0.0f ? engageRange : observe.scanRange();
    }

    /**
     * 读取每轮连打持续的游戏 tick 数，转发到决策块的火力分配项。
     *
     * @return 连打 tick 数；0 表示持续射击
     */
    public int getBurstTicks() {
        return decide.fireAllocation().burstTicks();
    }

    /**
     * 读取两轮连打之间的停火游戏 tick 数，转发到决策块的火力分配项。
     *
     * @return 停火 tick 数；0 表示两轮之间不停火，{@link #getBurstTicks()} 为 0 时不生效
     */
    public int getBurstPauseTicks() {
        return decide.fireAllocation().burstPauseTicks();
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

    /**
     * 探测块：目标搜索的范围与频率。
     *
     * @param scanRange 活物目标的最大扫描距离（格），有限、大于 0、至多 4096
     * @param scanIntervalTicks 没有当前目标时搜索新目标的间隔（游戏 tick），范围 1 至 1200
     */
    public record ObserveAttr(float scanRange, int scanIntervalTicks) {

        private static final Codec<Float> SCAN_RANGE_CODEC = Codec.FLOAT.validate(value ->
                Float.isFinite(value) && value > 0.0f && value <= 4096.0f
                        ? DataResult.success(value)
                        : DataResult.error(() -> "scan_range must be finite, positive, and at most 4096"));
        private static final Codec<Integer> SCAN_INTERVAL_CODEC = Codec.INT.validate(value ->
                value > 0 && value <= 1200
                        ? DataResult.success(value)
                        : DataResult.error(() -> "scan_interval_ticks must be between 1 and 1200"));

        public static final Codec<ObserveAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                SCAN_RANGE_CODEC.fieldOf("scan_range").forGetter(ObserveAttr::scanRange),
                SCAN_INTERVAL_CODEC.optionalFieldOf("scan_interval_ticks", 5).forGetter(ObserveAttr::scanIntervalTicks)
        ).apply(instance, ObserveAttr::new));
    }

    /**
     * 决策块：怎样把已经选定的目标变成射击动作。整块可缺省，缺省即发现即开火且持续射击。
     *
     * @param engageRange 请求开火的最大距离（格）；0 表示与扫描半径相同，否则有限、大于 0、至多 4096，
     *                    且不得大于扫描半径
     * @param fireAllocation 火力分配项，缺省时各项取 0
     */
    public record DecideAttr(float engageRange, FireAllocationAttr fireAllocation) {

        public static final DecideAttr DEFAULT = new DecideAttr(0.0f, FireAllocationAttr.DEFAULT);

        private static final Codec<Float> ENGAGE_RANGE_CODEC = Codec.FLOAT.validate(value ->
                Float.isFinite(value) && value >= 0.0f && value <= 4096.0f
                        ? DataResult.success(value)
                        : DataResult.error(() -> "engage_range must be finite, non-negative, and at most 4096"));

        public static final Codec<DecideAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ENGAGE_RANGE_CODEC.optionalFieldOf("engage_range", 0.0f).forGetter(DecideAttr::engageRange),
                FireAllocationAttr.CODEC.optionalFieldOf("fire_allocation", FireAllocationAttr.DEFAULT)
                        .forGetter(DecideAttr::fireAllocation)
        ).apply(instance, DecideAttr::new));
    }

    /**
     * 火力分配项：把一次交战切成连打段与停火段。
     *
     * @param burstTicks 每轮连打持续的游戏 tick 数，0 表示持续射击
     * @param burstPauseTicks 两轮连打之间的停火游戏 tick 数，0 表示不停火
     */
    public record FireAllocationAttr(int burstTicks, int burstPauseTicks) {

        public static final FireAllocationAttr DEFAULT = new FireAllocationAttr(0, 0);

        private static final Codec<Integer> BURST_TICKS_CODEC = tickCountCodec("burst_ticks");
        private static final Codec<Integer> BURST_PAUSE_CODEC = tickCountCodec("burst_pause_ticks");

        public static final Codec<FireAllocationAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BURST_TICKS_CODEC.optionalFieldOf("burst_ticks", 0).forGetter(FireAllocationAttr::burstTicks),
                BURST_PAUSE_CODEC.optionalFieldOf("burst_pause_ticks", 0).forGetter(FireAllocationAttr::burstPauseTicks)
        ).apply(instance, FireAllocationAttr::new));
    }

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
     * 跨块校验交战门与扫描半径的关系：交战门一旦写出，就必须落在扫描半径以内。
     * <p>
     * 目标只能在扫描半径内被发现与保持，交战门开得更大也不会有目标落进那段区间，等于写了一项
     * 永远不生效的配置。按内容错误拦下，而不是运行期悄悄退回扫描半径。0 表示跟随扫描半径，
     * 此时没有可校验的区间。
     *
     * @param attr 已由各字段编解码器校验过取值的型号属性
     * @return 原属性；交战门大于扫描半径时返回带两项实际值的错误
     */
    private static DataResult<BasicAiSubsystemStaticAttr> validateEngagement(BasicAiSubsystemStaticAttr attr) {
        float engageRange = attr.decide.engageRange();
        if (engageRange <= 0.0f) return DataResult.success(attr);
        float scanRange = attr.observe.scanRange();
        if (engageRange > scanRange) {
            return DataResult.error(() -> "decide.engage_range（" + engageRange
                    + "）不得超过 observe.scan_range（" + scanRange + "）：扫描半径以外的目标不会成为目标");
        }
        return DataResult.success(attr);
    }
}
