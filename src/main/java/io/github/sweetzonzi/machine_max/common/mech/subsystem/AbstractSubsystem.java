package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.particle.common.IParticleAnchor;
import cn.solarmoon.spark_core.physics.PenetrationKey;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.sound.ISoundSpreader;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.energy.IEnergyConsumer;
import io.github.sweetzonzi.machine_max.common.mech.energy.IEnergyProducer;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalSlotKey;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.event.subpart.SubPartDamageEvent;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.visual.SubsystemDestroyedParticles;
import io.github.sweetzonzi.machine_max.common.score_reward.PlayerReward;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardManager;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardScoring;
import io.github.sweetzonzi.machine_max.common.score_reward.SubsystemDisableReward;
import io.github.sweetzonzi.machine_max.common.score_reward.SubsystemHitReward;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import jme3utilities.math.MyQuaternion;
import lombok.Getter;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SyncedDataHolder;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;

@Getter
abstract public class AbstractSubsystem implements ISignalReceiver, ISignalSender, SyncedDataHolder, ISoundSpreader, IParticleAnchor {

    public final String name;
    public final AbstractSubsystemAttr attr;
    public final ISubsystemHost owner;

    public final Map<String, Map<String, ISignalReceiver>> targets = new HashMap<>();//信号频道名->接收者名称->接收者
    public final Map<String, Set<ISignalReceiver>> callbackTargets = new HashMap<>();//信号频道名->回调接收者
    public final ConcurrentMap<SignalSlotKey, SignalChannel> signalInputChannels = new ConcurrentHashMap<>();
    public final ConcurrentMap<String, Float> resourceInputs = new ConcurrentHashMap<>();
    public final ConcurrentMap<String, Float> resourceOutputs = new ConcurrentHashMap<>();
    /**
     * 物理线程发布、主线程投递的最新反馈值（频道 → 值）。<br>
     * 写入只发生在物理步，读取与发送只发生在主线程 {@link #onTick()}；键来自接线配置，数量很小。
     */
    private final ConcurrentMap<String, Object> publishedFeedback = new ConcurrentHashMap<>();

    protected static final EntityDataAccessor<Float> DATA_DURABILITY_ID = SynchedEntityData.defineId(AbstractSubsystem.class, EntityDataSerializers.FLOAT);
    protected static final EntityDataAccessor<Boolean> DATA_ACTIVE_ID = SynchedEntityData.defineId(AbstractSubsystem.class, EntityDataSerializers.BOOLEAN);
    protected static final EntityDataAccessor<Boolean> DATA_DESTROYED_ID = SynchedEntityData.defineId(AbstractSubsystem.class, EntityDataSerializers.BOOLEAN);
    protected final SynchedEntityData synchedData;

    /**
     * 恢复门槛：被摧毁的子系统（或模块）耐久回到自身上限的这个比例才算修好，
     * 在此之前一直保持摧毁。一般子系统按整机耐久判定；模块化子系统按每个模块各自的
     * 最大耐久判定，{@link SubModule#applyRepair} 与 {@link #shouldRecover()} 共用这一条。
     */
    /**
     * 保留定位器名：子系统自己作为粒子锚点时，这个名字交出它的命中箱中心。
     *
     * <p>与内容包里的 locator 名（炮口、排气口）同处一个命名空间，因此写成一眼能看出用途的短名。
     * 型号作者不需要写这个名字，它只由 {@link SubsystemDestroyedParticles} 使用。</p>
     */
    public static final String HITBOX_CENTER_LOCATOR = "hitbox_center";

    public static final float RECOVERY_RATIO = 0.3f;

    /**
     * 持久化的摧毁状态键。它不能由耐久唯一推出（摧毁后修到恢复门槛之前仍是摧毁），
     * 因此存档保留它，并在 {@link #restoreDestroyed} 里与耐久对照。
     * 模块化子系统的摧毁状态由各模块推导，{@link ModularSubsystem#saveData} 不写这个键。
     */
    protected static final String TAG_DESTROYED = "destroyed";
    /** 持久化的主动开关状态；与受宿主、摧毁状态影响的 {@link #isActive()} 区分。 */
    protected static final String TAG_ACTIVE = "active";
    /**
     * 持久化的耐久比例键，取值 {@code [0, 1]}。
     * <p>公开给结构生成的磨损写入方复用：写子系统状态时必须与 {@link #saveData} 用同一个键，
     * 否则载入时按缺失处理、直接回到满耐久。
     */
    public static final String TAG_DURABILITY_RATIO = "durability_ratio";

    /** 当前子系统为其宿主贡献的额外质量（kg），由子类通过 setExtraMass 管理 */
    @Getter
    private float extraMass = 0f;

    /**
     * 最近一次<b>有效</b>受击的定稿事件：本次伤害确实减少了本子系统耐久时才写入。
     * <p>
     * 有效受击以"本次应用确实减少了自身耐久"为准，不以伤害是否继续传导给零件为准。
     * 每次有效受击都更新它，导致耐久归零的那一次自然成为最后一条；零耐久后的追加命中
     * 不再减少耐久，因此不会覆盖它。
     * <p>
     * 保存的是<b>定稿副本</b>：金额、上下文与取消标志在写入后不再变化。命中箱不另存引用，
     * 起爆定位时经 {@link #resolveHitBox} 从事件里的命中箱名回宿主查当前那一个，
     * 因此结构变化替换掉命中箱实例也不会指到旧几何。
     * 新实例初值为 {@code null}，不从存档恢复事件对象引用；脱离生命周期清除。
     */
    @Nullable
    private SubPartDamageEvent.Pre lastDamageEvent;

    /** 是否已完成初次 attach；由 {@link SubsystemController} 维护，保证每个子系统恰好 attach 一次。 */
    private boolean attached;

    public int tickCount = 0;
    public int physicsTickCount = 0;

    protected AbstractSubsystem(ISubsystemHost owner, String name, AbstractSubsystemAttr attr) {
        this.owner = owner;
        this.attr = attr;
        this.name = name;
        SynchedEntityData.Builder syncheddata$builder = new SynchedEntityData.Builder(this);
        syncheddata$builder.define(DATA_DURABILITY_ID, attr.getBasicDurability());
        syncheddata$builder.define(DATA_ACTIVE_ID, true);
        syncheddata$builder.define(DATA_DESTROYED_ID, false);
        this.defineSynchedData(syncheddata$builder);
        this.synchedData = syncheddata$builder.build();
        this.resetSignalOutputs();
    }

    /**
     * 子系统以自身名称为寻址名（虚拟分派，脚本子系统可经 Hook 覆写 getName()）。
     */
    @Override
    public String getSignalAddress() {
        return getName();
    }

    public void onTick() {
        tickCount++;
        if (!getLevel().isClientSide()) {
            boolean dataDestroyed = synchedData.get(DATA_DESTROYED_ID);
            if (!dataDestroyed && shouldDestroy()) {
                // 摧毁判定通过 → 标记摧毁并触发回调。
                synchedData.set(DATA_DESTROYED_ID, true);
                onDestroyed();
            } else if (dataDestroyed && !shouldDestroy() && shouldRecover()) {
                // 已摧毁但已满足恢复条件 → 清理上一生命周期的受击记录，再标记恢复并触发回调
                clearLastDamageRecord();
                synchedData.set(DATA_DESTROYED_ID, false);
                onRecovered();
            }
        }
        if(!getSubPart().getLevel().isClientSide()) flushPublishedFeedback();
    }

    /**
     * 物理线程：发布某个反馈频道的最新采样，由本端主线程在下一个 {@link #onTick()} 通过普通发送入口投递。
     * 值应为不可变对象或写入后不再修改的副本；下一次发布可以覆盖尚未投递的旧值。
     */
    protected void publishFeedback(String channel, Object value) {
        publishedFeedback.put(channel, value);
    }

    /** 主线程：把物理线程发布的最新反馈按配置线路投递到总线存储引脚。 */
    protected void flushPublishedFeedback() {
        if (publishedFeedback.isEmpty()) return;
        for (Map.Entry<String, Object> entry : publishedFeedback.entrySet()) {
            sendSignalToAllTargets(entry.getKey(), SignalPins.STORAGE, entry.getValue());
        }
    }

    /**
     * 清空本子系统的普通输入频道与已发布的最近反馈。<br>
     * 结构变化时由装配体统一调用；绑定重建后从下一次业务 tick 重新读输入，旧信号不会流入新接线。
     * <p>
     * <b>调用线程：</b>主线程。
     */
    public void clearSignalStorage() {
        signalInputChannels.clear();
        publishedFeedback.clear();
    }

    /**
     * 是否需要判定为摧毁。默认耐久 ≤ 0。
     * 模块化子系统覆写以检查 critical 模块状态。
     */
    protected boolean shouldDestroy() {
        return getDurability() <= 0;
    }

    /**
     * 是否已恢复到可运转状态。默认耐久 ≥ {@link #RECOVERY_RATIO}。
     * 模块化子系统覆写以检查所有 critical 模块是否都已脱离摧毁状态。
     */
    protected boolean shouldRecover() {
        return getDurability() >= getMaxDurability() * RECOVERY_RATIO;
    }

    /**
     * 从摧毁状态恢复时的回调。默认空实现，子类覆写用于重新注册能源网等业务逻辑。
     * 注意：DATA_DESTROYED_ID 已由 onTick() 框架层设置为 false，回调中不需重复操作。
     */
    protected void onRecovered() {}

    /**
     * 主线程 tick 收尾：业务 tick 与同步广播都完成之后调用，用于把本 tick 收到的权威值落地。<br>
     * 与 {@link #onPostPhysicsTick()} 是两回事：那个在物理步之后，本方法在游戏 tick 的最后。
     * 默认空实现；只有"同步回调先缓存、tick 末统一应用"的子系统才覆写（见
     * {@code LauncherSubsystem#onPostTick()}），这样一次收到的多项变化不会在模拟中途被逐项落地。
     * <p><b>调用线程：</b>主线程，由 {@link SubsystemController#postTick()} 统一调用。
     */
    public void onPostTick() {
    }

    /**
     * 全量补推之前的一次性刷新：把"只在离散时刻写入、平时不写"的值（例如作业进度基线）刷成当前值，
     * 让刚拿到载具的客户端从"现在"开始模拟，而不是从上次写入时的旧值开始。<br>
     * 变化广播不经过这里——那条路只在值真的变化时发送，而基线的特点恰恰是平时不写。
     * 默认空实现；只有持有这类值的子系统才覆写。
     * <p><b>调用线程：</b>主线程（服务端，{@link SubsystemController#pushAllTo(ServerPlayer)}）。
     */
    public void refreshSyncBaseline() {
    }

    public void onPrePhysicsTick() {
    }

    /** 动画姿态完成本物理步混合后、物理求解前调用。 */
    public void onPostAnimationPhysicsTick() {
    }

    public void onPostPhysicsTick() {
        physicsTickCount++;
    }

    /**
     * 子系统对应的碰撞箱与方块发生碰撞时调用。调用于物理线程。<p>
     * Called when the hit-box of the subsystem collides with block. Called on the physics thread.
     */
    public void onCollideWithBlock(
            PhysicsRigidBody subPartBody,
            PhysicsRigidBody blockBody,
            BlockPos blockPos,
            BlockState blockState,
            Vector3f relativeVelocity,
            Vector3f normal,
            Vector3f contactPoint,
            float impartAngle,
            HitBox hitBox,
            long manifoldPointId) {
    }

    public void onCollideWithPart(
            PhysicsRigidBody subPartBody,
            PhysicsRigidBody otherSubPartBody,
            Vector3f relativeVelocity,
            Vector3f normal,
            Vector3f contactPoint,
            float impartAngle,
            HitBox hitBox,
            HitBox otherHitBox,
            long manifoldPointId
    ) {
    }

    public void onCollideWithEntity(
            PhysicsRigidBody subPartBody,
            PhysicsRigidBody entityBody,
            Vector3f relativeVelocity,
            Vector3f normal,
            Vector3f contactPoint,
            float impartAngle,
            HitBox hitBox,
            long manifoldPointId
    ) {
    }

    public void onAttach() {
        this.attached = true;
        var grid = owner.getEnergyGrid();
        if (grid != null) {
            if (this instanceof IEnergyProducer p) grid.registerProducer(p);
            if (this instanceof IEnergyConsumer c) grid.registerConsumer(c);
        }
    }

    public void onDetach() {
        this.attached = false;
        SubsystemDestroyedParticles.stop(this);
        var grid = owner.getEnergyGrid();
        if (grid != null) {
            if (this instanceof IEnergyProducer p) grid.unregisterProducer(p);
            if (this instanceof IEnergyConsumer c) grid.unregisterConsumer(c);
        }
        clearLastDamageRecord();
    }

    /** 是否已经完成初次 attach；由 {@link SubsystemController} 维护。 */
    boolean isAttached() {
        return attached;
    }

    /** 主线程：宿主装配体即将停止运行。只收尾运行交互，不解绑、不改变工作开关。 */
    public void onAssemblyDeactivating() {
    }

    /** 主线程：只对已挂接的实例执行一次正常拆离，避免宿主和零件重复清理。 */
    public final void detachIfAttached() {
        if (isAttached()) onDetach();
    }

    /**
     * 按发现表解析视点：遍历频道，取 {@link #resolveTargets(String)} 的终端并筛出同装配体的
     * {@link AbstractViewpointSubsystem}，按实例去重并保持首次出现顺序。<br>
     * 只读发现：不写信号槽、不建输入频道，也不赋予对这些视点的控制权。
     * <p>
     * 放在子系统基类而不是 {@link ISignalSender}：端口、交互区与总线各有各的发现语义，
     * 只有子系统会把另一类子系统当作发现结果。
     * <p><b>调用线程：</b>主线程（attach 与结构变化回调）。
     *
     * @param discoveryTargets 频道 → 目标名；空频道跳过
     * @return 不可变列表，没有可到达的视点时为 {@link List#of()}
     */
    protected List<AbstractViewpointSubsystem> resolveViewpoints(Map<String, List<String>> discoveryTargets) {
        List<AbstractViewpointSubsystem> viewpoints = new ArrayList<>();
        Set<AbstractViewpointSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String channel : discoveryTargets.keySet()) {
            if (channel.isEmpty()) continue;
            for (List<ISignalReceiver> terminals : resolveTargets(channel).values()) {
                for (ISignalReceiver terminal : terminals) {
                    if (terminal instanceof AbstractViewpointSubsystem viewpoint
                            && viewpoint.getSubPart().getPart().assembly
                            == this.getSubPart().getPart().assembly
                            && seen.add(viewpoint)) {
                        viewpoints.add(viewpoint);
                    }
                }
            }
        }
        return List.copyOf(viewpoints);
    }

    public void onDisabled() {
    }

    public void onActive() {
    }

    /** 第一人称听者正在控制任一子系统时，使用车内混音。 */
    public static boolean isInteriorListener(@Nullable Entity listener, boolean firstPerson) {
        return firstPerson && listener instanceof IEntityMixin entity
                && entity.machine_Max$getControllingSubsystem() != null;
    }

    /**
     * 命中钩子：本子系统所属的命中箱被一次命中选中时调用，<b>与本次伤害金额无关</b>。
     * <p>
     * 与 {@link #onHurt(SubPartDamageEvent.Pre)} 的分工：金额、取消与耐久记账属于 {@code onHurt}，
     * 后者只在入口金额为正时被调用；本方法只表达"被命中了"这一事实，因此未击穿、被
     * {@code damage_modifiers} 抹平、以及碰撞冲击这类金额为 0 的命中同样会走到这里。
     * 需要"被打到就失效"的子系统（例如反应装甲砖）由本方法承担判定。
     * <p>
     * 调用时序：每次结算命中恰好一次，且总在 {@code onHurt} 之前，因此本方法对事件的修改
     * （金额、取消）对随后的 {@code onHurt} 可见。入口取消（{@link SubPartDamageEvent.Pre#isCanceled()}）
     * 与履带吸收（{@link SubPartDamageEvent.Pre#isTrackAbsorbed()}）的命中不调用本方法。
     * <p>
     * 默认实现为空：普通装甲不需要"被打到"这一事件，没有伤害就什么都不该发生。
     * <p>
     * <b>调用线程：</b>主线程（{@code SubPart#settleAccumulatedDamage} 的命中结算阶段）。
     *
     * @param event 本次命中的入口事件，可被修改；金额为 0 时同样会传入
     */
    public void onHit(SubPartDamageEvent.Pre event) {
    }

    /**
     * 默认受击处理：直接扣减自身耐久；只有本次确实减少了耐久时才记为最近有效受击。
     * <p>
     * 记录供 tick 判毁后的起爆定位使用（见 {@link #getLastDamageEvent()} 与
     * {@link #getLastDamageOrigin()}）。{@link BasicSubsystem} 覆写后调用本实现，
     * 因此同样走这条记录；{@link ModularSubsystem} 自行路由伤害，另行比较聚合耐久后记录。
     * <p>
     * <b>调用线程：</b>主线程（命中统一结算阶段）。
     *
     * @param event 本次命中的入口事件，可被子类修改金额或取消
     */
    public void onHurt(SubPartDamageEvent.Pre event) {
        float before = getDurability();
        setDurability(Math.clamp(before - event.getDamageAmount(), 0, getMaxDurability()));
        if (getDurability() < before) {
            recordLastDamage(event);
        }
    }

    /**
     * 主线程结算一笔未被入口取消或履带吸收的命中，并上报实际耐久损失与失效战果。
     * 主动开关不参与判定。先执行命中钩子，正伤害再执行耐久钩子，后继 tick 触发失效回调。
     *
     * @param event 当次命中，钩子可修改传播金额或取消向宿主传播
     * @return 命中钩子执行后、耐久钩子执行前的伤害金额，供宿主发布 Post 事件
     */
    public final float settleHit(SubPartDamageEvent.Pre event) {
        var player = RewardManager.damagePlayer(event.getCtx());
        boolean attributed = player != null && !getSubPart().isDestroyed();
        boolean operational = attributed && !isDestroyed() && !shouldDestroy();
        float before = attributed ? getDurability() : 0f;
        onHit(event);
        float entryDamage = event.getDamageAmount();
        if (!(entryDamage <= 0f)) onHurt(event);
        if (!attributed) return entryDamage;
        // pass_damage=false 会取消向宿主传播，但子系统可能已经被这笔命中打坏。
        // 逐笔读同一判据，避免用 tick 末「最近受击」误认随后才受击的非关键模块。
        float appliedDamage = before - getDurability();
        boolean disabled = operational && shouldDestroy();
        event.recordSubsystemResult(appliedDamage > 0f, disabled);
        if (appliedDamage > 0f || disabled) {
            SubPart host = getSubPart();
            int index = player.level() == host.level ? host.subsystemIndex(this) : PlayerReward.NO_TARGET;
            int target = index >= 0 ? host.getId() : PlayerReward.NO_TARGET;
            if (appliedDamage > 0f) {
                RewardManager.report(player, new SubsystemHitReward(RewardScoring.hit(appliedDamage), target, index));
            }
            if (disabled) {
                RewardManager.report(player, new SubsystemDisableReward(RewardScoring.subsystemDisable(), target, index));
            }
        }
        return entryDamage;
    }

    /**
     * 记录一次最近有效受击：保存定稿事件副本。
     * <p>
     * 事件在记录前已定稿（金额、上下文与取消标志），保存后不再修改；调用方无需、也不应
     * 再回写原事件。命中箱不在这里固化——{@link #resolveHitBox} 按事件里的命中箱名
     * 回宿主查当前实例，没有该扩展时回退到宿主的最厚命中箱，与当次结算的目标一致。
     * <p>
     * <b>调用线程：</b>主线程。
     *
     * @param event 本次已定稿的入口事件
     */
    protected void recordLastDamage(SubPartDamageEvent.Pre event) {
        this.lastDamageEvent = finalizedCopy(event);
    }

    /** 事件的可长期保存副本：金额、上下文与取消标志定格在当次结算。 */
    protected static SubPartDamageEvent.Pre finalizedCopy(SubPartDamageEvent.Pre event) {
        SubPartDamageEvent.Pre finalized = new SubPartDamageEvent.Pre(
                event.getSubPart(), event.getCtx(), event.getDamageAmount());
        if (event.isCanceled()) finalized.setCanceled(true);
        return finalized;
    }

    /**
     * 把一次受击记录解析成当前仍关联到本子系统的命中箱。
     * <p>
     * 从事件上下文取 {@code HIT_BOX} 扩展里的命中箱，按<b>实际命中的子零件与骨骼名</b>
     * （{@link HitBox#getHitBoxKey()}）重新取当前实例：关联箱的几何可以属于同一 Part 的另一个
     * SubPart，不能退回安装本子系统的子零件上按同名找。当前实例必须仍引用本子系统对象；
     * 扩展缺失、命中子零件不同 Part、同名箱已被替换或关联已失效时都视为没有可用箱，
     * 不拿安装处的同名箱顶替。结构变化替换掉命中箱实例后，本方法返回的是新实例。
     * <p>
     * 上下文没有 {@code HIT_BOX} 扩展的普通命中沿用安装宿主的回退判定（最厚命中箱）。
     * 取键不能用 {@link HitBoxAttr#id}——那是"同一次攻击不重复命中"的伤害分组键，可以缺省或重复。
     *
     * @param event 受击记录，可为 {@code null}
     * @return 实际命中且当前仍关联本子系统的命中箱；无记录、无安装宿主或引用已失效时为 {@code null}
     */
    @Nullable
    protected HitBox resolveHitBox(@Nullable SubPartDamageEvent.Pre event) {
        SubPart installed = getSubPart();
        if (installed == null || event == null) return null;
        HitBox hitBox = event.getCtx() == null
                ? null
                : event.getCtx().extensions().get(MMDamageExtensions.HIT_BOX);
        if (hitBox == null) return installed.findStrongestHitBox();
        SubPart hitHost = event.getSubPart();
        if (hitHost == null || hitHost.part != installed.part) return null;
        HitBox current = hitHost.hitBoxes.get(hitBox.getHitBoxKey());
        return current != null && current.getSubsystem() == this ? current : null;
    }

    /**
     * 最近一次有效受击的定稿事件；从未有效受击或已清理时为 {@code null}。
     *
     * @return 事件副本，只读使用
     */
    @Nullable
    public SubPartDamageEvent.Pre getLastDamageEvent() {
        return lastDamageEvent;
    }

    /**
     * 清除最近有效受击记录（恢复与脱离生命周期）。
     */
    protected void clearLastDamageRecord() {
        this.lastDamageEvent = null;
    }

    /**
     * 殉爆来源事件：起爆定位、豁免与<b>归属</b>共用的唯一事件来源。
     * <p>
     * 基类读子系统级的记录（{@link #lastDamageEvent}）；模块化子系统覆写为读某个模块的记录，
     * 让殉爆只认打到该模块身上的那一击。三处消费方（{@link #getLastHitBox()}、
     * {@link #getCookoffIgnoredKeys()}、{@link #getLastDamageAttacker()}）都经本方法取事件，
     * 因此"用哪一击定位、豁免谁、记谁的功"不会各走一路。
     *
     * @return 起爆依据的那次有效受击；没有有效受击记录时为 {@code null}
     */
    @Nullable
    protected SubPartDamageEvent.Pre getCookoffDamageEvent() {
        return lastDamageEvent;
    }

    /**
     * 起爆定位与豁免的唯一依据：本子系统最近一次有效受击指认的命中箱。
     * <p>
     * 定位与豁免都只经过这一个方法，事件来源见 {@link #getCookoffDamageEvent()}。
     *
     * @return 命中箱；没有有效受击记录时为 {@code null}
     */
    @Nullable
    public HitBox getLastHitBox() {
        return resolveHitBox(getCookoffDamageEvent());
    }

    /**
     * 殉爆归属：本子系统起爆时应记功的实体，即<b>导致殉爆那一击</b>的 causing entity。
     * <p>
     * 殉爆不是"炸自己"就无主：敌人瞄准弹药架/炮闩的弱点打穿并摧毁它时，那一次伤害事件带着
     * 自己的归属（射手的 {@code DamageSource}），这次殉爆应当继续算在同一个射手头上，
     * 否则打弱点与打装甲在战果上没有区别。取值与定位同源——都来自
     * {@link #getCookoffDamageEvent()}，因此殉爆认的是"打坏关键模块的那一击"。
     * <p>
     * 归属随伤害链自然传递：外来投射物 → 零件/子系统 → 殉爆爆炸 → 下一个被打爆的弹药架，
     * 链条上每一环都读前一环 {@code DamageSource} 的 causing entity。
     *
     * <p><b>调用线程：</b>主线程（子系统摧毁边沿）。
     *
     * @return 记功实体；没有有效受击记录、或那一击本身无归属时为 {@code null}
     */
    @Nullable
    public Entity getLastDamageAttacker() {
        SubPartDamageEvent.Pre event = getCookoffDamageEvent();
        if (event == null || event.getCtx() == null) return null;
        return event.getCtx().source().getEntity();
    }

    /**
     * 起爆定位用的世界坐标：按 {@link #getLastHitBox()} 的命中箱局部形心与<b>该命中箱所属
     * 子零件</b>已发布的位姿换算。关联箱可以位于同一 Part 的另一个 SubPart，局部形心与旋转
     * 都取几何所属子零件，不取安装本子系统的子零件。
     * <p>
     * 换算式 {@code worldOrigin = hitHostPosition + hitHostRotation × hitBox.localCenter}，
     * 其中位姿取几何所属子零件的 {@code DestroyableObject#transform}（主线程可读的已发布快照），
     * 不直接读取正在步进的物理刚体。
     * <p>
     * 没有命中箱来源时回退安装宿主质心。首期没有延迟殉爆请求队列，因此起爆当时固定该坐标。
     * <p>
     * <b>调用线程：</b>主线程（子系统 tick 的摧毁边沿）。
     *
     * @return 双精度世界坐标（方块）；安装宿主不可用时为零向量
     */
    public Vec3 getLastDamageOrigin() {
        SubPart host = getSubPart();
        if (host == null) return Vec3.ZERO;
        HitBox hitBox = getLastHitBox();
        SubPart geometryHost = hitBox == null ? host : hitBox.getSubPart();
        var pose = PhysicsBodyExtensionKt.stateOf(geometryHost.body);
        Vec3 center = pose.getAbsoluteLocation();
        if (hitBox == null) return center;
        Vector3f localCenter = hitBox.getLocalCenter();
        Quaternion rotation = pose.getTransform().getRotation();
        Vector3f offset = rotation == null ? localCenter : MyQuaternion.rotate(rotation, localCenter, new Vector3f());
        // 从同一份刚体快照取旋转和双精度质心，在 double 域加上局部偏移。
        return center.add(offset.x, offset.y, offset.z);
    }

    /**
     * 殉爆起爆时应被豁免的穿透键：{@link #getLastHitBox()} 指认的那<b>一个</b>命中箱。
     *
     * <p>起爆点由 {@link #getLastDamageOrigin()} 给出，取的是该命中箱的局部形心，因此几何上
     * 必然落在它内部。普通爆炸的射线自该点出发后第一次命中的就是同一个命中箱，命中距离仍在近场
     * 平台内（{@code d < near_radius}，故 {@code I ≈ 1}），穿深按近场满值结算，要么直接把射线拦死、
     * 要么按 η 吃掉相当比例的能量，表现为爆炸威力被自身外壳挡掉。把键交给
     * {@code ExplosionManager#detonate} 的豁免重载即可跳过它。</p>
     *
     * <p>只豁免这一个命中箱：同一零件的其余装甲命中箱仍正常参与穿透与伤害结算，
     * 即"弹从自己肚子里炸开"不额外吃亏，但爆炸仍须穿透其余结构才能外传。豁免键的
     * 所属子零件取实际提供该命中箱几何的子零件，与起爆定位的世界变换使用同一个宿主。</p>
     *
     * <p>没有命中箱来源时返回空集——不知道起爆点在哪个命中箱里，就一个都不豁免；
     * 不把宿主全部命中箱放行，那种豁免等于让整块装甲对这次爆炸透明。</p>
     *
     * <p><b>调用线程：</b>主线程（与起爆调用同一处）。</p>
     *
     * @return 不可变豁免键集合；无来源或宿主不存在时为空集
     */
    @NotNull
    public Set<PenetrationKey> getCookoffIgnoredKeys() {
        SubPart host = getSubPart();
        HitBox hitBox = getLastHitBox();
        if (host == null || hitBox == null) return Set.of();
        return Set.of(new PenetrationKey(hitBox.getSubPart(), hitBox.getAttr().getId()));
    }

    public void onDestroyed() {
        synchedData.set(DATA_DESTROYED_ID, true);
    }

    public boolean isDestroyed() {
        return synchedData.get(DATA_DESTROYED_ID);
    }

    @Override
    public SignalResult onSignalUpdated(String channelName, SignalPin<?> pin, ISignalSender sender) {
        return ISignalReceiver.super.onSignalUpdated(channelName, pin, sender);
    }

    /**
     * 此刻这个子系统能否被玩家交互：交互区靠它决定要不要亮出提示，玩家的点击最终由
     * {@link #onInteract(LivingEntity)} 裁决。
     * <p>
     * <b>默认 false。</b>能被交互是一种能力声明，不是所有子系统都有：只有提供了玩家可直接使用
     * 的功能（座位、储物箱……）才覆写本方法。交互区的目标解析会丢掉全部非子系统，因此
     * 这里返回 false 的子系统不会让提示亮起来。
     * <p>
     * <b>双端都会被调用：</b>客户端每 tick 对指针下的交互区问一次（决定提示），服务端在收到交互
     * 请求时再问一次（挡住拿着过期状态的客户端）。实现里只许读两端同步值（如座位的
     * {@code occupied}、{@link #isActive()}），不得做服务端独有的写操作。
     * <p>
     * 本方法只是预报：预报与 {@link #onInteract(LivingEntity)} 的实际结果不一致是允许的
     * （客户端永远晚一个单程），交互区在 {@code CONSUME} 之前会继续试下一个目标。
     */
    public boolean isInteractable() {
        return false;
    }

    /**
     * <p>子系统被实体交互时调用，调用于主线程</p>
     * <p>Called when the subsystem is interacted with an entity. Called on the main thread.</p>
     *
     * @param entity 交互的实体
     */
    public SignalResult onInteract(LivingEntity entity) {
        return SignalResult.PASS;
    }

    /**
     * 载具结构变化的第一阶段：清空由拓扑推导出来的缓存。<br>
     * {@link SubsystemController#onVehicleStructureChanged()} 先对所有子系统调用本方法，再统一调用
     * {@link #onVehicleStructureChanged()} 让它们重新握手。两个阶段分开是必要的：某个子系统的清空
     * （例如发射器丢掉旧的供给者登记表）若落在另一个子系统的握手之后，本轮刚发现的结果会被清掉，
     * 并一直保持为空到下一次结构变化。
     * <p>
     * 默认空实现。只有持有"结构变化后必须重建的发现结果"的子系统才覆写本方法。
     * <p>
     * <b>调用线程：</b>主线程。
     */
    public void onVehicleStructurePreChanged() {
    }

    /**
     * 载具结构变化的第二阶段：重建总线订阅之后让子系统重新发现。<br>
     * 由 {@link #onVehicleStructurePreChanged()} 先清空缓存，因此本方法里可以安全地重新建立关系；
     * 需要在结构变化时丢弃的状态写在那一个方法里。
     * <p>
     * <b>调用线程：</b>主线程。
     */
    public void onVehicleStructureChanged() {
    }

    public boolean isActive() {
        return isActivationRequested()
                && !this.isDestroyed()
                && !getOwner().getSubPart().isDestroyed()
                && getSubPart().part.permitsSubsystemWork();
    }

    /** 主动开关的原始状态，不包含摧毁或宿主是否可工作的判定。 */
    public boolean isActivationRequested() {
        return synchedData.get(DATA_ACTIVE_ID);
    }

    public void setActive(boolean active) {
        if (active && !isActivationRequested()) {
            synchedData.set(DATA_ACTIVE_ID, true);
            if (!getLevel().isClientSide()) this.onActive();
        } else if (!active && isActivationRequested()) {
            synchedData.set(DATA_ACTIVE_ID, false);
            if (!getLevel().isClientSide()) this.onDisabled();
        }
    }

    // ======================== 表现读数（MoLang local.subsystem_value） ========================

    /**
     * 读取本子系统对外公开的合成表现数值，例如车控的平滑转向量与踏板开度。
     * <p>
     * 子类按字段名显式分派，未知字段交给父类；基类没有字段，因此默认实现一律返回
     * {@link Double#NaN}，表示"本端没有可用读数"。只有确实持有该字段的子系统才覆写。
     * <p>
     * <b>有效性与零值分开：</b>返回有限值即表示本端当前有读数，数值本身可以是 {@code 0.0}
     * （方向盘回中、油门松开都是合法的零）；返回非有限值表示缺样本或字段不支持。停用与离座
     * 只在业务上把读数归零，不因此判成缺样本。
     * <p>
     * <b>实现约束：</b>只读。不发送信号、不写同步字段、不修改物理状态，也不在内部跨调用缓存
     * 外部对象。查询入口每读一次就按名字重新定位宿主与实例。
     * <p>
     * <b>调用线程：</b>主线程或物理线程（两端都会求值）。实现只许读本端已有的并发安全快照
     * 或同步值，不得触碰 native 物理体，也不得在主线程临时拼读一组可变的物理线程字段。
     *
     * @param field 文档列出的精确小写字段键，区分大小写
     * @return 本端当前有读数时返回该数值；字段不认识、没有样本或读数非有限时返回 {@link Double#NaN}
     */
    protected double readPresentationValue(String field) {
        return Double.NaN;
    }

    /**
     * 读取表现数值的数值形式，缺样本折叠为 {@code 0.0}。
     * <p>
     * 折叠只在 MoLang 边界发生：{@link Double#NaN} 不进入表达式、共享键或网络数据，表达式里
     * 看到的是可直接参与运算的零。要区分"读数就是零"与"没有读数"，用
     * {@link #hasPresentationValue(String)} 或 MoLang 的 {@code local.has_subsystem_value}。
     *
     * @param field 字段键，语义见 {@link #readPresentationValue(String)}
     * @return 有限的读数；没有可用读数时为 {@code 0.0}
     */
    public final double getPresentationValue(String field) {
        double value = readPresentationValue(field);
        return Double.isFinite(value) ? value : 0.0;
    }

    /**
     * 本端此刻有没有 {@code field} 的可用读数，与数值是否为零无关。
     *
     * @param field 字段键，语义见 {@link #readPresentationValue(String)}
     * @return 有有限的读数时返回 {@code true}；字段不支持、实例缺失或本端还没有样本时返回 {@code false}
     */
    public final boolean hasPresentationValue(String field) {
        return Double.isFinite(readPresentationValue(field));
    }

    /**
     * 载入耐久与摧毁状态。<br>
     * 耐久按 {@code durability_ratio} 的比例写入 {@link #setDurability}，因此超出当前上限的比例、
     * 以及非有限的非法值都在这里收敛（非法值记一条诊断后按满耐久载入）。模块化子系统的
     * {@code setDurability} 会把这一笔按比例分摊进模块，旧存档因此不需要单独的迁移分支。
     * <p>
     * 摧毁状态要单独存：它不能由耐久唯一决定——子系统在摧毁后修到恢复门槛（{@link #shouldRecover()}）
     * 之前一直保持摧毁，那段区间里"已摧毁但耐久为正"同样是合法状态。载入时按
     * {@link #restoreDestroyed} 的规则把存档值与当前耐久对照一次，首个 tick 的摧毁边沿
     * 因此不会把历史状态当成一次新的摧毁事件。
     * <p>
     * 模块化子系统的 {@code shouldDestroy()} / {@code shouldRecover()} 要看各模块，而模块在父类这一步
     * 还没读入，因此它在模块读入之后再执行同一规则修正一次。
     */
    public void loadData(CompoundTag data) {
        // 旧存档没有主动开关字段时沿用构造默认值：启用。
        synchedData.set(DATA_ACTIVE_ID, data.contains(TAG_ACTIVE) ? data.getBoolean(TAG_ACTIVE) : true);
        //加载子系统耐久度（按比例持久化；旧数据缺失该键时视为满耐久）
        float ratio = data.contains(TAG_DURABILITY_RATIO) ? data.getFloat(TAG_DURABILITY_RATIO) : 1f;
        if (!Float.isFinite(ratio)) {
            MachineMax.LOGGER.warn("子系统 '{}' 的存档耐久比例不是有限数（{}），按满耐久载入", getName(), ratio);
            ratio = 1f;
        }
        setDurability(Math.clamp(ratio, 0f, 1f) * getMaxDurability());
        restoreDestroyed(data);
    }

    /**
     * 用存档里的摧毁标记恢复摧毁状态，并与当前耐久对照。<br>
     * 两条都比存档值优先：
     * <ul>
     *   <li>耐久判定为摧毁（{@link #shouldDestroy()}）→ 一律恢复成摧毁，缺该键的旧存档也走这条</li>
     *   <li>耐久已经到恢复门槛（{@link #shouldRecover()}）→ 即便存档写着摧毁也算已恢复，
     *       手改或旧版本写出的"满耐久 + 摧毁"不会留在存档里</li>
     * </ul>
     * 其余情况沿用存档值，因此 0%—30% 之间的恢复锁存能跨存档保留。
     */
    protected void restoreDestroyed(CompoundTag data) {
        boolean stored = data.getBoolean(TAG_DESTROYED);
        synchedData.set(DATA_DESTROYED_ID, shouldDestroy() || (stored && !shouldRecover()));
    }

    public CompoundTag saveData(CompoundTag data) {
        //保存子系统耐久度比例，避免内容包调整耐久上限后存档数值失真
        float maxDurability = getMaxDurability();
        data.putFloat(TAG_DURABILITY_RATIO, maxDurability > 0f
                ? Math.clamp(getDurability() / maxDurability, 0f, 1f)
                : 1f);
        data.putBoolean(TAG_ACTIVE, isActivationRequested());
        data.putBoolean(TAG_DESTROYED, isDestroyed());
        return data;
    }

    @Override
    public SubPart getSubPart() {
        return getOwner().getSubPart();
    }

    @Override
    public void onSyncedDataUpdated(@NotNull List<SynchedEntityData.DataValue<?>> newData) {}

    @Override
    public void onSyncedDataUpdated(@NotNull EntityDataAccessor<?> dataAccessor) {
        if (getLevel().isClientSide()) {
            if (dataAccessor.equals(DATA_ACTIVE_ID)) {
                if (synchedData.get(DATA_ACTIVE_ID)) this.onActive();
                else this.onDisabled();
            } else if (dataAccessor.equals(DATA_DESTROYED_ID)) {
                if (synchedData.get(DATA_DESTROYED_ID)) {
                    this.onDestroyed();
                    SubsystemDestroyedParticles.onDestroyed(this);
                } else {
                    // 修复到恢复门槛：立即断烟，已铺开的粒子按各自寿命散完
                    SubsystemDestroyedParticles.stop(this);
                }
            }
        }
    }

    protected void defineSynchedData(SynchedEntityData.Builder builder){}

    /**
     * 取走本轮变化过的同步值，交回给控制器的统一发送边界。
     *
     * <p>业务 tick 与收尾都可能写同步数据，只有全部收尾跑完之后
     * 采一次样，才能保证同一轮里靠后的收尾所改变的值也进入这一批。因此打包点只有
     * {@link SubsystemController#flushSync(java.util.UUID)} 一处，本方法只负责取出脏值。</p>
     *
     * <p><b>调用线程：</b>主线程（服务端，控制器本轮收尾之后）。</p>
     *
     * @return 本轮变化的访问器值；没有变化时为空列表
     */
    public List<SynchedEntityData.DataValue<?>> packDirtyValues() {
        if (getLevel().isClientSide()) return List.of();
        List<SynchedEntityData.DataValue<?>> dirty = getSynchedData().packDirty();
        return dirty == null ? List.of() : dirty;
    }

    /**
     * 只读全量快照：按访问器声明顺序遍历本子系统全部同步值，<b>不触碰任何脏标记</b>。
     * <p>
     * 与 {@link #syncToClient()} 的分工：那条路是"变化广播"，只在值真的变过时发得出去，
     * 而且是发给维度内所有玩家；本方法只取值、不发包、不改状态，供
     * {@link SubsystemController#pushAllTo(ServerPlayer)} 给单个玩家补一份权威初值。
     * <p>
     * 两者都不写 {@code DataItem} 的脏标记与全局脏门：补推之后，该值若本来就是脏的，
     * 仍会按原节奏经变化广播发给所有人。
     * <p>
     * <b>调用线程：</b>主线程（服务端）。
     *
     * @param consumer 逐个接收同步值的消费者，通常把值攒成列表
     */
    public void forEachSyncedValue(Consumer<SynchedEntityData.DataValue<?>> consumer) {
        for (SynchedEntityData.DataItem<?> item : getSynchedData().itemsById) {
            // 槽位 0 恒为空：defineId 从 1 开始分配
            if (item != null) consumer.accept(item.value());
        }
    }

    public float getDurability() {
        return synchedData.get(DATA_DURABILITY_ID);
    }

    public void setDurability(float durability) {
        synchedData.set(DATA_DURABILITY_ID, durability);
    }

    public float getMaxDurability() {
        return attr.getBasicDurability();
    }

    /** 声源与子系统宿主共用所在世界。 */
    @NotNull
    @Override
    public Level getLevel() {
        return getOwner().getLevel();
    }

    /** 客户端只读取宿主发布的位置，供默认的子系统空间声源使用。 */
    @NotNull
    @Override
    public Vec3 getPosition(UUID uuid) {
        return SparkMathKt.toVec3(getSubPart().getPosition());
    }

    /** 子系统的默认声源随宿主平动，速度单位为方块/秒。 */
    @NotNull
    @Override
    public Vec3 getSpeed(UUID uuid) {
        return SparkMathKt.toVec3(getSubPart().getLinearVelocity());
    }

    /**
     * 客户端在发射波面时读取会话音速。
     * @param uuid 声音实例标识
     * @return 声波传播速度，格每秒
     */
    @Override
    public float getSoundSpeed(UUID uuid) {
        return SimulationScale.current().soundSpeed();
    }

    /**
     * 粒子锚点：保留定位器名 {@link #HITBOX_CENTER_LOCATOR} 交出本子系统的
     * 世界空间命中箱中心，其余定位器名不由基类回答。
     *
     * <p>基类只认这一个名字，别的名字返回 {@code null}，由真正提供定位器的子类覆写（发射器把炮口 locator
     * 交出去）。因此内容包不需要为一个"喷烟点"配 locator：任何型号的被毁粒子都能落在自己的命中箱上。</p>
     *
     * <p>朝向与缩放取单位值——烟柱不需要跟着车体转。宿主不存在时返回 {@code null}，发射器保持上次位姿。</p>
     *
     * <p><b>调用线程：</b>客户端主线程，每个绑定到本子系统的发射器每 tick 一次。</p>
     */
    @Nullable
    @Override
    public Transform getLocatorTransform(@NotNull UUID instanceId, @NotNull String locatorName) {
        if (!HITBOX_CENTER_LOCATOR.equals(locatorName)) return null;
        Vec3 center = hitBoxCenter();
        if (center == null) return null;
        return new Transform().setTranslation(
                new Vector3f((float) center.x, (float) center.y, (float) center.z));
    }

    /**
     * 本子系统全部关联命中箱在世界空间里的几何中心，作为它的代表点（喷烟点、损毁表现等）。
     *
     * <p>关联箱可以分布在所属 Part 的多个子零件上，每个箱按自己的几何所属子零件的位姿换算，
     * 再按稳定的「子零件声明序、骨骼键」顺序取平均。没有关联命中箱的型号（绑定炮闩的弹药架、
     * 没有命中箱的导弹架）回退到安装宿主的呈现位置。</p>
     *
     * @return 世界空间代表点；安装宿主不存在时返回 {@code null}
     */
    @Nullable
    protected Vec3 hitBoxCenter() {
        SubPart host = getSubPart();
        if (host == null) return null;
        List<HitBox> boxes = host.part.findHitBoxes(this);
        if (boxes.isEmpty()) return host.getPresentationPosition();
        Vec3 sum = Vec3.ZERO;
        for (HitBox hitBox : boxes) sum = sum.add(hitBox.point(1));
        return sum.scale(1.0 / boxes.size());
    }

    /** 客户端按当前听者和视角选择车内混音，供操作音与机械音共用。 */
    @Override
    public boolean shouldApplyInteriorEffect(@Nullable Entity listener, boolean firstPerson) {
        return isInteriorListener(listener, firstPerson);
    }

    public PhysicsLevel getPhysicsLevel() {
        return SparkLevel.getPhysicsLevel(getLevel());
    }

    /**
     * 设置此子系统的额外质量，自动同步到宿主映射表并触发质量回调。
     * 子类在内部状态变化时调用（如物品增减、弹药变化、乘员上下）。
     *
     * @param extraMass 新的额外质量值（kg），≤0 表示无额外贡献
     */
    public void setExtraMass(float extraMass) {
        this.extraMass = Math.max(extraMass, 0f);
        if (owner != null) {
            owner.updateExtraMass(this, this.extraMass);
        }
    }

}
