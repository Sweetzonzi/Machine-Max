package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import lombok.Getter;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.sounds.SoundEvent;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * basic_ai 的静态型号属性，按 OODA 环节分块：{@code observe} 决定看多远、多久重扫一次，
 * {@code decide} 里的 {@code engage_range} 决定进到多近才开火，{@code fire_allocation} 决定交战时的点射节奏，
 * 可选的目标关系表 {@code orient} 决定目标相对于本台 AI 的关系。
 * <p>
 * 分块只表达"这个旋钮属于哪个环节"，不承担行为：一台 AI 做炮手还是做驾驶员由内容侧的实例名与
 * 接线表达，类型本身不带角色键。整块 {@code decide} 可缺省：缺省即发现即开火（交战门等于扫描半径）、
 * 持续射击（各点射项取 0）。{@code orient} 可整块缺省，缺省时任何通过候选过滤的活物都按敌对处理。
 * <p>
 * 三处距离各司其职：扫描半径管"能不能发现、还能不能跟住"，交战门管"现在该不该扣扳机"，
 * 武器射程与弹道归武器侧，AI 不重复配置。驾驶块 {@code drive} 是第四块，可整块缺省，
 * 缺省表示这个型号不接管行驶；写了它的型号会自己把车开到交战门里侧再停下开火。
 */
@Getter
public final class BasicAiSubsystemStaticAttr extends BasicSubsystemStaticAttr {

    private final ObserveAttr observe;
    private final DecideAttr decide;
    private final AiOrient orient;
    /** 驾驶块；为空表示这个型号不接管行驶。见 {@link DriveAttr}。 */
    private final Optional<DriveAttr> drive;
    /** 型号音效块：基础三音加锁定与脱锁提示音，见 {@link BasicAiSoundAttr}。 */
    private final BasicAiSoundAttr sounds;

    /**
     * 型号的编解码器：基础属性、探测块、决策块与音效沿用普通字段校验，只对 {@code orient} 块做严格检查。
     * <p>
     * {@code orient} 缺省与 {@code {}} 都表示没有规则表；显式 {@code null}、错类型或拼错的字段在这里报错，
     * 不会退化成"没有规则表"。规则表内部的错误由 {@link AiOrient} 补上具体行号。
     */
    public static final MapCodec<BasicAiSubsystemStaticAttr> CODEC = new MapCodec<>() {

        @Override
        public <T> DataResult<BasicAiSubsystemStaticAttr> decode(DynamicOps<T> ops, MapLike<T> input) {
            return BASE_CODEC.decode(ops, input).flatMap(base ->
                    decodeOrient(ops, input).flatMap(orient ->
                            validateEngagement(new BasicAiSubsystemStaticAttr(
                                    base.basicAttr(), base.observe(), base.decide(), orient, base.drive(), base.sounds()))));
        }

        @Override
        public <T> RecordBuilder<T> encode(BasicAiSubsystemStaticAttr attr, DynamicOps<T> ops, RecordBuilder<T> prefix) {
            RecordBuilder<T> builder = BASE_CODEC.encode(
                    new Base(attr.getBasicAttr(), attr.observe, attr.decide, attr.drive, attr.sounds), ops, prefix);
            if (attr.orient.targetRelations().isEmpty()) return builder;
            DataResult<T> encoded = AiOrient.CODEC.encodeStart(ops, attr.orient);
            builder.withErrorsFrom(encoded);
            encoded.result().ifPresent(value -> builder.add("orient", value));
            return builder;
        }

        @Override
        public <T> Stream<T> keys(DynamicOps<T> ops) {
            return Stream.concat(BASE_CODEC.keys(ops), Stream.of(ops.createString("orient")));
        }
    };

    /** 型号里与 {@code orient} 无关的字段；只在解码/编码时成对搬运。 */
    private static final MapCodec<Base> BASE_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(Base::basicAttr),
            ObserveAttr.CODEC.fieldOf("observe").forGetter(Base::observe),
            DecideAttr.CODEC.codec().optionalFieldOf("decide", DecideAttr.DEFAULT).forGetter(Base::decide),
            DriveAttr.CODEC.optionalFieldOf("drive").forGetter(Base::drive),
            BasicAiSoundAttr.CODEC.optionalFieldOf("sounds", BasicAiSoundAttr.DEFAULT).forGetter(Base::sounds)
    ).apply(instance, Base::new));

    /**
     * 保存型号的基础属性、探测块、决策块、目标关系表与生命周期音效。内容值由编解码器校验。
     *
     * @param basicAttr 耐久与伤害传递等基础属性
     * @param observe 探测块，给出扫描半径与重扫间隔
     * @param decide 决策块，缺省时按持续射击处理
     * @param orient 目标关系表；{@link AiOrient#EMPTY} 表示没有规则表
     * @param drive 驾驶块；为空表示这个型号不接管行驶
     * @param sounds 型号音效块：激活、停用、损毁等生命周期音效，以及锁定与脱锁提示音
     */
    public BasicAiSubsystemStaticAttr(BasicAttr basicAttr, ObserveAttr observe, DecideAttr decide,
                                      AiOrient orient, Optional<DriveAttr> drive, BasicAiSoundAttr sounds) {
        super(basicAttr, sounds.basicSounds());
        this.observe = observe;
        this.decide = decide;
        this.orient = orient;
        this.drive = drive;
        this.sounds = sounds;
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

    /** 型号提供的扳机时序。 */
    public FireAllocationAttr getFireAllocation() {
        return decide.fireAllocation();
    }

    /**
     * 读取持有有效目标时额外周期复评的间隔，转发到决策块。
     *
     * @return {@link DecideAttr#NO_RETARGET} 表示不做周期复评；否则为 1 至 1200 的游戏 tick 数
     */
    public int getRetargetIntervalTicks() {
        return decide.retargetIntervalTicks();
    }

    /**
     * 读取型号定义的目标评分表，转发到决策块。
     *
     * @return 不可变评分表；空表表示只按瞄准点距离择近
     */
    public TargetScoreTable getTargetScores() {
        return decide.targetScores();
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
     * 驾驶块：这台 AI 能不能开车、开得多保守、追目标时开多快。
     *
     * <p>整块是驾驶的准入：没有这一块时 AI 不接管行驶，即使外部给它装了参考路径；写了空块
     * {@code "drive": {}} 就按默认余量与默认车速驾驶。两个余量都是“名义值的百分之几”，越小越保守：
     * 过弯只用到这一比例的可用侧向加速度，规划制动只按这一比例的名义减速度推进。</p>
     *
     * <p>有这一块就意味着会追：目标在交战门外时车自己开过去，进到交战门里侧再停。不是每个型号都想
     * 追（例如只负责防空的固定炮位），那就不要写这一块——只写 {@code decide} 的型号仍然只瞄准开火。</p>
     *
     * @param corneringMargin 过弯余量，范围 0.3 至 0.95
     * @param brakingMargin 制动余量，范围 0.3 至 0.95
     * @param chaseSpeed 追击巡航车速（m/s），范围 0.5 至 40；实际车速还会被转向需求与参考剖面压低
     */
    public record DriveAttr(double corneringMargin, double brakingMargin, double chaseSpeed) {

        /** 允许的最小余量：再小会让限速低到车开不动。 */
        public static final double MIN_MARGIN = 0.3;

        /** 允许的最大余量：1 等于把标定极限当保证值用，留不出任何余量。 */
        public static final double MAX_MARGIN = 0.95;

        /** 不写字段时的余量。 */
        public static final double DEFAULT_MARGIN = 0.7;

        /** 不写字段时的追击巡航车速（m/s）：越野路面上的常规追击速度。 */
        public static final double DEFAULT_CHASE_SPEED = 8.0;

        /** 允许的最低巡航车速（m/s）：低于此值追击退化成爬行，不如不写驾驶块。 */
        public static final double MIN_CHASE_SPEED = 0.5;

        /** 允许的最高巡航车速（m/s）：方块的尺度上再快也没有意义。 */
        public static final double MAX_CHASE_SPEED = 40.0;

        private static final Codec<Double> MARGIN_CODEC = Codec.DOUBLE.validate(margin ->
                margin >= MIN_MARGIN && margin <= MAX_MARGIN
                        ? DataResult.success(margin)
                        : DataResult.error(() -> "驾驶余量必须在 " + MIN_MARGIN + " 至 " + MAX_MARGIN + " 之间，实际为 " + margin));

        private static final Codec<Double> CHASE_SPEED_CODEC = Codec.DOUBLE.validate(speed ->
                Double.isFinite(speed) && speed >= MIN_CHASE_SPEED && speed <= MAX_CHASE_SPEED
                        ? DataResult.success(speed)
                        : DataResult.error(() -> "chase_speed must be finite and between "
                                + MIN_CHASE_SPEED + " and " + MAX_CHASE_SPEED + ", actual " + speed));

        public static final Codec<DriveAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                MARGIN_CODEC.optionalFieldOf("cornering_margin", DEFAULT_MARGIN).forGetter(DriveAttr::corneringMargin),
                MARGIN_CODEC.optionalFieldOf("braking_margin", DEFAULT_MARGIN).forGetter(DriveAttr::brakingMargin),
                CHASE_SPEED_CODEC.optionalFieldOf("chase_speed", DEFAULT_CHASE_SPEED).forGetter(DriveAttr::chaseSpeed)
        ).apply(instance, DriveAttr::new));
    }

    /**
     * 决策块：怎样把已经选定的目标变成射击动作。整块可缺省，缺省即发现即开火且持续射击。
     *
     * @param engageRange 请求开火的最大距离（格）；0 表示与扫描半径相同，否则有限、大于 0、至多 4096，
     *                    且不得大于扫描半径
     * @param retargetIntervalTicks 持有有效目标时额外进行周期复评的间隔（游戏 tick）；
     *                             {@code -1} 表示不做周期复评，{@code 1..1200} 表示定时复评
     * @param targetScores 目标评分表；空表表示只按瞄准点距离择近
     * @param fireAllocation 火力分配项，缺省时各项取 0
     * @param aimToleranceDeg 直接瞄准时允许的偏角（度），缺省由控制器决定
     * @param suppressionToleranceDeg 记忆压制时允许的偏角（度），缺省由控制器决定
     */
    public record DecideAttr(float engageRange, int retargetIntervalTicks, TargetScoreTable targetScores,
                             FireAllocationAttr fireAllocation, Optional<Float> aimToleranceDeg,
                             Optional<Float> suppressionToleranceDeg) {

        private static final MapCodec<Optional<Float>> DIRECT =
                Codec.floatRange(0, 180).optionalFieldOf("aim_tolerance_deg");
        private static final MapCodec<Optional<Float>> SUPPRESSION =
                Codec.floatRange(0, 180).optionalFieldOf("suppression_tolerance_deg");

        public DecideAttr(float engageRange, int retargetIntervalTicks, TargetScoreTable targetScores,
                          FireAllocationAttr fireAllocation) {
            this(engageRange, retargetIntervalTicks, targetScores, fireAllocation, Optional.empty(), Optional.empty());
        }

        public static final DecideAttr DEFAULT = new DecideAttr(0.0f, FireAllocationAttr.DEFAULT);
        /** 关闭周期复评的哨兵值。 */
        public static final int NO_RETARGET = -1;
        public static final int MAX_RETARGET_INTERVAL_TICKS = 1200;

        /**
         * 不带评分表与周期复评的便捷构造：评分表为空、重选间隔为 {@code -1}。
         * <p>
         * 选靶在空表下走就近快路径，与只写 {@code observe} 与 {@code engage_range} 的型号行为一致。
         *
         * @param engageRange 请求开火的最大距离（格）
         * @param fireAllocation 火力分配项
         */
        public DecideAttr(float engageRange, FireAllocationAttr fireAllocation) {
            this(engageRange, NO_RETARGET, TargetScoreTable.EMPTY, fireAllocation);
        }

        public static final Codec<Float> ENGAGE_RANGE_CODEC = Codec.FLOAT.validate(value ->
                Float.isFinite(value) && value >= 0.0f && value <= 4096.0f
                        ? DataResult.success(value)
                        : DataResult.error(() -> "engage_range must be finite, non-negative, and at most 4096"));

        /**
         * 决策块的严格解码入口。
         * <p>
         * {@code engage_range} 与 {@code fire_allocation} 沿用原字段校验；{@code retarget_interval_ticks} 与
         * {@code target_scores} 逐项严格解码——显式 {@code null}、未知枚举、非整数、越界值与未知字段都报出带
         * {@code decide.} 路径的内容错误，不跳过、不静默回落。
         */
        public static final MapCodec<DecideAttr> CODEC = new MapCodec<>() {

            @Override
            public <T> DataResult<DecideAttr> decode(DynamicOps<T> ops, MapLike<T> input) {
                return decodeEngage(ops, input).flatMap(engage -> decodeRetarget(ops, input).flatMap(interval ->
                        decodeScores(ops, input).flatMap(scores -> decodeFire(ops, input).flatMap(fire ->
                                DIRECT.decode(ops, input).apply2((direct, suppression) ->
                                                new DecideAttr(engage, interval, scores, fire, direct, suppression),
                                        SUPPRESSION.decode(ops, input))))));
            }

            @Override
            public <T> RecordBuilder<T> encode(DecideAttr attr, DynamicOps<T> ops, RecordBuilder<T> prefix) {
                RecordBuilder<T> builder = DIRECT.encode(attr.aimToleranceDeg, ops, prefix);
                builder = SUPPRESSION.encode(attr.suppressionToleranceDeg, ops, builder);
                if (attr.engageRange != 0.0f) {
                    builder = builder.add("engage_range", ops.createFloat(attr.engageRange));
                }
                if (attr.retargetIntervalTicks != NO_RETARGET) {
                    builder = builder.add("retarget_interval_ticks", ops.createInt(attr.retargetIntervalTicks));
                }
                if (!attr.targetScores.isEmpty()) {
                    DataResult<T> scores = TargetScoreTable.encode(ops, attr.targetScores, ops.empty());
                    builder.withErrorsFrom(scores);
                    var encoded = scores.result();
                    if (encoded.isPresent()) builder = builder.add("target_scores", encoded.get());
                }
                if (!attr.fireAllocation.equals(FireAllocationAttr.DEFAULT)) {
                    DataResult<T> fire = FireAllocationAttr.CODEC.encodeStart(ops, attr.fireAllocation);
                    builder.withErrorsFrom(fire);
                    var encoded = fire.result();
                    if (encoded.isPresent()) builder = builder.add("fire_allocation", encoded.get());
                }
                return builder;
            }

            @Override
            public <T> Stream<T> keys(DynamicOps<T> ops) {
                return Stream.of(ops.createString("engage_range"), ops.createString("retarget_interval_ticks"),
                        ops.createString("target_scores"), ops.createString("fire_allocation"),
                        ops.createString("aim_tolerance_deg"), ops.createString("suppression_tolerance_deg"));
            }
        };

        private static <T> DataResult<Float> decodeEngage(DynamicOps<T> ops, MapLike<T> input) {
            Optional<T> raw = rawField(ops, input, "engage_range");
            if (raw.isEmpty()) return DataResult.success(0.0f);
            return ENGAGE_RANGE_CODEC.parse(ops, raw.get())
                    .mapError(message -> "decide.engage_range：" + message);
        }

        /**
         * 解码重选间隔：只有一个哨兵值 {@code -1} 与 {@code 1..1200}，{@code 0} 与更小的数都不是合法配置。
         * <p>
         * 单独手写而不是靠通用数值 Codec：JSON 里的 {@code 2.5} 在通用数值路径上会被截成 2，
         * 而这里要求非整数必须被拒绝。
         */
        private static <T> DataResult<Integer> decodeRetarget(DynamicOps<T> ops, MapLike<T> input) {
            Optional<T> raw = rawField(ops, input, "retarget_interval_ticks");
            if (raw.isEmpty()) return DataResult.success(NO_RETARGET);
            T value = raw.get();
            if (value.equals(ops.empty())) {
                return DataResult.error(() -> "decide.retarget_interval_ticks 不能为 null");
            }
            var number = ops.getNumberValue(value).result();
            if (number.isEmpty()) {
                return DataResult.error(() -> "decide.retarget_interval_ticks 必须是整数");
            }
            double asDouble = number.get().doubleValue();
            if (!Double.isFinite(asDouble) || asDouble != Math.rint(asDouble)) {
                return DataResult.error(() -> "decide.retarget_interval_ticks 必须是整数");
            }
            int ticks = (int) asDouble;
            if (ticks != NO_RETARGET && (ticks < 1 || ticks > MAX_RETARGET_INTERVAL_TICKS)) {
                return DataResult.error(() -> "decide.retarget_interval_ticks 只能是 " + NO_RETARGET
                        + "（不做周期复评）或 1 至 " + MAX_RETARGET_INTERVAL_TICKS + " 之间的整数");
            }
            return DataResult.success(ticks);
        }

        private static <T> DataResult<TargetScoreTable> decodeScores(DynamicOps<T> ops, MapLike<T> input) {
            Optional<T> raw = rawField(ops, input, "target_scores");
            if (raw.isEmpty()) return DataResult.success(TargetScoreTable.EMPTY);
            T value = raw.get();
            if (value.equals(ops.empty())) {
                return DataResult.error(() -> "decide.target_scores 不能为 null");
            }
            return TargetScoreTable.decode(ops, value, "decide.target_scores");
        }

        private static <T> DataResult<FireAllocationAttr> decodeFire(DynamicOps<T> ops, MapLike<T> input) {
            Optional<T> raw = rawField(ops, input, "fire_allocation");
            if (raw.isEmpty()) return DataResult.success(FireAllocationAttr.DEFAULT);
            return FireAllocationAttr.CODEC.parse(ops, raw.get())
                    .mapError(message -> "decide.fire_allocation：" + message);
        }
    }

    /**
     * 火力分配项：把一次交战切成连打段与停火段。
     *
     * @param burstTicks 每轮连打持续的游戏 tick 数，0 表示持续射击
     * @param burstPauseTicks 两轮连打之间的停火游戏 tick 数，0 表示不停火
     */
    public record FireAllocationAttr(int burstTicks, int burstPauseTicks) {

        public static final FireAllocationAttr DEFAULT = new FireAllocationAttr(0, 0);
        public static final int MAX_TICKS = 1200;

        /** 两段都有正时长时才会间歇停火。 */
        public boolean isCyclic() {
            return burstTicks > 0 && burstPauseTicks > 0;
        }

        private static final Codec<Integer> BURST_TICKS_CODEC = tickCountCodec("burst_ticks");
        private static final Codec<Integer> BURST_PAUSE_CODEC = tickCountCodec("burst_pause_ticks");

        public static final Codec<FireAllocationAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BURST_TICKS_CODEC.optionalFieldOf("burst_ticks", 0).forGetter(FireAllocationAttr::burstTicks),
                BURST_PAUSE_CODEC.optionalFieldOf("burst_pause_ticks", 0).forGetter(FireAllocationAttr::burstPauseTicks)
        ).apply(instance, FireAllocationAttr::new));

        /**
         * 构造一个描述点射节奏的 tick 计数编解码器。
         * <p>
         * 0 是该字段的关闭值：{@code burst_ticks} 为 0 表示持续射击，{@code burst_pause_ticks} 为 0
         * 表示两轮之间没有停火。上限取一分钟，避免内容写成事实上永不结束的连打或永不恢复的停火。
         * <p>
         * 本方法放在本 record 内：外层类的静态初始化会读取 {@link DecideAttr#CODEC}，而
         * {@link DecideAttr#DEFAULT} 又会初始化本类。这些静态字段因此不反向触发外层类，
         * 两条初始化路径不会互相触发，编解码器字段也不会停在 {@code null} 的半初始化状态。
         *
         * @param field 字段名，只用于解码失败时的错误信息
         * @return 接受 0 至 1200 的整数编解码器
         */
        private static Codec<Integer> tickCountCodec(String field) {
            return Codec.INT.validate(value -> value >= 0 && value <= MAX_TICKS
                    ? DataResult.success(value)
                    : DataResult.error(() -> field + " must be between 0 and 1200"));
        }
    }

    /**
     * 读取型号里的 {@code orient} 块。
     * <p>
     * 先看原始键是否存在，因此"没写"与"写了 null"是两种结果：没写得到空配置，写了 null 交给
     * {@link AiOrient} 的编解码器报错。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param input 型号对象
     * @return 目标关系表配置
     */
    private static <T> DataResult<AiOrient> decodeOrient(DynamicOps<T> ops, MapLike<T> input) {
        Optional<T> raw = rawField(ops, input, "orient");
        return raw.isEmpty() ? DataResult.success(AiOrient.EMPTY) : AiOrient.CODEC.parse(ops, raw.get());
    }

    /**
     * 遍历原始键取字段值，区分「没写」与「写了 {@code null}」。
     * <p>
     * {@code JsonOps} 的 {@code MapLike#get} 把显式 {@code null} 折成"没写"，而型号的严格检查正需要
     * 这两者不同，因此这里读原始条目而不是按名取值。
     *
     * @param ops 内容加载路径使用的数据操作器
     * @param input 待读取的对象
     * @param name 字段名
     * @return 字段存在时为字段原始值（含显式 {@code null}）；没写时为 {@link Optional#empty()}
     */
    private static <T> Optional<T> rawField(DynamicOps<T> ops, MapLike<T> input, String name) {
        for (Pair<T, T> entry : input.entries().toList()) {
            String key = ops.getStringValue(entry.getFirst()).result().orElse(null);
            if (name.equals(key)) return Optional.ofNullable(entry.getSecond());
        }
        return Optional.empty();
    }

    /**
     * 型号里的 {@code orient} 块：本版只有一张可选的目标关系规则表。
     * <p>
     * {@link Optional#empty()} 表示没声明规则，沿用旧判别行为；{@code Optional.of(List.of())} 表示明确写了
     * 空表，此时任何目标都按未知处理。两者在解码与编码上都不互相折叠，只有"没写"与"写了 {@code {}}"
     * 归一化成同一种空配置。
     *
     * @param targetRelations 有序的目标关系规则表；{@code Optional.empty()} 表示没有规则表
     */
    public record AiOrient(Optional<List<TargetRelationRule>> targetRelations) {

        /** 没有声明任何规则，型号里也没有 {@code orient} 块。 */
        public static final AiOrient EMPTY = new AiOrient(Optional.empty());
        public static final int MAX_EDIT_ROWS = 64;
        private static final int MAX_EDIT_VALUE_BYTES = 256;

        /**
         * 冻结规则表：保留书写顺序，不允许之后修改；空表与缺省保持区分。
         */
        public AiOrient {
            targetRelations = targetRelations.map(List::copyOf);
        }

        /** 仅限制玩家覆盖，不限制内容包的型号默认。 */
        public boolean fitsEditLimits() {
            var rules = targetRelations.orElse(List.of());
            if (rules.size() > MAX_EDIT_ROWS) return false;
            for (var rule : rules) {
                String value = switch (rule.selector()) {
                    case TargetRelationRule.TeamSelector team -> team.name();
                    case TargetRelationRule.EntityTypeSelector entity -> entity.entityType().toString();
                    case TargetRelationRule.EntityTypeTagSelector tag -> tag.tag().location().toString();
                    default -> "";
                };
                if (value.getBytes(StandardCharsets.UTF_8).length > MAX_EDIT_VALUE_BYTES) return false;
            }
            return true;
        }

        /**
         * {@code orient} 块的严格编解码器：只接受 {@code target_relations}，显式 {@code null} 与
         * 未知字段都报错；数组内逐条解码，错误带元素下标。
         */
        public static final Codec<AiOrient> CODEC = new Codec<>() {

            @Override
            public <T> DataResult<Pair<AiOrient, T>> decode(DynamicOps<T> ops, T input) {
                MapLike<T> map = ops.getMap(input).result().orElse(null);
                if (map == null) return DataResult.error(() -> "orient 必须是 JSON 对象");
                for (Pair<T, T> entry : map.entries().toList()) {
                    DataResult<String> key = ops.getStringValue(entry.getFirst());
                    if (key.result().isEmpty()) return DataResult.error(() -> "orient 的字段名必须是字符串");
                    String field = key.result().orElseThrow();
                    if (!"target_relations".equals(field)) {
                        return DataResult.error(() -> "orient 包含未知字段 \"" + field
                                + "\"；只接受 target_relations");
                    }
                }
                Optional<T> rawRules = rawField(ops, map, "target_relations");
                if (rawRules.isEmpty()) return DataResult.success(Pair.of(AiOrient.EMPTY, ops.empty()));
                T rulesInput = rawRules.get();
                if (rulesInput.equals(ops.empty())) {
                    return DataResult.error(() -> "orient.target_relations 不能为 null");
                }
                return decodeRules(ops, rulesInput)
                        .map(rules -> Pair.of(new AiOrient(Optional.of(rules)), ops.empty()));
            }

            @Override
            public <T> DataResult<T> encode(AiOrient orient, DynamicOps<T> ops, T prefix) {
                var builder = ops.mapBuilder();
                if (orient.targetRelations().isEmpty()) return builder.build(prefix);
                DataResult<T> encoded = RULES_CODEC.encodeStart(ops, orient.targetRelations().get());
                return encoded.flatMap(value -> builder.add("target_relations", value).build(prefix));
            }
        };

        public static final StreamCodec<ByteBuf, AiOrient> STREAM_CODEC =
                ByteBufCodecs.fromCodec(CODEC, () -> NbtAccounter.create(128 * 1024));

        /** 规则表的编码入口；解码走 {@link #decodeRules}，以便错误带下标。 */
        private static final Codec<List<TargetRelationRule>> RULES_CODEC = TargetRelationRule.CODEC.listOf();

        /**
         * 整表解码，不跳过任何一条坏规则。
         *
         * @param ops 内容加载路径使用的数据操作器
         * @param input {@code target_relations} 的原始值
         * @return 保持书写顺序的不可变规则表；任一条失败时返回带下标的错误
         */
        private static <T> DataResult<List<TargetRelationRule>> decodeRules(DynamicOps<T> ops, T input) {
            var listReader = ops.getList(input).result().orElse(null);
            if (listReader == null) {
                return DataResult.error(() -> "orient.target_relations 必须是数组");
            }
            List<T> elements = new ArrayList<>();
            listReader.accept(elements::add);
            List<TargetRelationRule> rules = new ArrayList<>(elements.size());
            for (int index = 0; index < elements.size(); index++) {
                DataResult<TargetRelationRule> parsed = TargetRelationRule.CODEC.parse(ops, elements.get(index));
                var rule = parsed.result();
                if (rule.isEmpty()) {
                    int failingIndex = index;
                    String reason = parsed.error().map(DataResult.Error::message).orElse("规则无法解码");
                    return DataResult.error(() -> "orient.target_relations[" + failingIndex + "]: " + reason);
                }
                rules.add(rule.get());
            }
            return DataResult.success(List.copyOf(rules));
        }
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

    /** 型号里 {@code orient} 之外的字段，只在解码/编码时成对搬运。 */
    private record Base(BasicAttr basicAttr, ObserveAttr observe, DecideAttr decide, Optional<DriveAttr> drive,
                        BasicAiSoundAttr sounds) {
    }

    /**
     * basic_ai 的音效块——基础三音加两条目标提示音。
     *
     * <p>结构与其它子系统同一形态：{@code sounds} 是一个扁平对象，基础三音由
     * {@link BasicSoundAttr#basicSounds} 复用，本类型自己的音效另加字段。</p>
     *
     * <p>两条提示音都只是雷达提示，不参与任何判定：{@code target_locked} 在"从没有目标到有目标"
     * （含换到另一个目标）时响一次，{@code target_lost} 在"丢掉目标且同一 tick 的重扫没找到替代者"
     * 时响一次。两者缺省取 {@link BasicSoundAttr#SILENT}，不写就没有声音；一次目标变化最多响一声，
     * 因此不需要冷却字段。</p>
     *
     * @param basicSounds  基础音效（被摧毁 / 激活 / 失活）
     * @param targetLocked 锁定提示音；缺省静默
     * @param targetLost   脱锁且没有新目标时的提示音；缺省静默
     */
    public record BasicAiSoundAttr(BasicSoundAttr basicSounds, SoundEvent targetLocked, SoundEvent targetLost) {

        /** 缺省音效：基础三音取 {@link BasicSoundAttr#DEFAULT}，两条提示音静默。 */
        public static final BasicAiSoundAttr DEFAULT = new BasicAiSoundAttr(
                BasicSoundAttr.DEFAULT, BasicSoundAttr.SILENT, BasicSoundAttr.SILENT);

        public static final Codec<BasicAiSoundAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BasicSoundAttr.basicSounds(BasicAiSoundAttr::basicSounds),
                SoundEvent.DIRECT_CODEC.optionalFieldOf("target_locked", BasicSoundAttr.SILENT)
                        .forGetter(BasicAiSoundAttr::targetLocked),
                SoundEvent.DIRECT_CODEC.optionalFieldOf("target_lost", BasicSoundAttr.SILENT)
                        .forGetter(BasicAiSoundAttr::targetLost)
        ).apply(instance, BasicAiSoundAttr::new));
    }
}
