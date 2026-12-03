package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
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
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetRelation;
import io.github.sweetzonzi.machine_max.common.menu.BasicAiRelationsMenu;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.netty.buffer.ByteBuf;
import lombok.Getter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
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
 * basic_ai 子系统：在本端主线程按扫描距离选择最近的可见活物，并向声明过的输出频道持续投递瞄准点与开火请求。
 * <p>
 * 它是 AI 类型里最简的一档：只有探测（{@code observe}）、交战条件（{@code decide.engage_range}）
 * 与火力分配（{@code decide.fire_allocation}），不含提前量、火控解算、驾驶与协同。一台 AI 是什么角色由
 * 内容侧的实例名与 {@code aim_outputs} 接线表达，类型本身不带角色键；同一份型号接上瞄准输出就是炮手，
 * 将来接上驾驶输出（{@code move_outputs}）就是驾驶员。
 * <p>
 * 客户端与服务端各自选敌并发送本地火控信号；客户端的开火仅驱动表现。只有判为敌对的可见活物
 * 才能被选中和保持。关系判别优先读实例覆盖，再读型号定义的目标关系表：没有表时一律按敌对（旧 PvE 判别），有表时按书写
 * 顺序逐条匹配，未命中按未知处理。玩家目标在两种情形下都还要再过一道游戏模式门禁：创造模式玩家只有
 * 运行期调试开关打开时才按敌对处理，开关关闭时一律收敛为中立；旁观者始终不进入候选。
 * <p>
 * 目标按扫描半径发现并保持，进到交战距离以内才请求开火。门外仍然跟瞄，并按扫描间隔寻找可交战目标；
 * 有门内目标才切换，没有就继续跟瞄，不会因为跨过交战距离就丢目标。门内的有效目标不因出现更近的目标而切换。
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
    private boolean hasPublishedControls;
    /**
     * 当前点射周期内已经走过的游戏 tick 数，每次重新取得目标时归零。
     */
    private int burstElapsedTicks;

    /**
     * 菜单提交、存档和同步共用的覆盖值。缺项各自取内容包默认。
     */
    public record Settings(AiOrient rules, Optional<Float> engageRange, Optional<FireAllocationAttr> fireAllocation) {
        public static final Settings INHERIT = new Settings(AiOrient.EMPTY, Optional.empty(), Optional.empty());
        public static final Codec<Settings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                AiOrient.CODEC.optionalFieldOf(TAG_RELATIONS_OVERRIDE, AiOrient.EMPTY).forGetter(Settings::rules),
                DecideAttr.ENGAGE_RANGE_CODEC.optionalFieldOf(TAG_ENGAGE_RANGE_OVERRIDE).forGetter(Settings::engageRange),
                FireAllocationAttr.CODEC.optionalFieldOf(TAG_FIRE_ALLOCATION_OVERRIDE).forGetter(Settings::fireAllocation)
        ).apply(instance, Settings::new));
        public static final StreamCodec<ByteBuf, Settings> STREAM_CODEC = StreamCodec.composite(
                AiOrient.STREAM_CODEC, Settings::rules,
                ByteBufCodecs.optional(ByteBufCodecs.FLOAT), Settings::engageRange,
                ByteBufCodecs.optional(StreamCodec.composite(
                        ByteBufCodecs.VAR_INT, FireAllocationAttr::burstTicks,
                        ByteBufCodecs.VAR_INT, FireAllocationAttr::burstPauseTicks, FireAllocationAttr::new)),
                Settings::fireAllocation, Settings::new);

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
        if (currentTarget != null && !isEligible(level, currentTarget, origin, range)) {
            dropTarget();
        }

        if (ticksUntilScan <= 0) {
            if (currentTarget == null) {
                currentTarget = findNearestTarget(level, origin, range);
                ticksUntilScan = model.getScanIntervalTicks();
            } else if (currentTarget.point(1).distanceToSqr(origin) > engageRangeSq) {
                EntityTarget replacement = findNearestTarget(level, origin, engageRange);
                if (replacement != null) {
                    currentTarget = replacement;
                    burstElapsedTicks = 0;
                }
                ticksUntilScan = model.getScanIntervalTicks();
            }
        }
        if (ticksUntilScan > 0) ticksUntilScan--;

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
     * 在本端主线程查询扫描范围内最近的可见敌对活物。
     * <p>
     * 候选先过与射线无关的廉价过滤并按瞄准点距离排序，再逐个检查方块遮挡和敌我关系。
     * 活物数量远大于玩家，对每个候选都打一条射线会在农场、刷怪塔附近放大成明显开销。
     *
     * @param level  本端世界，只能查询该世界当前已知的实体
     * @param origin 扫描原点，世界坐标（格）
     * @param range  大于零的扫描半径（格）
     * @return 最近且视线通畅的敌对活物；没有合格候选时为 {@code null}
     */
    @Nullable
    private EntityTarget findNearestTarget(Level level, Vec3 origin, double range) {
        AABB searchBounds = new AABB(
                origin.x - range, origin.y - range, origin.z - range,
                origin.x + range, origin.y + range, origin.z + range);
        List<LivingEntity> candidates = new ArrayList<>(level.getEntitiesOfClass(LivingEntity.class, searchBounds,
                living -> isCandidate(level, living, origin, range)));
        candidates.sort(Comparator
                .comparingDouble((LivingEntity living) -> EntityTarget.of(living).point(1).distanceToSqr(origin))
                .thenComparing(LivingEntity::getUUID));
        for (LivingEntity candidate : candidates) {
            EntityTarget target = EntityTarget.of(candidate);
            if (isVisibleHostile(level, origin, target)) return target;
        }
        return null;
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
        settings = override;
        if (!relations.equals(getEffectiveTargetRelations())
                || distance != settings.engageRange().orElseGet(this::getDefaultEngageRange)
                || !fire.equals(effectiveFireAllocation())) resetTargeting();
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
        settings = decodeSettings(data).orElse(Settings.INHERIT);
        if (settings.engageRange().filter(range -> !Settings.validDistance(range, getScanRange())).isPresent()) {
            MachineMax.LOGGER.warn("子零件 {} 的 AI {} 交战距离覆盖超出探测上限 {}，本项采用内容包默认",
                    getSubPart().getId(), getName(), getScanRange());
            settings = new Settings(settings.rules(), Optional.empty(), settings.fireAllocation());
        }
        if (!settings.fitsEngagement(getScanRange())) {
            settings = new Settings(settings.rules(), settings.engageRange(), Optional.empty());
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
            decodeSettings(getSynchedData().get(DATA_SETTINGS)).filter(value -> value.fitsEngagement(getScanRange()))
                    .ifPresent(this::replaceSettings);
        }
    }

    private static CompoundTag encodeSettings(Settings override) {
        return (CompoundTag) Settings.CODEC.encodeStart(NbtOps.INSTANCE, override).getOrThrow();
    }

    private Optional<Settings> decodeSettings(CompoundTag tag) {
        var decoded = Settings.CODEC.parse(NbtOps.INSTANCE, tag);
        decoded.error().ifPresent(error -> MachineMax.LOGGER.warn("子零件 {} 的 AI {} 配置覆盖无法读取：{}",
                getSubPart().getId(), getName(), error.message()));
        return decoded.result().filter(value -> value.rules().fitsEditLimits());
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
     * 在主线程放弃当前目标、归零点射相位并解除扫描节流。
     * <p>
     * 点射相位必须随目标一起归零：新目标从第一轮连打开始，而不是继承上一个目标打到一半的相位。
     * 失效时把扫描计时清零，让本 tick 就能重扫；一直找不到目标时才由扫描间隔节流。
     */
    private void dropTarget() {
        currentTarget = null;
        burstElapsedTicks = 0;
        ticksUntilScan = 0;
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
