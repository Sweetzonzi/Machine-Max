package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.AnimResourceKey;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.AnimLayer;
import cn.solarmoon.spark_core.animation.anim.origin.Loop;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimationSet;
import cn.solarmoon.spark_core.animation.model.ModelInstance;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OLocator;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import jme3utilities.math.MyMath;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.attachment.CrewReloadAttachment;
import io.github.sweetzonzi.machine_max.common.control.aim.AimMath;
import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SeatSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.CollisionManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.registry.MMEntityDataSerializers;
import io.github.sweetzonzi.machine_max.common.visual.HudLayout;
import io.github.sweetzonzi.machine_max.common.visual.HudView;
import io.github.sweetzonzi.machine_max.common.visual.IHudHost;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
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
public class SeatSubsystem extends AbstractControllableSubsystem implements IHudHost, ITargetLockHost {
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
    /** 原版乘员包会先全部摘下再按列表挂回。客户端在下一刻确认实际离座。 */
    @Getter(AccessLevel.NONE)
    private boolean pendingClientDismount;
    @Getter(AccessLevel.NONE)
    private final TargetLock targetLock = new TargetLock(this);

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

    /** 物理线程单点采样发布的动画座椅局部变换（相对宿主 SubPart 刚体）；无动画贡献时为 null。 */
    @Getter(AccessLevel.NONE)
    private volatile @Nullable Transform animatedSeatLocal;
    /** 本步座椅挂点父骨链是否存在活跃动画变换贡献。 */
    private volatile boolean animatedSeatActive;
    /** 物理线程发布的只读乘员规范骨骼快照。 */
    private volatile SeatPassengerPose passengerPose = SeatPassengerPose.EMPTY;
    /** 物理线程私有缓存：上次解析到的座椅定位器与父骨链。 */
    @Getter(AccessLevel.NONE)
    @Nullable
    private OLocator sampledSeatLocator;
    @Getter(AccessLevel.NONE)
    private List<OBone> sampledSeatBones = List.of();
    /** 物理线程私有缓存：默认乘员兜底动画源片段、惰性求值上下文与累计采样时间（秒）。 */
    @Getter(AccessLevel.NONE)
    @Nullable
    private OAnimation cachedFallbackOrigin;
    @Getter(AccessLevel.NONE)
    @Nullable
    private AnimInstance cachedFallbackAnim;
    @Getter(AccessLevel.NONE)
    private float fallbackAnimTime;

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

    /**
     * 主线程先释放控制组输入，再撤销锁定，停用座位不能把按住的扳机发回频道。
     */
    @Override
    public void onDisabled() {
        super.onDisabled();
        if (getLevel().isClientSide()) targetLock.invalidateContacts();
        else targetLock.clear();
    }

    /**
     * 主线程在座位损毁时释放锁和观测，不等待下一刻处理失效目标。
     */
    @Override
    public void onDestroyed() {
        super.onDestroyed();
        clearAnimatedSeatState();
        if (getLevel().isClientSide()) targetLock.invalidateContacts();
        else targetLock.clear();
    }

    @Override
    public void onDetach() {
        super.onDetach();
        clearAnimatedSeatState();
        clearClientPassengerBinding();
        removePassenger();
    }

    /** 主线程：停用宿主时解绑乘客并刷新占用与装填候选，供收尾同步采样。 */
    @Override
    public void onAssemblyDeactivating() {
        super.onAssemblyDeactivating();
        clearAnimatedSeatState();
        clearClientPassengerBinding();
        removePassenger();
        publishLoaderCandidate();
    }

    private void clearAnimatedSeatState() {
        animatedSeatLocal = null;
        animatedSeatActive = false;
        passengerPose = SeatPassengerPose.EMPTY;
        sampledSeatLocator = null;
        sampledSeatBones = List.of();
        clearFallbackAnimCache();
    }

    private void clearFallbackAnimCache() {
        cachedFallbackOrigin = null;
        cachedFallbackAnim = null;
        fallbackAnimTime = 0f;
    }

    @Override
    public void onTick() {
        super.onTick();
        if (getLevel().isClientSide()) {
            tickClientPassengerBinding();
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
        targetLock.tick();
        // 客户端可能晚于锁定身份才解析到目标。持锁期间也要刷新微调参考系。
        if (canHoldTargetLock() && synchedData.get(DATA_TARGET_LOCK_ID).isPresent()) republishControlSignals(false);
        // 乘员计数是状态型输出：结构变化清空信号槽后由本 tick 补回，不依赖上下车边沿。
        for (String channel : attr.passengerNumSignalTargets.keySet()) {
            sendSignalToAllTargets(channel, SignalPins.STORAGE, isOccupied() ? 1f : 0f);
        }
        // 装填候选是人员条件的权威采样：上下座与个人能力变化都不触发结构变化，只能逐轮采样
        publishLoaderCandidate();
    }

    /**
     * 物理线程：在 {@code part.onPrePhysicsTick()} 之后单点采样动画座椅定位器与乘员规范骨骼快照，
     * 供主线程、渲染线程及下游物理乘员只读消费。
     */
    @Override
    public void onPostAnimationPhysicsTick() {
        SubPart host = getSubPart();
        if (host == null || host.isRemoved || !isActive()) {
            animatedSeatLocal = null;
            animatedSeatActive = false;
            passengerPose = SeatPassengerPose.EMPTY;
            clearFallbackAnimCache();
            return;
        }
        sampleAnimatedSeatLocator(host);
        if (attr.isPassengerAnimationEnabled() && isOccupied()) {
            SeatPassengerPose partPose = SeatPassengerPose.sample(
                    host.part.animController,
                    attr.getPassengerBonePrefix(),
                    attr.getPassengerBoneSuffix(),
                    host.attr.getScale(),
                    attr.staticAttribute.getPassengerScale()
            );
            if (partPose.hasAnyTracks()) {
                passengerPose = partPose;
                fallbackAnimTime = 0f;
            } else {
                passengerPose = sampleDefaultPassengerPose(host);
            }
        } else {
            passengerPose = SeatPassengerPose.EMPTY;
            clearFallbackAnimCache();
        }
    }

    private SeatPassengerPose sampleDefaultPassengerPose(SubPart host) {
        if (!attr.hasDefaultPassengerAnimation()) {
            clearFallbackAnimCache();
            return SeatPassengerPose.EMPTY;
        }
        OAnimationSet set = OAnimationSet.getOrNull(new AnimResourceKey("seat", attr.getDefaultPassengerAnimation()));
        if (set == null || set.getAnimations().isEmpty()) {
            clearFallbackAnimCache();
            return SeatPassengerPose.EMPTY;
        }
        OAnimation origin = null;
        for (OAnimation candidate : set.getAnimations().values()) {
            if (origin == null) origin = candidate;
            if (candidate.getLoop() == Loop.TRUE) {
                origin = candidate;
                break;
            }
        }
        if (origin == null) {
            clearFallbackAnimCache();
            return SeatPassengerPose.EMPTY;
        }
        if (cachedFallbackOrigin != origin || cachedFallbackAnim == null || cachedFallbackAnim.getHolder() != host.part) {
            cachedFallbackOrigin = origin;
            // 仅作表达式求值上下文，严禁调用 enter() 以免污染宿主 Part 的 AnimController
            cachedFallbackAnim = new AnimInstance(host.part, origin);
            fallbackAnimTime = 0f;
        }
        SeatPassengerPose pose = SeatPassengerPose.sampleFromAnimation(
                origin,
                cachedFallbackAnim,
                fallbackAnimTime,
                host.attr.getScale(),
                attr.staticAttribute.getPassengerScale()
        );
        int tps = cachedFallbackAnim.getTps();
        fallbackAnimTime += 1.0f / (tps > 0 ? tps : 60);
        return pose;
    }

    private void sampleAnimatedSeatLocator(SubPart host) {
        ModelInstance model = host.part.modelController.getModel();
        if (model == null) {
            animatedSeatLocal = null;
            animatedSeatActive = false;
            return;
        }
        OLocator locator = model.getOrigin().getLocators().get(attr.locator);
        if (locator == null) {
            animatedSeatLocal = null;
            animatedSeatActive = false;
            return;
        }
        if (sampledSeatLocator != locator) {
            sampledSeatLocator = locator;
            sampledSeatBones = JointTargetSampler.locatorBoneChain(locator, host.attr.startBone);
        }
        if (sampledSeatBones.isEmpty() || !hasSeatBoneAnimation(host, sampledSeatBones)) {
            animatedSeatLocal = null;
            animatedSeatActive = false;
            return;
        }
        animatedSeatLocal = JointTargetSampler.animatedLocator(
                locator,
                sampledSeatBones,
                model.getPose()::getPhysicsLocalTransform,
                host.attr.getScale(),
                host.getLocalMassCenterTransform()
        );
        animatedSeatActive = true;
    }

    private static boolean hasSeatBoneAnimation(SubPart host, List<OBone> boneChain) {
        for (AnimLayer layer : host.part.animController.getLayers().values()) {
            for (AnimInstance animation : layer.getAnimations()) {
                if (!JointTargetSampler.hasDriveTarget(animation.getOrigin().getLoop(), animation.getTime(),
                        animation.getMaxLength(), animation.getCurrentWeight())) continue;
                for (OBone bone : boneChain) {
                    if (animation.getOrigin().hasTransform(bone.getName())) return true;
                }
            }
        }
        return false;
    }

    /** 读取座椅局部变换拷贝：有动画贡献时返回动画采样结果，否则退回绑定姿态。 */
    public Transform getAnimatedSeatLocalTransform() {
        Transform animated = animatedSeatLocal;
        if (animated != null) return animated.clone();
        SubPart host = getSubPart();
        return host == null ? new Transform() : host.getLocatorLocalTransform(attr.locator);
    }

    private void updatePassengerExtraMass(LivingEntity entity) {
        if (entity instanceof IPhysicalSeatPassenger physical && physical.managesOwnSeatMass()) {
            setExtraMass(0f);
        } else {
            setExtraMass((float) MassUtil.getEntityMass(entity));
        }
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

    /**
     * 主线程在乘员或锁定身份发生变化时作废火控来源，客户端同步刷新绑定和瞄准信号。
     *
     * @param accessor 本次同步值发生变化的字段
     */
    @Override
    public void onSyncedDataUpdated(@NotNull EntityDataAccessor<?> accessor) {
        super.onSyncedDataUpdated(accessor);
        if (accessor == DATA_PASSENGER_ID || accessor == DATA_TARGET_LOCK_ID) aimSourceRevision++;
        if (accessor == DATA_PASSENGER_ID && getLevel().isClientSide()) {
            refreshClientPassengerBinding();
        }
        if (accessor == DATA_TARGET_LOCK_ID && getLevel().isClientSide()) {
            targetLock.acceptSyncedIdentity(synchedData.get(DATA_TARGET_LOCK_ID).orElse(null));
            if (canHoldTargetLock()) republishControlSignals(usesTargetOffset(currentEntityViewpoint()));
        }
    }

    /**
     * 客户端主线程在原版乘员列表重建完成后核对骑乘关系，并重试未追踪到的乘员。
     * 同车其他人上下车时，留座乘员的输入、观测和绑定代次均保持不变。
     */
    private void tickClientPassengerBinding() {
        if (pendingClientDismount) {
            Entity mount = clientBoundPassenger.getVehicle();
            if (mount == null || mount != getVehicleActor()) releaseClientPassengerBinding(clientBoundPassenger);
            pendingClientDismount = false;
        }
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
        updatePassengerExtraMass(livingEntity);
    }

    /**
     * 客户端主线程只释放本座位实际绑定的实体。同步乘员 ID 也可能先于下一刻确认离座。
     *
     * @param boundPassenger 需要解除关系的乘员
     */
    private void releaseClientPassengerBinding(@NotNull LivingEntity boundPassenger) {
        if (boundPassenger instanceof IEntityMixin mixin
                && mixin.machine_Max$getControllingSubsystem() == this) {
            mixin.machine_Max$setControllingSubsystem(null);
        }
        if (clientBoundPassenger == boundPassenger) {
            if (pendingClientDismount && boundPassenger.getVehicle() == null && !boundPassenger.isRemoved()) {
                applyDismountImpulse(boundPassenger);
            }
            pendingClientDismount = false;
            clientBoundPassenger = null;
            setExtraMass(0f);
            // 换人时同步值可能直接从一个乘员 id 变为另一个，不一定经过空座。
            targetLock.invalidateContacts();
            clearInputSignals();
            resetSignalOutputs();
        }
    }

    private void clearClientPassengerBinding() {
        if (clientBoundPassenger != null) releaseClientPassengerBinding(clientBoundPassenger);
        unresolvedClientPassengerId = -1;
        clearAnimatedSeatState();
    }

    @Override
    @Nullable
    public LivingEntity getSignalOperator() {
        if (!isActive() || isDestroyed() || getSubPart().isRemoved) return null;
        LivingEntity op = getPassenger();
        return op != null && op.isAlive() ? op : null;
    }

    /**
     * 读取本座位当前已解析的乘员实例。
     * <p>服务端返回权威字段 {@link #passenger}；客户端按同步乘员 id 在本端
     * {@link net.minecraft.world.level.Level} 中解析 {@link LivingEntity}，空座、尚未追踪到或已移除时返回
     * {@code null}。字段 {@link #passenger} 本身仍仅由服务端维护。</p>
     * <p><b>调用线程：</b>主线程。</p>
     */
    @Nullable
    public LivingEntity getPassenger() {
        var level = getLevel();
        if (level == null) return null;
        if (!level.isClientSide()) return passenger;
        int passengerId = getPassengerId();
        if (passengerId < 0) return null;
        Entity entity = level.getEntity(passengerId);
        return entity instanceof LivingEntity living && !living.isRemoved() ? living : null;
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

    /** {@inheritDoc} */
    @Override
    public TargetLock targetLock() {
        return targetLock;
    }

    /**
     * 主线程读取座位锁定目标。
     *
     * @return 本端已解析的有效目标，无锁或未解析时为空
     */
    @Nullable
    public Target getTargetLock() {
        return targetLock.target();
    }

    /**
     * 服务端主线程读取取得锁定的实体观察设备。
     *
     * @return 取得锁定的设备，虚拟观察者、无锁或客户端返回空
     */
    @Nullable
    public AbstractViewpointSubsystem getTargetLockOwner() {
        return targetLock.getOwner();
    }

    /**
     * 服务端主线程读取当前锁定的保持距离。
     *
     * @return 获取时冻结的距离，单位为格，无锁或客户端返回零
     */
    public double getTargetLockHoldRange() {
        return targetLock.getHoldRange();
    }

    /**
     * 客户端主线程请求锁定本轮观察到的目标。
     *
     * @param candidate 需要服务端复核的候选
     * @return 请求成功发出时为真
     */
    public boolean requestTargetLock(@Nullable Target candidate) {
        return targetLock.requestTargetLock(candidate);
    }

    /**
     * 服务端主线程主动清锁，保有操作权时恢复手动瞄准。
     */
    public void clearTargetLock() {
        if (!getLevel().isClientSide()) targetLock.clear();
    }

    /**
     * 服务端主线程核对乘员、控制关系、实际骑乘和座位工作状态。
     *
     * @param player 请求操作此座位的玩家
     * @return 当前实际操作座位且座位可持锁时为真
     */
    @Override
    public boolean isControlledBy(Player player) {
        return !getLevel().isClientSide() && canHoldTargetLock()
                && AbstractControllableSubsystem.isControlledBy(this, player);
    }

    /**
     * 服务端主线程按当前座位来源复核目标身份。
     *
     * @param requestedTarget 待锁定的本端目标
     */
    public void lockTarget(Target requestedTarget) {
        targetLock.lockTarget(TargetIdentity.of(requestedTarget));
    }

    /** {@inheritDoc} */
    @Override
    public boolean canHoldTargetLock() {
        return isOccupied() && isActive() && !isDestroyed()
                && (getLevel().isClientSide() || passenger != null);
    }

    /**
     * 服务端主线程同步目标身份。交出操作权时，控制组已释放，不能再次投递瞄准或扳机。
     *
     * @param identity 新锁定身份，清锁时为空
     */
    @Override
    public void onTargetLockChanged(@Nullable TargetIdentity identity) {
        synchedData.set(DATA_TARGET_LOCK_ID, Optional.ofNullable(identity));
        if (canHoldTargetLock()) republishControlSignals(usesTargetOffset(currentEntityViewpoint()));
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
        targetLock.collect(observationPosition, observationForward, search, output, identifiable);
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
        targetLock.collect(observationPosition, observationForward,
                searchOutput, lockOutput, identifiableOutput);
    }

    /**
     * 主线程取得遮挡射线的观察者。
     *
     * @return 服务端乘员，客户端依次查绑定乘员、同步乘员与载具代理，均缺失时为空
     */
    @Override
    @Nullable
    public Entity targetSensorObserver() {
        if (!getLevel().isClientSide()) return passenger;
        if (clientBoundPassenger != null) return clientBoundPassenger;
        int passengerId = getPassengerId();
        Entity syncedPassenger = passengerId < 0 ? null : getLevel().getEntity(passengerId);
        if (syncedPassenger != null) return syncedPassenger;
        VehicleCore vehicle = getVehicleCore();
        return vehicle == null ? null : vehicle.getActorEntity();
    }

    /**
     * 主线程排除整车、自身命中框及本车乘员，包含骑乘关系交接中的乘员。
     *
     * @param target 候选目标
     * @return 目标属于本车时为真
     */
    @Override
    public boolean isOwnTarget(Target target) {
        VehicleCore vehicle = getVehicleCore();
        if (target instanceof EntityTarget entityTarget) {
            Entity entity = entityTarget.entity();
            if (entity == targetSensorObserver()) return true;
            if (vehicle == null) return false;
            Entity actor = vehicle.getActorEntity();
            if (entity == actor || actor != null && entity.getVehicle() == actor) return true;
            return entity instanceof IEntityMixin mixin
                    && mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem otherSeat
                    && otherSeat.getVehicleCore() == vehicle;
        }
        if (vehicle == null) return false;
        if (target instanceof VehicleCore targetVehicle) return targetVehicle == vehicle;
        if (target instanceof HitBox hitBox) return hitBox.getSubPart().getPart().assembly == vehicle;
        return false;
    }

    /** {@inheritDoc} */
    @Override
    public boolean isTargetLockOwnerValid(@Nullable AbstractViewpointSubsystem owner) {
        if (owner != null && !hasViewCandidate(owner)) return false;
        ViewpointTargeting targeting = owner == null ? attr.getTargeting() : owner.attr.staticAttribute.getTargeting();
        return targeting != null && targeting.canLock();
    }

    /**
     * 主线程采样座位定位器，第一、第三人称使用同一虚拟观察位置。
     *
     * @return 单位为格的世界坐标，定位器无效时为空
     */
    @Override
    @Nullable
    public Vec3 targetLockAnchor() {
        Transform seatPoint = getSeatPointWorldTransform();
        if (seatPoint == null) return null;
        Vector3f position = seatPoint.getTranslation();
        if (!Float.isFinite(position.x) || !Float.isFinite(position.y) || !Float.isFinite(position.z)) {
            return null;
        }
        return new Vec3(position.x, position.y, position.z);
    }

    /**
     * 客户端主线程切换观察设备时，立即使上一设备的预览失效，持锁来源保持独立。
     *
     * @param camera 当前设备，空值表示座椅虚拟观察者
     */
    @Override
    public void setActiveCamera(@Nullable AbstractViewpointSubsystem camera) {
        if (activeCamera != camera) {
            aimSourceRevision++;
            targetLock.invalidateContacts();
        }
        super.setActiveCamera(camera);
    }

    /** {@inheritDoc} */
    @Override
    @Nullable
    public AbstractViewpointSubsystem currentEntityViewpoint() {
        if (getLevel() == null) return null;
        if (getLevel().isClientSide()) {
            return activeCamera != null && hasViewCandidate(activeCamera) ? activeCamera : null;
        }
        return resolveRecordedEntityViewpoint();
    }

    /**
     * 主线程和客户端渲染线程按固定炮镜配对的机构判断鼠标角度语义。
     * 自由观察与可转设备用世界点手瞄，相对角可用于独立的跟踪机构。
     *
     * @param view 当前视点，空值表示虚拟观察
     * @return 持锁时相对角能否用作目标微调
     */
    public boolean usesTargetOffset(@Nullable AbstractViewpointSubsystem view) {
        if (!(view instanceof SightSubsystem)) return true;
        WeaponControllerSubsystem paired = getViewCandidateController(view);
        if (paired == null) paired = getActiveMainWeaponController();
        return paired == null || paired.attr.staticAttribute.isTrackLockedTarget();
    }

    /**
     * 主线程查询本端确认的来源，失效的设备不能借用座位自身的能力。
     *
     * @return 当前来源的属性，纯观察、无有效输入或来源失效时为空
     */
    @Override
    @Nullable
    public ViewpointTargeting currentTargeting() {
        AbstractViewpointSubsystem device = currentEntityViewpoint();
        if (device != null) return device.attr.staticAttribute.getTargeting();
        boolean virtual = getLevel().isClientSide() ? activeCamera == null : hasRecordedVirtualViewpoint();
        return virtual ? attr.getTargeting() : null;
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

    /**
     * 主线程只采用宿主确认的锁，保留手动世界点。固定炮镜使用机构角时不按微调范围裁剪。
     *
     * @param input 视点原始输入，不接受发送方指定的目标和归属
     * @return 带本端来源信息与可空目标的输入
     */
    @Override
    protected AimInputSignal resolveAimInput(AimInputSignal input) {
        Target target = targetLock.target();
        boolean offset = target != null && usesTargetOffset(currentEntityViewpoint());
        Vec2 angles = input.relativeAim;
        if (offset) {
            float limit = (float) AimMath.MAX_INPUT_LEAD_RAD;
            angles = new Vec2(Mth.clamp(angles.x, -limit, limit), Mth.clamp(angles.y, -limit, limit));
        }
        AimPose reference = null;
        if (offset && (angles.x != 0 || angles.y != 0)) {
            SubPart host = getSubPart();
            Transform mount = getLevel().isClientSide()
                    ? host.getAnimatedLocatorWorldTransform(attr.locator, 1)
                    : getSeatPointWorldTransform();
            if (mount == null) mount = host.getLerpedLocatorWorldTransform(attr.locator, 1);
            reference = new AimPose(SparkMathKt.toVec3(mount.getTranslation()), mount.getRotation());
        }
        boolean authorized = canHoldTargetLock() && (getLevel().isClientSide()
                || passenger instanceof Player player && isControlledBy(player));
        var origin = new AimInputSignal.Origin(aimSourceRevision, targetSensorObserver(), reference,
                authorized, !offset && input.mode != AimTargetState.Mode.WORLD);
        // 跟踪炮镜的角度是微调。同一信号中的手瞄机构只用原始世界点，不能把微调当作关节角。
        return new AimInputSignal(input.aimPoint, angles, offset ? AimTargetState.Mode.WORLD : input.mode,
                input.firing, input.priority, target, origin);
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

    /**
     * 服务端主线程在原版挂载成功后提交座位状态。
     *
     * @param passenger 已挂载到本车代理的乘员
     * @return 乘员与座位匹配并已接纳时为真，客户端由同步关系接管并返回真
     */
    public boolean attachFromVehicle(LivingEntity passenger) {
        if (getLevel().isClientSide()) return true;
        if (this.passenger != null && this.passenger != passenger) return false;
        if (passenger.getVehicle() != getVehicleActor()) return false;
        if (this.passenger == passenger) {
            ((IEntityMixin) passenger).machine_Max$setControllingSubsystem(this);
            updatePassengerExtraMass(passenger);
            return true;
        }
        if (isOccupied()) return false;

        clearInputSignals();
        this.passenger = passenger;
        setPassengerId(passenger.getId());
        ((IEntityMixin) passenger).machine_Max$setControllingSubsystem(this);
        updatePassengerExtraMass(passenger);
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
        updatePassengerExtraMass(passenger);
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

    /**
     * 主线程响应载具代理摘下乘员。服务端直接清理，客户端等待整张原版乘员列表应用完毕。
     *
     * @param passenger 这次从代理摘下的乘员
     */
    public void onVehiclePassengerRemoved(LivingEntity passenger) {
        if (getLevel().isClientSide()) {
            if (clientBoundPassenger == passenger) pendingClientDismount = true;
            return;
        }
        if (this.passenger != passenger) return;
        clearSeatState();
        applyDismountImpulse(passenger);
    }

    /**
     * 主线程在真正离车时按车体速度给乘员离座冲量，玩家由客户端处理，其他乘员由服务端处理。
     *
     * @param passenger 已离座的乘员
     */
    private void applyDismountImpulse(LivingEntity passenger) {
        SubPart host = getSubPart();
        if (!SeatSwitchHelper.isSwitching(passenger) && host != null && !host.isRemoved()
                && passenger.level().isClientSide() == (passenger instanceof Player)) {
            CollisionManager.addImpulse(passenger,
                    SparkMathKt.toVec3(host.getLinearVelocity().add(0, 1, 0).mult(0.05f)));
        }
    }

    /** 座位侧的状态清理：乘客、占用、额外质量、乘客计数信号与输入信号 */
    private void clearSeatState() {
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
        targetLock.clear();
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
        SubPart host = getOwner().getSubPart();
        Transform animated = animatedSeatLocal;
        if (animated != null && host != null && host.body != null) {
            return MyMath.combine(animated, host.body.getTransform(null), null);
        }
        return host.getLocatorWorldTransform(attr.locator);
    }

    public Transform getSeatPointLocalTransform() {
        return getAnimatedSeatLocalTransform();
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
