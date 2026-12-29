package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Vector3f;
import com.jme3.bullet.joints.New6Dof;
import io.github.sweetzonzi.ballistics_framework.api.trajectory.FiringSolution;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.aim.AimGeometrySnapshot;
import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.control.aim.JointAimGeometry;
import net.minecraft.world.phys.Vec2;

import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBeltSpec;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.RotationSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponFireMode;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.util.data.KeyInputMapping;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.WeaponControllerSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetSample;
import io.github.sweetzonzi.machine_max.common.mech.target.PositionTarget;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControl;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.visual.HudLayout;
import io.github.sweetzonzi.machine_max.common.visual.HudView;
import io.github.sweetzonzi.machine_max.common.visual.IHudHost;

import lombok.AccessLevel;
import lombok.Getter;
import net.minecraft.nbt.CompoundTag;
import io.github.sweetzonzi.machine_max.common.registry.MMEntityDataSerializers;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.*;
import java.util.function.Predicate;

/**
 * 武器控制器子系统。<br>
 * 从控制输入表读出瞄准与扳机决策，并按信号优先级扫描攻击来源，据此驱动炮塔指向目标，
 * 并在瞄准门通过后让发射器开火。<br>
 * 瞄准与扳机由三键排序后的首个有效信号决定：越级量降序 → 档位降序 → 发送者稳定身份升序；攻击来源
 * 则按同一顺序查找信号携带的首个有效射手，没有时回退到载具代理。扳机位合并该瞄准发送者所有被接受频道的请求。<br>
 * 弹药管理：按交付规格（一份 {@link AmmoBelt} 的内容与长度）分组、选择与路由供给者的决策。<br>
 * 通过只读终端查询发现并绑定同载具内的 TurretDriver 和 Launcher 子系统，绑定以不可变快照发布给物理线程。
 */
@Getter
public class WeaponControllerSubsystem extends BasicSubsystem implements IHudHost {

    private static final List<SignalPin<?>> SIGNAL_PINS = List.of(
            SignalPins.AIM_FIRE,
            SignalPins.AMMO_SELECT
    );

    public final WeaponControllerSubsystemAttr attr;

    @Getter(AccessLevel.NONE)
    private volatile AimTelemetry aimTelemetry;

    /**
     * 通过发现解析出的炮塔驱动子系统及其到达（控制）频道名。整体替换发布，物理线程只读快照。
     */
    private volatile Map<TurretDriverSubsystem, String> turrets = Map.of();
    /**
     * 通过发现解析出的发射器子系统及其到达（控制）频道名。整体替换发布，物理线程只读快照。
     */
    private volatile Map<LauncherSubsystem, String> launchers = Map.of();

    /** 仅在配置需要时随本次执行器绑定创建，结构变化后两端的采样与计算结果整体失效。 */
    @Getter(AccessLevel.NONE)
    @Nullable
    private volatile WeaponFireControl fireControl;
    /** 主线程一次发布同一来源的基础指向、扳机、射手和火控结果。 */
    @Getter(AccessLevel.NONE)
    @Nullable
    private volatile ControlSlot publishedControl;

    /**
     * 主线程发布同一游戏刻的参考管、发射条件和目标状态，供物理执行和客户端显示共用。
     *
     * @param launcher 本次选择的参考管
     * @param shot 待发弹的出膛状态，不含随机散布
     * @param target 锁定或测距点的世界坐标，单位为格，无参考点时为空
     * @param targetVelocity 锁定点的世界速度，单位为格每秒，没有连续样本时为空
     * @param solution 可执行的反解，方向未叠加玩家微调，不能执行时为空
     * @param targetIdentity 当前可用锁定目标的身份，未持锁时为空
     * @param lockPoint 独立于手动测距的锁定点，单位为格，无有效锁定时为空
     */
    public record FireControlFrame(LauncherSubsystem launcher, FireControl.Shot shot, @Nullable Vec3 target,
                                   @Nullable Vec3 targetVelocity, @Nullable FiringSolution solution,
                                   @Nullable TargetIdentity targetIdentity, @Nullable Vec3 lockPoint) {}

    /**
     * 主线程与渲染线程只读当前快照。查询不会取弹、推进射击轮次或触发弹道计算。
     *
     * @param observer 读取本控制器的输入来源
     * @return 当前胜出来源的预测输入，来源不符或发射状态不可用时为空
     */
    @Nullable
    public FireControlFrame fireControlFrame(ISignalSender observer) {
        var control = fireControl;
        var slot = currentControl();
        return control != null && slot != null && slot.sender == observer && isActive() && !isDestroyed()
                ? control.frame(slot.result, slot.aim, liveManualPoint(slot)) : null;
    }

    /**
     * 主线程与渲染线程读取本游戏刻用于判定总偏角的期望点 P。
     *
     * @return 含已采用的补偿及微调的世界点，单位为格，无有效目标或控制器不可用时为空
     */
    @Nullable
    public Vec3 getTargetPosition() {
        return isActive() && !isDestroyed() ? targetPosition : null;
    }

    /**
     * 本火控负责的视点，按发现顺序去重后整体替换发布。<br>
     * 只读发现结果：它不参与瞄准路由，由座椅汇总成候选供切换与校验使用。
     */
    private volatile List<AbstractViewpointSubsystem> discoveredViewpoints = List.of();

    /** 本游戏刻的期望点 P，供 HUD 判断跟随误差。 */
    private volatile Vec3 targetPosition;
    /** 与型号共享的只读配置，主线程和物理线程直接读取。为空时执行点等于期望点。 */
    @Getter(AccessLevel.NONE)
    @Nullable
    private final WeaponControllerSubsystemStaticAttr.Aim aimConfig;
    @Getter(AccessLevel.NONE)
    private final WeaponAim.Tracker tracker = new WeaponAim.Tracker();
    @Getter(AccessLevel.NONE)
    private volatile WeaponRecoil recoil = new WeaponRecoil();

    /**
     * 客户端主线程将发射确认交给当前武器站。
     *
     * @param kick 本发向右、向上的角速度增量（度/秒）
     */
    void confirmedRecoil(io.github.sweetzonzi.machine_max.util.geometry.Vec2 kick) {
        recoil.confirm(kick);
    }
    private volatile Vec3 executionTarget;

    /** 物理步末分别冻结基础方向和后坐，主线程可对同刻收到的瞄准和扳机使用新目标。station 标识空间绑定。 */
    private record PhysicalState(WeaponRecoil station, @Nullable Vec3 baseDirection,
                                 io.github.sweetzonzi.machine_max.util.geometry.Vec2 recoilOffset,
                                 Map<LauncherSubsystem, LauncherSubsystem.MuzzlePose> poses) {}
    /** 物理线程只消费跟瞄几何。参考管与来源身份用于标记下一次火控采样。 */
    private record Motion(WeaponAim aim, @Nullable Vec3 origin, Vec3 guidance,
                          @Nullable WeaponFireControl computer, @Nullable LauncherSubsystem reference,
                          @Nullable ISignalSender sender, long revision) {}
    @Getter(AccessLevel.NONE) private volatile PhysicalState physical;
    @Getter(AccessLevel.NONE) private volatile Motion motion;
    @Getter(AccessLevel.NONE) private Motion stepOrder;
    @Getter(AccessLevel.NONE) private WeaponRecoil stepStation;
    @Getter(AccessLevel.NONE) private Vec3 guidance;
    @Getter(AccessLevel.NONE) private ShotRequest pendingRequest;

    /** 渲染及物理线程只读执行点 Q，手臂 IK、炮塔和各管共用。 */
    @Nullable
    public Vec3 getExecutionTarget() {
        return isActive() && !isDestroyed() ? executionTarget : null;
    }

    /**
     * 客户端主线程在枪口射向采样时冻结本站的逻辑后坐角。
     * 每站每次快照采集一次，齐射与轮射共用同一对样本。
     */
    void captureRecoilSample() {
        if (aimConfig != null) recoil.capture();
    }

    /**
     * 主线程核对本站当前接受的操作来源。只瞄准、松开扳机和装填均保留控制权。
     *
     * @param source 武器宿主发送瞄准信号的子系统
     * @return 本站可用且胜出输入来自该宿主时为真，调试自动射击不属于宿主控制
     */
    public boolean controlledBy(ISignalSender source) {
        if (!isActive() || isDestroyed() || getSubPart().isRemoved || debugAutoFire) return false;
        ControlSlot slot = currentControl();
        return slot != null && slot.sender == source;
    }

    /**
     * 客户端主线程按当前获准的信号源读取后坐角。松开扳机后也呈现本站的回正过程。
     *
     * @param source 当前观察者操控的武器宿主子系统
     * @param partialTick 与枪口射向一致的插值比例，范围 [0, 1]
     * @return 水平向右、垂直向上为正的角度（度），无控制权或无逻辑后坐时为零
     */
    public Vec2 getInterpolatedRecoil(ISignalSender source, float partialTick) {
        if (aimConfig == null || !controlledBy(source)) return Vec2.ZERO;
        var slot = publishedControl;
        if (slot == null || slot.input.aimOrigin == null) return Vec2.ZERO;
        var angle = recoil.interpolate(partialTick);
        return angle.lengthSquared() == 0 ? Vec2.ZERO : new Vec2((float) angle.x(), (float) angle.y());
    }

    /** 装配或世界位姿发生跳变时撤销旧请求。普通换人、切锁和松开扳机不调用。 */
    public void resetAim() {
        publishedControl = null;
        pendingRequest = null;
        cancelSequence();
        presses.clear();
        down.clear();
        blocked = null;
        physical = null;
        motion = null;
        firing = false;
        shotOwner = null;
        targetPosition = executionTarget = null;
        tracker.reset();
        // 旧空间的在途出膛请求只持有该空间的后坐状态。
        recoil = new WeaponRecoil();
    }
    /** 操作者的基础目标供制导、调试和存档使用，禁止将反解的虚拟指向写回这些渠道。 */
    @Getter(AccessLevel.NONE)
    private volatile Vec3 baseTarget;
    /** 主线程本刻的扳机与射手。 */
    private volatile boolean firing;
    @Nullable
    private LivingEntity shotOwner;

    /**
     * 调试自动开火开关。开启后无视控制输入里的扳机位，按下面的间隔与时长周期开火。<br>
     * 由 /mm debug autofire 命令控制，用于测试武器系统。
     */
    private volatile boolean debugAutoFire = false;

    /**
     * 调试自动开火：发射触发间隔（tick）。
     */
    private volatile int debugTriggerInterval = 20;
    /**
     * 调试自动开火：每次发射持续时长（tick）。
     * 若 >= debugTriggerInterval，则为持续开火。
     */
    private volatile int debugFireDuration = 10;
    /**
     * 调试自动开火：内部循环计数器，按主线程 tick 推进。
     */
    private int debugFireTickCounter = 0;
    /**
     * 主线程在本刻结算时使用的调试扳机。<br>
     * 计数器留在主线程，是因为开火间隔以 tick 为单位；若改到物理步推进，同一份 20 tick 的间隔
     * 会按 tps/20 倍加速。
     */
    private volatile boolean debugFiring = false;

    @Getter(AccessLevel.NONE)
    private final RippleSequence ripple = new RippleSequence();
    @Getter(AccessLevel.NONE) private final FireSequence<LauncherSubsystem> sequence = new FireSequence<>();
    @Getter(AccessLevel.NONE) private final TargetSample lockSample = new TargetSample();
    // 有限轮次在首发成功扣弹时确定分配。空瞄也是一种已确认的结果。
    @Getter(AccessLevel.NONE) private boolean assigned;
    @Getter(AccessLevel.NONE) @Nullable private Target assignedTarget;
    @Getter(AccessLevel.NONE) @Nullable private TargetIdentity assignedIdentity;
    @Getter(AccessLevel.NONE) @Nullable private Vec3 assignedPoint;
    @Getter(AccessLevel.NONE) private final Map<ISignalSender, String> presses = new IdentityHashMap<>();
    @Getter(AccessLevel.NONE) private final Set<ISignalSender> down = Collections.newSetFromMap(new IdentityHashMap<>());
    @Getter(AccessLevel.NONE) private ISignalSender blocked;
    @Getter(AccessLevel.NONE)
    private List<LauncherSubsystem> orderedTubes = List.of();

    /**
     * 插桩用：上一次记录的开火门状态。{@code 0} 无开火指令，{@code 1} 有指令且至少一根管已瞄准，
     * {@code 2} 有指令但没有可开火的管。<br>
     * 只在状态变化时写一条记录，日志因此能直接读出"扳机按下／松开"与"瞄准门拦下了开火"。
     * <p><b>调用线程：</b>仅主线程的武器调度阶段。
     */
    private int traceFireState;

    // ==================== 弹药管理（弹链模式） ====================

    private volatile Map<AmmoBeltSpec, List<IAmmoSupplier>> ammoPool = Map.of();
    private volatile List<AmmoBelt> availableBelts = List.of();
    private boolean needsAmmoPoolUpdate = true;
    private AmmoBeltSpec pendingSelection;
    private int selectionPriority;
    private static final EntityDataAccessor<AmmoRef> REFERENCE =
            SynchedEntityData.defineId(WeaponControllerSubsystem.class, MMEntityDataSerializers.getAMMO_REF());
    private static final EntityDataAccessor<String> FIRE_MODE =
            SynchedEntityData.defineId(WeaponControllerSubsystem.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Float> FIRE_RATE =
            SynchedEntityData.defineId(WeaponControllerSubsystem.class, EntityDataSerializers.FLOAT);

    /**
     * 主线程装配武器站时解析一次型号的瞄准配置，供跟瞄、开火和后坐采样共用。
     *
     * @param owner 武器站所属的子系统宿主
     * @param name 武器站在宿主内的名称
     * @param attr 绑定静态型号的安装属性
     */
    public WeaponControllerSubsystem(ISubsystemHost owner, String name, WeaponControllerSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        this.aimConfig = attr.staticAttribute.getAim().orElse(null);
        getSynchedData().set(FIRE_MODE, attr.staticAttribute.getDefaultFireModeId());
        var rates = attr.staticAttribute.getFireRates();
        if (!rates.isEmpty()) getSynchedData().set(FIRE_RATE, rates.getFirst());
    }

    // ==================== 同步数据 ====================

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(REFERENCE, AmmoRef.NONE);
        builder.define(FIRE_MODE, WeaponControllerSubsystemStaticAttr.DEFAULT_MODE_ID);
        builder.define(FIRE_RATE, 0f);
    }

    /** 站内选中的单管目标 RPM。零表示没有选档，各管按自身额定值执行。 */
    public float getSelectedFireRate() {
        return getSynchedData().get(FIRE_RATE);
    }

    public String getSelectedFireModeId() {
        String id = getSynchedData().get(FIRE_MODE);
        return attr.staticAttribute.getFireModes().containsKey(id) ? id : attr.staticAttribute.getDefaultFireModeId();
    }

    public WeaponFireMode getSelectedFireMode() {
        return attr.staticAttribute.getFireModes().get(getSelectedFireModeId());
    }

    /** 快切已刷新激活路线，但本刻可能还未执行 prepareAim，须按实时输入重新核对胜者。 */
    void selectFireOptions(AbstractControllableSubsystem source, @Nullable String modeId, @Nullable Float rpm) {
        if (!isActive() || isDestroyed() || getSubPart().isRemoved || debugAutoFire) return;
        var ranked = rankedInputSlots(attr.staticAttribute.getControlInputs(), WeaponControllerSubsystem::isAimInput);
        if (ranked.isEmpty()) return;
        var best = ranked.getFirst();
        if (best.entry().getKey() != source || !source.hasActiveWeaponRoute(this, best.channel())) return;
        var input = toAimInput(best.entry().getValue());
        if (input == null || input.isViewOnly()) return;
        var mode = modeId == null ? getSelectedFireMode() : attr.staticAttribute.getFireModes().get(modeId);
        if (mode == null || rpm != null && (mode.fixedRate() || !attr.staticAttribute.getFireRates().contains(rpm))) return;
        if (modeId != null && !modeId.equals(getSelectedFireModeId())) {
            cancelSequence();
            presses.clear();
            blocked = down.contains(source) ? source : null;
            getSynchedData().set(FIRE_MODE, modeId);
        }
        if (rpm != null) getSynchedData().set(FIRE_RATE, rpm);
    }

    /** 预览、HUD 和补偿共用服务端实际选出的参考管。 */
    @Nullable
    public LauncherSubsystem referenceTube() {
        var ref = getSynchedData().get(REFERENCE);
        if (ref.isNone()) return null;
        for (var tube : orderedTubes) {
            var part = tube.getSubPart();
            if (part.getId() == ref.subPartId() && part.subsystemIndex(tube) == ref.subsystemIndex()) return tube;
        }
        return null;
    }

    private void publishReference(LauncherSubsystem tube) {
        if (referenceTube() != tube || tube == null && !getSynchedData().get(REFERENCE).isNone())
            getSynchedData().set(REFERENCE, tube == null ? AmmoRef.NONE : AmmoRef.of(tube));
    }

    /**
     * 主线程更新选弹、弹药路由及调试扳机。仅在调试模式没有基础目标时构造固定调试点。
     */
    @Override
    public void onTick() {
        super.onTick();
        AimTelemetry recorder = aimTelemetry;
        if (recorder != null) recorder.csv.flush();

        // 延迟重建弹药池：结构变化与执行器发现都在本轮主线程完成，首个 onTick 建池即可；
        // 空结果也完成本次建池，下一次建池由装配关系变化触发。
        if (needsAmmoPoolUpdate) {
            rebuildAmmoPool();
            needsAmmoPoolUpdate = false;
        }

        // 调试自动开火：周期性发射，由 debugTriggerInterval / debugFireDuration 控制。
        // 调试扳机与射速均按游戏刻推进。
        if (debugAutoFire) {
            this.debugFiring = debugFireTickCounter < debugFireDuration;
            debugFireTickCounter++;
            if (debugFireTickCounter >= debugTriggerInterval) {
                debugFireTickCounter = 0;
            }
            if (this.baseTarget == null) {
                Vector3f subPartPos = getOwner().getSubPart().getPosition();
                this.baseTarget = new Vec3(subPartPos.x, subPartPos.y + 20, subPartPos.z - 30);
            }
        } else {
            this.debugFiring = false;
        }

    }

    private int committedShotsThisTick;

    /**
     * 服务端主线程在子系统 tick 返回后读取本刻提交的整发数。
     * @return 本站所有管成功扣弹的合计，霰弹计一次，未开火时为零
     */
    public int getCommittedShotsThisTick() {
        return committedShotsThisTick;
    }

    /**
     * 主线程按本刻目标和同一物理步的基础方向、后坐与枪口重建执行点。
     * 只瞄准和扣扳机共用修正结果，均不推进物理线程的跟瞄方向。
     */
    void prepareAim() {
        committedShotsThisTick = 0;
        if (!getLevel().isClientSide()) ripple.tick();
        ControlSlot slot = isActive() && !isDestroyed() ? selectControlInput(rankedInputSlots(
                attr.staticAttribute.getControlInputs(), WeaponControllerSubsystem::isAimInput)) : null;
        ControlSlot previous = publishedControl;
        publishedControl = slot;
        WeaponAim input = slot == null ? null : slot.aim;
        if (input != null) baseTarget = input.aimPoint();
        else if (!debugAutoFire) baseTarget = null;
        var computer = fireControl;
        boolean compute = computer != null && slot != null && slot.fireControl && !debugAutoFire;
        WeaponAim command = compute ? computer.command(slot.result, input, liveManualPoint(slot)) : input;
        if (command == null && debugAutoFire && baseTarget != null && isActive() && !isDestroyed()) {
            command = new WeaponAim(baseTarget, Vec2.ZERO, AimTargetState.Mode.WORLD, false, false, 0);
        }
        var state = physical;
        if (state != null && state.station != recoil) state = null;
        Vec3 origin = slot == null ? null : slot.input.aimOrigin;
        Vec3 target = command == null ? null : command.aimPoint();
        Vec3 execution = null;
        if (target != null && TargetLockSensor.finite(target)) {
            if (origin == null || aimConfig == null) {
                execution = target;
            } else {
                execution = WeaponAim.project(origin, target, state == null ? null : state.baseDirection, aimConfig.freeAimAngle());
                if (execution != null && state != null) execution = WeaponRecoil.apply(origin, execution, state.recoilOffset);
            }
        }
        float allowed = getLevel().isClientSide() ? triggerTolerance(slot) : beginFire(previous, slot);
        if (debugAutoFire) allowed = debugFiring ? attr.staticAttribute.getAimToleranceDeg() : -1;
        targetPosition = execution == null ? null : target;
        firing = execution != null && allowed >= 0;
        shotOwner = !firing ? null : slot != null ? selectShotOwner(slot.input) : vehicleActor();
        pendingRequest = execution == null ? null : new ShotRequest(slot, command, execution, origin,
                firing ? allowed : attr.staticAttribute.getAimToleranceDeg(), state);
        // 主线程先为所有站声明控制权。只有调度结束后的胜者才向物理步发布跟瞄来源。
        for (var entry : launchers.entrySet()) {
            if (pendingRequest == null) {
                sendSignalToTarget(entry.getValue(), SignalPins.FIRE_COMMAND, entry.getKey(), EmptySignal.INSTANCE);
            } else {
                sendSignalToTarget(entry.getValue(), SignalPins.FIRE_COMMAND, entry.getKey(),
                        new LauncherSubsystem.FireCommand(execution, false, null, command.priority(), pendingRequest));
            }
        }
    }

    /**
     * 物理线程先推进限速跟瞄，再叠加自由瞄准与后坐。
     * 手臂、关节和发射器共用执行点，扳机状态不影响跟瞄。
     */
    @Override
    public void onPrePhysicsTick() {
        super.onPrePhysicsTick();
        Motion order = isActive() && !isDestroyed() ? motion : null;
        stepOrder = order;
        stepStation = recoil;
        var input = order == null ? null : order.aim;
        guidance = order == null ? null : order.guidance;
        Vec3 target = input == null ? null : input.aimPoint();
        var recorder = aimTelemetry;
        var level = getPhysicsLevel();
        if (recorder != null) recorder.beginStep(level.getTickCount(), level.getTps(), input, target);
        double dt = 1.0 / level.getTps();
        if (aimConfig != null) stepStation.advance(aimConfig, dt);
        Vec3 execution = target;
        if (aimConfig != null && order != null && order.origin != null) {
            execution = tracker.step(order.origin, target, aimConfig, dt);
            if (execution != null) execution = stepStation.apply(order.origin, execution);
        }
        executionTarget = execution;
        if (execution == null) {
            releaseTurrets();
            return;
        }
        driveAim(execution == target ? input : new WeaponAim(execution, input.relativeAim(), input.mode(),
                input.tracking(), false, input.priority()), recorder);
    }

    /**
     * 物理线程在步末一次发布完整采样，扣弹和判定共用同一份位置与局部角。
     * 基础方向不含自由瞄准或后坐，避免主线程重复修正。
     */
    @Override
    public void onPostPhysicsTick() {
        super.onPostPhysicsTick();
        var station = stepStation;
        if (station == null || station != recoil) return;
        station.finishStep();
        var controller = fireControl;
        Motion order = stepOrder;
        var poses = new IdentityHashMap<LauncherSubsystem, LauncherSubsystem.MuzzlePose>(launchers.size());
        for (var launcher : launchers.keySet()) {
            if (!launcher.getSubPart().isRemoved && launcher.isActive() && !launcher.isDestroyed()) {
                poses.put(launcher, launcher.samplePose());
            }
        }
        physical = new PhysicalState(station, tracker.direction(), station.offset(), poses);
        if (controller != null) {
            if (order != null && order.computer == controller) {
                controller.capture(order.sender, order.revision, order.origin != null, order.reference, poses.get(order.reference));
            } else controller.release();
        }
        AimTelemetry recorder = aimTelemetry;
        if (recorder != null) recorder.sampleStep(getPhysicsLevel().getTickCount(), this, turrets.keySet(), launchers.keySet());
    }

    /** 主线程为本武器控制器开启服务端瞄准录制。 */
    public boolean startAimTelemetry() {
        if (aimTelemetry != null || getLevel().isClientSide()) return false;
        SubPart host = getSubPart();
        var part = host.getPart();
        try {
            AimTelemetry recorder = new AimTelemetry("aim-" + part.name + "-" + host.name + "-" + getName());
            aimTelemetry = recorder;
            MachineMax.LOGGER.info("瞄准录制开始: {}", recorder.csv.path());
            return true;
        } catch (IOException failure) {
            MachineMax.LOGGER.error("瞄准录制创建失败", failure);
            return false;
        }
    }

    /** 主线程排空并关闭录制，返回路径、行数与写入状态。 */
    @Nullable
    public String stopAimTelemetry() {
        AimTelemetry recorder = aimTelemetry;
        if (recorder == null) return null;
        aimTelemetry = null;
        DriveTelemetry csv = recorder.csv;
        csv.close();
        String summary = csv.path() + " (" + csv.samples() + " queued, " + csv.dropped() + " dropped)"
                + (csv.failed() ? " [write failed]" : "");
        MachineMax.LOGGER.info("瞄准录制结束: {}", summary);
        return summary;
    }

    /**
     * 主线程解除挂接时清空执行器相关的火控状态，并关闭瞄准记录。
     */
    @Override
    public void onDetach() {
        super.onDetach();
        resetAim();
        fireControl = null;
        stopAimTelemetry();
    }

    /** 当前物理步采纳的基础目标，供持有本控制器的制导管使用。 */
    @Nullable
    Vec3 guidancePoint() {
        return guidance;
    }

    // ==================== 弹药管理（弹链模式） ====================

    /** 目录只含拓扑与不可变规格。实时余量由显示端直接读去重后的架。 */
    private void rebuildAmmoPool() {
        var pool = new TreeMap<AmmoBeltSpec, List<IAmmoSupplier>>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<IAmmoSupplier, Boolean>());
        for (var tube : orderedTubes) for (var route : tube.getRoutes()) {
            var provider = route.provider();
            var def = provider.getDeliverySpec();
            if (def == null || !tube.canAcceptBelt(def) || !seen.add(provider)) continue;
            pool.computeIfAbsent(def.spec(), ignored -> new ArrayList<>()).add(provider);
        }
        pool.replaceAll((spec, sources) -> List.copyOf(sources));
        ammoPool = Collections.unmodifiableMap(pool);
        availableBelts = pool.values().stream().map(list -> list.getFirst().getDeliverySpec()).toList();
    }

    public AmmoRef representative(int index) {
        if (index < 0 || index >= availableBelts.size()) return AmmoRef.NONE;
        return AmmoRef.ofProvider(ammoPool.get(availableBelts.get(index).spec()).getFirst());
    }

    /** 混合目标无统一高亮。 */
    @Nullable
    public AmmoBelt getSelectedBelt() {
        AmmoBeltSpec spec = null;
        for (var tube : orderedTubes) {
            var target = tube.getTargetSpec();
            if (target == null) continue;
            if (spec != null && !spec.equals(target)) return null;
            spec = target;
        }
        if (spec == null) return null;
        var sources = ammoPool.get(spec);
        return sources == null ? null : sources.getFirst().getDeliverySpec();
    }

    void submitBeltSelection() {
        if (pendingSelection == null) return;
        if (isActive() && !isDestroyed() && ammoPool.containsKey(pendingSelection)) {
            for (var entry : launchers.entrySet())
                entry.getKey().feed.offer(this, entry.getValue(), selectionPriority, pendingSelection);
        }
        pendingSelection = null;
    }

    private void cycleSelectedBelt(boolean reverse, int priority) {
        if (availableBelts.isEmpty()) return;
        int index = -1;
        var selected = pendingSelection == null ? getSelectedBelt() : null;
        for (int i = 0; i < availableBelts.size(); ++i) {
            var belt = availableBelts.get(i);
            if (selected == belt || belt.spec().equals(pendingSelection)) index = i;
        }
        int next = index < 0 ? (reverse ? availableBelts.size() - 1 : 0)
                : Math.floorMod(index + (reverse ? -1 : 1), availableBelts.size());
        selectBeltAt(next, priority);
    }

    /**
     * 设置调试自动开火开关。启用时重置内部计数器。
     */
    public void setDebugAutoFire(boolean v) {
        this.debugAutoFire = v;
        if (v) {
            this.debugFireTickCounter = 0;
        }
    }

    public void setDebugTriggerInterval(int v) {
        this.debugTriggerInterval = Math.max(1, v);
    }

    public void setDebugFireDuration(int v) {
        this.debugFireDuration = Math.max(1, v);
    }

    public List<AmmoBelt> getAvailableBelts() { return availableBelts; }

    /**
     * 全部已绑定且所属子零件仍在装配体中的发射器列表（包含已损毁者，按稳定序排列，
     * 供 3D 武器快切预览按静暗异常规则将损毁发射器标红而不是静默隐藏）。
     */
    public List<LauncherSubsystem> getAllBoundLaunchers() {
        List<LauncherSubsystem> bound = new ArrayList<>();
        for (LauncherSubsystem launcher : launchers.keySet()) {
            if (launcher != null && !launcher.getSubPart().isRemoved) {
                bound.add(launcher);
            }
        }
        bound.sort(Comparator.comparing(LauncherSubsystem::getName)
                .thenComparingInt(l -> l.getSubPart().getId())
                .thenComparingInt(l -> l.getSubPart().subsystemIndex(l)));
        return List.copyOf(bound);
    }

    /**
     * 当前存活且启用的发射器列表（按稳定序排列，供 3D 载体定位预览与 HUD 使用）。
     */
    public List<LauncherSubsystem> getActiveLaunchers() {
        List<LauncherSubsystem> active = new ArrayList<>();
        for (LauncherSubsystem launcher : launchers.keySet()) {
            if (launcher != null && launcher.isActive() && !launcher.isDestroyed() && !launcher.getSubPart().isRemoved) {
                active.add(launcher);
            }
        }
        active.sort(Comparator.comparing(LauncherSubsystem::getName)
                .thenComparingInt(l -> l.getSubPart().getId())
                .thenComparingInt(l -> l.getSubPart().subsystemIndex(l)));
        return List.copyOf(active);
    }

    /**
     * 全部已绑定发射器可达的供弹子系统列表（含已损毁弹药架，按稳定序去重，供 3D 预览呈现健康度与库存微标）。
     */
    public List<AbstractSubsystem> getAllBoundAmmoSuppliers() {
        List<AbstractSubsystem> suppliers = new ArrayList<>();
        Set<AbstractSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (LauncherSubsystem launcher : getAllBoundLaunchers()) {
            for (AmmoPath route : launcher.getRoutes()) {
                IAmmoSupplier provider = route.provider();
                if (provider instanceof AbstractSubsystem sub
                        && !sub.getSubPart().isRemoved
                        && seen.add(sub)) {
                    suppliers.add(sub);
                }
            }
        }
        suppliers.sort(Comparator.comparing(AbstractSubsystem::getName)
                .thenComparingInt(s -> s.getSubPart().getId())
                .thenComparingInt(s -> s.getSubPart().subsystemIndex(s)));
        return List.copyOf(suppliers);
    }

    /**
     * 当前存活发射器可达的供弹子系统列表（按稳定序去重，供 3D 载体预览高亮关联弹药架）。
     */
    public List<AbstractSubsystem> getActiveAmmoSuppliers() {
        List<AbstractSubsystem> suppliers = new ArrayList<>();
        Set<AbstractSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (LauncherSubsystem launcher : getActiveLaunchers()) {
            for (AmmoPath route : launcher.getRoutes()) {
                IAmmoSupplier provider = route.provider();
                if (provider instanceof AbstractSubsystem sub
                        && sub.isActive() && !sub.isDestroyed() && !sub.getSubPart().isRemoved
                        && seen.add(sub)) {
                    suppliers.add(sub);
                }
            }
        }
        suppliers.sort(Comparator.comparing(AbstractSubsystem::getName)
                .thenComparingInt(s -> s.getSubPart().getId())
                .thenComparingInt(s -> s.getSubPart().subsystemIndex(s)));
        return List.copyOf(suppliers);
    }

    /** 数字地址必须指向本站当前目录中的实际提供者。 */
    public boolean selectBelt(AmmoRef provider, ISignalSender sender, int priority) {
        if (getLevel() == null || getLevel().isClientSide() || !isActive() || isDestroyed() || needsAmmoPoolUpdate)
            return false;
        if (provider.isNone() || !isSenderUsable(sender) || !isAuthorizedForAmmoSelect(sender, priority)) return false;
        for (var entry : ammoPool.entrySet()) for (var source : entry.getValue()) {
            if (!provider.equals(AmmoRef.ofProvider(source))) continue;
            pendingSelection = entry.getKey();
            selectionPriority = priority;
            return true;
        }
        return false;
    }

    /**
     * 同一游戏刻向各管发布的指向和授权。扣弹前可收紧或撤销授权，扣弹后只读本发已绑定的数据。
     * 由所属控制器创建，避免混用别的控制器的射手或扳机。
     */
    final class ShotRequest {
        final WeaponFireMode mode = getSelectedFireMode();
        final float targetRpm = mode.fixedRate() ? mode.targetFireRate() : getSelectedFireRate();
        @Nullable private final ControlSlot slot;
        private final boolean debug;
        final Vec3 target;
        final Vec3 execution;
        @Nullable final Vec3 origin;
        final WeaponAim drive;
        final PhysicalState state;
        final float tolerance;
        @Nullable final WeaponFireControl.Result correction;
        /** 物理线程只向这次授权绑定的站施加冲击。 */
        @Nullable final WeaponRecoil station;

        /**
         * 服务端主线程为本次实际取出的自主弹确认单锁。跟瞄开关只管机构，
         * 锁定许可取自本次获权输入。后坐、火控提前量和炮口指向不参与手瞄射线。
         * @param launcher 实际成功取弹的管
         */
        void assignSeeker(LauncherSubsystem launcher) {
            if (debug || slot == null || slot.input.isViewOnly()) {
                clearAssignment();
                return;
            }
            if (!assigned || mode.burstCount() == 0) {
                clearAssignment();
                assigned = true;
                var input = slot.input;
                if (input.positionTarget != null) {
                    assignedTarget = input.positionTarget;
                } else if (input.target != null && input.target.isLockable()) {
                    assignedTarget = input.target;
                    assignedIdentity = TargetIdentity.of(input.target);
                } else if (input.aimOrigin != null) {
                    double range = Math.min(input.aimOrigin.distanceTo(input.aimPoint),
                            attr.staticAttribute.getFireControl().maxRange());
                    Vec3 hit = WeaponAim.measureAim(launcher, input, input.aimOrigin, range);
                    if (hit != null) assignedTarget = new PositionTarget(hit);
                }
                refreshAssignment();
            }
        }

        /** 主线程入队时只转交活动实例，位置目标只需要坐标。 */
        @Nullable Target seekerTarget() { return assignedTarget instanceof PositionTarget ? null : assignedTarget; }

        /** 主线程入队时冻结的本发初值，空瞄时为空。 */
        @Nullable Vec3 seekerPoint() { return assignedPoint; }

        private ShotRequest(@Nullable ControlSlot slot, WeaponAim drive, Vec3 execution, @Nullable Vec3 origin,
                            float tolerance, PhysicalState state) {
            this.station = origin != null && aimConfig != null ? recoil : null;
            this.slot = slot;
            this.debug = debugAutoFire;
            this.drive = drive;
            this.target = drive.aimPoint();
            this.execution = execution;
            this.origin = origin;
            this.tolerance = tolerance;
            this.state = state;
            var computer = fireControl;
            this.correction = computer == null || slot == null || !slot.fireControl || debug ? null : computer.executing();
        }

        @Nullable
        LauncherSubsystem.MuzzlePose pose(LauncherSubsystem launcher) {
            return state == null ? null : state.poses.get(launcher);
        }

        /** 只有已提交的轮射弹才能消耗这一轮机会。 */
        int limit(LauncherSubsystem launcher) {
            return debug ? Integer.MAX_VALUE : sequence.limit(launcher);
        }

        void committed(LauncherSubsystem launcher) {
            committedShotsThisTick++;
            if (!debug) sequence.committed(launcher);
            if (mode.pattern() == WeaponControllerSubsystemStaticAttr.FireMode.RIPPLE) {
                ripple.commit(orderedTubes.indexOf(launcher), orderedTubes.size(), mode.rippleInterval());
            }
        }

        WeaponControllerSubsystem controller() {
            return WeaponControllerSubsystem.this;
        }

        /** 主线程扣弹前复核本次授权。负数表示已撤销。 */
        float liveTolerance() {
            if (!isActive() || isDestroyed()) return -1;
            if (debug) return debugAutoFire && debugFiring ? tolerance : -1;
            if (slot == null || currentControl() != slot || getSelectedFireMode() != mode) return -1;
            var live = getSignalValueFrom(slot.channel, SignalPins.AIM_FIRE, slot.sender);
            if (live == null || live.isViewOnly()) return -1;
            return Math.min(tolerance, slot.triggers.isEmpty() ? tolerance(live) : triggerTolerance(slot));
        }
    }

    /** 所有站声明完毕后，主线程按各管的实际胜者判断总偏角。 */
    void scheduleFire() {
        ShotRequest request = pendingRequest;
        List<LauncherSubsystem> aimed = new ArrayList<>();
        if (request != null) {
            for (var launcher : launchers.keySet()) {
                if (launcher.isActive() && !launcher.isDestroyed() && launcher.canAim(request)) aimed.add(launcher);
            }
        }
        int state = !firing ? 0 : aimed.isEmpty() ? 2 : 1;
        if (state != traceFireState) {
            String event = state == 0 ? "trigger-up" : traceFireState == 0 ? "trigger-down"
                    : state == 1 ? "trigger-aim" : "trigger-noaim";
            WeaponTrace.log(getLevel(), "{} controller={} aimed={} target={}", event, name, aimed.size(), targetPosition);
            traceFireState = state;
        }
        if (!getLevel().isClientSide() && !debugAutoFire) sequence.retain(aimed, LauncherSubsystem::isFireReady);
        if (request == null) {
            if (!getLevel().isClientSide()) publishReference(chooseReference(aimed, null));
            motion = null;
            return;
        }
        LauncherSubsystem selected = null;
        if (!getLevel().isClientSide() && firing && !aimed.isEmpty()) {
            switch (request.mode.pattern()) {
                case SALVO -> {
                    for (var launcher : aimed) {
                        if (request.limit(launcher) > 0) publishFire(launcher, request);
                    }
                }
                case RIPPLE -> {
                    if (ripple.ready()) {
                        int index = ripple.select(orderedTubes.size(), i -> {
                            var launcher = orderedTubes.get(i);
                            return aimed.contains(launcher) && launcher.isFireReady() && request.limit(launcher) > 0
                                    && (request.mode.burstCount() == 0 || launcher.readyThisTick(request.targetRpm));
                        });
                        if (index >= 0) {
                            selected = orderedTubes.get(index);
                            publishFire(selected, request);
                        }
                    }
                }
            }
        }
        // 只把跟瞄和采样所需的数据交给物理步，射手、容差和扳机留在主线程。
        var slot = request.slot;
        var computer = slot != null && slot.fireControl && !request.debug ? fireControl : null;
        var reference = getLevel().isClientSide() ? referenceTube() : chooseReference(aimed, selected);
        if (!getLevel().isClientSide()) publishReference(reference);
        var aim = request.drive;
        motion = new Motion(new WeaponAim(aim.aimPoint(), aim.relativeAim(), aim.mode(), aim.tracking(), false,
                aim.priority()), request.origin, baseTarget, computer, reference, slot == null ? null : slot.sender,
                slot == null ? 0 : slot.revision);
    }

    @Nullable
    private LauncherSubsystem chooseReference(List<LauncherSubsystem> aimed, @Nullable LauncherSubsystem held) {
        var launchers = orderedTubes;
        boolean ripple = getSelectedFireMode().pattern() == WeaponControllerSubsystemStaticAttr.FireMode.RIPPLE;
        int cursor = this.ripple.cursor();
        // 单管装填期间也可采样位姿，主线程可在装填完成的当刻直接配对。
        if (launchers.size() == 1) return launchers.getFirst();
        if (ripple && held != null && aimed.contains(held) && held.isFireReady()) return held;
        // 轮射按整组装配顺序解释游标。候选增减不能改变下标的含义。
        LauncherSubsystem fallback = null;
        for (int offset = 0; offset < launchers.size(); offset++) {
            var launcher = launchers.get(((ripple ? cursor : 0) + offset) % launchers.size());
            if (!launcher.isFireReady()) continue;
            if (!ripple || aimed.contains(launcher)) return launcher;
            if (fallback == null) fallback = launcher;
        }
        return fallback;
    }

    private void publishFire(LauncherSubsystem launcher, ShotRequest request) {
        int priority = request.drive.priority();
        sendSignalToTarget(launchers.get(launcher), SignalPins.FIRE_COMMAND, launcher,
                new LauncherSubsystem.FireCommand(request.execution, true, shotOwner, priority, request));
    }

    /** 物理步失去指向，仅释放本控制器的炮塔轴。发射管的归属在主线程结算。 */
    private void releaseTurrets() {
        for (var entry : turrets.entrySet()) {
            sendSignalToTarget(entry.getValue(), SignalPins.TARGET_ROTATION, entry.getKey(), EmptySignal.INSTANCE);
        }
    }

    /**
     * 主线程选出生效的控制来源，每刻对胜出信号采样一次，独立决定是否跟踪。<br>
     * 候选是 {@code control_inputs} 全部频道里的有效信号，按三键排序取第一项（{@link #rankedInputSlots}）；
     * 全部越级量为 0 时退化为"按列表顺序取第一个有效信号"。必须扫完——排在后面的频道可能带着更大的越级量。
     * <p>
     * 只合并同一发送者、代次和瞄准意图的有效扳机。记录每一路按下时的许可，以便即时收回。
     *
     * @param rankedInputs 本次所有有效频道，按越级量、档位和发送者排序
     * @return 主线程本次仲裁的控制快照，无输入时为空
     */
    @Nullable
    private ControlSlot selectControlInput(List<RankedInputSlot> rankedInputs) {
        if (rankedInputs.isEmpty()) return null;
        RankedInputSlot best = rankedInputs.getFirst();
        AimInputSignal aim = toAimInput(best.entry.getValue());
        if (aim == null) return null;
        ISignalSender sender = best.entry.getKey();
        Map<String, Float> triggers = new HashMap<>();
        for (var slot : rankedInputs) {
            if (slot.entry.getKey() == sender && slot.entry.getValue() instanceof AimInputSignal other
                    && other.firing && aim.sameIntent(other)) {
                triggers.put(slot.channel, tolerance(other));
            }
        }
        aim = aim.withFiring(!triggers.isEmpty());
        boolean track = attr.staticAttribute.isTrackLockedTarget();
        boolean compute = fireControl != null && !debugAutoFire && aim.origin.fireControl()
                && (!(sender instanceof AbstractSubsystem source) || belongsToThisAssembly(source));
        Vec3 lockPoint = null;
        if ((track || compute) && aim.target != null && aim.target.isLockable() && aim.target.sample(1f, lockSample)) {
            lockPoint = new Vec3(lockSample.x, lockSample.y, lockSample.z);
        }
        WeaponAim base = WeaponAim.resolve(aim, track ? lockPoint : null);
        var result = compute ? fireControl.tick(sender, aim, base, lockPoint, lockSample) : null;
        return new ControlSlot(sender, best.channel, best.priority, aim.origin.revision(), base, compute, result,
                aim, Map.copyOf(triggers));
    }

    /** 本刻唯一胜出的输入。目标采样、扳机合并和撤权复核都由主线程完成。 */
    private record ControlSlot(ISignalSender sender, String channel, int priority, long revision, WeaponAim aim,
                               boolean fireControl,
                               @Nullable WeaponFireControl.Result result, AimInputSignal input,
                               Map<String, Float> triggers) {
    }

    /**
     * 扣弹与显示前只核对获准的槽位。撤回输入、换组或换锁可立即作废旧指令，
     * 新来源和新目标必须等待主线程仲裁。
     *
     * @return 仍可执行的指令，无输入或已撤回时为空
     */
    @Nullable
    private ControlSlot currentControl() {
        var slot = publishedControl;
        if (slot == null || !isSenderUsable(slot.sender)) return null;
        AimInputSignal live = getSignalValueFrom(slot.channel, SignalPins.AIM_FIRE, slot.sender);
        return live != null && sameSource(slot, live) ? slot : null;
    }

    /**
     * 主线程校验手动测距解与最新视线是否匹配。
     *
     * @param slot 主线程发布的胜出指令
     * @return 最新手瞄点，单位为格，跟踪或无修正时直接使用本刻指向
     */
    private Vec3 liveManualPoint(ControlSlot slot) {
        if (!slot.aim.tracking() && slot.result != null && slot.result.command() != null) {
            AimInputSignal input = getSignalValueFrom(slot.channel, SignalPins.AIM_FIRE, slot.sender);
            if (input != null) return input.aimPoint;
        }
        return slot.aim.aimPoint();
    }

    /** 只允许主线程曾选中的扳机继续生效。按住期间可以收紧，重新放宽须等待下次仲裁。 */
    private float triggerTolerance(@Nullable ControlSlot slot) {
        if (slot == null || slot.triggers.isEmpty()) return -1;
        AimInputSignal winner = getSignalValueFrom(slot.channel, SignalPins.AIM_FIRE, slot.sender);
        if (winner == null || !sameSource(slot, winner)) return -1;
        float result = -1;
        for (var entry : slot.triggers.entrySet()) {
            AimInputSignal live = getSignalValueFrom(entry.getKey(), SignalPins.AIM_FIRE, slot.sender);
            if (live == null || !live.firing || !winner.sameIntent(live)) continue;
            result = Math.max(result, Math.min(entry.getValue(), tolerance(live)));
        }
        return result;
    }

    private float tolerance(AimInputSignal input) {
        return input.aimToleranceDeg == null ? attr.staticAttribute.getAimToleranceDeg() : input.aimToleranceDeg;
    }

    /** 比较身份和代次，物理线程不解引用活动目标。 */
    private static boolean sameSource(ControlSlot slot, AimInputSignal live) {
        return slot.revision == live.origin.revision() && slot.input.origin.observer() == live.origin.observer()
                && slot.input.target == live.target && java.util.Objects.equals(slot.input.positionTarget, live.positionTarget)
                && slot.input.origin.fireControl() == live.origin.fireControl();
    }

    /** 依既有三键顺序保存的一格有效控制信号。 */
    private record RankedInputSlot(String channel, Map.Entry<ISignalSender, Object> entry, int priority, int tier) {
    }

    /** 控制读取点能消费的值：完整决策，或只瞄不开火的裸世界点。 */
    private static boolean isAimInput(Object value) {
        return value instanceof AimInputSignal || value instanceof Vec3 || value instanceof Vector3f;
    }

    /**
     * 把频道值读成一次决策；裸世界点按"只瞄不开火"处理。
     *
     * @param value 频道里的信号值
     * @return 有效决策。类型不匹配或坐标非有限时为 {@code null}
     */
    @Nullable
    private static AimInputSignal toAimInput(@Nullable Object value) {
        AimInputSignal aim = switch (value) {
            case AimInputSignal signal -> signal;
            case Vec3 point -> new AimInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD);
            case Vector3f point -> new AimInputSignal(new Vec3(point.x, point.y, point.z), Vec2.ZERO, AimTargetState.Mode.WORLD);
            case null, default -> null;
        };
        if (aim == null || !TargetLockSensor.finite(aim.aimPoint)
                || (aim.aimOrigin != null && !TargetLockSensor.finite(aim.aimOrigin))) return null;
        return aim;
    }

    /** 按越级量降序、频道档位降序、发送者稳定身份升序排列全部有效控制信号。 */
    private List<RankedInputSlot> rankedInputSlots(List<String> channels, Predicate<Object> usable) {
        List<RankedInputSlot> ranked = new ArrayList<>();
        for (int i = 0; i < channels.size(); i++) {
            int tier = channels.size() - i;
            String channel = channels.get(i);
            SignalChannel sigChannel = getSignalInputChannels().get(SignalPins.AIM_FIRE.slotKey(channel));
            if (sigChannel == null || sigChannel.isEmpty()) continue;
            for (Map.Entry<ISignalSender, Object> entry : sigChannel.entrySet()) {
                if (!isSenderUsable(entry.getKey()) || !usable.test(entry.getValue())) {
                    continue;
                }
                ranked.add(new RankedInputSlot(channel, entry, sigChannel.priorityOf(entry.getKey()), tier));
            }
        }
        ranked.sort((left, right) -> {
            int byPriority = Integer.compare(right.priority(), left.priority());
            if (byPriority != 0) return byPriority;
            int byTier = Integer.compare(right.tier(), left.tier());
            if (byTier != 0) return byTier;
            return ISignalSender.compareSenders(left.entry().getKey(), right.entry().getKey());
        });
        return ranked;
    }

    /** 发送者还在：子系统已摧毁、已失活或所在 SubPart 已被移除的槽位不算候选。 */
    private static boolean isSenderUsable(ISignalSender sender) {
        return !(sender instanceof AbstractSubsystem source
                && (!source.isActive() || source.isDestroyed() || source.getSubPart().isRemoved));
    }

    /**
     * 物理线程分别驱动全部 control_outputs 已发现执行器。<br>
     * 稳定轴使用各自的枢轴与参考对世界点求角；无稳轴直接采用绝对目标，
     * 不从实际角继续累计，也不把某个炮管的执行角复制给其他机构。
     * 目标模式下两轴均由锁定目标与操作者角偏移解算，不按稳定模式分轴。
     *
     * @param input 本步选中的完整目标，角度以弧度表示
     */
    private void driveAim(WeaponAim input, @Nullable AimTelemetry recorder) {
        float dt = 1f / getPhysicsLevel().getTps();
        for (var entry : turrets.entrySet()) {
            TurretDriverSubsystem driver = entry.getKey();
            if (!driver.isActive() || driver.isDestroyed()) {
                sendSignalToTarget(entry.getValue(), SignalPins.TARGET_ROTATION, driver, EmptySignal.INSTANCE);
                continue;
            }
            RotationSignal command = driver.computeAimCommand(input, dt);
            sendSignalToTarget(entry.getValue(), SignalPins.TARGET_ROTATION, driver, command);
            if (recorder != null) recorder.recordDemand(driver, command);
        }
    }

    /**
     * 物理线程从既有 control_outputs 发现结果采样炮镜所用的机构。<br>
     * 优先选择直接驱动炮镜宿主的高低机，再匹配支承同一炮塔的方向机；
     * 带后坐子部件等间接挂载使用同 WC 的首套有效机构。一体驱动器同时提供两轴。
     * 该选择仅服务输入初始化与 HUD，WC 的执行分发仍遍历全部已发现驱动器。
     */
    @Nullable
    public AimGeometrySnapshot sampleAimGeometry(SightSubsystem sight) {
        New6Dof[] joints = aimJoints(sight);
        return joints == null ? null : JointAimGeometry.sample(joints[0], joints[1],
                sight.getSubPart().getLocatorWorldTransform(sight.sightAttr.locator));
    }

    /**
     * 主线程／渲染线程读取同一帧的机构几何与实际角。<br>
     * getBodyA/B 和 owner 只读取 Java 对象身份；基座、炮镜位姿均来自已发布挂点的插值，
     * 不读取 native 变换或关节角。返回值仅供输入限幅与绘制，不写电机目标。
     */
    @Nullable
    public AimGeometrySnapshot sampleAimGeometry(SightSubsystem sight, float partialTick) {
        AimGeometrySnapshot geometry = sight.getAimGeometry();
        New6Dof[] joints = geometry == null ? null : aimJoints(sight);
        if (joints == null) {
            return null;
        }
        var rootBody = joints[0] != null ? joints[0].getBodyB() : joints[1].getBodyA();
        if (!(PhysicsBodyExtensionKt.getOwner(rootBody) instanceof SubPart base)) {
            return null;
        }
        var mount = base.getLerpedLocatorWorldTransform("", partialTick);
        return geometry.atPose(new AimPose(SparkMathKt.toVec3(mount.getTranslation()), mount.getRotation()),
                sight.samplePose(partialTick));
    }

    /** 按已有绑定和宿主关系选择关节；数组依次为方向机、高低机，缺失轴为 null。 */
    @Nullable
    private New6Dof[] aimJoints(SightSubsystem sight) {
        List<TurretDriverSubsystem> drivers = turrets.keySet().stream()
                .filter(driver -> driver.isActive() && !driver.isDestroyed() && !driver.getSubPart().isRemoved
                        && driver.connector != null && driver.connector.joint instanceof New6Dof)
                .sorted(Comparator.comparing(TurretDriverSubsystem::getName)).toList();
        TurretDriverSubsystem pitch = drivers.stream().filter(TurretDriverSubsystem::hasPitchAxis)
                .min(Comparator.comparingInt(driver -> {
                    New6Dof joint = (New6Dof) driver.connector.joint;
                    return (driver.hasYawAxis() ? joint.getBodyA() : joint.getBodyB()) == sight.getSubPart().body ? 0 : 1;
                })).orElse(null);
        New6Dof pitchJoint = pitch == null ? null : (New6Dof) pitch.connector.joint;
        New6Dof yawJoint = pitch != null && pitch.hasYawAxis() ? pitchJoint : drivers.stream()
                .filter(TurretDriverSubsystem::hasYawAxis)
                .map(driver -> (New6Dof) driver.connector.joint)
                .filter(joint -> pitchJoint == null || joint.getBodyA() == pitchJoint.getBodyA())
                .findFirst().orElse(null);
        if (yawJoint == null && pitchJoint == null) {
            return null;
        }
        return new New6Dof[]{yawJoint, pitchJoint};
    }

    // ==================== 输入信号 ====================

    /**
     * 主线程只取胜出信号的有效射手；无人操作时使用载具代理。
     * 客户端不读取服务端乘员引用，也不为表现层构造攻击来源。
     *
     * @param aim 本刻胜出的瞄准信号
     * @return 本步发射命令使用的攻击来源；客户端或代理缺失时为 {@code null}
     */
    @Nullable
    private LivingEntity selectShotOwner(AimInputSignal aim) {
        if (getLevel().isClientSide()) return null;
        if (aim.origin.observer() instanceof LivingEntity shooter
                && shooter.isAlive() && !shooter.isRemoved()) return shooter;
        return vehicleActor();
    }

    /** 服务端获取无人操作时的攻击来源，代理不存在或已移除时返回空。 */
    @Nullable
    private LivingEntity vehicleActor() {
        if (getLevel().isClientSide()) return null;
        if (getOwner().getSubPart().part.assembly instanceof VehicleCore vehicle) {
            MMVehicleEntity actor = vehicle.getActorEntity();
            if (actor != null && !actor.isRemoved()) return actor;
        }
        return null;
    }

    /** 每次投递时捕获按下沿。瞄准重发、同站跨槽与同刻松开不能重复或吞掉一次按下。 */
    @Override
    public SignalResult onSignalUpdated(String channel, SignalPin<?> pin, ISignalSender sender) {
        if (pin == SignalPins.AIM_FIRE && !getLevel().isClientSide()
                && attr.staticAttribute.getControlInputs().contains(channel)) {
            AimInputSignal live = getSignalValueFrom(channel, SignalPins.AIM_FIRE, sender);
            if (live != null && live.firing) {
                if (down.add(sender)) presses.putIfAbsent(sender, channel);
            } else if (down.contains(sender) || live == null || live.isViewOnly()) {
                boolean authorized = live != null && !live.isViewOnly();
                boolean held = false;
                for (String other : attr.staticAttribute.getControlInputs()) {
                    if (channel.equals(other)) continue;
                    var input = getSignalValueFrom(other, SignalPins.AIM_FIRE, sender);
                    if (input != null && !input.isViewOnly()) {
                        authorized = true;
                        held |= input.firing;
                    }
                }
                if (!held) {
                    down.remove(sender);
                    if (blocked == sender) blocked = null;
                }
                if (!authorized) abortTrigger(sender);
            }
        }
        return super.onSignalUpdated(channel, pin, sender);
    }

    void abortTrigger(ISignalSender source) {
        presses.remove(source);
        if (publishedControl != null && publishedControl.sender == source) cancelSequence();
        if (down.contains(source)) blocked = source;
    }

    /** 主线程仲裁后只消费胜者的输入。已受理的点射在松开后沿用当前获权瞄准，逐发再核对。 */
    private float beginFire(@Nullable ControlSlot previous, @Nullable ControlSlot slot) {
        if (slot == null || slot.input.isViewOnly() || debugAutoFire) {
            cancelSequence();
            presses.clear();
            return -1;
        }
        if (previous == null || previous.sender != slot.sender || previous.revision != slot.revision
                || previous.input.origin.observer() != slot.input.origin.observer()) cancelSequence();
        String channel = presses.get(slot.sender);
        presses.clear();
        if (blocked == slot.sender) return -1;
        var press = channel == null ? null : getSignalValueFrom(channel, SignalPins.AIM_FIRE, slot.sender);
        boolean pressed = press != null && !press.isViewOnly() && slot.input.sameIntent(press);
        float held = triggerTolerance(slot);
        boolean requested = sequence.begin(getSelectedFireMode(), held >= 0, pressed);
        if (!sequence.continuing()) clearAssignment();
        else refreshAssignment();
        if (!requested) return -1;
        return held >= 0 ? held : tolerance(slot.input);
    }

    /** 主线程在切换选态、失权或中止输入时同步释放射击额度和本轮目标。 */
    private void cancelSequence() {
        sequence.cancel();
        clearAssignment();
    }

    /** 主线程释放尚未提交的单锁分配，已出膛的弹持有独立引用。 */
    private void clearAssignment() {
        assigned = false;
        assignedPoint = null;
        assignedTarget = null;
        assignedIdentity = null;
    }

    /** 主线程逐刻更新本轮最后有效点，失效后只保留坐标。 */
    private void refreshAssignment() {
        if (assignedTarget == null) return;
        if (assignedTarget instanceof PositionTarget fixed) {
            assignedPoint = fixed.position();
        } else if (assignedIdentity != null && assignedIdentity.resolve(getLevel()) == assignedTarget
                && assignedTarget.isLockable() && assignedTarget.sample(1f, lockSample)) {
            if (assignedPoint == null || assignedPoint.x != lockSample.x || assignedPoint.y != lockSample.y
                    || assignedPoint.z != lockSample.z) {
                assignedPoint = new Vec3(lockSample.x, lockSample.y, lockSample.z);
            }
        } else {
            assignedTarget = null;
            assignedIdentity = null;
        }
    }

    void finishFire() {
        sequence.finishTick();
        if (!sequence.continuing()) clearAssignment();
    }

    /** 事件车道接收 {@link SignalPins#AMMO_SELECT} 切弹指令，按当前 {@link SignalPins#AIM_FIRE} 归属授权。 */
    @Override
    public void onSignalEvent(String channelName, SignalPin<?> pin, ISignalSender sender,
                              @Nullable Object payload, int priority) {
        if (getLevel().isClientSide() || !isActive() || isDestroyed()) return;
        if (pin != SignalPins.AMMO_SELECT) return;
        if (!attr.staticAttribute.getControlInputs().contains(channelName)) return;
        if (!(payload instanceof KeyInputMapping inputType)) return;
        if (!isSenderUsable(sender)) return;
        if (!isAuthorizedForAmmoSelect(sender, priority)) return;
        switch (inputType) {
            case NEXT_AMMO_TYPE -> cycleSelectedBelt(false, priority);
            case PREV_AMMO_TYPE -> cycleSelectedBelt(true, priority);
            case SELECT_AMMO_TYPE_1 -> selectBeltAt(0, priority);
            case SELECT_AMMO_TYPE_2 -> selectBeltAt(1, priority);
            case SELECT_AMMO_TYPE_3 -> selectBeltAt(2, priority);
            case SELECT_AMMO_TYPE_4 -> selectBeltAt(3, priority);
            default -> {
            }
        }
    }

    private boolean isAuthorizedForAmmoSelect(ISignalSender sender, int priority) {
        List<RankedInputSlot> ranked = rankedInputSlots(attr.staticAttribute.getControlInputs(),
                WeaponControllerSubsystem::isAimInput);
        if (!ranked.isEmpty()) {
            RankedInputSlot owner = ranked.getFirst();
            return owner.entry().getKey() == sender || priority > owner.priority();
        }
        ControlSlot slot = currentControl();
        return slot == null || slot.sender == sender || priority > slot.priority;
    }

    /** 按可用弹链列表的稳定顺序直选；不存在对应条目时保留当前选择。 */
    private void selectBeltAt(int index, int priority) {
        if (index < 0 || index >= availableBelts.size()) return;
        pendingSelection = availableBelts.get(index).spec();
        selectionPriority = priority;
    }

    /**
     * 获取已瞄准目标的发射器数量。
     *
     * @param target 目标世界坐标
     * @param tolDeg 瞄准容差（度）
     * @return 已瞄准且可用的发射器数量
     */
    public int getAimedLauncherCount(Vec3 target, float tolDeg) {
        if (target == null) return 0;
        int count = 0;
        for (LauncherSubsystem launcher : launchers.keySet()) {
            if (!launcher.isDestroyed() && launcher.isActive() && launcher.isAimedAt(target, tolDeg)) {
                count++;
            }
        }
        return count;
    }

    /**
     * 主线程恢复基础目标，自动补偿依赖当前操作者与本地物理采样，不能从存档恢复。
     *
     * @param data 本控制器的持久数据，目标三坐标单位为格
     */
    @Override
    public void loadData(CompoundTag data) {
        super.loadData(data);
        resetAim();
        if (data.contains("target_x") && data.contains("target_y") && data.contains("target_z")) {
            this.baseTarget = new Vec3(
                    data.getDouble("target_x"),
                    data.getDouble("target_y"),
                    data.getDouble("target_z")
            );
        }
    }

    /**
     * 主线程只保存操作者的基础目标，避免调试开火或在飞制导沿用自动补偿后的指向。
     *
     * @param data 接收本控制器持久状态的数据
     * @return 写入基础状态和可用目标世界坐标的数据，坐标单位为格
     */
    @Override
    public CompoundTag saveData(CompoundTag data) {
        super.saveData(data);
        Vec3 point = baseTarget;
        if (point != null) {
            data.putDouble("target_x", point.x);
            data.putDouble("target_y", point.y);
            data.putDouble("target_z", point.z);
        }
        return data;
    }

    @Override
    public void onAttach() {
        super.onAttach();
        handShake();
        refreshDiscoveredViewpoints();
    }

    /**
     * 主线程在装配体重建控制线路时作废本次火控绑定。
     * 物理线程无法从失效的装配关系继承预测输入或执行结果。
     */
    @Override
    public void onVehicleStructurePreChanged() {
        super.onVehicleStructurePreChanged();
        resetAim();
        fireControl = null;
    }

    /**
     * 主线程在控制线路就绪后重建炮塔、发射器和观察设备的绑定。
     * 弹药池等待各提供者完成发现后再建立。
     */
    @Override
    public void onVehicleStructureChanged() {
        super.onVehicleStructureChanged();
        // 旧绑定随即失效：先整体下掉快照，再按当前接线重新解析。执行器侧的输入槽已由装配体清空。
        this.turrets = Map.of();
        this.launchers = Map.of();
        handShake();
        refreshDiscoveredViewpoints();
        // 载具结构变化后标记重建弹药池，实际重建延迟到下一个 onTick
        needsAmmoPoolUpdate = true;
    }

    /**
     * 主线程发现并绑定下属执行器，遍历全部控制输出频道，用 {@link ISignalSender#resolveTargets(String)}
     * 取终端，按到达频道登记炮塔与发射器。结果以不可变快照整体发布，物理线程只读快照。
     */
    protected void handShake() {
        Map<TurretDriverSubsystem, String> foundTurrets = new LinkedHashMap<>();
        Map<LauncherSubsystem, String> foundLaunchers = new LinkedHashMap<>();
        for (String signalChannel : attr.controlOutputTargets.keySet()) {
            for (Map.Entry<String, List<ISignalReceiver>> arrival : resolveTargets(signalChannel).entrySet()) {
                for (ISignalReceiver terminal : arrival.getValue()) {
                    if (terminal instanceof TurretDriverSubsystem turret) {
                        if (belongsToThisAssembly(turret)) foundTurrets.putIfAbsent(turret, arrival.getKey());
                    } else if (terminal instanceof LauncherSubsystem launcher) {
                        if (!belongsToThisAssembly(launcher)) continue;
                        foundLaunchers.putIfAbsent(launcher, arrival.getKey());
                        needsAmmoPoolUpdate = true;
                    }
                }
            }
        }
        this.turrets = Collections.unmodifiableMap(foundTurrets);
        this.launchers = Collections.unmodifiableMap(foundLaunchers);
        pendingSelection = null;
        orderedTubes = attr.staticAttribute.getFireModes().values().stream()
                .anyMatch(m -> m.pattern() == WeaponControllerSubsystemStaticAttr.FireMode.RIPPLE)
                ? List.copyOf(foundLaunchers.keySet()) : getAllBoundLaunchers();
        ripple.reset();
        var config = attr.staticAttribute.getFireControl();
        this.fireControl = !foundLaunchers.isEmpty() && (config.compensates() || getLevel().isClientSide() && config.predicts())
                ? new WeaponFireControl(this, config) : null;
    }

    private boolean belongsToThisAssembly(AbstractSubsystem subsystem) {
        return subsystem.getSubPart().getPart().assembly == getSubPart().getPart().assembly;
    }

    /**
     * 按 {@link WeaponControllerSubsystemAttr#cameraDiscoveryTargets} 重新解析本火控负责的视点。
     *
     * <p>与 {@link #handShake()} 同两处调用但互不影响：握手只读 {@code control_outputs}。
     * 解析只读接线，不写信号槽、不建输入频道；本类在 attach 之后不调用
     * {@link #resetSignalOutputs()}，因此发现频道不会在运行期被写成空信号。</p>
     *
     * <p><b>调用线程：</b>主线程（attach 与结构变化回调）。</p>
     */
    private void refreshDiscoveredViewpoints() {
        this.discoveredViewpoints = resolveViewpoints(attr.cameraDiscoveryTargets);
    }

    @Override
    public List<String> getAcceptedChannels() {
        return attr.staticAttribute.getControlInputs();
    }

    @Override
    public List<SignalPin<?>> getSignalPins() {
        return SIGNAL_PINS;
    }

    /**
     * 首跳表的两张来源：命令输出与视点发现。<br>
     * 发现表只加频道与目标名，不改变任何命令频道的含义；同一频道出现在两张表里时取有序并集。
     */
    @Override
    public Map<String, List<String>> getTargetNames() {
        Map<String, List<String>> names = new LinkedHashMap<>(attr.controlOutputTargets);
        attr.cameraDiscoveryTargets.forEach((channel, targets) ->
                names.merge(channel, targets, AbstractControllableSubsystem::unionTargets));
        return names;
    }

    /**
     * 武器控制器的按视角布局来自动态属性，因此同一份 {@code definition} 的不同实例
     * 可以各配各的 HUD。字段缺省时取 {@link HudLayout#EMPTY}，解析结果为空。
     */
    @Override
    @Nullable
    public HudLayout hudLayoutFor(HudView view) {
        return IHudHost.resolve(switch (view) {
            case FIRST -> attr.getFirstHudLayout();
            case THIRD -> attr.getThirdHudLayout();
            case SCOPE -> attr.getScopeHudLayout();
        });
    }
}
