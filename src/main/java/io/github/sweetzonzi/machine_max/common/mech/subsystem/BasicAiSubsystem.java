package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicAiSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetRelation;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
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

/**
 * basic_ai 子系统：在本端主线程按扫描距离选择最近的可见活物，并向声明过的输出频道持续投递瞄准点与开火请求。
 * <p>
 * 它是 AI 类型里最简的一档：只有探测（{@code observe}）、交战条件（{@code decide.engage_range}）
 * 与火力分配（{@code decide.fire_allocation}），不含提前量、火控解算、驾驶与协同。一台 AI 是什么角色由
 * 内容侧的实例名与 {@code outputs} 接线表达，类型本身不带角色键；同一份型号接上瞄准族就是炮手，
 * 将来接上驾驶族就是驾驶员。
 * <p>
 * 客户端与服务端各自选敌并发送本地火控信号；客户端的开火仅驱动表现。只有判为敌对的可见活物
 * 才能被选中和保持。现有 PvE 规则视创造模式玩家为中立（调试开关可改为敌对），其余合格活物视为敌对。
 * <p>
 * 目标按扫描半径发现并保持，进到交战距离以内才请求开火。门外仍然跟瞄，并按扫描间隔寻找可交战目标；
 * 有门内目标才切换，没有就继续跟瞄，不会因为跨过交战距离就丢目标。门内的有效目标不因出现更近的目标而切换。
 * <p>
 * 瞄准点每 tick 都投递，扳机位按型号的点射节奏取值（见 {@link #advanceBurst()}）：停火段炮塔也继续跟随瞄准点，
 * 因此两轮之间的间歇不是"松手不管"，而是让机构在下一轮起手前收敛到目标上。
 */
public final class BasicAiSubsystem extends BasicSubsystem {

    private static final EntityDataAccessor<Boolean> DATA_CREATIVE_HOSTILE =
            SynchedEntityData.defineId(BasicAiSubsystem.class, EntityDataSerializers.BOOLEAN);
    private static volatile boolean creativePlayersAreHostile;

    private final BasicAiSubsystemAttr aiAttr;
    @Nullable
    private EntityTarget currentTarget;
    private int ticksUntilScan;
    private boolean hasPublishedControls;
    /** 当前点射周期内已经走过的游戏 tick 数，每次重新取得目标时归零。 */
    private int burstElapsedTicks;

    /**
     * 为宿主构造一个尚未选定目标的 basic_ai。
     *
     * @param owner 安装此子系统的宿主
     * @param name 子系统名称，也是信号寻址名
     * @param attr 型号参数与输出接线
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
     * 在构造期声明两端共有的调试开关字段，默认排除创造模式玩家。
     *
     * @param builder 子系统的同步数据构建器
     */
    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_CREATIVE_HOSTILE, false);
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
        double engageRange = model.getEngageRange();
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
        for (String channel : aiAttr.getOutputs().aim().keySet()) {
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
        return aiAttr.getOutputs().aim();
    }

    /**
     * 在本端主线程查询扫描范围内最近的可见敌对活物。
     * <p>
     * 候选先过与射线无关的廉价过滤并按瞄准点距离排序，再逐个检查方块遮挡和敌我关系。
     * 活物数量远大于玩家，对每个候选都打一条射线会在农场、刷怪塔附近放大成明显开销。
     *
     * @param level 本端世界，只能查询该世界当前已知的实体
     * @param origin 扫描原点，世界坐标（格）
     * @param range 大于零的扫描半径（格）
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
     * @param level 本端世界
     * @param living 候选活物
     * @param origin 扫描原点，世界坐标（格）
     * @param range 大于零的扫描半径（格）
     * @return 候选仍在范围内且满足基本探测条件时为 {@code true}
     */
    private boolean isCandidate(Level level, LivingEntity living, Vec3 origin, double range) {
        if (living.level() != level || !living.isAlive() || living.isRemoved() || living.isInvisible()) return false;
        if (living instanceof Player player && player.isSpectator()) return false;
        return EntityTarget.of(living).point(1).distanceToSqr(origin) <= range * range;
    }

    /** 在本端主线程按本 AI 的规则判别已观测的目标，不写目标状态。 */
    private TargetRelation relationTo(Target target) {
        if (!(target instanceof EntityTarget entityTarget) || !(entityTarget.entity() instanceof LivingEntity living)) {
            return TargetRelation.UNKNOWN;
        }
        if (living instanceof Player player && player.isCreative() && !getSynchedData().get(DATA_CREATIVE_HOSTILE)) {
            return TargetRelation.NEUTRAL;
        }
        return TargetRelation.HOSTILE;
    }

    private boolean isVisibleHostile(Level level, Vec3 origin, Target target) {
        return hasLineOfSight(level, origin, target.point(1)) && relationTo(target) == TargetRelation.HOSTILE;
    }

    /**
     * 在本端主线程检查从扫描原点到瞄准点的方块遮挡。
     *
     * @param level 本端世界
     * @param origin 扫描原点，世界坐标（格）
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
     * @param level 本端世界
     * @param target 正在保持的目标
     * @param origin 扫描原点，世界坐标（格）
     * @param range 大于零的扫描半径（格）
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
        BasicAiSubsystemStaticAttr model = aiAttr.getStaticAttribute();
        int burstTicks = model.getBurstTicks();
        if (burstTicks <= 0) return true;
        boolean firing = burstElapsedTicks < burstTicks;
        int cycleTicks = burstTicks + model.getBurstPauseTicks();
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
        for (String channel : aiAttr.getOutputs().aim().keySet()) {
            sendSignalToAllTargets(channel, EmptySignal.INSTANCE);
        }
        hasPublishedControls = false;
    }
}
