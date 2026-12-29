package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.api.SparkLevel;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleRoiManager;
import io.github.sweetzonzi.machine_max.common.mech.energy.EnergyGrid;
import com.jme3.bullet.joints.New6Dof;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainWiring;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalBus;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalSlotKey;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyDynamics;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyTopology;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.network.payload.SubsystemSyncPayload;
import lombok.Getter;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Getter
public class SubsystemController implements ISignalBus {
    public final String name = "subsystemController";
    public final Level level;
    public final ConcurrentMap<SignalSlotKey, SignalChannel> channels = new ConcurrentHashMap<>();//可查可改
    public final ConcurrentMap<String, Object> signalStorage = new ConcurrentHashMap<>();//部件内供Molang查询的信号
    public final ConcurrentMap<String, Object> resources = new ConcurrentHashMap<>();//可查可改
    /**
     * 成员快照：按宿主的注册调用序排列，发布后不再修改。<br>
     * 写入只发生在主线程的成员变化点，一次替换整份快照；物理线程 {@link #prePhysicsTick()} /
     * {@link #postPhysicsTick()} 与主线程遍历各自捕获当时那一份，因此不需要 CopyOnWrite 的逐次复制，
     * 也不会看到构建到一半的集合。顺序属于装配状态：成员追加不减既有位置，删除只移除目标本身。
     */
    private volatile Set<AbstractSubsystem> allSubsystems = Set.of();
    private volatile PowertrainWiring powertrain = PowertrainWiring.EMPTY;

    /** @return 最近一次完成结构握手的接线快照。物理线程可用引用相等校验代次。 */
    public PowertrainWiring powertrain() {
        return powertrain;
    }
    /** 主线程在成员变化时按装配顺序建立两份列表，业务刻按阶段遍历。 */
    @Getter(lombok.AccessLevel.NONE)
    private List<WeaponControllerSubsystem> weaponStations = List.of();
    @Getter(lombok.AccessLevel.NONE)
    private List<LauncherSubsystem> weaponTubes = List.of();
    /** 按宿主安装顺序发布，外部控制器按实例选择设备，不同部件允许同名。 */
    private volatile List<ThrusterSubsystem> thrusters = List.of();
    @Getter(lombok.AccessLevel.NONE)
    private final ThrusterForces thrust = new ThrusterForces();
    public final EnergyGrid energyGrid = new EnergyGrid();
    private static final ThreadLocal<Level> PRE_PHYSICS_LEVEL = new ThreadLocal<>();

    // 总线订阅者集合（广播时遍历此集合，运行时检查接受条件）
    private final Set<ISignalReceiver> busSubscribers = ConcurrentHashMap.newKeySet();

    /**
     * 所属装配体，用于把 {@code global} 事件付给宿主的零件扇出。
     * <p>独立构造的控制器（只有世界、没有宿主）为 {@code null}，此时事件只分发给订阅者。
     */
    @Nullable
    private final IPartAssembly assembly;

    /** 是否已经跑过首次订阅；此前加入的子系统由 {@link #initAllSubsystems()} 统一 attach。 */
    private boolean initialized;

    /** 主线程在成员发布或宿主重新接线后递增，物理线程据此废弃绑定。 */
    volatile long bindingRevision;
    private record DerivedTopology(IPartAssembly owner, long revision, AssemblyTopology<?> topology) {}
    @Getter(lombok.AccessLevel.NONE)
    private volatile DerivedTopology derivedTopology;
    @Getter(lombok.AccessLevel.NONE)
    private volatile Map<AdvancedConnector, List<JointDriverSubsystem>> jointDrivers = Map.of();

    /** 物理线程。外部宿主自行管理成员和接线，在成员或结构变更后按需重建。 */
    public AssemblyTopology<?> topologyFor(IPartAssembly owner) {
        if (owner.getSubsystemController() != this) throw new IllegalArgumentException("Wrong assembly controller");
        var cached = derivedTopology;
        long revision = bindingRevision;
        if (cached == null || cached.owner != owner || cached.revision != revision) {
            cached = new DerivedTopology(owner, revision, AssemblyTopology.fromParts(owner.getPartMap().values()));
            derivedTopology = cached;
        }
        return cached.topology;
    }

    /** 当前成员中的驱动器。一个挂点存在多个驱动器时，调用方可识别冲突。 */
    public List<JointDriverSubsystem> jointDrivers(AdvancedConnector socket) {
        return jointDrivers.getOrDefault(socket, List.of());
    }

    @Getter(lombok.AccessLevel.NONE)
    private AssemblyIK ik;

    /** 物理线程按需绑定装配体定位任务。无需 IK 的宿主不分配骨架。 */
    public AssemblyIK ik() {
        if (ik == null) ik = new AssemblyIK(this);
        return ik;
    }

    @Nullable
    JointPose jointTarget(JointDriverSubsystem driver, New6Dof joint) {
        return ik == null ? null : ik.target(driver, joint);
    }

    /** 客户端待应用的权威同步值，业务 tick 收尾统一落地。 */
    private final SyncValueBuffer pendingValues = new SyncValueBuffer();

    public SubsystemController(Level level) {
        this.level = level;
        this.assembly = null;
    }

    public SubsystemController(VehicleCore vehicle) {
        this.level = vehicle.getLevel();
        this.assembly = vehicle;
    }

    /**
     * 当前成员快照：只读、按宿主的注册调用序排列。
     * <p>遍历方拿到的是调用时刻那一份，不会看到发布到一半的集合，也不会因为随后发布的
     * 新快照而在遍历中途改变内容。
     *
     * @return 不可变成员快照
     */
    public Set<AbstractSubsystem> getAllSubsystems() {
        return allSubsystems;
    }

    // ===== 现有生命周期方法（整合总线订阅） =====

    /** 调用所有子系统的 onTick，在主线程 20tps 下执行 */
    public void tick() {
        Set<AbstractSubsystem> snapshot = allSubsystems;
        for (AbstractSubsystem subsystem : snapshot) {
            if (subsystem != null) {
                subsystem.onTick();
            }
        }
        // 全部输入、选弹与装填完成后，先让每个站声明本刻控制权，再统一选管和扣弹。
        if (!level.isClientSide()) {
            for (var station : weaponStations) station.submitBeltSelection();
            for (var launcher : weaponTubes) launcher.prepareFeed();
        }
        for (var station : weaponStations) station.prepareAim();
        for (var station : weaponStations) station.scheduleFire();
        for (var launcher : weaponTubes) launcher.tickFiring();
        if (!level.isClientSide()) for (var station : weaponStations) station.finishFire();
    }

    /**
     * 本轮子系统业务 tick 之后的统一落地边界。
     *
     * <p>先把客户端收到的权威值写进各子系统的同步数据，再逐个调用
     * {@link AbstractSubsystem#onPostTick()}。分成两趟而不是在同一次遍历里做，是因为一个子系统的
     * 收尾可能依赖别的子系统本 tick 的结果：客户端把同步到的分配、库存与作业一起落地时，读的
     * 必须是同一轮已推进完的状态。</p>
     *
     * <p>由 {@code VehicleCore#preTick()} 在 {@link #tick()} 之后紧接着调用。它既不是物理线程的
     * {@code postPhysicsTick}，也不在 {@code LevelTickEvent.Post}：粒度是"这台载具的子系统本轮跑完了"，
     * 因此同一个 tick 内到达的同步值只会被应用一次。</p>
     */
    public void postTick() {
        applyPendingValues();
        Set<AbstractSubsystem> snapshot = allSubsystems;
        for (AbstractSubsystem subsystem : snapshot) {
            if (subsystem != null) {
                subsystem.onPostTick();
            }
        }
    }

    /**
     * 客户端主线程：把待应用的权威值按宿主聚合后写入各子系统的同步数据。
     * 在业务 tick 收尾或载具切换活跃资格时应用，不要求载具处于活跃状态。
     *
     * <p>一个子系统在本边界只 <b>assignValues 一次</b>：合并表里同一字段只留最后的值，因此每轮
     * 收尾看到的是"本边界之后的当前值"，而不是一串中间态。写入即触发各子系统的变化回调，业务收尾
     * 随后读到的就是本轮已落地的权威值。</p>
     *
     * <p>成员缺失的条目整组跳过并记一次日志：序号对不上说明两端结构定义已经不一致，回退不到别的
     * 子系统。</p>
     */
    public void applyPendingValues() {
        if (!level.isClientSide() || pendingValues.isEmpty()) return;
        Map<Integer, Map<Integer, List<SynchedEntityData.DataValue<?>>>> grouped = new LinkedHashMap<>();
        pendingValues.forEach((key, value) -> grouped
                .computeIfAbsent(key.subPartId(), id -> new LinkedHashMap<>())
                .computeIfAbsent(key.subsystemIndex(), index -> new ArrayList<>())
                .add(value));
        pendingValues.clear();
        for (Map.Entry<Integer, Map<Integer, List<SynchedEntityData.DataValue<?>>>> byPart : grouped.entrySet()) {
            DestroyableObject holder = ObjectManager.getDestroyableObject(level, byPart.getKey());
            if (!(holder instanceof SubPart subPart) || subPart.part.assembly == null
                    || subPart.part.assembly.getSubsystemController() != this) {
                MachineMax.LOGGER.warn("丢弃子系统同步条目：维度{}没有子零件 id={}",
                        level.dimension().location(), byPart.getKey());
                continue;
            }
            for (Map.Entry<Integer, List<SynchedEntityData.DataValue<?>>> byIndex : byPart.getValue().entrySet()) {
                AbstractSubsystem subsystem = subPart.subsystemAt(byIndex.getKey());
                if (subsystem == null) {
                    MachineMax.LOGGER.warn("丢弃子系统同步条目：SubPart(id={}) 上没有序号为 {} 的子系统",
                            byPart.getKey(), byIndex.getKey());
                    continue;
                }
                subsystem.getSynchedData().assignValues(byIndex.getValue());
            }
        }
    }

    // 主线程追加。移交网络时直接交出列表，异步编码不与下一刻共享可写内容。
    @Getter(lombok.AccessLevel.NONE)
    private List<WeaponEvent> weaponEvents = List.of();

    void recordEvent(WeaponEvent event) {
        if (weaponEvents.isEmpty()) weaponEvents = new ArrayList<>();
        weaponEvents.add(event);
    }

    /** 同管连续射击复用尾段。被声标分隔时必须开启下一段。 */
    WeaponEvent.Fire fireSegment(LauncherSubsystem tube) {
        var part = tube.getSubPart();
        int index = part.subsystemIndex(tube);
        if (!weaponEvents.isEmpty() && weaponEvents.getLast() instanceof WeaponEvent.Fire fire
                && fire.part() == part.getId() && fire.index() == index) return fire;
        var fire = new WeaponEvent.Fire(part.getId(), index);
        recordEvent(fire);
        return fire;
    }

    @Nullable
    AbstractSubsystem resolve(int id, int index) {
        var holder = ObjectManager.getDestroyableObject(level, id);
        if (!(holder instanceof SubPart part) || part.part.assembly == null
                || part.part.assembly.getSubsystemController() != this) return null;
        return part.subsystemAt(index);
    }

    /**
     * 客户端主线程先校验整批。全量单独落地，不能与后继增量合并为一次恢复。
     * @param batch 同一装配体的状态与有序事件
     */
    public void mergeSyncBatch(SubsystemSyncPayload batch) {
        if (!level.isClientSide() || assembly != null && !assembly.getAssemblyId().equals(batch.assemblyId())) return;
        for (var entry : batch.entries()) {
            var target = resolve(entry.subPartId(), entry.subsystemIndex());
            if (target == null) return;
            var items = target.getSynchedData().itemsById;
            for (var field : entry.values()) {
                int i = field.id();
                if (i < 0 || i >= items.length || items[i] == null
                        || items[i].getAccessor().serializer() != field.serializer()) return;
                if (target instanceof LauncherSubsystem tube && !tube.validField(field, this)) return;
                if (target instanceof ThrusterSubsystem jet && !jet.validField(field)) return;
            }
        }
        if (!batch.events().isEmpty() && hasBaseline) {
            int cycle = ++presentationCycle;
            for (var event : batch.events()) {
                if (event instanceof WeaponEvent.Fire fire) {
                    if (!(resolve(fire.part(), fire.index()) instanceof LauncherSubsystem tube)
                            || !tube.validateFire(fire, this, cycle)) return;
                } else if (event instanceof WeaponEvent.Mark mark && !mark.apply(this, false)) return;
            }
        }
        // 先用到达前的设备基线消费有序事件。事件目标脱离、序号过期或类型变化时只丢弃该次点火。
        if (hasBaseline) {
            for (var event : batch.ignitions()) {
                if (resolve(event.subPartId(), event.subsystemIndex()) instanceof ThrusterSubsystem jet
                        && allSubsystems.contains(jet) && jet.getSubPart().part.assembly.getAssemblyId().equals(batch.assemblyId())) {
                    jet.receiveIgnition(event);
                }
            }
        }
        if (!thrusters.isEmpty()) {
            for (var entry : batch.entries()) {
                if (resolve(entry.subPartId(), entry.subsystemIndex()) instanceof ThrusterSubsystem jet) {
                    jet.mergeSequence(entry.values(), batch.full());
                }
            }
        }
        if (batch.full()) pendingValues.clear();
        pendingValues.merge(batch.entries());
        if (batch.full()) {
            applyPendingValues();
            for (var tube : weaponTubes) tube.applyBaseline();
            hasBaseline = true;
        }
        if (!hasBaseline) return;
        for (var event : batch.events()) {
            if (event instanceof WeaponEvent.Fire fire) {
                var tube = (LauncherSubsystem) resolve(fire.part(), fire.index());
                tube.playConfirmed(fire, this, presentationCycle);
            } else if (event instanceof WeaponEvent.Mark mark) mark.apply(this, true);
        }
    }

    @Getter(lombok.AccessLevel.NONE)
    private int presentationCycle;
    private boolean hasBaseline;

    /** 客户端退出跟踪时清理全部待应用状态，不触发正常停火的尾音。 */
    public void stopWeaponPresentation() {
        if (!level.isClientSide()) return;
        pendingValues.clear();
        hasBaseline = false;
        for (var tube : weaponTubes) tube.stopClientFmodFire();
        for (var jet : thrusters) jet.stopPresentation();
        for (var station : weaponStations) station.resetAim();
    }

    /**
     * 服务端把本轮脏字段打成一份批次，按装配体的接收范围分发。
     *
     * <p>必须在所有子系统的 {@link AbstractSubsystem#onPostTick()} 都跑完之后调用：收尾里产生的
     * 变化也要进入本轮的采样。打包与发送都只在这里发生，不在逐个执行 onPostTick 的同时进行，
     * 因为后面的收尾可能改变同一份资源。</p>
     *
     * <p><b>调用线程：</b>主线程（服务端）。</p>
     *
     * @param assemblyId 本装配体身份，随批次下发供客户端核对归属
     */
    public void flushSync(UUID assemblyId) {
        if (level.isClientSide()) return;
        List<SubsystemSyncPayload.Entry> entries = new ArrayList<>();
        Set<AbstractSubsystem> snapshot = allSubsystems;
        List<IgnitionEvent> ignitions = null;
        for (AbstractSubsystem subsystem : snapshot) {
            if (subsystem == null) continue;
            if (subsystem instanceof ThrusterSubsystem jet) {
                if (ignitions == null) ignitions = new ArrayList<>();
                jet.collectSync(ignitions);
            }
            List<SynchedEntityData.DataValue<?>> dirty = subsystem.packDirtyValues();
            if (dirty.isEmpty()) continue;
            SubPart host = subsystem.getSubPart();
            entries.add(new SubsystemSyncPayload.Entry(host.getId(), host.subsystemIndex(subsystem), dirty));
        }
        if (ignitions == null) ignitions = List.of();
        if (entries.isEmpty() && weaponEvents.isEmpty() && ignitions.isEmpty()) return;
        var batch = new SubsystemSyncPayload(assemblyId, entries, false, weaponEvents, ignitions);
        weaponEvents = List.of();
        VehicleRoiManager.sendRuntime((ServerLevel) level, assembly, batch);
    }

    @Getter(lombok.AccessLevel.NONE)
    private final AssemblyDynamics.Step physicsStep = new AssemblyDynamics.Step();

    /**
     * 宿主在求解前控制逻辑开始时调用。物理线程独占作用域，结束时须在 finally 中关闭。
     *
     * @param owner 持有本控制器的装配体
     * @param dt 本步时长，s。无效值不提供施力接口
     */
    public void beginPhysicsStep(IPartAssembly owner, double dt) {
        if (owner.getSubsystemController() != this || owner.getLevel() != level) {
            throw new IllegalArgumentException("Wrong assembly physics owner");
        }
        physicsStep.begin(owner, dt);
        if (physicsStep.seconds() > 0 && !thrusters.isEmpty()) thrust.begin(thrusters, physicsStep);
    }

    /** 物理线程在宿主退出求解前回调时解除本步借用。 */
    public void endPhysicsStep() {
        try {
            if (physicsStep.seconds() > 0) thrust.end();
        } finally {
            physicsStep.end();
        }
    }

    /**
     * 物理线程查询来源对应的连通分量，供控制器、设备和外部宿主共同使用。
     *
     * @param source 本步施力来源
     * @return 来源不可用或不在当前权威物理步时返回 null
     */
    @Nullable
    public AssemblyDynamics dynamics(SubPart source) {
        return physicsStep.dynamics(source);
    }

    /** 物理 tick 前调用所有子系统的 onPrePhysicsTick（物理引擎步进前更新控制量） */
    public void prePhysicsTick() {
        // 宿主可能因区块休眠跳过上一步的动画阶段。
        if (ik != null) ik.finish();
        Level previous = PRE_PHYSICS_LEVEL.get();
        PRE_PHYSICS_LEVEL.set(level);
        try {
            Set<AbstractSubsystem> snapshot = allSubsystems;
            // 站先推进跟瞄，炮塔、手臂和发射管才能消费同一步的执行点。
            for (var subsystem : snapshot) {
                if (subsystem instanceof WeaponControllerSubsystem station) station.onPrePhysicsTick();
            }
            for (AbstractSubsystem subsystem : snapshot) {
                if (subsystem != null && !(subsystem instanceof WeaponControllerSubsystem)) {
                    subsystem.onPrePhysicsTick();
                }
            }
            double dt = physicsStep.seconds();
            if (dt > 0) thrust.preparePower();
            energyGrid.prePhysicsTick(dt > 0 ? (float) (1d / dt) : getPhysicsTps());
            if (dt > 0) thrust.deliver();
        } finally {
            if (previous == null) PRE_PHYSICS_LEVEL.remove();
            else PRE_PHYSICS_LEVEL.set(previous);
        }
    }

    /** 同步信号回调用此判据确认当前线程正在为该世界执行子系统的求解前更新。 */
    static boolean isPrePhysicsTick(Level level) {
        return PRE_PHYSICS_LEVEL.get() == level;
    }

    /** 物理 tick 后调用所有子系统的 onPostPhysicsTick（物理引擎步进后读取反馈） */
    public void postPhysicsTick() {
        Set<AbstractSubsystem> snapshot = allSubsystems;
        for (AbstractSubsystem subsystem : snapshot) {
            if (subsystem != null) {
                subsystem.onPostPhysicsTick();
            }
        }
    }

    /** 不需要在采样与提交之间处理姿态的宿主可直接调用。 */
    public void postAnimationPhysicsTick() {
        try {
            if (ik != null) {
                var rig = ik.sampleJoints();
                if (rig != null) rig.solve();
            }
            applyAnimationTargets();
        } finally {
            if (ik != null) ik.finish();
        }
    }

    /** 物理线程在 Spark 求解后调用一次。提交关节目标，并派发所有子系统的动画后阶段。 */
    public void applyAnimationTargets() {
        if (ik != null) ik.collectTargets();
        for (var subsystem : allSubsystems) {
            if (subsystem != null) subsystem.onPostAnimationPhysicsTick();
        }
    }

    /**
     * 初始化子系统，发布动力图接线，调用{@link AbstractSubsystem#onAttach}方法并注册总线订阅
     */
    public void initAllSubsystems() {
        publishPowertrainWiring();
        allSubsystems.forEach(this::subscribe);
        allSubsystems.forEach(this::attachSubsystem);
        initialized = true;
    }

    /**
     * 将子系统加入控制器。初始化之后加入的零件在这里立即订阅并 attach；初始化之前的加入由
     * {@link #initAllSubsystems()} 统一处理。
     * <p>
     * 参数顺序即执行序：调用方按零件安装序、零件内按子零件声明序、子系统安装序展开后传入。
     * 已经在集合里的成员保位不动，重复注册不会把既有成员挪到队尾。
     * <p><b>调用线程：</b>主线程。
     */
    public void addSubsystems(Collection<AbstractSubsystem> subSystems) {
        List<AbstractSubsystem> added = new ArrayList<>(subSystems.size());
        Set<AbstractSubsystem> current = allSubsystems;
        LinkedHashSet<AbstractSubsystem> ordered = LinkedHashSet.newLinkedHashSet(current.size() + subSystems.size());
        ordered.addAll(current);
        for (AbstractSubsystem subSystem : subSystems) {
            if (subSystem != null && ordered.add(subSystem)) added.add(subSystem);
        }
        if (added.isEmpty()) return;
        publishMembers(ordered);
        if (!initialized) return;
        for (AbstractSubsystem subSystem : added) {
            subscribe(subSystem);
            attachSubsystem(subSystem);
        }
    }

    /** 主线程：以新成员序一次替换整份快照；发布后的集合只读，遍历方各自持有自己捕获的那一份。 */
    private void publishMembers(Collection<AbstractSubsystem> members) {
        powertrain = PowertrainWiring.EMPTY;
        LinkedHashSet<AbstractSubsystem> ordered = LinkedHashSet.newLinkedHashSet(members.size());
        Map<AdvancedConnector, List<JointDriverSubsystem>> drivers = null;
        for (AbstractSubsystem member : members) {
            if (member == null || !ordered.add(member)) continue;
            if (member instanceof JointDriverSubsystem driver && driver.connector != null) {
                if (drivers == null) drivers = new IdentityHashMap<>();
                drivers.computeIfAbsent(driver.connector, key -> new ArrayList<>(1)).add(driver);
            }
        }
        if (drivers != null) drivers.replaceAll((socket, list) -> List.copyOf(list));
        if (level.isClientSide()) pendingValues.clear();
        jointDrivers = drivers == null ? Map.of() : drivers;
        weaponStations = ordered.stream().filter(WeaponControllerSubsystem.class::isInstance)
                .map(WeaponControllerSubsystem.class::cast).toList();
        weaponTubes = ordered.stream().filter(LauncherSubsystem.class::isInstance)
                .map(LauncherSubsystem.class::cast).toList();
        thrusters = ordered.stream().filter(ThrusterSubsystem.class::isInstance)
                .map(ThrusterSubsystem.class::cast).toList();
        allSubsystems = Collections.unmodifiableSet(ordered);
        bindingRevision++;
    }

    /** 每个子系统恰好 attach 一次；跨载具转移过来的已 attach 实例只重新订阅。 */
    private void attachSubsystem(AbstractSubsystem subSystem) {
        if (subSystem.isAttached()) return;
        subSystem.onAttach();
    }

    public void removeSubsystems(Collection<AbstractSubsystem> subSystems, boolean transferToAnotherVehicle) {
        if (subSystems.isEmpty()) return;
        for (AbstractSubsystem subSystem : subSystems) detachSubsystem(subSystem, transferToAnotherVehicle);
        Set<AbstractSubsystem> removing = new HashSet<>(subSystems);
        LinkedHashSet<AbstractSubsystem> ordered = new LinkedHashSet<>(allSubsystems);
        if (ordered.removeAll(removing)) publishMembers(ordered);
    }

    public void removeSubsystem(AbstractSubsystem subSystem, boolean transferToAnotherVehicle) {
        detachSubsystem(subSystem, transferToAnotherVehicle);
        LinkedHashSet<AbstractSubsystem> ordered = new LinkedHashSet<>(allSubsystems);
        if (ordered.remove(subSystem)) publishMembers(ordered);
    }

    /** 脱离生命周期；转移给其它装配体的实例保持订阅与 attach 状态，由接收方按新顺序注册。 */
    private void detachSubsystem(AbstractSubsystem subSystem, boolean transferToAnotherVehicle) {
        if (transferToAnotherVehicle) {
            if (subSystem instanceof ThrusterSubsystem thruster) thruster.transferred();
            return;
        }
        subSystem.detachIfAttached();
        unsubscribe(subSystem);
    }

    public void onVehicleStructureChanged() {
        powertrain = PowertrainWiring.EMPTY;
        bindingRevision++;
        // 重建总线订阅
        rebuildSubscriptions();
        initialized = true;
        // 两阶段：先让所有子系统清空由拓扑推导的缓存，再统一重新握手。
        // 合成一趟时遍历顺序决定成败——后清空的子系统会把先握手得到的结果抹掉。
        allSubsystems.forEach(AbstractSubsystem::onVehicleStructurePreChanged);
        allSubsystems.forEach(AbstractSubsystem::onVehicleStructureChanged);
        publishPowertrainWiring();
        energyGrid.rebuildFrom(allSubsystems);
    }

    /**
     * 主线程：清空总线的输入频道与 MoLang 信号存储。结构变化时由装配体在重建首跳表之前调用。
     */
    public void clearSignalStorage() {
        channels.clear();
        signalStorage.clear();
    }

    /**
     * 给单个玩家补发本装配体全部子系统的同步值全量快照。<br>
     * 用于向已登记装配体的接收者补发当前状态，包括载入后未发生变化的字段。
     * <p>
     * 全量样本与变化批次用同一种包（{@link SubsystemSyncPayload}）：它携带着每个字段的当前值，
     * 客户端按字段并入待应用值表，因此后到的值与先到的增量不会拼出中间态。
     * 全量采样不消费脏标记，也不为补发强制标脏。
     * <p>
     * <b>调用线程：</b>主线程（服务端）。
     *
     * @param assemblyId 本装配体身份，随批次下发供客户端核对归属
     * @param player     接收方
     */
    public void pushAllTo(UUID assemblyId, ServerPlayer player) {
        if (assembly instanceof VehicleCore vehicle && !VehicleRoiManager.tracking(player, vehicle)) return;
        var snapshot = snapshotSyncedValues(assemblyId);
        if (snapshot != null) PacketDistributor.sendToPlayer(player, snapshot);
    }

    /**
     * 服务端主线程：刷新需要采样的运行值，再收集全部子系统的同步字段，不发送数据包。
     *
     * @param assemblyId 所属装配体的 UUID，用于接收方校验归属
     * @return 含当前值的全量同步载荷；没有子系统时返回 {@code null}
     */
    @Nullable
    public SubsystemSyncPayload snapshotSyncedValues(UUID assemblyId) {
        List<SubsystemSyncPayload.Entry> entries = new ArrayList<>();
        Set<AbstractSubsystem> snapshot = allSubsystems;
        for (AbstractSubsystem subsystem : snapshot) {
            if (subsystem == null) continue;
            // 只写本地模拟意义的值（如作业进度基线）在这一刻刷新成当前值，
            // 新加入的客户端拿到的才是"现在"而不是上次写入时的旧值
            subsystem.refreshSyncBaseline();
            List<SynchedEntityData.DataValue<?>> values = new ArrayList<>();
            subsystem.forEachSyncedValue(values::add);
            SubPart host = subsystem.getSubPart();
            entries.add(new SubsystemSyncPayload.Entry(host.getId(), host.subsystemIndex(subsystem), values));
        }
        return entries.isEmpty() ? null : new SubsystemSyncPayload(assemblyId, entries, true, List.of(), List.of());
    }

    /**
     * 主线程在装配或接线变化后发布本车的动力端口快照，供物理线程按代次接管。
     */
    public void publishPowertrainWiring() {
        if (!level.isClientSide()) powertrain = PowertrainWiring.capture(allSubsystems);
    }

    @Override
    public ConcurrentMap<SignalSlotKey, SignalChannel> getSignalInputChannels() {
        return channels;
    }

    /** 装配体在信号路由中的保留地址：{@code "global"} */
    @Override
    public String getSignalAddress() {
        return "global";
    }

    @Override
    public ConcurrentMap<String, Object> getSignalStorage() {
        return signalStorage;
    }

    /**
     * 装配体总线收到值车道信号时：
     * {@link SignalPins#STORAGE} 仅写入 {@code signalStorage}，不向业务子系统广播；
     * 其余业务引脚向声明接受该 {@code (频道, 引脚)} 的订阅者广播，不写入 {@code signalStorage}。
     */
    @Override
    public SignalResult onSignalUpdated(String channelName, SignalPin<?> pin, ISignalSender sender) {
        SignalChannel sigChannel = channels.get(pin.slotKey(channelName));
        if (sigChannel == null) return SignalResult.PASS;
        Object value = sigChannel.get(sender);
        if (value == null) return SignalResult.PASS;
        if (pin == SignalPins.STORAGE) {
            signalStorage.put(channelName, value);
            return SignalResult.PASS;
        }
        broadcast(channelName, pin, value, sender, sigChannel.priorityOf(sender));
        return SignalResult.PASS;
    }

    /**
     * 事件到达装配体总线（{@code global}）：仅 {@link SignalPins#ANIM_EVENT} 扇出给装配体全部零件动画状态机；
     * 业务事件不触碰动画状态机，仅由 {@link ISignalBus#broadcastEvent} 分发给匹配订阅者。
     */
    @Override
    public void onSignalEvent(String channelName, SignalPin<?> pin, ISignalSender sender,
                              @Nullable Object payload, int priority) {
        if (pin == SignalPins.ANIM_EVENT) {
            IPartAssembly assembly = this.assembly;
            if (assembly != null) assembly.broadcastInteractionEvent(channelName);
        }
    }

    /**
     * {@code global} 与 {@code local} 取值一致：总线本身一律接受经连接器路由的输入，频道筛选交给订阅者。
     * <p>
     * 端口转发要求 {@code acceptAllRoutingInput() || getAcceptedChannels().contains(到达频道)}。总线没有排他性的
     * 接受列表，它的职责是把频道交给订阅者、由订阅者各自的声明决定收不收（{@link #broadcast} 与
     * {@link ISignalBus#broadcastEvent} 都做这层筛选）。返回 {@code false} 会让经连接点指向 {@code global} 的
     * 频道在端口处被静默丢掉，只读发现也随之表现为不可达——变的是线路能力，不是接受语义。
     */
    @Override
    public boolean acceptAllRoutingInput() {
        return true;
    }

    // ===== ISignalBus 实现 =====

    @Override
    public Set<ISignalReceiver> getAllSubscribers() {
        return busSubscribers;
    }

    @Override
    public void subscribe(ISignalReceiver subscriber) {
        busSubscribers.add(subscriber);
    }

    @Override
    public void unsubscribe(ISignalReceiver subscriber) {
        busSubscribers.remove(subscriber);
    }

    /**
     * 清除所有旧的订阅关系，为所有子系统重新注册订阅。
     * 在载具结构变化时调用。
     */
    private void rebuildSubscriptions() {
        busSubscribers.clear();
        busSubscribers.addAll(allSubsystems);
    }

    // ===== 销毁 =====

    /** 主线程：收尾全部已挂接子系统，包含已摧毁或关闭工作的实例。 */
    public void onAssemblyDeactivating() {
        for (AbstractSubsystem subsystem : allSubsystems) {
            if (subsystem.isAttached()) subsystem.onAssemblyDeactivating();
        }
    }

    /** 主线程：解除全部已挂接子系统并释放控制器的结构引用。 */
    public void destroy() {
        destroy(true);
    }

    /**
     * 主线程：销毁子系统；收纳库存已由载具快照接管，只清除这份副本。
     * @param dropItems 是否允许库存按通常规则掉落
     */
    public void destroy(boolean dropItems) {
        for (AbstractSubsystem subsystem : allSubsystems) {
            if (!dropItems) {
                if (subsystem instanceof ItemStorageSubsystem storage) storage.discardStoredItems();
                if (subsystem instanceof ItemDisplaySubsystem display) display.discardDisplayedItem();
            }
            subsystem.detachIfAttached();
        }
        discardUninitialized();
    }

    /** Releases construction-local state without gameplay detach effects such as inventory drops. */
    public void discardUninitialized() {
        publishMembers(Set.of());
        derivedTopology = null;
        busSubscribers.clear();
        channels.clear();
        resources.clear();
        signalStorage.clear();
        initialized = false;
    }

    private float getPhysicsTps() {
        return SparkLevel.getPhysicsLevel(getLevel()).getTps();
    }
}
