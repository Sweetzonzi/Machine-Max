package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreference;
import io.github.sweetzonzi.machine_max.common.control.drive.AutoDriver;
import io.github.sweetzonzi.machine_max.common.control.drive.DriveCommand;
import io.github.sweetzonzi.machine_max.common.control.drive.PursuitDriver;
import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingSnapshot;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingTuning;
import io.github.sweetzonzi.machine_max.common.control.nav.Pose2D;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.mech.nav.ChassisFootprintResolver;
import io.github.sweetzonzi.machine_max.common.mech.nav.RouteNavigator;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicAiSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.AiOrient;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.DecideAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.DriveAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.FireAllocationAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreTable;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.BasicAiSoundAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetManager;
import io.github.sweetzonzi.machine_max.common.mech.target.PositionTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetRelation;
import io.github.sweetzonzi.machine_max.common.menu.BasicAiRelationsMenu;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.util.MMMath;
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
import java.util.function.Consumer;

/**
 * basic_ai 子系统：在本端主线程按扫描距离发现活物，按型号定义的目标评分表在候选里择优，并向声明过的输出频道
 * 持续投递瞄准点与开火请求；型号声明了 {@code drive} 块时，另在 {@code autopilot_move} 上向本装配体的车控
 * 投递驾驶输入。
 * <p>
 * 它是最简的一档：只有探测（{@code observe}）、交战条件与重选策略（{@code decide}）、
 * 目标评分表（{@code decide.target_scores}）、火力分配（{@code decide.fire_allocation}），以及一块可缺省的
 * 驾驶余量（{@code drive}），不含提前量、火控解算与规划。一台 AI 是什么角色由内容侧的实例名与
 * {@code aim_outputs} 接线表达，类型本身不带角色键：接上瞄准输出就是炮手，再写上 {@code drive} 块
 * 就能连驾驶员一起做。
 * <p>
 * 驾驶与瞄准是两条独立的循环：瞄准每 tick 都跑，驾驶只在两种情形下接管——目标在交战门外时自己开过去
 * （见 {@link #advancePursuit}），或命令侧装进了一条参考（{@link #beginAutopilot}，供调试与验收用，
 * 优先于追击）。两者都不影响瞄准：没有目标时车停着，没有参考时炮照打。追击的几何由
 * {@link PursuitDriver} 现画——起点取车控的控制点、方向取目标方向、包络与余量从车控静态属性与
 * {@code drive} 块现取。席位有人时驾驶整段让位（车控按输入频道顺序先读座位那条），人离开后从当时的
 * 位姿重新接管。
 * <p>
 * 追击的停与走是两档迟滞：目标出了交战门才开始追，进到交战门里侧减去一段容差（
 * {@link PursuitDriver#standoffDistance}）就刹停并交还车控，停在带内不追、目标再跑出去才重新起步。
 * 停车走的是与参考跑完同一条收尾路径——踩住脚刹到停，停稳才交还，而不是直接撤输入。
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
    /** 视线被遮挡后保留最后已知位置的短时记忆时长（tick，15 秒）：记忆期内继续压制射击并绕障追击。 */
    public static final int TARGET_MEMORY_TICKS = 300;

    /** 记忆追击靠近掩体时的最大停靠余量（格）：让载具绕出掩体重新建立视线而非停在墙后。 */
    private static final double MEMORY_PURSUIT_MAX_STANDOFF = 2.5;

    @Nullable
    private EntityTarget currentTarget;
    /** 短时记忆持有的原目标身份：用于判断目标死亡/改队失效，或在重获视线时立即切回实瞄。 */
    @Nullable
    private EntityTarget memoryTarget;
    /** 目标最后一次可见时的瞄准点：记忆期内压制射击与绕障追击只使用该冻结坐标，不穿墙透视。 */
    @Nullable
    private Vec3 memoryAimPoint;
    /** 主线程在一次记忆压制期间共用同一个位置目标。 */
    @Nullable
    private PositionTarget suppressionTarget;
    /** 剩余短时记忆 tick；归零时彻底放弃目标。 */
    private int memoryRemainingTicks;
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

    /** 驾驶环的控制周期（s）：与主线程 20 tps 一致。 */
    private static final double DRIVE_DT = 0.05;

    /** 参考跑完后制动到停的车速阈值（格/秒）：低于它就把输入交还车控，由自动手刹保持。 */
    private static final double PARK_SPEED = 0.5;

    /** 参考的采样间距（m）：短于车身长度，投影找垂足才够准。 */
    private static final double ROUTE_SPACING = 1.0;

    /**
     * 静止起步时的最小入口车速（格/秒）。
     *
     * <p>速度剖面在 {@code s = 0} 处的限速就是入口车速，而跟踪器的制动包络从当前弧长（距离 0）开始取样，
     * 于是“此处允许的车速 ≤ 入口车速”直接成为本拍指令。入口车速为 0 时这条式子把指令钉在 0 上：
     * 车的实际车速也是 0，速度环误差为零，车永远不动。因此静止起步要给一个最小入口车速，
     * 让剖面的第一拍就有一个正的限速，车先爬出去再按前向加速段加速。</p>
     */
    private static final double PULL_AWAY_SPEED = 1.0;

    /**
     * 跑完参考后的收尾指令：松油门、踩满脚刹。<br>
     * 直接撤输入会让车控在“没有来源”的分支里立刻拉起自动手刹，而手刹没有车速门限——参考跑完时
     * 车通常还有名义车速，那一下就是高速抱死。踩脚刹到停再由车控接管才是它自己的停车路径。
     */
    private static final DriveCommand PARKING_COMMAND = new DriveCommand(0.0, 0.0, 1.0);

    /** 已装上的参考；{@code null} 表示命令侧没有给本 AI 装参考。 */
    @Nullable
    private ReferencePath autopilotRoute;
    /** 与当前参考绑定的跟踪参数：两条余量在装参考时定下，换参考就重取。 */
    @Nullable
    private TrackingTuning autopilotTuning;
    /** 接管中的适配实例；换参考、跑完或让位时置空，跟踪器历史随之丢弃。 */
    @Nullable
    private AutoDriver autopilotDriver;
    /** 参考已跑完，正在制动到停。 */
    private boolean parking;
    /** 驾驶环解析出的车控；结构变化、停用或摧毁时置空。 */
    @Nullable
    private CarControllerSubsystem driveController;
    /** 与 {@link #driveController} 同生共死的转向包络；内容包给的极限不可用时为 {@code null}。 */
    @Nullable
    private SpeedEnvelope driveEnvelope;
    /** 与 {@link #driveController} 同生共死的刚性刚体簇底盘包络缓存；结构变化时失效。 */
    @Nullable
    private ChassisFootprintResolver.ChassisProfile chassisProfile;
    /** 多段路径导航与后台异步规划执行器。 */
    private final RouteNavigator routeNavigator = new RouteNavigator();
    /** 本 AI 是否在 {@link CarControllerSubsystem#AUTOPILOT_MOVE} 上留着自己写的槽位。 */
    private boolean hasPublishedDrive;
    /** 追击制导；结构变化、车控或包络失效时随 {@link #releaseDrive()} 一起置空。 */
    @Nullable
    private PursuitDriver pursuitDriver;
    /** 正在接近目标：目标出交战门时起步，进到停车带内或目标消失时清除。 */
    private boolean pursuing;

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
     * 主线程每 tick 的两件事：先维持或重选目标并投递瞄准，再推进自动驾驶。
     * <p>
     * 两件事各自独立失效：没有目标只撤瞄准，不接管行驶时驾驶环整段跳过，所以一台只会瞄准的 AI
     * 与一台只会开车的 AI 走的是同一条 tick 路径，不必为角色分叉。
     */
    @Override
    public void onTick() {
        super.onTick();
        updateTargeting();
        updateDrive();
    }

    /**
     * 在本端主线程维持或重选目标，并向全部已声明的瞄准频道更新输入。
     * 服务端负责发布调试开关，客户端读取同步到的值。
     * <p>
     * 每个 tick 先复核当前目标；失效当 tick 清锁定、点射相位与计时，并在完整扫描范围内立即重获，没有替代者
     * 时撤销本 AI 的信号。有效目标在交战门内直接保持，门外按扫描间隔寻找门内替代者；重选间隔为正时另有
     * 一轮周期复评，它同时覆盖门内候选与门外候选。三条搜索路径共用同一套候选过滤、评分与按序视线检查。
     */
    private void updateTargeting() {
        Level level = getLevel();
        if (!level.isClientSide()) {
            getSynchedData().set(DATA_CREATIVE_HOSTILE, creativePlayersAreHostile);
        }
        if (!isActive() || isDestroyed() || getSubPart().isRemoved) {
            resetTargeting();
            return;
        }

        // 目标的有无变化要在本 tick 结束时才知道（丢目标与同一 tick 的重新捕获是一对动作），
        // 因此先记下进这一 tick 时手里有没有目标（含短时记忆中的目标，避免进记忆瞬间误播脱锁音）。
        EntityTarget targetBefore = currentTarget != null ? currentTarget : memoryTarget;
        Vec3 origin = scanOrigin();
        BasicAiSubsystemStaticAttr model = aiAttr.getStaticAttribute();
        double range = model.getScanRange();
        double engageRange = settings.engageRange().orElseGet(model::getEngageRange);
        double engageRangeSq = engageRange * engageRange;
        int retargetInterval = retargetIntervalTicks();
        int scanInterval = model.getScanIntervalTicks();

        if (currentTarget != null) {
            if (!isAliveHostileCandidate(level, currentTarget, origin, range)) {
                dropTarget();
                clearMemory();
            } else if (!hasLineOfSight(level, origin, currentTarget.point(1))) {
                // 仅视线被遮挡：转入短时记忆，保留最后已知坐标继续压制并绕障追击
                if (memoryTarget != currentTarget || memoryAimPoint == null) {
                    memoryTarget = currentTarget;
                    memoryAimPoint = currentTarget.point(1);
                }
                memoryRemainingTicks = TARGET_MEMORY_TICKS;
                currentTarget = null;
                ticksUntilScan = 0;
                retargetCountdown = 0;
            }
        }

        if (currentTarget == null && memoryTarget != null) {
            if (!isAliveHostileCandidate(level, memoryTarget, origin, range)) {
                clearMemory();
            } else if (hasLineOfSight(level, origin, memoryTarget.point(1))) {
                // 目标重新露面：立刻恢复实瞄，保留点射相位
                currentTarget = memoryTarget;
                memoryAimPoint = currentTarget.point(1);
                memoryRemainingTicks = TARGET_MEMORY_TICKS;
                retargetCountdown = retargetInterval;
            }
        }

        boolean periodicDue = retargetInterval > 0 && currentTarget != null && retargetCountdown <= 0;
        if (currentTarget == null) {
            if (ticksUntilScan <= 0) {
                EntityTarget found = findTarget(level, origin, range, null, false, engageRangeSq);
                if (found != null) {
                    boolean sameAsMemory = memoryTarget != null && memoryTarget.entity() == found.entity();
                    currentTarget = found;
                    if (!sameAsMemory) {
                        burstElapsedTicks = 0;
                    }
                    memoryTarget = found;
                    memoryAimPoint = found.point(1);
                    memoryRemainingTicks = TARGET_MEMORY_TICKS;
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

        if (currentTarget != null) {
            EntityTarget target = currentTarget;
            Vec3 aimPoint = target.point(1);
            memoryTarget = target;
            memoryAimPoint = aimPoint;
            memoryRemainingTicks = TARGET_MEMORY_TICKS;
            boolean engaging = aimPoint.distanceToSqr(origin) <= engageRangeSq;
            // 一条信号同时给出瞄准点与扳机位：火控读到的归属者就是本 AI 自己，
            // 不存在"瞄着 A 点、扳机却来自另一个来源"的形态。
            AimInputSignal aim = new AimInputSignal(
                    aimPoint, Vec2.ZERO, AimTargetState.Mode.WORLD, engaging && advanceBurst(), 0,
                    target.entity() instanceof MMVehicleEntity actor ? actor.getVehicleCore() : target,
                    new AimInputSignal.Origin(0, null, null, true, false), origin,
                    model.getDecide().aimToleranceDeg().orElse(null));
            for (String channel : aiAttr.getAimOutputs().keySet()) {
                sendSignalToAllTargets(channel, SignalPins.AIM_FIRE, aim);
            }
            hasPublishedControls = true;
            // 与座位一致：只要还在下指令就每 tick 唤醒刚体，休眠中的炮塔不会响应伺服。
            getSubPart().getPart().assembly.activatePhysics();
            playTargetChangeCue(targetBefore);
            return;
        }

        if (memoryTarget != null && memoryAimPoint != null && memoryRemainingTicks > 0) {
            memoryRemainingTicks--;
            boolean engaging = memoryAimPoint.distanceToSqr(origin) <= engageRangeSq;
            // 记忆点只供压制瞄准和逐弹装订，火控不能通过活动目标读到掩体后的移动。
            if (suppressionTarget == null || suppressionTarget.position() != memoryAimPoint) {
                suppressionTarget = new PositionTarget(memoryAimPoint);
            }
            AimInputSignal suppress = new AimInputSignal(
                    memoryAimPoint, Vec2.ZERO, AimTargetState.Mode.WORLD, engaging && advanceBurst(), 0,
                    suppressionTarget,
                    new AimInputSignal.Origin(0, null, null, true, false), origin,
                    model.getDecide().suppressionToleranceDeg().orElse(null));
            for (String channel : aiAttr.getAimOutputs().keySet()) {
                sendSignalToAllTargets(channel, SignalPins.AIM_FIRE, suppress);
            }
            hasPublishedControls = true;
            getSubPart().getPart().assembly.activatePhysics();
            if (memoryRemainingTicks <= 0) {
                clearMemory();
            }
            playTargetChangeCue(targetBefore);
            return;
        }

        clearMemory();
        clearPublishedControls();
        playTargetChangeCue(targetBefore);
    }

    /**
     * 目标的有无变化各响一声：拿到（或换到）一个目标播锁定音，丢了目标且没有替代者播脱锁音。
     *
     * <p>判据是"本 tick 开始时的目标"与"本 tick 结束时的目标"是否同一个实例——同一实体取到的
     * {@link EntityTarget} 恒为同一实例，因此绝大多数 tick 在这里直接返回，不会因为按扫描间隔
     * 反复复评而重复发声，也不需要冷却计时。两条音都只在客户端播放（见
     * {@link BasicSubsystem#playLifecycleSound}），不参与服务端任何判定。</p>
     *
     * @param before 本 tick 开始时的目标；{@code null} 表示当时没有目标
     */
    private void playTargetChangeCue(@Nullable EntityTarget before) {
        EntityTarget after = currentTarget != null ? currentTarget : memoryTarget;
        if (before == after) return;
        BasicAiSoundAttr sounds = aiAttr.getStaticAttribute().getSounds();
        playLifecycleSound(after == null ? sounds.targetLost() : sounds.targetLocked());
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
     * 主线程停用回调：清空目标并撤销本 AI 的火控输入与驾驶输入。
     */
    @Override
    public void onDisabled() {
        super.onDisabled();
        resetTargeting();
        stopAutopilot();
    }

    /**
     * 主线程摧毁回调：清空目标并撤销本 AI 的火控输入与驾驶输入。
     */
    @Override
    public void onDestroyed() {
        super.onDestroyed();
        resetTargeting();
        stopAutopilot();
    }

    /**
     * 主线程拆离回调：在拆除信号接线前撤销本 AI 的输入并释放目标引用。
     */
    @Override
    public void onDetach() {
        resetTargeting();
        stopAutopilot();
        super.onDetach();
    }

    /**
     * 主线程结构变化回调：撤回驾驶输入并丢弃车控与包络的缓存。
     *
     * <p>结构一变，缓存的车控引用就可能指向已摘掉的零件。参考留着——它是一份装上的指令，
     * 不随零件存亡消失；下一次 tick 重新解析到车控后从当时的位姿继续。</p>
     */
    @Override
    public void onVehicleStructureChanged() {
        super.onVehicleStructureChanged();
        releaseDrive();
        driveController = null;
        driveEnvelope = null;
        chassisProfile = null;
        pursuitDriver = null;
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
        AABB searchBounds = TargetManager.boundsAround(origin, range);
        List<LivingEntity> candidates = new ArrayList<>();
        TargetManager.forEachEntityTarget(level, LivingEntity.class, searchBounds,
                living -> isCandidate(level, living, origin, range),
                target -> candidates.add((LivingEntity) target.entity()));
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
     * 在本端主线程检查目标是否依然存活、同维度、未隐身、在扫描范围内且关系为敌对（不检查视线）。
     */
    private boolean isAliveHostileCandidate(Level level, EntityTarget target, Vec3 origin, double range) {
        if (!(target.entity() instanceof LivingEntity living)) return false;
        return isCandidate(level, living, origin, range) && relationTo(target) == TargetRelation.HOSTILE;
    }

    /** 本 AI 当前是否正处于“丢失视线后的短时记忆压制”状态。 */
    public boolean isSuppressingMemory() {
        return currentTarget == null && memoryTarget != null && memoryAimPoint != null && memoryRemainingTicks > 0;
    }

    /** 读取短时记忆保存的最后已知瞄准点（不在记忆态时返回 {@code null}）。 */
    @Nullable
    public Vec3 memoryAimPoint() {
        return isSuppressingMemory() ? memoryAimPoint : null;
    }

    private void clearMemory() {
        memoryTarget = null;
        memoryAimPoint = null;
        suppressionTarget = null;
        memoryRemainingTicks = 0;
    }

    /**
     * 在主线程丢弃目标、重置扫描计时并撤销本 AI 曾发出的输入。
     */
    private void resetTargeting() {
        dropTarget();
        clearMemory();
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
            sendSignalToAllTargets(channel, SignalPins.AIM_FIRE, EmptySignal.INSTANCE);
        }
        hasPublishedControls = false;
    }

    // ===== 自动驾驶 =====

    /**
     * 主线程：本型号是否被允许接管行驶。
     *
     * <p>准入就是型号静态属性里的 {@code drive} 块：没有这一块的 AI 只瞄准，连参考都装不上。
     * 它与余量写在同一个块里，是因为一辆车要不要自动驾驶、以及开得多保守，是同一个内容决策。</p>
     *
     * @return 静态属性声明了 {@code drive} 块时为 {@code true}
     */
    public boolean canDrive() {
        return aiAttr.getStaticAttribute().getDrive().isPresent();
    }

    /**
     * 主线程：以本车此刻的控制点为起点、车头方向为切线装一条参考，并从下一个 tick 起接管行驶。
     *
     * <p>参考由调用方画几何、由本方法定位与收边：起点必须是车控的控制点（与阿克曼转角、跟踪器的入口
     * 同一个点，取车身原点会让弯道切内角），切线必须是车头的世界方向，入口车速必须取当前车速——
     * 拿静止起步的剖面去接一辆正在跑的车，第一拍就会因为“限速为零”而满刹车。包络与余量同样在这里
     * 从车控静态属性与 {@code drive} 块取出，调用方不必知道跟踪律吃哪些参数。</p>
     *
     * <p>装参考会先撤掉上一条的输入与跟踪器历史：转向偏置、车速积分与上一拍航向不能跨参考延续，
     * 否则新参考的第一拍会带着旧参考学到的偏置打一把舵。</p>
     *
     * @param geometry 在已定位的构造器上追加路段，参数非空且至少追加一段
     * @param nominalSpeed 参考的名义车速（m/s），须为有限正数
     * @return 装上参考时为 {@code true}；型号没有 {@code drive} 块、找不到车控、位姿不可用，
     *         或按该车速入场不可行时为 {@code false}，此时不接管行驶
     */
    public boolean beginAutopilot(Consumer<ReferencePath.Builder> geometry, double nominalSpeed) {
        if (getLevel().isClientSide() || !isActive() || isDestroyed() || getSubPart().isRemoved) {
            return false;
        }
        DriveAttr config = aiAttr.getStaticAttribute().getDrive().orElse(null);
        if (config == null) return false;
        CarControllerSubsystem controller = driveController();
        if (controller == null || driveEnvelope == null) return false;

        Vector3f start = controlPoint(controller);
        Vector3f front = controller.getSubPart().getFrontVector();
        double heading = AutoDriver.headingOf(front.x, front.z);
        if (!isUsablePose(start, heading)) return false;

        TrackingTuning tuning = TrackingTuning.defaults(config.corneringMargin(), config.brakingMargin());
        double entrySpeed = Math.max(controller.speed, PULL_AWAY_SPEED);
        ReferencePath route;
        try {
            ReferencePath.Builder builder = ReferencePath.builder(ROUTE_SPACING)
                    .startAt(start.x, start.z, heading);
            geometry.accept(builder);
            route = builder.build(nominalSpeed, entrySpeed, driveEnvelope, tuning);
        } catch (IllegalArgumentException rejected) {
            // 命令侧的几何与车速是外部输入：弯太急、段为空、车速非正都在这里退化成一条可读的失败原因。
            MachineMax.LOGGER.warn("子零件 {} 的 AI {} 装不出这条参考，本车不接管行驶：{}",
                    getSubPart().getId(), getName(), rejected.getMessage());
            return false;
        }
        stopAutopilot();
        autopilotRoute = route;
        autopilotTuning = tuning;
        return true;
    }

    /**
     * 主线程：使用混合 A* 规划器规划并驶向指定世界坐标（可选终朝向），供 {@code /mm autodrive goto} 使用。
     *
     * <p>主线程仅采集局部 {@code NavGrid} 快照，搜索在后台工作线程执行；结果返回后按单向段依次跟踪，
     * 换向点自动刹停切段。优先级与 {@link #beginAutopilot} 同级，高于追击制导。</p>
     *
     * @param goalX 目标世界 X（格）
     * @param goalZ 目标世界 Z（格）
     * @param goalHeading 可选终朝向（rad，与 {@code AutoDriver.headingOf} 同口径）；为 {@code null} 时只约束位置
     * @param nominalSpeed 名义巡航车速（m/s），须为正
     * @return 采样成功并提交后台规划时返回 {@code true}
     */
    public boolean beginNavigateTo(double goalX, double goalZ, @Nullable Double goalHeading, double nominalSpeed) {
        if (getLevel().isClientSide() || !isActive() || isDestroyed() || getSubPart().isRemoved) {
            return false;
        }
        if (!Double.isFinite(goalX) || !Double.isFinite(goalZ)
                || (goalHeading != null && !Double.isFinite(goalHeading))
                || !Double.isFinite(nominalSpeed) || nominalSpeed <= 0.0) {
            return false;
        }
        DriveAttr config = aiAttr.getStaticAttribute().getDrive().orElse(null);
        if (config == null) return false;
        CarControllerSubsystem controller = driveController();
        ChassisFootprintResolver.ChassisProfile profile = chassisProfile(controller);
        if (controller == null || driveEnvelope == null || profile == null) return false;

        Vector3f start = controlPoint(controller);
        Vector3f front = controller.getSubPart().getFrontVector();
        double heading = AutoDriver.headingOf(front.x, front.z);
        if (!isUsablePose(start, heading)) return false;

        stopAutopilot();
        TrackingTuning tuning = TrackingTuning.defaults(config.corneringMargin(), config.brakingMargin());
        double refGroundY = controller.getSubPart().getPosition().y + profile.bottomOffsetY();
        return routeNavigator.startGoto(
                getLevel(), new Pose2D(start.x, start.z, heading), refGroundY,
                goalX, goalZ, goalHeading, nominalSpeed, profile, driveEnvelope, tuning);
    }

    /** 主线程：读取多段路径导航的状态摘要，供 {@code /mm autodrive status} 打印。 */
    public String autopilotNavStatus() {
        return routeNavigator.statusSummary();
    }

    /** 主线程：当前是否正在执行混合 A* 点到点导航。 */
    public boolean isNavigatingGoto() {
        return routeNavigator.isGotoActive();
    }

    /**
     * 主线程：撤掉本 AI 的驾驶输入并放弃当前参考、导航与追击状态。
     *
     * <p>参考、跟踪器历史与追击状态一起丢弃：再一次 {@link #beginAutopilot} 会从当时的位姿重新起算，
     * 不会接续上一条参考的偏置与积分；追击则在下一次目标出交战门时重新起步。</p>
     */
    public void stopAutopilot() {
        releaseDrive();
        autopilotRoute = null;
        autopilotTuning = null;
    }

    /**
     * 主线程：不再跑这条参考，但先踩住脚刹停稳，停稳后才把输入交还车控。
     *
     * <p>正在跑的时候直接 {@link #stopAutopilot()} 是急活：来源当场消失，车控只能按车速自己收尾，
     * 高速下往往只剩滑行。收尾与调试停止都要的是“刹车到停”，也就是参考跑完后的同一段处置
     * （{@code parking}）；因此这里只立一个标志，由 {@link #updateDrive()} 继续投递制动指令。</p>
     *
     * <p>本 AI 此刻没有在下发驾驶指令时无从收尾：参考装了但还没跑第一拍、追击没起步、
     * 或者已经交还车控——这些情形一律返回 {@code false}，不立一个永远不会被消费的收尾标志。</p>
     *
     * @return 已经开始收尾返回 {@code true}；本来就没接管行驶、或已经处于收尾时返回 {@code false}
     */
    public boolean beginParking() {
        if (parking || (autopilotRoute == null && !routeNavigator.isGotoActive() && !hasPublishedDrive)) return false;
        routeNavigator.cancel();
        parking = true;
        return true;
    }

    /**
     * 主线程：读取本 AI 的自动驾驶读数，供调试命令与后续叠层使用。
     *
     * @return 最近一拍的跟踪输出；没有接管行驶、或刚装上参考还没跑第一拍时为 {@code null}
     */
    @Nullable
    public TrackingSnapshot autopilotSnapshot() {
        if (autopilotDriver != null) return autopilotDriver.snapshot();
        TrackingSnapshot navSnap = routeNavigator.activeSnapshot();
        if (navSnap != null) return navSnap;
        return pursuitDriver == null ? null : pursuitDriver.snapshot();
    }

    /**
     * 主线程：读取当前装上的参考。
     *
     * <p>追击与混合 A* 导航也有活动参考，因此调试命令在行驶期间同样读得到读数；
     * 没有接管行驶时全部来源都为空。</p>
     *
     * @return 参考；不接管行驶时为 {@code null}
     */
    @Nullable
    public ReferencePath autopilotRoute() {
        if (autopilotRoute != null) return autopilotRoute;
        ReferencePath navRef = routeNavigator.activeReference();
        if (navRef != null) return navRef;
        return pursuitDriver == null ? null : pursuitDriver.reference();
    }

    /**
     * 主线程：推进一拍驾驶，命令侧装过参考时跑那条，否则跑追击。
     *
     * <p>顺序是「失效先撤 → 让位 → 收尾 → 命令侧的参考 → 追击」。失效、人类接管与位姿不可用
     * 共用同一个出口 {@link #releaseDrive()}：撤回本 AI 在 {@code autopilot_move} 上的槽位、
     * 丢掉跟踪器与追击状态。其中让位不靠撤槽位成立——{@code autopilot_move} 排在内容包声明的乘员频道
     * 之后，席位有人时车控读到的是玩家那一份；撤槽位是为了不留一条陈旧指令：席位一空，座位把移动频道
     * 写成 {@link EmptySignal}，车控随即往下一条频道找，槽里若还留着坐进来之前的那一脚油门，
     * 就会按它走一拍。人离开后从当时的位姿重新接管（历史已丢，因此不会带着人类驾驶期间的偏置跳一下）。</p>
     *
     * <p>命令侧的参考优先于追击：{@code /mm autodrive} 装参考时会先 {@link #stopAutopilot()}，
     * 追击状态随之清空；参考跑完停稳以后，追击在目标仍处于门外时重新起步。</p>
     */
    private void updateDrive() {
        if (getLevel().isClientSide()) return;
        if (!isActive() || isDestroyed() || getSubPart().isRemoved) {
            stopAutopilot();
            return;
        }
        // 既没有命令侧装上的参考或导航、型号又不允许驾驶：整段跳过，免去每 tick 一次车控解析。
        if (autopilotRoute == null && !routeNavigator.isGotoActive() && !canDrive()) return;
        CarControllerSubsystem controller = driveController();
        if (controller == null || driveEnvelope == null) {
            releaseDrive();
            return;
        }
        if (ControlPreference.hasHumanDriver(controller)) {
            releaseDrive();
            return;
        }
        if (parking) {
            parkDrive(controller);
            return;
        }
        if (autopilotRoute != null) {
            advanceAutopilotRoute(controller);
            return;
        }
        if (routeNavigator.isGotoActive()) {
            advanceGoto(controller);
            return;
        }
        advancePursuit(controller);
    }

    /**
     * 主线程：推进一拍混合 A* 点到点导航（{@code /mm autodrive goto}）。
     */
    private void advanceGoto(CarControllerSubsystem controller) {
        DriveAttr config = aiAttr.getStaticAttribute().getDrive().orElse(null);
        ChassisFootprintResolver.ChassisProfile profile = chassisProfile(controller);
        if (config == null || profile == null || driveEnvelope == null) {
            releaseDrive();
            return;
        }
        Vector3f point = controlPoint(controller);
        Vector3f front = controller.getSubPart().getFrontVector();
        double heading = AutoDriver.headingOf(front.x, front.z);
        float speed = controller.speed;
        if (!isUsablePose(point, heading) || !Float.isFinite(speed)) {
            releaseDrive();
            return;
        }
        TrackingTuning tuning = TrackingTuning.defaults(config.corneringMargin(), config.brakingMargin());
        double refGroundY = controller.getSubPart().getPosition().y + profile.bottomOffsetY();
        RouteNavigator.StepOutcome outcome = routeNavigator.tickGoto(
                getLevel(), new Pose2D(point.x, point.z, heading), refGroundY, speed, profile, driveEnvelope, tuning);
        if (outcome.arrived() || outcome.failed()) {
            parking = true;
            return;
        }
        if (outcome.command() != null) {
            publishDrive(controller, outcome.command());
            getSubPart().part.assembly.activatePhysics();
        }
    }

    /**
     * 主线程：跑一拍命令侧装上的参考。
     *
     * @param controller 本装配体的车控
     */
    private void advanceAutopilotRoute(CarControllerSubsystem controller) {
        if (autopilotDriver == null) {
            autopilotDriver = new AutoDriver(autopilotRoute, driveEnvelope, autopilotTuning);
        }
        Vector3f point = controlPoint(controller);
        Vector3f front = controller.getSubPart().getFrontVector();
        double heading = AutoDriver.headingOf(front.x, front.z);
        float speed = Math.max(controller.speed, 0.0f);
        if (!isUsablePose(point, heading) || !Float.isFinite(speed)) {
            // 位姿是物理量：同步数据里出现非有限数时不喂给跟踪器，它会当场抛出并打断整个服务端 tick。
            releaseDrive();
            return;
        }
        TrackingSnapshot snapshot = autopilotDriver.advance(
                new Vec3(point.x, point.y, point.z), heading, speed, DRIVE_DT);
        publishDrive(controller, snapshot.command());
        if (autopilotDriver.finished()) parking = true;
        // 与座位一致：只要还在下指令就每 tick 唤醒刚体，休眠中的车不会响应踏板。
        getSubPart().part.assembly.activatePhysics();
    }

    /**
     * 主线程：推进一拍追击制导。
     *
     * <p>三档判断：没有目标就收尾停车；在交战门内且没在追就什么都不做（只管打）；在追就按停车点画参考。
     * 起步与停车用两个不同的门槛——门外才起步、进到门里侧再减掉容差才停，两者之间的宽度就是迟滞带，
     * 目标在门口来回漂不会变成一起一停。收尾一旦开始就不再重新起步：剩余距离进到制动距离以内时
     * 交给刹停程序，停稳后由车控的自动手刹保持，目标重新跑出交战门才会再追。</p>
     *
     * @param controller 本装配体的车控
     */
    private void advancePursuit(CarControllerSubsystem controller) {
        DriveAttr config = aiAttr.getStaticAttribute().getDrive().orElse(null);
        if (config == null) return;
        boolean inMemory = currentTarget == null && memoryTarget != null && memoryAimPoint != null
                && memoryRemainingTicks > 0;
        Vec3 aim = currentTarget != null ? currentTarget.point(1) : (inMemory ? memoryAimPoint : null);
        if (aim == null) {
            if (!pursuing) return;
            pursuing = false;
            routeNavigator.cancel();
            beginParking();
            return;
        }
        Vector3f point = controlPoint(controller);
        Vector3f front = controller.getSubPart().getFrontVector();
        double heading = AutoDriver.headingOf(front.x, front.z);
        float signedSpeed = controller.speed;
        if (!isUsablePose(point, heading) || !Float.isFinite(signedSpeed)) {
            releaseDrive();
            return;
        }
        float forwardSpeed = Math.max(signedSpeed, 0.0f);
        Vec3 here = new Vec3(point.x, point.y, point.z);
        double distance = Math.hypot(aim.x - here.x, aim.z - here.z);
        double engageRange = settings.engageRange().orElseGet(aiAttr.getStaticAttribute()::getEngageRange);
        PursuitDriver driver = pursuitDriver(config);
        if (driver == null) return;

        double normalStandoff = PursuitDriver.standoffDistance(engageRange);
        // 短时记忆中目标躲在掩体后：主动逼近最后已知位置附近以绕出掩体重新建立视线
        double standoff = inMemory ? Math.min(normalStandoff, MEMORY_PURSUIT_MAX_STANDOFF) : normalStandoff;
        double startThreshold = inMemory ? standoff + 1.5 : engageRange;

        if (!pursuing) {
            if (distance <= startThreshold) return;
            // 上一次接手（人类驾驶、结构变化）留下的跟踪器历史不能带进这一次起步。
            driver.reset();
            routeNavigator.cancel();
            pursuing = true;
        }
        if (distance <= standoff || distance - standoff <= driver.stoppingDistance(forwardSpeed)) {
            // 直接立收尾标志而不是走 beginParking()：起步那一拍就可能已经该停车（目标刚出交战门、
            // 车又正好在跑），此刻还没有写过任何驾驶指令，按“有没有可撤的槽位”判定会把这一次收尾吞掉，
            // 下一拍再判一次仍然是同一结论，于是车既不接近也不刹车。
            pursuing = false;
            routeNavigator.cancel();
            parking = true;
            return;
        }

        Vec3 goal = PursuitDriver.goalPoint(here, aim, standoff);
        DriveCommand command = null;
        ChassisFootprintResolver.ChassisProfile profile = chassisProfile(controller);
        if (profile != null && driveEnvelope != null) {
            TrackingTuning tuning = TrackingTuning.defaults(config.corneringMargin(), config.brakingMargin());
            double refGroundY = controller.getSubPart().getPosition().y + profile.bottomOffsetY();
            command = routeNavigator.tickPursuit(
                    getLevel(), new Pose2D(here.x, here.z, heading), refGroundY, signedSpeed,
                    goal.x, goal.z, config.chaseSpeed(), profile, driveEnvelope, tuning);
        }
        if (command == null) {
            // 后台首条绕障路线尚未返回、或处于浮空测试场无连续地面时，无缝回退直线追击
            command = driver.advance(here, heading, forwardSpeed, goal, DRIVE_DT);
        }
        publishDrive(controller, command);
        // 与座位一致：只要还在下指令就每 tick 唤醒刚体，休眠中的车不会响应踏板。
        getSubPart().part.assembly.activatePhysics();
    }

    /**
     * 主线程：取（必要时新建）本 AI 的追击制导器。
     *
     * <p>包络与余量只在结构变化时变，因此随 {@link #driveEnvelope} 一起缓存；结构变化清掉包络时
     * 这里也会重建。型号没有 {@code drive} 块时调用方早已返回，不会走到这里。</p>
     *
     * @param config 型号的驾驶块
     * @return 追击制导器；包络不可用时为 {@code null}
     */
    @Nullable
    private PursuitDriver pursuitDriver(DriveAttr config) {
        PursuitDriver cached = pursuitDriver;
        if (cached != null) return cached;
        if (driveEnvelope == null) return null;
        pursuitDriver = new PursuitDriver(driveEnvelope,
                TrackingTuning.defaults(config.corneringMargin(), config.brakingMargin()), config.chaseSpeed());
        return pursuitDriver;
    }

    /**
     * 主线程：参考跑完后的收尾——踩住脚刹到停，再把输入交还车控。
     *
     * @param controller 本装配体的车控
     */
    private void parkDrive(CarControllerSubsystem controller) {
        if (Math.abs(controller.speed) <= PARK_SPEED) {
            stopAutopilot();
            return;
        }
        publishDrive(controller, PARKING_COMMAND);
    }

    /**
     * 主线程：把一条驾驶指令投到车控的自动驾驶频道。
     *
     * <p>按实例投递而不是按名：车控可能挂在另一个子零件上，而这条连线不写进任何内容包
     * （{@link CarControllerSubsystem#AUTOPILOT_MOVE} 由车控自己在输入频道末位追加）。</p>
     *
     * @param controller 本装配体的车控
     * @param command 本拍驾驶指令
     */
    private void publishDrive(CarControllerSubsystem controller, DriveCommand command) {
        sendSignalToTarget(CarControllerSubsystem.AUTOPILOT_MOVE, SignalPins.MOVE, controller, AutoDriver.signalOf(command));
        hasPublishedDrive = true;
    }

    /**
     * 主线程：撤掉本 AI 在自动驾驶频道上的槽位并丢弃跟踪器与追击状态。
     *
     * <p>写 {@link EmptySignal} 而不是零字节的驾驶输入：零字节是“踩着零油门、零刹车”，车控会照它
     * 平滑踏板；空信号表达的是“这一路没有来源”，车控因此走自己的离座分支。跟踪器历史与追击状态
     * 同样一起丢，让下一次接管从当时的位姿重新收敛。</p>
     */
    private void releaseDrive() {
        if (hasPublishedDrive && driveController != null) {
            sendSignalToTarget(CarControllerSubsystem.AUTOPILOT_MOVE, SignalPins.MOVE, driveController, EmptySignal.INSTANCE);
        }
        hasPublishedDrive = false;
        autopilotDriver = null;
        parking = false;
        pursuing = false;
        pursuitDriver = null;
        routeNavigator.cancel();
    }

    /**
     * 主线程：读取并缓存车控所属刚性刚体簇的底盘导航档案（结构变化时失效）。
     */
    @Nullable
    private ChassisFootprintResolver.ChassisProfile chassisProfile(@Nullable CarControllerSubsystem controller) {
        if (controller == null) return null;
        ChassisFootprintResolver.ChassisProfile cached = chassisProfile;
        if (cached != null) return cached;
        chassisProfile = ChassisFootprintResolver.resolve(controller);
        return chassisProfile;
    }

    /**
     * 主线程：解析并缓存本装配体的车控与它的转向包络。
     *
     * <p>缓存随结构变化与车控失效一起作废。包络的构造要按半径逐档反解限速，不能每 tick 重算；
     * 它又只由型号的静态属性决定，所以与车控引用同生共死。内容包给出不可用的极限（半径非正、
     * 侧向加速度曲线非正）时包络为 {@code null}，本车不接管行驶并记一条 WARN——那是内容错误，
     * 不该在每一次 tick 上重试。</p>
     *
     * @return 本装配体第一个有效车控；一个都没有时为 {@code null}
     */
    @Nullable
    private CarControllerSubsystem driveController() {
        CarControllerSubsystem cached = driveController;
        if (cached != null && !cached.isDestroyed() && !cached.getSubPart().isRemoved) return cached;
        driveController = null;
        driveEnvelope = null;
        chassisProfile = null;
        pursuitDriver = null;
        for (AbstractSubsystem candidate : getOwner().getSubsystemController().getAllSubsystems()) {
            if (!(candidate instanceof CarControllerSubsystem car)
                    || car.isDestroyed() || car.getSubPart().isRemoved) {
                continue;
            }
            driveController = car;
            driveEnvelope = envelopeOf(car);
            return car;
        }
        return null;
    }

    /**
     * 主线程：由车控型号的转向极限构造跟踪用的包络。
     *
     * @param controller 车控
     * @return 包络；内容包给出的满舵半径或侧向加速度不可用时为 {@code null}
     */
    @Nullable
    private static SpeedEnvelope envelopeOf(CarControllerSubsystem controller) {
        var attr = controller.attr.staticAttribute;
        try {
            return new SpeedEnvelope(attr.getMinSteeringRadius(),
                    mps -> attr.getLateralAccelerationAtSpeed((float) mps));
        } catch (IllegalArgumentException invalid) {
            MachineMax.LOGGER.warn("车控 {} 的转向包络不可用，本车不接管行驶：{}",
                    controller.getName(), invalid.getMessage());
            return null;
        }
    }

    /**
     * 主线程：车控的控制点在世界系里的位置。
     *
     * <p>转向中心是车控宿主子零件的局部坐标，经同步位姿的旋转与平移搬到世界系。读同步数据而不是
     * 物理体本身：主线程与物理线程并行，同步值是一次完整的 tick 快照，读到的是上一拍而不是拆开的一半。</p>
     *
     * @param controller 车控
     * @return 控制点的世界坐标（格）
     */
    private static Vector3f controlPoint(CarControllerSubsystem controller) {
        Vec3 center = controller.getComputedSteeringCenter();
        Vector3f local = new Vector3f((float) center.x, (float) center.y, (float) center.z);
        Vector3f world = MMMath.localVectorToWorldVector(local, controller.getSubPart().getRotation());
        return world.addLocal(controller.getSubPart().getPosition());
    }

    /**
     * 主线程：判断一拍位姿能否喂给跟踪器。
     *
     * @param point 控制点的世界坐标（格）
     * @param heading 航向（rad）
     * @return 三个量都是有限数时为 {@code true}
     */
    private static boolean isUsablePose(Vector3f point, double heading) {
        return Float.isFinite(point.x) && Float.isFinite(point.z) && Double.isFinite(heading);
    }
}
