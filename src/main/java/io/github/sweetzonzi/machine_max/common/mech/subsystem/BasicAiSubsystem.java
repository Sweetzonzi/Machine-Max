package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicAiSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.AiOrient;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.DecideAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.FireAllocationAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreTable;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetRelation;
import io.github.sweetzonzi.machine_max.common.menu.BasicAiRelationsMenu;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import lombok.Getter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.Tag;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * basic_ai 子系统：在本端主线程按扫描距离发现活物，按型号定义的目标评分表在候选里择优，并向声明过的输出频道
 * 持续投递瞄准点与开火请求。
 * <p>
 * 它是 AI 类型里最简的一档：只有探测（{@code observe}）、交战条件与重选策略（{@code decide}）、
 * 目标评分表（{@code decide.target_scores}）与火力分配（{@code decide.fire_allocation}），不含提前量、
 * 火控解算、驾驶与协同。一台 AI 是什么角色由内容侧的实例名与 {@code aim_outputs} 接线表达，类型本身不带
 * 角色键；同一份型号接上瞄准输出就是炮手，将来接上驾驶输出（{@code move_outputs}）就是驾驶员。
 * <p>
 * 客户端与服务端各自选敌并发送本地火控信号；客户端的开火仅驱动表现。只有判为敌对的可见活物
 * 才能被选中和保持。关系判别优先读实例覆盖，再读型号定义的目标关系表：没有表时一律按敌对（旧 PvE 判别），有表时按书写
 * 顺序逐条匹配，未命中按未知处理。玩家目标在两种情形下都还要再过一道游戏模式门禁：创造模式玩家只有
 * 运行期调试开关打开时才按敌对处理，开关关闭时一律收敛为中立；旁观者始终不进入候选。
 * <p>
 * 关系表决定能不能选，重选策略决定何时比较候选，评分表决定同一候选档内先选谁。目标按扫描半径发现并保持，
 * 进到交战距离以内才请求开火。门外仍然跟瞄，并按扫描间隔寻找可交战目标；找到门内可见候选就换，
 * 不拿它与门外当前目标比总分，找不到就继续跟瞄、不请求开火。重选间隔为正时另有周期复评：到期重新比较门内
 * 与门外候选（门内优先），保留同一目标时点射相位不重置。单纯出了交战距离不算失效；死亡、移除、超出扫描
 * 半径、视线被挡或关系改变算失效，当 tick 清锁定并在完整扫描范围立即重获。
 * <p>
 * 瞄准点每 tick 都投递，扳机位按生效的射击节奏取值（见 {@link #advanceBurst()}）：停火段炮塔也继续跟随瞄准点，
 * 因此两轮之间的间歇不是"松手不管"，而是让机构在下一轮起手前收敛到目标上。
 */
public final class BasicAiSubsystem extends BasicSubsystem {

    private static final EntityDataAccessor<Boolean> DATA_CREATIVE_HOSTILE =
            SynchedEntityData.defineId(BasicAiSubsystem.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<CompoundTag> DATA_SETTINGS =
            SynchedEntityData.defineId(BasicAiSubsystem.class, EntityDataSerializers.COMPOUND_TAG);
    private static final String TAG_RELATIONS_OVERRIDE = "target_relations_override";
    private static final String TAG_ENGAGE_RANGE_OVERRIDE = "engage_range_override";
    private static final String TAG_FIRE_ALLOCATION_OVERRIDE = "fire_allocation_override";
    private static final String TAG_TARGET_SCORES_OVERRIDE = "target_scores_override";
    private static final String TAG_RETARGET_INTERVAL_OVERRIDE = "retarget_interval_ticks_override";
    private static volatile boolean creativePlayersAreHostile;

    private final BasicAiSubsystemAttr aiAttr;
    /**
     * 主线程读取实例覆盖，用于打开编辑会话。
     */
    @Getter
    private Settings settings = Settings.INHERIT;
    @Nullable
    private EntityTarget currentTarget;
    private int ticksUntilScan;
    /**
     * 距离下一次周期复评的游戏 tick 数；仅在重选间隔为正时有意义，获得或保留目标时重新计时。
     */
    private int retargetCountdown;
    private boolean hasPublishedControls;
    /**
     * 当前点射周期内已经走过的游戏 tick 数，每次重新取得目标时归零。
     */
    private int burstElapsedTicks;

    /** 一个已算过分的候选：瞄准点、距离与总分各只取一次，排序不反复读取实体。 */
    private record ScoredCandidate(EntityTarget target, Vec3 aimPoint, double distanceSq, double score) {
    }

    /**
     * 菜单提交、存档和同步共用的覆盖值。缺项各自取内容包默认。
     */
    public record Settings(AiOrient rules, Optional<Float> engageRange, Optional<FireAllocationAttr> fireAllocation,
                           Optional<TargetScoreTable> targetScores, Optional<Integer> retargetIntervalTicks) {
        public Settings(AiOrient rules, Optional<Float> engageRange, Optional<FireAllocationAttr> fireAllocation) {
            this(rules, engageRange, fireAllocation, Optional.empty(), Optional.empty());
        }

        public static final Settings INHERIT = new Settings(AiOrient.EMPTY, Optional.empty(), Optional.empty());
        private static final Codec<Integer> RETARGET_CODEC = Codec.INT.validate(ticks -> validRetarget(ticks)
                ? com.mojang.serialization.DataResult.success(ticks)
                : com.mojang.serialization.DataResult.error(() -> TAG_RETARGET_INTERVAL_OVERRIDE + " must be -1 or 1..1200"));
        public static final Codec<Settings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                AiOrient.CODEC.optionalFieldOf(TAG_RELATIONS_OVERRIDE, AiOrient.EMPTY).forGetter(Settings::rules),
                DecideAttr.ENGAGE_RANGE_CODEC.optionalFieldOf(TAG_ENGAGE_RANGE_OVERRIDE).forGetter(Settings::engageRange),
                FireAllocationAttr.CODEC.optionalFieldOf(TAG_FIRE_ALLOCATION_OVERRIDE).forGetter(Settings::fireAllocation),
                TargetScoreTable.CODEC.optionalFieldOf(TAG_TARGET_SCORES_OVERRIDE).forGetter(Settings::targetScores),
                RETARGET_CODEC.optionalFieldOf(TAG_RETARGET_INTERVAL_OVERRIDE).forGetter(Settings::retargetIntervalTicks)
        ).apply(instance, Settings::new));

        private static final StreamCodec<ByteBuf, TargetScoreTable> SCORE_NBT = ByteBufCodecs.fromCodec(
                TargetScoreTable.CODEC, () -> NbtAccounter.create(512 * 1024));
        private static final StreamCodec<ByteBuf, byte[]> SCORE_FRAME =
                ByteBufCodecs.byteArray(TargetScoreTable.MAX_TRANSPORT_BYTES);
        private static final StreamCodec<ByteBuf, TargetScoreTable> SCORE_STREAM = SCORE_FRAME.map(bytes -> {
            ByteBuf buffer = Unpooled.wrappedBuffer(bytes);
            try {
                var table = SCORE_NBT.decode(buffer);
                if (buffer.isReadable()) throw new DecoderException("Trailing target score data");
                return table;
            } finally {
                buffer.release();
            }
        }, Settings::scoreBytes);
        public static final StreamCodec<ByteBuf, Settings> STREAM_CODEC = StreamCodec.composite(
                AiOrient.STREAM_CODEC, Settings::rules,
                ByteBufCodecs.optional(ByteBufCodecs.FLOAT), Settings::engageRange,
                ByteBufCodecs.optional(StreamCodec.composite(
                        ByteBufCodecs.VAR_INT, FireAllocationAttr::burstTicks,
                        ByteBufCodecs.VAR_INT, FireAllocationAttr::burstPauseTicks, FireAllocationAttr::new)),
                Settings::fireAllocation,
                ByteBufCodecs.optional(SCORE_STREAM), Settings::targetScores,
                ByteBufCodecs.optional(ByteBufCodecs.VAR_INT), Settings::retargetIntervalTicks,
                Settings::new);

        private static byte[] scoreBytes(TargetScoreTable table) {
            var buffer = Unpooled.buffer();
            try {
                SCORE_NBT.encode(buffer, table);
                var bytes = new byte[buffer.readableBytes()];
                buffer.readBytes(bytes);
                return bytes;
            } finally {
                buffer.release();
            }
        }

        public static boolean validRetarget(int ticks) {
            return ticks == DecideAttr.NO_RETARGET || ticks > 0 && ticks <= DecideAttr.MAX_RETARGET_INTERVAL_TICKS;
        }

        public static boolean validScoreOverride(TargetScoreTable table) {
            return table.fitsEditLimits() && scoreBytes(table).length <= TargetScoreTable.MAX_TRANSPORT_BYTES;
        }

        public boolean fitsTargeting() {
            return retargetIntervalTicks.map(Settings::validRetarget).orElse(true)
                    && targetScores.map(Settings::validScoreOverride).orElse(true);
        }

        /** 严格读取同步快照，或仅剔除存档里损坏的新覆盖。 */
        public static Optional<Settings> decodeTag(CompoundTag tag, @Nullable java.util.function.Consumer<String> dropped) {
            var score = tag.get(TAG_TARGET_SCORES_OVERRIDE);
            var retarget = tag.get(TAG_RETARGET_INTERVAL_OVERRIDE);
            boolean badScore = score != null && !TargetScoreTable.CODEC.parse(NbtOps.INSTANCE, score).result()
                    .map(Settings::validScoreOverride).orElse(false);
            boolean badRetarget = retarget != null && (!tag.contains(TAG_RETARGET_INTERVAL_OVERRIDE, Tag.TAG_INT)
                    || !validRetarget(tag.getInt(TAG_RETARGET_INTERVAL_OVERRIDE)));
            if (badScore || badRetarget) {
                if (dropped == null) return Optional.empty();
                tag = tag.copy();
                if (badScore) {
                    tag.remove(TAG_TARGET_SCORES_OVERRIDE);
                    dropped.accept(TAG_TARGET_SCORES_OVERRIDE);
                }
                if (badRetarget) {
                    tag.remove(TAG_RETARGET_INTERVAL_OVERRIDE);
                    dropped.accept(TAG_RETARGET_INTERVAL_OVERRIDE);
                }
            }
            return CODEC.parse(NbtOps.INSTANCE, tag).result().filter(value -> value.rules().fitsEditLimits());
        }

        public static boolean validDistance(float value, float scanRange) {
            return Float.isFinite(value) && value > 0f && value <= scanRange;
        }

        public boolean fitsEngagement(float scanRange) {
            return engageRange.map(value -> validDistance(value, scanRange)).orElse(true)
                    && fireAllocation.map(fire -> fire.equals(FireAllocationAttr.DEFAULT)
                    || fire.isCyclic() && fire.burstTicks() <= FireAllocationAttr.MAX_TICKS
                    && fire.burstPauseTicks() <= FireAllocationAttr.MAX_TICKS).orElse(true);
        }
    }

    /**
     * 为宿主构造一个尚未选定目标的 basic_ai。
     *
     * @param owner 安装此子系统的宿主
     * @param name  子系统名称，也是信号寻址名
     * @param attr  型号参数与输出接线
     */
    public BasicAiSubsystem(ISubsystemHost owner, String name, BasicAiSubsystemAttr attr) {
        super(owner, name, attr);
        this.aiAttr = attr;
    }

    /**
     * 读取服务端运行期的创造模式敌对开关，供主线程的调试命令查询。
     *
     * @return 为 {@code true} 时，创造模式玩家可作为候选目标
     */
    public static boolean areCreativePlayersHostile() {
        return creativePlayersAreHostile;
    }

    /**
     * 在服务端主线程修改运行期调试开关。各 AI 在业务 tick 中将其写入同步状态。
     *
     * @param hostile 是否允许选择创造模式玩家；不影响旁观者过滤
     */
    public static void setCreativePlayersHostile(boolean hostile) {
        creativePlayersAreHostile = hostile;
    }

    /**
     * 在构造期声明两端共有的调试开关与实例规则状态。
     *
     * @param builder 子系统的同步数据构建器
     */
    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_CREATIVE_HOSTILE, false);
        builder.define(DATA_SETTINGS, new CompoundTag());
    }

    /**
     * 在本端主线程维持或重选目标，并向全部已声明的瞄准频道更新输入。
     * 服务端负责发布调试开关，客户端读取同步到的值。
     * <p>
     * 每个 tick 先复核当前目标；失效当 tick 清锁定、点射相位与计时，并在完整扫描范围内立即重获，没有替代者
     * 时撤销本 AI 的信号。有效目标在交战门内直接保持，门外按扫描间隔寻找门内替代者；重选间隔为正时另有
     * 一轮周期复评，它同时覆盖门内候选与门外候选。三条搜索路径共用同一套候选过滤、评分与按序视线检查。
     */
    @Override
    public void onTick() {
        super.onTick();
        Level level = getLevel();
        if (!level.isClientSide()) {
            getSynchedData().set(DATA_CREATIVE_HOSTILE, creativePlayersAreHostile);
        }
        if (!isActive() || isDestroyed() || getSubPart().isRemoved) {
            resetTargeting();
            return;
        }

        Vec3 origin = scanOrigin();
        BasicAiSubsystemStaticAttr model = aiAttr.getStaticAttribute();
        double range = model.getScanRange();
        double engageRange = settings.engageRange().orElseGet(model::getEngageRange);
        double engageRangeSq = engageRange * engageRange;
        int retargetInterval = retargetIntervalTicks();
        int scanInterval = model.getScanIntervalTicks();

        if (currentTarget != null && !isEligible(level, currentTarget, origin, range)) {
            dropTarget();
        }

        boolean periodicDue = retargetInterval > 0 && currentTarget != null && retargetCountdown <= 0;
        if (currentTarget == null) {
            if (ticksUntilScan <= 0) {
                EntityTarget found = findTarget(level, origin, range, null, false, engageRangeSq);
                if (found != null) {
                    currentTarget = found;
                    retargetCountdown = retargetInterval;
                }
                ticksUntilScan = scanInterval;
            }
        } else if (periodicDue) {
            // 周期复评同时覆盖门内与门外候选，因此到期时不必再单独跑一次门外搜索。
            adopt(findTarget(level, origin, range, currentTarget, true, engageRangeSq));
            retargetCountdown = retargetInterval;
            ticksUntilScan = scanInterval;
        } else if (currentTarget.point(1).distanceToSqr(origin) > engageRangeSq && ticksUntilScan <= 0) {
            // 门外替换不比较总分：只要门内存在可见候选就换，即使它比门外当前目标分数更低。
            EntityTarget replacement = findTarget(level, origin, engageRange, null, false, engageRangeSq);
            if (replacement != null) {
                adopt(replacement);
                retargetCountdown = retargetInterval;
            }
            ticksUntilScan = scanInterval;
        }

        if (ticksUntilScan > 0) ticksUntilScan--;
        if (currentTarget != null && retargetCountdown > 0) retargetCountdown--;

        if (currentTarget == null) {
            clearPublishedControls();
            return;
        }

        EntityTarget target = currentTarget;
        Vec3 aimPoint = target.point(1);
        boolean engaging = aimPoint.distanceToSqr(origin) <= engageRangeSq;
        // 一条信号同时给出瞄准点与扳机位：火控读到的归属者就是本 AI 自己，
        // 不存在"瞄着 A 点、扳机却来自另一个来源"的形态。
        AimInputSignal aim = new AimInputSignal(
                aimPoint, Vec2.ZERO, AimTargetState.Mode.WORLD, engaging && advanceBurst(), 0);
        for (String channel : aiAttr.getAimOutputs().keySet()) {
            sendSignalToAllTargets(channel, aim);
        }
        hasPublishedControls = true;
        // 与座位一致：只要还在下指令就每 tick 唤醒刚体，休眠中的炮塔不会响应伺服。
        getSubPart().getPart().assembly.activatePhysics();
    }

    /**
     * 主线程激活回调：从空目标开始查找，不沿用停用前的输入。
     */
    @Override
    public void onActive() {
        super.onActive();
        resetTargeting();
    }

    /**
     * 主线程停用回调：清空目标并撤销本 AI 的火控输入。
     */
    @Override
    public void onDisabled() {
        super.onDisabled();
        resetTargeting();
    }

    /**
     * 主线程摧毁回调：清空目标并撤销本 AI 的火控输入。
     */
    @Override
    public void onDestroyed() {
        super.onDestroyed();
        resetTargeting();
    }

    /**
     * 主线程拆离回调：在拆除信号接线前撤销本 AI 的输入并释放目标引用。
     */
    @Override
    public void onDetach() {
        resetTargeting();
        super.onDetach();
    }

    /**
     * 提供本 AI 的信号接线声明，供主线程解析接收者。
     *
     * @return 瞄准频道到目标地址列表的映射；未接线时为空
     */
    @Override
    public Map<String, List<String>> getTargetNames() {
        return aiAttr.getAimOutputs();
    }

    /**
     * 在本端主线程按扫描范围挑选下一个目标。
     * <p>
     * 候选先过 AABB、精确距离、活物过滤、敌对关系与创造模式门禁，再取分并排序，最后按序打方块视线，
     * 首个可见者胜出。排序键是「档位 → 总分降序 → 瞄准点距离平方升序 → 实体 UUID 升序」：只有
     * {@code tierByEngageRange} 为真（周期复评）时才分门内门外两档，其余路径只有一个档位。先排序后发射线，
     * 而不是为整批候选先打完射线：被挡的门内候选因此不会阻止选到可见的门外目标，射线条数也只到首个可见者为止。
     * <p>
     * 评分表为空时总分恒为 0，排序退化成"最近优先"，这条快路径不读取任何评分用的速度或耐久数据。
     *
     * @param level 本端世界，只能查询该世界当前已知的实体
     * @param origin 扫描原点，世界坐标（格）
     * @param range 大于零的扫描半径（格）
     * @param keep 本 tick 已通过复核、需要一并参与的下一个目标；没有时为 {@code null}
     * @param tierByEngageRange 是否先按交战门分档；只有正间隔的周期复评使用
     * @param engageRangeSq 交战门的平方（格²），仅用于分档
     * @return 排在最前且视线通畅的敌对活物；没有合格候选时为 {@code null}
     */
    @Nullable
    private EntityTarget findTarget(Level level, Vec3 origin, double range, @Nullable EntityTarget keep,
                                    boolean tierByEngageRange, double engageRangeSq) {
        TargetScoreTable scores = targetScores();
        boolean needsMotion = scores.needsMotion();
        boolean needsMaxHealth = scores.needsMaxHealth();
        Vec3 hostVelocity = needsMotion ? hostVelocity() : null;
        AABB searchBounds = new AABB(
                origin.x - range, origin.y - range, origin.z - range,
                origin.x + range, origin.y + range, origin.z + range);
        List<LivingEntity> candidates = new ArrayList<>(level.getEntitiesOfClass(LivingEntity.class, searchBounds,
                living -> isCandidate(level, living, origin, range)));
        if (keep != null && keep.entity() instanceof LivingEntity kept && !candidates.contains(kept)) {
            candidates.add(kept);
        }

        List<ScoredCandidate> scored = new ArrayList<>(candidates.size());
        for (LivingEntity candidate : candidates) {
            EntityTarget target = EntityTarget.of(candidate);
            Vec3 aimPoint = target.point(1);
            double distanceSq = aimPoint.distanceToSqr(origin);
            if (distanceSq > range * range) continue;
            if (relationTo(target) != TargetRelation.HOSTILE) continue;
            // 观测按表的样本需求取：空表、常量表与距离表一次都不读速度或耐久。
            double score = 0.0;
            if (!scores.isEmpty()) {
                Vec3 candidateVelocity = needsMotion ? targetVelocity(candidate) : null;
                double maxHealth = needsMaxHealth ? maxHealthOf(candidate) : Double.NaN;
                score = scores.score(candidate, TargetScoreRule.Sample.of(
                        origin, aimPoint, hostVelocity, candidateVelocity, maxHealth));
            }
            scored.add(new ScoredCandidate(target, aimPoint, distanceSq, score));
        }
        scored.sort(Comparator
                .comparingInt((ScoredCandidate candidate) ->
                        tierByEngageRange && candidate.distanceSq() > engageRangeSq ? 1 : 0)
                .thenComparing(Comparator.comparingDouble(ScoredCandidate::score).reversed())
                .thenComparingDouble(ScoredCandidate::distanceSq)
                .thenComparing(candidate -> candidate.target().entity().getUUID()));
        for (ScoredCandidate candidate : scored) {
            if (hasLineOfSight(level, origin, candidate.aimPoint())) return candidate.target();
        }
        return null;
    }

    /**
     * 在本端主线程读取宿主装配体的速度快照，单位格/秒，不乘 20。
     * <p>
     * 载具读核心在主线程汇总的形心速度；其它装配体读宿主子零件的物理快照。两种情况都不直接读原生刚体，
     * 也不给实体朝向当后备——没有样本时评分表里依赖运动的项按无贡献处理。
     *
     * @return 宿主速度；没有可用样本或数值非有限时为 {@code null}
     */
    @Nullable
    private Vec3 hostVelocity() {
        if (getOwner().getSubsystemController().getAssembly() instanceof VehicleCore core) {
            return TargetScoreRule.Sample.finite(core.getVelocity());
        }
        return TargetScoreRule.Sample.finite(SparkMathKt.toVec3(getSubPart().getLinearVelocity()));
    }

    /**
     * 在本端主线程读取候选的速度快照，单位格/秒。
     * <p>
     * 载具目标读代理绑定的载具核心速度，不读代理的 {@code deltaMovement}，也不乘 20；未绑定核心的代理
     * 没有可用样本。普通活物读原版已知移动量再乘 20（原版单位是格/游戏 tick）。远程玩家样本是近似值，
     * 只作为评分输入，不影响伤害归属。
     *
     * @param candidate 候选活物
     * @return 候选速度；载具未绑定核心或数值非有限时为 {@code null}
     */
    @Nullable
    private static Vec3 targetVelocity(LivingEntity candidate) {
        if (candidate instanceof MMVehicleEntity actor) {
            VehicleCore core = actor.getVehicleCore();
            return core == null ? null : TargetScoreRule.Sample.finite(core.getVelocity());
        }
        return TargetScoreRule.Sample.finite(candidate.getKnownMovement().scale(20.0));
    }

    /**
     * 在本端主线程读取候选的耐久上限。
     * <p>
     * 普通活物取最大生命，载具取整车耐久上限；这样代理原版属性范围不会影响评分读数。没有样本时返回
     * {@link Double#NaN}，不能当作读数 {@code 0} 去命中 {@code min: 0}。
     *
     * @param candidate 候选活物
     * @return 耐久上限；载具未绑定核心时为 {@link Double#NaN}
     */
    private static double maxHealthOf(LivingEntity candidate) {
        if (candidate instanceof MMVehicleEntity actor) {
            VehicleCore core = actor.getVehicleCore();
            return core == null ? Double.NaN : core.getMaxHp();
        }
        return candidate.getMaxHealth();
    }

    /**
     * 在本端主线程采纳一次搜索结论，只在实体身份改变时重置点射相位。
     * <p>
     * 目标接口由 Mixin 直接接入原版实体，同一个实体取到的永远是同一个 {@link EntityTarget} 实例，因此
     * 「同一实体再次入选」只比较实体身份，不重置点射相位。
     *
     * @param found 搜索结论；{@code null} 表示保留当前目标
     */
    private void adopt(@Nullable EntityTarget found) {
        if (found == null) return;
        if (currentTarget != null && currentTarget.entity() == found.entity()) return;
        currentTarget = found;
        burstElapsedTicks = 0;
    }

    /**
     * 主线程读取参与评分的规则表。
     * <p>
     * 型号是唯一的来源：实例覆盖不含评分表，因此这里直接读静态型号；选敌与计时都经这一个入口。
     *
     * @return 不可变评分表；空表表示只按距离择近
     */
    public TargetScoreTable targetScores() {
        return settings.targetScores().orElseGet(this::getDefaultTargetScores);
    }

    /**
     * 主线程读取周期复评间隔。
     *
     * @return {@link DecideAttr#NO_RETARGET} 表示不做周期复评；否则为 1 至 1200 的游戏 tick 数
     */
    public int retargetIntervalTicks() {
        return settings.retargetIntervalTicks().orElseGet(this::getDefaultRetargetIntervalTicks);
    }

    /**
     * 在本端主线程检查候选的存活、隐身、旁观模式与距离，不判断视线或关系。
     * <p>
     * 同维度比较只对保持中的目标有意义：新候选来自本世界的实体查询，而跨维度传送的玩家是同一个实例，
     * 靠这一条才能及时释放。
     *
     * @param level  本端世界
     * @param living 候选活物
     * @param origin 扫描原点，世界坐标（格）
     * @param range  大于零的扫描半径（格）
     * @return 候选仍在范围内且满足基本探测条件时为 {@code true}
     */
    private boolean isCandidate(Level level, LivingEntity living, Vec3 origin, double range) {
        if (living.level() != level || !living.isAlive() || living.isRemoved() || living.isInvisible()) return false;
        if (living instanceof Player player && player.isSpectator()) return false;
        if (living instanceof MMVehicleEntity actor) {
            VehicleCore targetVehicle = actor.getVehicleCore();
            if (targetVehicle == null || getOwner().getSubsystemController().getAssembly() == targetVehicle) {
                return false;
            }
        }
        return EntityTarget.of(living).point(1).distanceToSqr(origin) <= range * range;
    }

    /**
     * 在本端主线程按本 AI 的规则判别已观测的目标，不写目标状态。
     * <p>
     * 有规则表时按书写顺序匹配、第一次命中即返回（显式的 {@code unknown} 也算命中），未命中任何规则时
     * 按未知处理；没有规则表时一律按敌对（旧 PvE 判别）。两种情形都要再过一道玩家游戏模式门禁，见
     * {@link #gateCreativePlayer(LivingEntity, TargetRelation)}。这里不缓存任何单实体分类结果，目标换队伍、
     * 换游戏模式或标签变化都会在下一次调用中生效。
     *
     * @param target 待判别的目标
     * @return 目标相对于本台 AI 的关系
     */
    private TargetRelation relationTo(Target target) {
        if (!(target instanceof EntityTarget entityTarget) || !(entityTarget.entity() instanceof LivingEntity living)) {
            return TargetRelation.UNKNOWN;
        }
        return gateCreativePlayer(living, matchRelation(living));
    }

    /**
     * 在本端主线程按规则表或旧 PvE 规则给出初筛关系，不含玩家游戏模式门禁。
     *
     * @param living 待判别的活物
     * @return 规则表命中或旧行为给出的关系；有表但未命中时为未知
     */
    private TargetRelation matchRelation(LivingEntity living) {
        var rules = getEffectiveTargetRelations();
        if (rules.isEmpty()) return TargetRelation.HOSTILE;
        for (TargetRelationRule rule : rules.get()) {
            if (rule.matches(living)) return rule.relation();
        }
        return TargetRelation.UNKNOWN;
    }

    /**
     * 主线程读取型号定义里的默认规则。
     *
     * @return 型号的不可变配置；未声明表时为空
     */
    public Optional<List<TargetRelationRule>> getDefaultTargetRelations() {
        return aiAttr.getStaticAttribute().getOrient().targetRelations();
    }

    /**
     * 主线程提示维护口可用；AI 开关不限制配置。
     */
    @Override
    public boolean isInteractable() {
        return !isDestroyed() && !getSubPart().isRemoved();
    }

    /**
     * 服务端主线程处理维护口交互。
     */
    @Override
    public SignalResult onInteract(LivingEntity entity) {
        return entity instanceof ServerPlayer player && BasicAiRelationsMenu.open(player, this)
                ? SignalResult.CONSUME : SignalResult.PASS;
    }

    /**
     * 主线程读取当前参与匹配的规则表。
     *
     * @return 有覆盖时返回覆盖，否则返回型号默认；缺省保留旧 PvE 行为
     */
    public Optional<List<TargetRelationRule>> getEffectiveTargetRelations() {
        return settings.rules().targetRelations().or(this::getDefaultTargetRelations);
    }

    public float getScanRange() {
        return aiAttr.getStaticAttribute().getScanRange();
    }

    public float getDefaultEngageRange() {
        return aiAttr.getStaticAttribute().getEngageRange();
    }

    public FireAllocationAttr getDefaultFireAllocation() {
        return aiAttr.getStaticAttribute().getFireAllocation();
    }

    public TargetScoreTable getDefaultTargetScores() {
        return aiAttr.getStaticAttribute().getTargetScores();
    }

    public int getDefaultRetargetIntervalTicks() {
        return aiAttr.getStaticAttribute().getRetargetIntervalTicks();
    }

    /**
     * 服务端主线程原子替换实例覆盖并发布同步；等值提交不打断已有目标。
     *
     * @param override 已通过菜单校验的完整实例覆盖
     */
    public void applySettings(Settings override) {
        if (getLevel().isClientSide() || settings.equals(override)) return;
        var encoded = encodeSettings(override);
        replaceSettings(override);
        getSynchedData().set(DATA_SETTINGS, encoded);
    }

    private void replaceSettings(Settings override) {
        var relations = getEffectiveTargetRelations();
        float distance = settings.engageRange().orElseGet(this::getDefaultEngageRange);
        var fire = effectiveFireAllocation();
        int interval = retargetIntervalTicks();
        settings = override;
        if (!relations.equals(getEffectiveTargetRelations())
                || distance != settings.engageRange().orElseGet(this::getDefaultEngageRange)
                || !fire.equals(effectiveFireAllocation())) {
            resetTargeting();
        } else if (interval != retargetIntervalTicks()) {
            retargetCountdown = Math.max(0, retargetIntervalTicks());
        }
    }

    private FireAllocationAttr effectiveFireAllocation() {
        var fire = settings.fireAllocation().orElseGet(this::getDefaultFireAllocation);
        return fire.isCyclic() ? fire : FireAllocationAttr.DEFAULT;
    }

    /**
     * 主线程装入存档覆盖并填入同步字段，不在接线建立前发出控制信号。
     *
     * @param data 子系统运行数据；无法解码的覆盖采用内容包默认
     */
    @Override
    public void loadData(CompoundTag data) {
        super.loadData(data);
        var loaded = Settings.decodeTag(data, key -> MachineMax.LOGGER.warn(
                "子零件 {} 的 AI {} 配置覆盖 {} 无法读取，本项采用内容包默认", getSubPart().getId(), getName(), key));
        if (loaded.isEmpty()) logInvalidSettings();
        settings = loaded.orElse(Settings.INHERIT);
        if (settings.engageRange().filter(range -> !Settings.validDistance(range, getScanRange())).isPresent()) {
            MachineMax.LOGGER.warn("子零件 {} 的 AI {} 交战距离覆盖超出探测上限 {}，本项采用内容包默认",
                    getSubPart().getId(), getName(), getScanRange());
            settings = new Settings(settings.rules(), Optional.empty(), settings.fireAllocation(),
                    settings.targetScores(), settings.retargetIntervalTicks());
        }
        if (!settings.fitsEngagement(getScanRange())) {
            settings = new Settings(settings.rules(), settings.engageRange(), Optional.empty(),
                    settings.targetScores(), settings.retargetIntervalTicks());
        }
        getSynchedData().set(DATA_SETTINGS, encodeSettings(settings));
    }

    /**
     * 主线程写出实例覆盖，不把型号默认复制到存档。
     *
     * @param data 要写入的运行数据，允许复用
     * @return 写入后的同一复合标签
     */
    @Override
    public CompoundTag saveData(CompoundTag data) {
        super.saveData(data);
        data.remove(TAG_RELATIONS_OVERRIDE);
        data.remove(TAG_ENGAGE_RANGE_OVERRIDE);
        data.remove(TAG_FIRE_ALLOCATION_OVERRIDE);
        data.remove(TAG_TARGET_SCORES_OVERRIDE);
        data.remove(TAG_RETARGET_INTERVAL_OVERRIDE);
        return data.merge(encodeSettings(settings));
    }

    /**
     * 客户端主线程一次性解码同步快照。坏快照不覆盖本地有效状态。
     *
     * @param key 变动的字段
     */
    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (key.equals(DATA_SETTINGS) && getLevel().isClientSide()) {
            var decoded = Settings.decodeTag(getSynchedData().get(DATA_SETTINGS), null)
                    .filter(value -> value.fitsEngagement(getScanRange()));
            decoded.ifPresentOrElse(this::replaceSettings, this::logInvalidSettings);
        }
    }

    private static CompoundTag encodeSettings(Settings override) {
        return (CompoundTag) Settings.CODEC.encodeStart(NbtOps.INSTANCE, override).getOrThrow();
    }

    private void logInvalidSettings() {
        MachineMax.LOGGER.warn("子零件 {} 的 AI {} 配置覆盖无法读取", getSubPart().getId(), getName());
    }

    /**
     * 对玩家目标追加一道运行期游戏模式门禁：创造模式玩家只有在调试开关打开时才保持敌对。
     * <p>
     * 规则表与旧 PvE 判别给出的是初筛结果，这道门禁决定创造模式玩家最终算不算敌对：开关关闭时，
     * 哪怕表里明确写着玩家敌对也收敛为中立，避免内容配置把创造模式测试者变成靶子；开关打开后
     * 才按初筛结果生效。生存、冒险模式玩家不受这道门禁影响，旁观者更早就被候选过滤挡掉。
     *
     * @param living   待判别的活物
     * @param relation 初筛关系
     * @return 门禁后的关系；非敌对或非创造模式玩家时为原值
     */
    private TargetRelation gateCreativePlayer(LivingEntity living, TargetRelation relation) {
        if (relation != TargetRelation.HOSTILE) return relation;
        if (!(living instanceof Player player) || !player.isCreative()) return relation;
        return getSynchedData().get(DATA_CREATIVE_HOSTILE) ? relation : TargetRelation.NEUTRAL;
    }

    private boolean isVisibleHostile(Level level, Vec3 origin, Target target) {
        return hasLineOfSight(level, origin, target.point(1)) && relationTo(target) == TargetRelation.HOSTILE;
    }

    /**
     * 在本端主线程检查从扫描原点到瞄准点的方块遮挡。
     *
     * @param level    本端世界
     * @param origin   扫描原点，世界坐标（格）
     * @param aimPoint 目标瞄准点，世界坐标（格）
     * @return 射线未命中任何方块时为 {@code true}
     */
    private static boolean hasLineOfSight(Level level, Vec3 origin, Vec3 aimPoint) {
        BlockHitResult hit = level.clip(new ClipContext(
                origin, aimPoint, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, CollisionContext.empty()));
        return hit.getType() == HitResult.Type.MISS;
    }

    /**
     * 在本端主线程复核正在保持的目标：探测条件、视线与敌对关系都必须成立。
     *
     * @param level  本端世界
     * @param target 正在保持的目标
     * @param origin 扫描原点，世界坐标（格）
     * @param range  大于零的扫描半径（格）
     * @return 目标仍可继续攻击时为 {@code true}
     */
    private boolean isEligible(Level level, EntityTarget target, Vec3 origin, double range) {
        if (!(target.entity() instanceof LivingEntity living)) return false;
        return isCandidate(level, living, origin, range) && isVisibleHostile(level, origin, target);
    }

    /**
     * 在本端主线程推进点射节奏，给出本 tick 的扳机位。
     * <p>
     * {@code burst_ticks} 为 0 表示持续射击：直接返回 {@code true}，不累计相位。否则按
     * 「连打 {@code burst_ticks} → 停火 {@code burst_pause_ticks}」循环，停火段也每 tick 投递瞄准点，
     * 炮塔在间歇里继续收敛，下一轮起手就压在目标上。停火段也让发射器的扳机走一次释放，
     * 循环音效与炮口特效因此按现有停火路径收尾，不需要额外的发射器状态。
     * <p>
     * 只在交战门内调用：门外的 tick 不推进相位，于是目标从门外进到门内时从第一轮连打起手，
     * 出出进进也不会因为重置相位而每次都白拿一轮连打。
     *
     * @return 本 tick 是否请求开火
     */
    private boolean advanceBurst() {
        var fire = effectiveFireAllocation();
        int burstTicks = fire.burstTicks();
        if (burstTicks == 0) return true;
        boolean firing = burstElapsedTicks < burstTicks;
        int cycleTicks = burstTicks + fire.burstPauseTicks();
        burstElapsedTicks = burstElapsedTicks + 1 >= cycleTicks ? 0 : burstElapsedTicks + 1;
        return firing;
    }

    /**
     * 在本端主线程取得宿主子零件用于扫描的位置。
     *
     * @return 子零件位置的世界坐标（格）
     */
    private Vec3 scanOrigin() {
        var position = getSubPart().getPosition();
        return new Vec3(position.x, position.y, position.z);
    }

    /**
     * 在主线程放弃当前目标、归零点射相位、复位周期复评计时并解除扫描节流。
     * <p>
     * 点射相位必须随目标一起归零：新目标从第一轮连打开始，而不是继承上一个目标打到一半的相位。
     * 失效时把扫描计时清零，让本 tick 就能重扫；一直找不到目标时才由扫描间隔节流。
     */
    private void dropTarget() {
        currentTarget = null;
        burstElapsedTicks = 0;
        ticksUntilScan = 0;
        retargetCountdown = 0;
    }

    /**
     * 在主线程丢弃目标、重置扫描计时并撤销本 AI 曾发出的输入。
     */
    private void resetTargeting() {
        dropTarget();
        clearPublishedControls();
    }

    /**
     * 在主线程清空本 AI 的控制槽位，只写本发送者在各已声明瞄准频道上的槽位。<br>
     * 写 {@link EmptySignal} 而不是带 {@code firing=false} 的信号：没有目标时炮塔也不该继续跟随
     * 上一个目标点，槽位置空后火控这一路就回到"没有来源"。
     */
    private void clearPublishedControls() {
        if (!hasPublishedControls) return;
        for (String channel : aiAttr.getAimOutputs().keySet()) {
            sendSignalToAllTargets(channel, EmptySignal.INSTANCE);
        }
        hasPublishedControls = false;
    }
}
