package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.attachment.CrewReloadAttachment;
import io.github.sweetzonzi.machine_max.common.control.aim.AimMath;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SeatSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.CollisionManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.registry.MMEntityDataSerializers;
import io.github.sweetzonzi.machine_max.common.visual.HudLayout;
import io.github.sweetzonzi.machine_max.common.visual.HudView;
import io.github.sweetzonzi.machine_max.common.visual.IHudHost;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.network.payload.TargetLockPayload;
import io.github.sweetzonzi.machine_max.util.MMMath;
import io.github.sweetzonzi.machine_max.util.mechanic.MassUtil;
import lombok.AccessLevel;
import lombok.Getter;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Getter
public class SeatSubsystem extends AbstractControllableSubsystem implements IHudHost {
    public final SeatSubsystemAttr attr;
    public boolean disableVanillaActions;
    /** 服务端维护的乘员实例；客户端始终通过 passenger id 解析，不把它当作同步事实。 */
    public LivingEntity passenger;
    /** 客户端解析出的当前乘员，仅供本座位在关系变化时解绑。 */
    @Getter(AccessLevel.NONE)
    @Nullable
    private LivingEntity clientBoundPassenger;
    /** 客户端暂未追踪到该实体时的重试 id；-1 表示无需重试。 */
    @Getter(AccessLevel.NONE)
    private int unresolvedClientPassengerId = -1;
    /** 座位当前锁定目标缓存；目标身份由 EntityDataAccessor 增量同步。 */
    @Nullable
    private Target targetLock;
    /**
     * 服务端锁定持有者：实体视点设备引用；{@code null} 且 {@link #targetLock} 非空时表示座位虚拟观察者。
     * 客户端不持有该字段，仅由服务端权威维护。
     */
    @Nullable
    private AbstractViewpointSubsystem targetLockOwner;
    /**
     * 服务端获取时冻结的保持距离上限，单位为格；只在 {@link #targetLock} 非空时有效。
     * 取获取源的 {@code lock_range × σ_vis_at_acquire}，不含倍率与照明因子。
     */
    private double targetLockHoldRange;
    /** 候选传感器，只在主线程查询与写入排序结果。 */
    private final SeatTargetLockSensor targetLockSensor = new SeatTargetLockSensor(this);
    private static final long TARGET_LOCK_REQUEST_INTERVAL_TICKS = 2;
    /** 上次受理或发出锁定请求的游戏刻，用于限制请求频率。 */
    private long lastTargetLockRequestTick = Long.MIN_VALUE;

    /** 乘员实体 id；空座为 -1，复用原占用字段的访问器位置以保持后续字段编号不变。 */
    private static final EntityDataAccessor<Integer> DATA_PASSENGER_ID =
            SynchedEntityData.defineId(SeatSubsystem.class, EntityDataSerializers.INT);

    /** 座位当前锁定目标身份，目标对象在各端按本地 Level 解析。 */
    private static final EntityDataAccessor<Optional<TargetIdentity>> DATA_TARGET_LOCK_ID =
            SynchedEntityData.defineId(SeatSubsystem.class, MMEntityDataSerializers.getOPTIONAL_TARGET_IDENTITY());

    /**
     * 装填候选的人物 UUID（同步）。空值表示本座位此刻没有候选。<br>
     * 客户端不能读 {@link #passenger}（它只有服务端有值），因此候选身份必须随同步值下发；
     * 只有乘员 id 也无法推出"有一个倍率 1.0 的装填手"。
     */
    private static final EntityDataAccessor<Optional<UUID>> DATA_LOADER_ID =
            SynchedEntityData.defineId(SeatSubsystem.class, EntityDataSerializers.OPTIONAL_UUID);

    /** 候选是否仍可作为存活执行者：乘员未移除、未濒死。 */
    private static final EntityDataAccessor<Boolean> DATA_LOADER_USABLE_ID =
            SynchedEntityData.defineId(SeatSubsystem.class, EntityDataSerializers.BOOLEAN);

    /** 候选的有效时间倍率 {@code A_eff}：属性层与药水效果的合成，由人物现算后人下发。 */
    private static final EntityDataAccessor<Float> DATA_LOADER_MULTIPLIER_ID =
            SynchedEntityData.defineId(SeatSubsystem.class, EntityDataSerializers.FLOAT);
    /**
     * 该座位的上车点，表达为所在 SubPart 刚体的局部坐标；null 表示本座位尚无车外登入记录。
     * <p>只在「从车外登入」时采样覆盖，或在「同一装配体内换座」时由旧座位经世界坐标换算交接过来；
     * 下车、死亡与子系统移除都不清空，随座位实例存续。</p>
     */
    public Vector3f boardingLocalOffset;

    /**
     * 本座位实际接受的频道：型号的交互输入、安装实例追加的交互输入与装填发现频道取并集。<br>
     * 在构造时算一次，广播与终端查询每 tick 都要读它，不在调用现场拼表。
     */
    private final List<String> acceptedChannels;

    public SeatSubsystem(ISubsystemHost owner, String name, SeatSubsystemAttr attr) {
        super(owner, name, attr, resolveControlGroupPreset(attr));
        this.attr = attr;
        this.acceptedChannels = mergeAcceptedChannels(
                attr.staticAttribute.getAcceptedChannels(), attr.getInteractInputs(), attr.getLoaderDiscoveryInputs());
        // 从动态属性加载摄像机发现目标
        this.cameraDiscoveryTargets = attr.getCameraDiscoveryTargets();
        if (boundControlGroupPreset != null) setControlGroupSet(boundControlGroupPreset);
        this.disableVanillaActions = !this.attr.isAllowUseItems();
    }

    @Nullable
    private static ControlGroupSet resolveControlGroupPreset(SeatSubsystemAttr attr) {
        if (attr.controlGroupPreset.equals(AbstractSubsystemAttr.NO_CONTROL_GROUP_PRESET)) return null;
        ControlGroupSet preset = MMDynamicRes.CONTROL_GROUP_PRESETS.get(attr.controlGroupPreset);
        if (preset == null) {
            MachineMax.LOGGER.warn("控制组预设 {} 未找到，使用空控制组", attr.controlGroupPreset);
        }
        return preset;
    }

    /**
     * 该玩家此刻能否使用物品：没有座位控制（不在载具座位上）时恒为 true；
     * 坐在座位上时取该座位的 {@code allow_use_items}（型号默认值叠加安装级覆盖）。
     * <p><b>调用线程：</b>主线程（客户端与服务端）。</p>
     */
    public static boolean canUseItems(Player player) {
        if (player instanceof IEntityMixin mixin
                && mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat) {
            return seat.attr.isAllowUseItems();
        }
        return true;
    }

    @Override
    public void onDetach() {
        super.onDetach();
        clearClientPassengerBinding();
        removePassenger();
    }

    /** 主线程：停用宿主时解绑乘客并刷新占用与装填候选，供收尾同步采样。 */
    @Override
    public void onAssemblyDeactivating() {
        super.onAssemblyDeactivating();
        removePassenger();
        publishLoaderCandidate();
    }

    @Override
    public void onTick() {
        super.onTick();
        if (getLevel().isClientSide()) {
            tickClientPassengerBinding();
            // 目标身份可能先于目标实体到达；实体开始追踪后再尝试解析一次。
            if (targetLock == null && synchedData.get(DATA_TARGET_LOCK_ID).isPresent()) refreshClientTargetLock();
            // 客户端没有服务端的 passenger 引用；有乘员时要保留座位输出供物理步读取。
            if (!isOccupied()) resetSignalOutputs();
        } else if (passenger != null) {
            if (passenger.isRemoved() || passenger.isDeadOrDying()) {
                removePassenger();
            } else if (getVehicleCore() == null || !ObjectManager.isVehicleRegistered(getVehicleCore())) {
                removePassenger();
            } else {
                rebindPassengerToActor();
                passenger.resetFallDistance();//防止摔死
            }
        } else resetSignalOutputs();
        if (!getLevel().isClientSide()) validateTargetLock();
        // 乘员计数是状态型输出：结构变化清空信号槽后由本 tick 补回，不依赖上下车边沿。
        for (String channel : attr.passengerNumSignalTargets.keySet()) {
            sendSignalToAllTargets(channel, isOccupied() ? 1f : 0f);
        }
        // 装填候选是人员条件的权威采样：上下座与个人能力变化都不触发结构变化，只能逐轮采样
        publishLoaderCandidate();
    }

    /**
     * 在服务端主线程把当前乘员挂回本载具的实体代理。
     *
     * <p>载具分裂或代理恢复时，座位状态可能先于原版骑乘关系转移。切换期间抑制旧代理的下车处理；
     * 若代理尚未创建或挂载暂时失败，则不清空座位，后续 tick 会再次尝试。</p>
     */
    public void rebindPassengerToActor() {
        if (getLevel().isClientSide()) return;
        LivingEntity currentPassenger = passenger;
        if (currentPassenger == null || currentPassenger.isRemoved() || currentPassenger.isDeadOrDying()) return;

        VehicleCore vehicle = getVehicleCore();
        if (vehicle == null || !ObjectManager.isVehicleRegistered(vehicle)) return;
        MMVehicleEntity actor = vehicle.getActorEntity();
        if (actor == null || actor.isRemoved() || currentPassenger.getVehicle() == actor) return;

        // 代理重建或旧载具代理尚未摘除时，保留座位并将乘员挂到当前载具代理。
        SeatSwitchHelper.beginSwitch(currentPassenger);
        try {
            actor.mountPassenger(currentPassenger, this);
        } finally {
            SeatSwitchHelper.endSwitch(currentPassenger);
        }
    }

    /**
     * 空座且完好时才算「可交互」。乘员 id 派生的占用值与 {@link #isActive()} 都是两端同步值：
     * 客户端据此决定要不要亮门与座椅的提示，服务端据此挡下拿着过期状态的点击请求。
     * <p>
     * 一扇门通往多个座位的交互区在试到被占的座位时会继续试下一个，本方法只负责预报——
     * 预报与 {@link #onInteract(LivingEntity)} 的结果不一致由那段遍历兜住。
     */
    @Override
    public boolean isInteractable() {
        return !isOccupied() && isActive();
    }

    @Override
    public SignalResult onInteract(LivingEntity entity) {
        SignalResult result = super.onInteract(entity);
        if (getLevel().isClientSide()) return SignalResult.PASS;
        if (!isOccupied() && isActive()) {
            setPassenger(entity);
            return entity.getVehicle() == getVehicleActor() && passenger == entity
                    ? SignalResult.CONSUME : SignalResult.FAIL;
        }
        return isOccupied() ? SignalResult.FAIL : result;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.@NotNull Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_PASSENGER_ID, -1);
        builder.define(DATA_TARGET_LOCK_ID, Optional.empty());
        builder.define(DATA_LOADER_ID, Optional.empty());
        builder.define(DATA_LOADER_USABLE_ID, false);
        builder.define(DATA_LOADER_MULTIPLIER_ID, (float) CrewReloadAttachment.DEFAULT_MULTIPLIER);
    }

    /**
     * 装填候选快照：人物 UUID、是否可作为存活执行者、有效时间倍率。
     *
     * <p>服务端由乘员实体现算，客户端由同步值组装——两端的业务判据因此是同一套字段，
     * 客户端不需要 {@code passenger} 引用，也不会把"座位占了人"当成"有人能装填"。</p>
     *
     * @param personId   人物 UUID
     * @param usable     是否可作为存活执行者
     * @param multiplier 有效时间倍率 {@code A_eff}（属性层 × 药水层，见
     *                   {@link CrewReloadAttachment#effectiveMultiplier()}）
     */
    public record LoaderCandidate(UUID personId, boolean usable, double multiplier) {
    }

    /**
     * 本座位此刻的装填候选。
     *
     * <p>服务端读乘员实体；客户端读同步值（见 {@link #DATA_LOADER_ID}），因此候选身份在两端同源。
     * 座位自身的启用／摧毁状态由调用方另判——那是座位条件，不是人的条件。</p>
     *
     * @return 候选；没有乘员时返回 {@code null}
     */
    @Nullable
    public LoaderCandidate loaderCandidate() {
        if (getLevel().isClientSide()) {
            Optional<UUID> id = synchedData.get(DATA_LOADER_ID);
            if (id.isEmpty()) return null;
            return new LoaderCandidate(id.get(), synchedData.get(DATA_LOADER_USABLE_ID),
                    synchedData.get(DATA_LOADER_MULTIPLIER_ID));
        }
        LivingEntity person = passenger;
        if (person == null) return null;
        boolean usable = !person.isRemoved() && !person.isDeadOrDying();
        return new LoaderCandidate(person.getUUID(), usable,
                CrewReloadAttachment.of(person).effectiveMultiplier());
    }

    /**
     * 服务端：把本座位的装填候选采样进同步值，人物或倍率变化时才写。
     * <p>乘员上下座与人物能力变化都不触发结构变化，因此每轮业务 tick 采一次；值相等时
     * 不写同步字段，也就不会产生无谓的包。
     */
    private void publishLoaderCandidate() {
        if (getLevel().isClientSide()) return;
        LivingEntity person = passenger;
        Optional<UUID> id = person == null
                ? Optional.empty()
                : Optional.of(person.getUUID());
        boolean usable = person != null && !person.isRemoved() && !person.isDeadOrDying();
        float multiplier = person == null
                ? (float) CrewReloadAttachment.DEFAULT_MULTIPLIER
                : (float) CrewReloadAttachment.of(person).effectiveMultiplier();
        if (!Objects.equals(synchedData.get(DATA_LOADER_ID), id)) {
            synchedData.set(DATA_LOADER_ID, id);
        }
        if (synchedData.get(DATA_LOADER_USABLE_ID) != usable) {
            synchedData.set(DATA_LOADER_USABLE_ID, usable);
        }
        if (Float.compare(synchedData.get(DATA_LOADER_MULTIPLIER_ID), multiplier) != 0) {
            synchedData.set(DATA_LOADER_MULTIPLIER_ID, multiplier);
        }
    }

    /**
     * 全量补推之前把装填候选刷成当前值：新加入的客户端要能立刻按候选选人，而不是等到下一次采样。
     */
    @Override
    public void refreshSyncBaseline() {
        publishLoaderCandidate();
    }

    @Override
    public void onSyncedDataUpdated(@NotNull EntityDataAccessor<?> accessor) {
        super.onSyncedDataUpdated(accessor);
        if (accessor == DATA_PASSENGER_ID && getLevel().isClientSide()) {
            refreshClientPassengerBinding();
        }
        if (accessor == DATA_TARGET_LOCK_ID && getLevel().isClientSide()) {
            refreshClientTargetLock();
        }
    }

    /** 客户端：检查已绑定实体是否离开 Level，并重试尚未解析的乘员 id。 */
    private void tickClientPassengerBinding() {
        int passengerId = getPassengerId();
        if (clientBoundPassenger != null
                && (clientBoundPassenger.getId() != passengerId
                || getLevel().getEntity(clientBoundPassenger.getId()) != clientBoundPassenger)) {
            int departedId = clientBoundPassenger.getId();
            releaseClientPassengerBinding(clientBoundPassenger);
            if (passengerId == departedId) unresolvedClientPassengerId = passengerId;
        }

        if (unresolvedClientPassengerId != passengerId) {
            unresolvedClientPassengerId = -1;
        } else if (passengerId >= 0) {
            tryBindClientPassenger(passengerId);
        }
    }

    /** 客户端：同步 id 变化时先放下旧映射，再立即解析新 id。 */
    private void refreshClientPassengerBinding() {
        int passengerId = getPassengerId();
        if (clientBoundPassenger != null && clientBoundPassenger.getId() != passengerId) {
            releaseClientPassengerBinding(clientBoundPassenger);
        }
        unresolvedClientPassengerId = -1;
        if (passengerId >= 0) tryBindClientPassenger(passengerId);
    }

    private void tryBindClientPassenger(int passengerId) {
        Entity entity = getLevel().getEntity(passengerId);
        if (!(entity instanceof LivingEntity livingEntity)) {
            unresolvedClientPassengerId = passengerId;
            return;
        }

        if (!(livingEntity instanceof IEntityMixin mixin)) {
            unresolvedClientPassengerId = passengerId;
            return;
        }
        if (mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem previous && previous != this) {
            previous.releaseClientPassengerBinding(livingEntity);
        }
        mixin.machine_Max$setControllingSubsystem(this);
        clientBoundPassenger = livingEntity;
        unresolvedClientPassengerId = -1;
        setExtraMass((float) MassUtil.getEntityMass(livingEntity));
    }

    /** 只释放本座位实际绑定的实体，避免旧座位清除已经转交给新座位的关系。 */
    private void releaseClientPassengerBinding(@NotNull LivingEntity boundPassenger) {
        if (boundPassenger instanceof IEntityMixin mixin
                && mixin.machine_Max$getControllingSubsystem() == this) {
            mixin.machine_Max$setControllingSubsystem(null);
        }
        if (clientBoundPassenger == boundPassenger) {
            clientBoundPassenger = null;
            setExtraMass(0f);
            // 换人时同步值可能直接从一个乘员 id 变为另一个，不一定经过空座。
            clearInputSignals();
            resetSignalOutputs();
        }
    }

    private void clearClientPassengerBinding() {
        if (clientBoundPassenger != null) releaseClientPassengerBinding(clientBoundPassenger);
        unresolvedClientPassengerId = -1;
    }

    /**
     * 取座位同步的乘员实体 id。
     *
     * @return 所属 Level 内的乘员实体 id；空座为 {@code -1}
     */
    public int getPassengerId() {
        return synchedData.get(DATA_PASSENGER_ID);
    }

    /**
     * 占用由乘员 id 派生，客户端实体是否已经追踪到不影响这个判定。
     *
     * @return 乘员 id 非负时为 {@code true}
     */
    public boolean isOccupied() {
        return getPassengerId() >= 0;
    }

    /** 当前锁定目标；服务端与客户端均只读本端主线程状态。 */
    @Nullable
    public Target getTargetLock() {
        return targetLock;
    }

    /**
     * 客户端主线程发送锁定请求：把已按当前观察位姿排好序的目标身份交给服务端复核。
     * 同一座位两次请求至少间隔 {@value #TARGET_LOCK_REQUEST_INTERVAL_TICKS} 游戏刻。
     *
     * @param candidate 要与服务端候选表匹配的目标；为空或当前不可锁时不发送
     * @return 请求已发出时为 true，否则为 false
     */
    public boolean requestTargetLock(@Nullable Target candidate) {
        if (candidate == null || !getLevel().isClientSide() || !canHoldTargetLock()
                || !candidate.isLockable() || !currentSourceCanLock() || !tryBeginTargetLockRequest()) {
            return false;
        }
        PacketDistributor.sendToServer(new TargetLockPayload(TargetIdentity.of(candidate)));
        return true;
    }

    /** 主线程：服务端清除本座位的当前目标；客户端调用无效果。 */
    public void clearTargetLock() {
        if (!getLevel().isClientSide()) clearTargetLockState();
    }

    /** 服务端主线程：该玩家是否仍是本座位当前乘员且座位有效。 */
    public boolean isTargetLockRequester(Player player) {
        return !getLevel().isClientSide() && player != null && passenger == player && canHoldTargetLock();
    }

    /**
     * 服务端主线程按本座位记录的最新有效获取源重新筛选锁定候选，只接受身份相同的目标。
     * 同一座位两次请求至少间隔 {@value #TARGET_LOCK_REQUEST_INTERVAL_TICKS} 游戏刻。
     *
     * @param requestedTarget 客户端请求锁定的目标；按其身份在服务端候选表中查找对应目标
     */
    public void lockTarget(Target requestedTarget) {
        if (getLevel().isClientSide() || !canHoldTargetLock() || !tryBeginTargetLockRequest()) return;
        ViewpointTargeting targeting = currentTargeting();
        if (targeting == null || !targeting.canLock() || !hasCurrentTargetSource()) return;
        Target candidate = targetLockSensor.findLockCandidate(TargetIdentity.of(requestedTarget));
        if (candidate == null) return;
        double sigma = targetLockSensor.sigmaAtAcquire(candidate);
        if (!Double.isFinite(sigma)) return;
        double holdRange = targeting.lockRange() * sigma;
        if (!(holdRange > 0.0) || !Double.isFinite(holdRange)) return;
        setAcquiredTargetLock(candidate, currentEntityViewpoint(), holdRange);
    }

    /** 本端座位此刻能否持有或请求目标锁定；服务端还要求乘员引用仍在。 */
    private boolean canHoldTargetLock() {
        return isOccupied() && isActive() && !isDestroyed()
                && (getLevel().isClientSide() || passenger != null);
    }

    /** 主线程记录一次锁定请求的时间；距离上次受理不足间隔时返回 false。 */
    private boolean tryBeginTargetLockRequest() {
        long gameTime = getLevel().getGameTime();
        if (lastTargetLockRequestTick != Long.MIN_VALUE
                && gameTime - lastTargetLockRequestTick < TARGET_LOCK_REQUEST_INTERVAL_TICKS) {
            return false;
        }
        lastTargetLockRequestTick = gameTime;
        return true;
    }

    private void clearTargetLockState() {
        // 生命周期清理可能在客户端调用；客户端只清缓存，权威同步值仍由服务端写入。
        if (getLevel().isClientSide()) {
            targetLock = null;
            return;
        }
        targetLock = null;
        targetLockOwner = null;
        targetLockHoldRange = 0.0;
        Optional<TargetIdentity> nextIdentity = Optional.empty();
        if (Objects.equals(synchedData.get(DATA_TARGET_LOCK_ID), nextIdentity)) {
            return;
        }
        synchedData.set(DATA_TARGET_LOCK_ID, nextIdentity);
        republishControlSignals();
    }

    /**
     * 服务端主线程提交一次成功的锁定获取：目标、所有者与冻结保持距离三项一起替换。
     *
     * @param target    已通过当前源完整获取门的目标
     * @param owner     所属实体设备；虚拟观察者用 {@code null}
     * @param holdRange 获取时冻结的保持距离上限，单位格
     */
    private void setAcquiredTargetLock(Target target, @Nullable AbstractViewpointSubsystem owner, double holdRange) {
        if (getLevel().isClientSide()) {
            targetLock = target;
            return;
        }
        targetLock = target;
        targetLockOwner = owner;
        targetLockHoldRange = holdRange;
        Optional<TargetIdentity> nextIdentity = Optional.of(TargetIdentity.of(target));
        if (!Objects.equals(synchedData.get(DATA_TARGET_LOCK_ID), nextIdentity)) {
            synchedData.set(DATA_TARGET_LOCK_ID, nextIdentity);
            republishControlSignals();
        }
    }

    /** 客户端按同步身份在本地 Level 中解析锁定目标。 */
    private void refreshClientTargetLock() {
        Optional<TargetIdentity> identity = synchedData.get(DATA_TARGET_LOCK_ID);
        Target resolved = identity.map(value -> value.resolve(getLevel())).orElse(null);
        targetLock = resolved;
    }

    /**
     * 按当前获取源查询锁定候选，并按观察方向排序后写入调用方列表。
     * 查询在本端主线程即时完成，不保存快照；观察位置与方向同时为空时只按各视点自身光轴排序。
     *
     * @param observationPosition 当前渲染相机位置（世界坐标）；与方向同时为空时按视点光轴排序
     * @param observationForward  从观察位置指向瞄准意图点的方向（世界坐标）；零向量按未提供处理
     * @param output              调用方持有的结果列表，方法会先清空再写入
     */
    public void collectTargetLockCandidates(@Nullable Vec3 observationPosition,
                                            @Nullable Vec3 observationForward,
                                            List<Target> output) {
        List<Target> search = new ArrayList<>();
        List<Target> identifiable = new ArrayList<>();
        targetLockSensor.collect(observationPosition, observationForward, search, output, identifiable);
    }

    /**
     * 按当前获取源重建发现、锁定与此刻可识别三张客户端呈现结果。
     *
     * <p>发现表包含所有通过自身发现门的接触；锁定表是其中同时通过锁定距离门的目标；
     * 可识别表是发现表中此刻满足识别门的目标，只在调用方本 tick 的呈现中使用且不跨 tick 保留。
     * 排序只由观察方向决定，不进入资格判定。</p>
     *
     * @param observationPosition 渲染相机位置，仅用于排序；可为 {@code null}
     * @param observationForward  渲染方向，仅用于排序；可为 {@code null}
     * @param searchOutput        写入全部发现接触，先清空
     * @param lockOutput          写入当前源的锁定候选，先清空
     * @param identifiableOutput  写入此刻满足识别门的接触，先清空；供当 tick 客户端呈现
     */
    public void collectTargetContacts(@Nullable Vec3 observationPosition, @Nullable Vec3 observationForward,
                                      List<Target> searchOutput, List<Target> lockOutput,
                                      List<Target> identifiableOutput) {
        targetLockSensor.collect(observationPosition, observationForward,
                searchOutput, lockOutput, identifiableOutput);
    }

    /** 获取遮挡射线的碰撞上下文实体；客户端依次使用已绑定乘员、已同步乘员、载具代理。 */
    @Nullable
    Entity targetSensorObserver() {
        if (!getLevel().isClientSide()) return passenger;
        if (clientBoundPassenger != null) return clientBoundPassenger;
        int passengerId = getPassengerId();
        Entity syncedPassenger = passengerId < 0 ? null : getLevel().getEntity(passengerId);
        if (syncedPassenger != null) return syncedPassenger;
        VehicleCore vehicle = getVehicleCore();
        return vehicle == null ? null : vehicle.getActorEntity();
    }

    /**
     * 服务端主线程校验锁定目标：目标不可锁、座位失效、所有者失效或超出获取时冻结的保持上限时
     * 统一清除目标、所有者和半径并同步。
     */
    private void validateTargetLock() {
        Target current = targetLock;
        if (current == null) return;
        if (!current.isLockable() || !canHoldTargetLock() || !isTargetLockOwnerValid()
                || !isWithinFrozenHoldRange(current)) {
            clearTargetLockState();
        }
    }

    /** 当前服务端所有者仍是有效候选并声明过锁定能力；虚拟观察者只看座位自己的配置。 */
    private boolean isTargetLockOwnerValid() {
        if (targetLockOwner == null) {
            ViewpointTargeting targeting = attr.getTargeting();
            return targeting != null && targeting.canLock();
        }
        if (!hasViewCandidate(targetLockOwner)) return false;
        ViewpointTargeting targeting = targetLockOwner.attr.staticAttribute.getTargeting();
        return targeting != null && targeting.canLock();
    }

    /** 保持阶段只量所有者当前位置到目标实时点的距离，不超过获取时冻结的上限。 */
    private boolean isWithinFrozenHoldRange(Target current) {
        if (!(targetLockHoldRange > 0.0) || !Double.isFinite(targetLockHoldRange)) return false;
        Vec3 ownerPosition = targetLockOwner == null
                ? targetLockAnchor()
                : targetLockOwner.samplePose(1).position();
        if (ownerPosition == null) return false;
        Vec3 point = current.point(1);
        double distanceSqr = ownerPosition.distanceToSqr(point);
        return Double.isFinite(distanceSqr) && distanceSqr <= targetLockHoldRange * targetLockHoldRange;
    }

    /** 固定座位观察锚点（座位定位器的世界位置），不随第一／第三人称渲染相机变化。 */
    @Nullable
    Vec3 targetLockAnchor() {
        Transform seatPoint = getSeatPointWorldTransform();
        if (seatPoint == null) return null;
        Vector3f position = seatPoint.getTranslation();
        if (!Float.isFinite(position.x) || !Float.isFinite(position.y) || !Float.isFinite(position.z)) {
            return null;
        }
        return new Vec3(position.x, position.y, position.z);
    }

    /** 当前是否已由本端有效来源确认：客户端 activeCamera，服务端最近一次有效瞄准输入或虚拟地址。 */
    boolean hasCurrentTargetSource() {
        if (getLevel() == null) return false;
        if (getLevel().isClientSide()) {
            return activeCamera == null || hasViewCandidate(activeCamera);
        }
        return hasRecordedVirtualViewpoint() || resolveRecordedEntityViewpoint() != null;
    }

    /** 当前当前获取源的实体设备；座位虚拟来源时为 {@code null}，来源失效时由 hasCurrent 拒绝。 */
    @Nullable
    AbstractViewpointSubsystem currentEntityViewpoint() {
        if (getLevel() == null) return null;
        if (getLevel().isClientSide()) {
            return activeCamera != null && hasViewCandidate(activeCamera) ? activeCamera : null;
        }
        return resolveRecordedEntityViewpoint();
    }

    /** 当前获取源自己声明的目标能力；纯观察、无来源或来源失效时为 {@code null}。 */
    @Nullable
    ViewpointTargeting currentTargeting() {
        if (!hasCurrentTargetSource()) return null;
        AbstractViewpointSubsystem entity = currentEntityViewpoint();
        return entity == null
                ? attr.getTargeting()
                : entity.attr.staticAttribute.getTargeting();
    }

    /**
     * 当前获取源是否具备锁定能力。
     *
     * <p>客户端用于区分可锁候选与超距预览、发送请求前复核；服务端受理也读取同一份自身配置。
     * 无来源、来源失效或当前来源没有 {@code targeting.lock_range} 时返回 {@code false}。</p>
     *
     * @return 当前来源有效且声明锁定能力时为 {@code true}
     */
    public boolean currentSourceCanLock() {
        ViewpointTargeting targeting = currentTargeting();
        return targeting != null && targeting.canLock();
    }

    @Override
    protected AimInputSignal resolveAimInput(AimInputSignal input) {
        Target current = targetLock;
        if (current == null || !current.isLockable()) return input;
        // 网络载荷在此信任边界再次限幅；客户端累计鼠标偏移时已按同一上限裁剪。
        float maxOffset = (float) AimMath.MAX_INPUT_LEAD_RAD;
        Vec2 targetOffset = new Vec2(
                Mth.clamp(input.relativeAim.x, -maxOffset, maxOffset),
                Mth.clamp(input.relativeAim.y, -maxOffset, maxOffset));
        return new AimInputSignal(current.point(1), targetOffset, input.mode,
                input.firing, input.priority, true);
    }

    /** 服务端唯一写入口：同步乘员 id；客户端不接受本地写入。 */
    private void setPassengerId(int passengerId) {
        if (!getLevel().isClientSide()) synchedData.set(DATA_PASSENGER_ID, Math.max(-1, passengerId));
    }

    /**
     * 公开占用读数，供 MoLang {@code local.subsystem_value} 按本件实例读取。
     * <p>
     * 乘员 id 派生的占用状态表示座位上有没有人：{@code 1} 已占用、{@code 0} 空座。读的是两端的同一份
     * 同步值，不是 {@link #passenger}——后者只有服务端有值。空座是合法的零读数，
     * {@code has_subsystem_value} 仍为真。
     * <p>
     * <b>调用线程：</b>主线程或物理线程，只读本端占用位。
     *
     * @param field 精确小写字段键：{@code occupied}
     * @return 占用为 1、空座为 0；不是该字段时交给父类按无读数处理
     */
    @Override
    protected double readPresentationValue(String field) {
        if ("occupied".equals(field)) return isOccupied() ? 1.0 : 0.0;
        return super.readPresentationValue(field);
    }

    /** 主线程：服务端优先读乘员引用，客户端按本端 Level 的乘员 id 解析；未追踪时返回空文本。 */
    public String getOccupantName() {
        if (!isOccupied()) return "";
        if (!getLevel().isClientSide() && passenger != null) {
            return passenger.getName().getString();
        }
        Entity entity = getLevel().getEntity(getPassengerId());
        return entity instanceof LivingEntity living ? living.getName().getString() : "";
    }

    /**
     * 本座位此刻能否被换入：座位与宿主都还在、宿主已有代理实体、且未被占用。
     * <p>只读乘员 id 派生的占用值；{@link #passenger} 只有服务端有值，客户端不从它判断占用。</p>
     */
    public boolean isAvailable() {
        SubPart host = getSubPart();
        VehicleCore vehicle = getVehicleCore();
        MMVehicleEntity actor = vehicle == null ? null : vehicle.getActorEntity();
        return host != null && actor != null && !actor.isRemoved()
                && isActive() && !isDestroyed() && !host.isDestroyed() && !isOccupied();
    }

    public void setPassenger(LivingEntity passenger) {
        if (getLevel().isClientSide()) return;
        SubPart host = getSubPart();
        MMVehicleEntity actor = getVehicleActor();
        if (host == null || actor == null || (this.passenger != null && this.passenger != passenger)) return;

        if (passenger.getVehicle() == actor) {
            if (((IEntityMixin) passenger).machine_Max$getControllingSubsystem() instanceof SeatSubsystem currentSeat
                    && currentSeat != this && currentSeat.getVehicleCore() == getVehicleCore()) {
                SeatSwitchHelper.switchSeat(passenger, currentSeat, this);
            } else if (((IEntityMixin) passenger).machine_Max$getControllingSubsystem() != this) {
                attachFromVehicle(passenger);
            }
            return;
        }

        Vector3f previousBoardingOffset = boardingLocalOffset == null ? null : boardingLocalOffset.clone();
        updateBoardingOffset(passenger);
        boolean switchingMount = passenger.getVehicle() != null;
        if (switchingMount) SeatSwitchHelper.beginSwitch(passenger);
        boolean mounted;
        try {
            mounted = actor.mountPassenger(passenger, this);
        } finally {
            if (switchingMount) SeatSwitchHelper.endSwitch(passenger);
        }
        if (!mounted) boardingLocalOffset = previousBoardingOffset;
    }

    /** 获取本座位所属的载具核心；非载具宿主返回 {@code null}。 */
    @Nullable
    public VehicleCore getVehicleCore() {
        SubPart host = getSubPart();
        return host != null && host.getPart().assembly instanceof VehicleCore vehicle ? vehicle : null;
    }

    @Nullable
    private MMVehicleEntity getVehicleActor() {
        VehicleCore vehicle = getVehicleCore();
        return vehicle == null ? null : vehicle.getActorEntity();
    }

    /** 载具代理接纳乘客时提交座位状态，不再递归调用原版挂载。 */
    public boolean attachFromVehicle(LivingEntity passenger) {
        if (getLevel().isClientSide()) return true;
        if (this.passenger != null && this.passenger != passenger) return false;
        if (passenger.getVehicle() != getVehicleActor()) return false;
        if (this.passenger == passenger) {
            ((IEntityMixin) passenger).machine_Max$setControllingSubsystem(this);
            setExtraMass((float) MassUtil.getEntityMass(passenger));
            return true;
        }
        if (isOccupied()) return false;

        clearInputSignals();
        this.passenger = passenger;
        setPassengerId(passenger.getId());
        ((IEntityMixin) passenger).machine_Max$setControllingSubsystem(this);
        setExtraMass((float) MassUtil.getEntityMass(passenger));
        getOwner().getSubPart().getPart().assembly.activatePhysics();
        VehicleCore vehicle = getVehicleCore();
        if (vehicle != null) vehicle.recalculateCameraDistance();
        resetControlGroupToPreset();
        return true;
    }

    /**
     * 车内换座的旧座位侧：与 {@link #removePassenger} 清同样的字段，但不 {@code stopRiding}、
     * 不加冲量——骑乘关系由换座路径自己处理（同子零件时根本不变）。
     */
    public void detachForSwitch(LivingEntity passenger) {
        if (((IEntityMixin) passenger).machine_Max$getControllingSubsystem() == this) {
            ((IEntityMixin) passenger).machine_Max$setControllingSubsystem(null);
        }
        clearSeatState();
    }

    /**
     * 车内换座的新座位侧：与 {@link #setPassenger} 写同样的字段，但不重复移除旧座位、
     * 也不调用 {@code startRiding}——同车的座位始终共用载具代理，骑乘关系无需改变。
     */
    public void attachForSwitch(LivingEntity passenger) {
        if (getLevel().isClientSide()) return;
        clearInputSignals();
        this.passenger = passenger;
        setPassengerId(passenger.getId());
        ((IEntityMixin) passenger).machine_Max$setControllingSubsystem(this);
        setExtraMass((float) MassUtil.getEntityMass(passenger));
        getOwner().getSubPart().getPart().assembly.activatePhysics();
        if (getOwner().getSubPart().getPart().assembly instanceof VehicleCore vc) {
            vc.recalculateCameraDistance();
        }
        resetControlGroupToPreset();
    }

    /**
     * 客户端离座预测：只处理本地骑乘、冲量和输入，不改同步乘员 id 或座位绑定映射。
     * 服务端下发的 {@code -1} 才会清理派生控制关系。
     *
     * @param passenger 本端执行离座预测的乘员
     */
    public void clientPredictLeave(LivingEntity passenger) {
        if (!getLevel().isClientSide()) return;
        clearInputSignals();
        MMVehicleEntity actor = getVehicleActor();
        if (actor == null || passenger.getVehicle() != actor) return;
        passenger.stopRiding();
    }

    /** 把活动子组写成给定索引；越界也照写，语义与服务端一致（{@code getActiveGroup()} 返回 null 退化为 base） */
    public void applyControlGroupIndex(int index) {
        ControlGroupSet current = getControlGroupSet();
        if (current == null || current == ControlGroupSet.EMPTY) return;
        if (current.getActiveIndex() == index) return;
        setControlGroupSet(new ControlGroupSet(current.baseGroup, current.groups, current.getGuiActions(), index));
    }

    /**
     * 更新本座位的上车点缓存。
     * <p>只有两种情况会写入：乘客此前不在任何载具上（从车外登入）时采样其当前位置；
     * 乘客此前在<strong>同一装配体</strong>的另一个座位（车内换座）时，把旧座位的缓存
     * 经世界坐标换算交接过来 —— 局部坐标锚在不同刚体上，直接复制没有几何意义。
     * 跨载具换乘与其他宿主未就绪的情形都不写入，缓存保持原值。</p>
     *
     * <p>采样条件必须限定为「车外登入」：若任何登入都采样，车内换座会把乘客的坐姿位置
     * 写成新车座的上车点。</p>
     *
     * @param passenger 本次登入的乘客
     */
    void updateBoardingOffset(LivingEntity passenger) {
        SubPart host = owner.getSubPart();
        if (host == null || host.body == null) return;
        if (passenger.getVehicle() == null) {
            // 车外登入：乘客当前位置就是上车点，直接覆盖旧值
            this.boardingLocalOffset = MMMath.worldPointLocalPos(
                    PhysicsHelperKt.toBVector3f(passenger.position()), host.body);
            return;
        }
        // 已在载具上：只有同一装配体内的换座需要交接缓存
        if (((IEntityMixin) passenger).machine_Max$getControllingSubsystem() instanceof SeatSubsystem oldSeat
                && oldSeat != this
                && oldSeat.getBoardingLocalOffset() != null
                && oldSeat.getSubPart() != null
                && oldSeat.getSubPart().body != null
                && oldSeat.getSubPart().getPart().assembly == host.getPart().assembly) {
            Vector3f worldPoint = MMMath.relPointWorldPos(oldSeat.getBoardingLocalOffset(), oldSeat.getSubPart().body);
            this.boardingLocalOffset = MMMath.worldPointLocalPos(worldPoint, host.body);
        }
    }

    /**
     * 主线程：清理座位的乘客、占用和控制状态。
     * 仅当乘客仍骑着本载具代理时执行原版下车，避免解除其他骑乘。
     */
    public void removePassenger() {
        LivingEntity currentPassenger = passenger;
        if (currentPassenger == null) {
            clearSeatState();
            return;
        }
        MMVehicleEntity actor = getVehicleActor();
        Entity currentMount = currentPassenger.getVehicle();
        boolean ridingSeatMount = actor != null && currentMount == actor;
        if (ridingSeatMount) {
            currentPassenger.stopRiding();
        }
        if (this.passenger == currentPassenger
                && (actor == null || currentPassenger.getVehicle() != actor)) {
            clearSeatState();
        }
    }

    /** 原版代理确认乘员已离座后清理座位，并在普通离座时保留旧有的离座冲量语义。 */
    public void onVehiclePassengerRemoved(LivingEntity passenger) {
        boolean matches = this.passenger == passenger || getPassengerId() == passenger.getId();
        if (!matches) return;
        if (getLevel().isClientSide()) {
            releaseClientPassengerBinding(passenger);
            clearInputSignals();
        } else {
            if (this.passenger != passenger) return;
            if (((IEntityMixin) passenger).machine_Max$getControllingSubsystem() == this) {
                ((IEntityMixin) passenger).machine_Max$setControllingSubsystem(null);
            }
            clearSeatState();
        }

        SubPart host = getSubPart();
        if (!SeatSwitchHelper.isSwitching(passenger) && host != null && !host.isRemoved()
                && passenger.level().isClientSide() == (passenger instanceof Player)) {
            CollisionManager.addImpulse(passenger,
                    SparkMathKt.toVec3(host.getLinearVelocity().add(0, 1, 0).mult(0.05f)));
        }
    }

    /** 座位侧的状态清理：乘客、占用、额外质量、乘客计数信号与输入信号 */
    private void clearSeatState() {
        clearTargetLockState();
        LivingEntity currentPassenger = passenger;
        if (currentPassenger instanceof IEntityMixin mixin
                && mixin.machine_Max$getControllingSubsystem() == this) {
            mixin.machine_Max$setControllingSubsystem(null);
        }
        setPassengerId(-1);
        passenger = null;
        // 乘客离去，清除额外质量
        setExtraMass(0f);
        resetSignalOutputs();
        clearInputSignals();
    }

    @Override
    public List<String> getAcceptedChannels() {
        return acceptedChannels;
    }

    /**
     * 各层声明的接受频道取并集，重复的频道只保留首次出现的位置。
     * <p>顺序即优先级：型号声明在前，安装实例追加的在后，因此型号里靠前的频道仍然排最前。
     *
     * @param sources 按优先级排列的频道表，首个是型号声明的交互输入
     * @return 不可变的频道表
     */
    @SafeVarargs
    private static List<String> mergeAcceptedChannels(List<String>... sources) {
        List<String> merged = new ArrayList<>(sources[0]);
        for (int i = 1; i < sources.length; i++) {
            for (String channel : sources[i]) {
                if (!merged.contains(channel)) merged.add(channel);
            }
        }
        return List.copyOf(merged);
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        Map<String, List<String>> result = setUpTargets(new HashMap<>(1));
        result.putAll(attr.passengerNumSignalTargets);
        return result;
    }

    public Transform getSeatPointWorldTransform() {
        String locatorName = attr.locator;
        return getOwner().getSubPart().getLocatorWorldTransform(locatorName);
    }

    public Transform getSeatPointLocalTransform() {
        String locatorName = attr.locator;
        return getOwner().getSubPart().getLocatorLocalTransform(locatorName);
    }

    /**
     * 座椅只有第一/第三人称布局；炮镜视角的基础元素由相机/瞄具的
     * {@code scope_hud_layout} 提供，武器分划由武器控制器提供，座椅在该视角返回 {@code null}。
     * <p>布局键取 {@link SeatSubsystemAttr#getFirstHudLayout()} / {@link SeatSubsystemAttr#getThirdHudLayout()}：
     * 零件实例可以按安装位覆盖型号定义里的默认布局。</p>
     */
    @Override
    @Nullable
    public HudLayout hudLayoutFor(HudView view) {
        return IHudHost.resolve(switch (view) {
            case FIRST -> attr.getFirstHudLayout();
            case THIRD -> attr.getThirdHudLayout();
            case SCOPE -> HudLayout.EMPTY;
        });
    }
}
