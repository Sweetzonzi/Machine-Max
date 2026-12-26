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
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.RotationSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.util.data.KeyInputMapping;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.WeaponControllerSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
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
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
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
     * 主线程与渲染线程读取最近物理步用于判定总偏角的期望点。
     *
     * @return 含已执行补偿及微调的世界点，单位为格，未执行或控制器不可用时为空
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

    /** 最近物理步的期望点 P，供 HUD 判断跟随误差。 */
    private volatile Vec3 targetPosition;
    @Getter(AccessLevel.NONE)
    private final WeaponAim.Tracker tracker = new WeaponAim.Tracker();
    @Getter(AccessLevel.NONE)
    private volatile WeaponRecoil recoil = new WeaponRecoil();
    private volatile Vec3 executionTarget;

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
        if (attr.staticAttribute.getAim().isPresent()) recoil.capture();
    }

    /**
     * 客户端主线程按当前获准的信号源读取后坐角。松开扳机后也呈现本站的回正过程。
     *
     * @param source 当前观察者操控的武器宿主子系统
     * @param partialTick 与枪口射向一致的插值比例，范围 [0, 1]
     * @return 水平向右、垂直向上为正的角度（度），无控制权或无逻辑后坐时为零
     */
    public Vec2 getInterpolatedRecoil(ISignalSender source, float partialTick) {
        if (attr.staticAttribute.getAim().isEmpty() || !isActive() || isDestroyed() || debugAutoFire) return Vec2.ZERO;
        ControlSlot slot = currentControl();
        return slot != null && slot.sender == source ? recoil.interpolate(partialTick) : Vec2.ZERO;
    }

    /** 装配或世界位姿发生跳变时撤销旧请求。普通换人、切锁和松开扳机不调用。 */
    public void resetAim() {
        publishedControl = null;
        targetPosition = executionTarget = null;
        tracker.reset();
        // 旧空间的在途出膛请求只持有该空间的后坐状态。
        recoil = new WeaponRecoil();
    }
    /** 操作者的基础目标供制导、调试和存档使用，禁止将反解的虚拟指向写回这些渠道。 */
    @Getter(AccessLevel.NONE)
    private volatile Vec3 baseTarget;
    /**
     * 当前是否有开火指令。<br>
     * 写点与读点都在 {@link #onPrePhysicsTick()}。主线程确定本刻扳机，物理步核对松开后立即下发，
     * 两者同线程，不需要跨线程可见性修饰。
     */
    private boolean firing = false;

    /**
     * 当前开火的攻击来源取胜出信号的射手，缺失时取载具代理。
     * 客户端恒为 {@code null}，无载具代理时也为 {@code null}。本字段<b>有读点</b>——
     * 开火时它随 {@link LauncherSubsystem.FireCommand} 下发给发射器，成为每发弹丸的 owner。
     * <p>
     * 写点与读点都在物理线程（{@link #onPrePhysicsTick()}），结果冻结到本步发射命令中。
     */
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
     * 调试自动开火在本 tick 的扳机位：主线程按计数器写入，物理步读取。<br>
     * 计数器留在主线程，是因为开火间隔以 tick 为单位；若改到物理步推进，同一份 20 tick 的间隔
     * 会按 tps/20 倍加速。
     */
    private volatile boolean debugFiring = false;

    /**
     * 轮射模式下的轮转位置：下一次从 {@code aimedLaunchers} 的这一个下标开始找能打的管。
     * <p>
     * 它是"位置"而不是"当前管"：每次选中一根管后移到它的下一根，一根都选不中时原地不动，
     * 因此装填中的管只让位一次，不会把轮转推回队首。
     */
    private int rippleIndex = 0;
    /**
     * 轮射模式下的物理子步计时器：{@code > 0} 时持续更新瞄准点并维持当前轮的开火标记，
     * 到 0 才选下一根管。
     */
    private int rippleTickCounter = 0;
    /** 轮射当前持有扳机的发射器；间隔期间持续更新其目标点。 */
    @Nullable
    private LauncherSubsystem rippleFiringLauncher;

    /**
     * 插桩用：上一次记录的开火门状态。{@code 0} 无开火指令，{@code 1} 有指令且至少一根管已瞄准，
     * {@code 2} 有指令但没有可开火的管。<br>
     * 只在状态变化时写一条记录，日志因此能直接读出"扳机按下／松开"与"瞄准门拦下了开火"。
     * <p><b>调用线程：</b>仅物理线程（{@link #onPrePhysicsTick()}）。
     */
    private int traceFireState;

    // ==================== 弹药管理（弹链模式） ====================

    /**
     * 当前选中的弹链规格。<br>
     * 弹药池里有链时不会是 null：{@link #rebuildAmmoPool()} 建池后默认选中排序第一条
     * （顺序见 {@link #BELT_ORDER}），选中的链随结构变化消失时也由它改选。池为空时保持 null
     * ——那时没有可选的链，路由改走无交付规格的兜底供给者。
     * <p>
     * 值是交付规格（满额模板），不含余量：同一份规格的多个供给者共用一个键，余量在读取时现算。
     * <p>
     * 写入点都在主线程：建池时的默认选中与改选、{@link SignalPins#AMMO_SELECT} 切弹事件
     * （{@link #onSignalEvent}）、{@link #cycleSelectedBelt(boolean)}；读取点也在主线程（路由与 HUD 刷新）。
     */
    @Nullable
    private AmmoBelt selectedBelt = null;

    /**
     * 弹链按交付规格排列：先比模式条目（弹种、数量），再比长度、标签与是否回充。<br>
     * 默认选中（{@link #rebuildAmmoPool()} 建池后）、轮切（{@link #cycleSelectedBelt(boolean)}）
     * 与 HUD 列表（{@link #getAvailableBelts()}）共用它，三者因此总是指向同一条链。
     */
    private static final Comparator<AmmoBelt> BELT_ORDER = AmmoBelt::compareSpec;

    /**
     * 选中弹链的同步镜像（服务端 → 客户端）。<br>
     * 值是交付规格本身，空值表示当前没有可选的弹链。选择本身只在服务端决定：客户端读到的
     * {@link #selectedBelt} 来自本条同步值，因此 HUD 高亮的选项卡与实际供弹的弹链总是同一条。
     */
    private static final EntityDataAccessor<Optional<AmmoBelt>> SELECTED_BELT =
            SynchedEntityData.defineId(WeaponControllerSubsystem.class, MMEntityDataSerializers.getOPTIONAL_AMMO_BELT());

    /**
     * 客户端收到选择、但弹药池还没建起来时暂存的规格。<br>
     * 建池依赖装弹机在结构变化阶段的发现结果，发现与同步值谁先到不确定；暂存后在 {@link #onTick()} 里重试落地，
     * 不因为一次"池里还没有这条链"就把选择丢掉。
     */
    @Nullable
    private AmmoBelt pendingSelectedBelt = null;

    /**
     * 聚合弹药池快照。<br>
     * key = 交付规格，value = 提供该规格的所有 Loader 条目（按装填速度升序）。
     * 载具结构变化时由 onVehicleStructureChanged 触发完整重建，volatile 保证跨线程可见。
     */
    private volatile Map<AmmoBelt, List<RouteEntry>> ammoPool = Map.of();

    /**
     * 自上次完整重建以来的 tick 计数，用于每 10 tick 轻量刷新 availableCount。
     */
    private int tickSincePoolRebuild = 0;

    /**
     * 是否需要重建弹药池。<br>
     * 载具结构变化或发现新 Launcher 时设为 true，在下一个 onTick() 中执行实际重建。<br>
     * 延迟重建确保 handshake 回调（Loader → Launcher 注册）已完成，
     * 避免路由时 supplierChannels 为空。
     */
    private boolean needsAmmoPoolUpdate = true;

    /**
     * 弹药池条目：一条路、它的交付规格与此刻可申请的数量。<br>
     * 池是"HUD 弹链选项卡与数量"的数据源，控制器级、跨所有管共享，因此条目里<b>不存逐消费者的量</b>
     * （例如某根管的预计耗时）——那等于把一根管的估计贴到所有管上。路由不读池，它从
     * {@code launcher.getRoutes()} 取候选并现算代价。
     */
    public record RouteEntry(
            AmmoPath route,                    // 一条路：运输者 + 提供者
            AmmoBelt belt,                     // 该提供者的交付规格（满额模板）
            int availableCount                 // 该提供者此刻可申请的数量
    ) {
        /** 该条的提供者（HUD 的计数与文案都读它）。 */
        public IAmmoSupplier provider() {
            return route.provider();
        }
    }

    public WeaponControllerSubsystem(ISubsystemHost owner, String name, WeaponControllerSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
    }

    // ==================== 同步数据 ====================

    /**
     * 定义选中弹链的同步项。<br>
     * 与基类的耐久/激活/摧毁位合并成同一张表，由基类每 tick 打包推送；载具刚在客户端建好时
     * 由 {@code SubsystemController.pushAllTo} 补一份全量快照。
     */
    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(SELECTED_BELT, Optional.empty());
    }

    /**
     * 同步值落地（客户端）。<br>
     * 只跟随服务端的选择，不自行改选：池里还没有这条链时先暂存，由 {@link #onTick()} 重试。
     */
    @Override
    public void onSyncedDataUpdated(@NotNull EntityDataAccessor<?> dataAccessor) {
        super.onSyncedDataUpdated(dataAccessor);
        if (getLevel().isClientSide() && dataAccessor.equals(SELECTED_BELT)) {
            applySyncedBelt(getSynchedData().get(SELECTED_BELT).orElse(null));
        }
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

        // 客户端：选择值可能先于弹药池到达（建池要等装弹机发现完成），池建好后把暂存的键串落地
        if (getLevel().isClientSide() && pendingSelectedBelt != null) {
            applySyncedBelt(pendingSelectedBelt);
        }

        // 调试自动开火：周期性发射，由 debugTriggerInterval / debugFireDuration 控制。
        // 计数器在本方法推进，物理步只读结果，开火间隔因此仍以 tick 为单位。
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

        // 弹药路由：与装弹机的装填计时、发射器的取弹同在主线程
        routeAmmoToLaunchers();

        // 每 10 tick 轻量刷新弹药池 availableCount
        tickSincePoolRebuild++;
        if (tickSincePoolRebuild >= 10) {
            tickSincePoolRebuild = 0;
            refreshAmmoPoolCounts();
        }
    }

    /**
     * 主线程在弹药路由、取弹和目标保持完成后解算本游戏刻。
     * 执行只取决于控制权和型号能力，与 HUD 的显示状态无关。
     */
    @Override
    public void onPostTick() {
        super.onPostTick();
        publishedControl = isActive() && !isDestroyed() ? selectControlInput(rankedInputSlots(
                attr.staticAttribute.getControlInputs(), WeaponControllerSubsystem::isAimInput)) : null;
    }

    /**
     * 物理线程按胜出来源生成本步执行指向，并据此驱动炮塔、检查容差和下发发射请求。
     * 扳机及在飞制导目标始终来自基础输入，反解只影响本步的武器指向。
     */
    @Override
    public void onPrePhysicsTick() {
        super.onPrePhysicsTick();

        // 物理步只读取主线程发布的指令，不解析目标或访问发送者的观测设备。
        ControlSlot control = currentControl();
        WeaponAim input = control == null ? null : control.aim;
        Vec3 guidance = input == null ? (debugAutoFire ? baseTarget : null) : input.aimPoint();
        baseTarget = guidance;
        WeaponFireControl computer = fireControl;
        boolean useComputer = computer != null && control != null && control.fireControl && !debugAutoFire;
        WeaponAim command = useComputer ? computer.command(control.result, input, liveManualPoint(control)) : input;
        Vec3 target = command == null ? guidance : command.aimPoint();
        var staticAttr = attr.staticAttribute;
        float allowed = debugAutoFire ? (debugFiring ? staticAttr.getAimToleranceDeg() : -1) : triggerTolerance(control);
        this.firing = allowed >= 0;
        this.shotOwner = firing ? (control != null ? control.shooter : vehicleActor()) : null;
        AimTelemetry recorder = aimTelemetry;
        if (recorder != null) {
            var physics = getPhysicsLevel();
            recorder.beginStep(physics.getTickCount(), physics.getTps(), input, target);
        }
        var aim = staticAttr.getAim().orElse(null);
        WeaponRecoil station = aim == null ? null : recoil;
        double dt = 1.0 / getPhysicsLevel().getTps();
        if (station != null) station.advance(aim, dt);
        Vec3 execution = null;
        if (isActive() && !isDestroyed() && target != null && TargetLockSensor.finite(target)) {
            Vec3 origin = control == null ? null : control.input.aimOrigin;
            execution = aim == null ? target : tracker.step(origin, target, aim.maxAngularVelocity(), dt);
            if (station != null && execution != null) execution = station.apply(origin, execution);
        }
        if (execution == null) {
            targetPosition = executionTarget = null;
            firing = false;
            shotOwner = null;
            if (computer != null) computer.release();
            pushGuidanceTargets(null);
            releaseAllControl();
            rippleFiringLauncher = null;
            return;
        }
        if (computer != null && !useComputer) computer.release();
        int aimPriority = input == null ? 0 : input.priority();
        var request = new ShotRequest(control, target, execution, firing ? allowed : staticAttr.getAimToleranceDeg(), station);
        WeaponAim drive = command == null
                ? new WeaponAim(execution, Vec2.ZERO, AimTargetState.Mode.WORLD, false, firing, 0)
                : execution == target ? command : new WeaponAim(execution, command.relativeAim(), command.mode(),
                        command.tracking(), command.firing(), command.priority());
        driveAim(drive, recorder);

        // ② 筛选瞄准目标的发射器
        List<LauncherSubsystem> aimedLaunchers = new ArrayList<>();
        for (LauncherSubsystem launcher : launchers.keySet()) {
            if (launcher.isDestroyed() || !launcher.isActive()) continue;
            if (launcher.canAim(request)) {
                aimedLaunchers.add(launcher);
            }
        }

        // ③ 按射击模式开火
        int traceState = !firing ? 0 : (aimedLaunchers.isEmpty() ? 2 : 1);
        if (traceState != traceFireState) {
            String event = traceState == 0 ? "trigger-up"
                    : traceFireState == 0 ? "trigger-down"
                    : traceState == 1 ? "trigger-aim"
                    : "trigger-noaim";
            WeaponTrace.log(getLevel(), "{} controller={} aimed={} target={}", event, name,
                    aimedLaunchers.size(), target);
            traceFireState = traceState;
        }
        if (firing && !aimedLaunchers.isEmpty()) {
            switch (staticAttr.getDefaultFireMode()) {
                case SALVO -> fireSalvo(aimedLaunchers, request, aimPriority);
                case RIPPLE -> fireRipple(aimedLaunchers, request, aimPriority);
            }
        } else {
            // 目标继续下发以供发射器渐进瞄准；仅撤销开火意图。
            publishLauncherCommands(request, aimPriority, List.of());
            if (!firing) {
                rippleTickCounter = 0;
                rippleIndex = 0;
            } else if (rippleTickCounter > 0) {
                rippleTickCounter--;
            }
            rippleFiringLauncher = null;
        }

        // ④ 向受控发射器推送制导目标（瞄准点）——在飞制导弹据此持续修正
        pushGuidanceTargets(guidance);
        targetPosition = target;
        executionTarget = execution;
        if (useComputer) computer.capture(control.sender, control.revision, aimedLaunchers, rippleFiringLauncher, rippleIndex);
    }

    @Override
    public void onPostPhysicsTick() {
        super.onPostPhysicsTick();
        recoil.finishStep();
        AimTelemetry recorder = aimTelemetry;
        if (recorder != null) {
            recorder.sampleStep(getPhysicsLevel().getTickCount(), this, turrets.keySet(), launchers.keySet());
        }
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

    /**
     * 向所有受控发射器推送制导目标点，并让其转发给本发射器打出的在飞制导弹。
     * <p>
     * 目标点是<b>世界坐标</b>（不一定是实体），可能每物理步变化；{@code null} 表示无目标，
     * 此时在飞制导弹交回纯弹道。首期同一发射器打出的所有制导弹共享同一瞄准点。
     * <p>
     * <b>调用线程：</b>物理线程（{@link #onPrePhysicsTick()}）——与
     * {@code LauncherSubsystem.onPrePhysicsTick()} 同处物理线程 tick，
     * 因此目标推送是对投射物 SoA 的物理线程直写，无需队列。
     *
     * @param target 瞄准点世界坐标，{@code null} = 无目标
     */
    private void pushGuidanceTargets(@Nullable Vec3 target) {
        for (LauncherSubsystem launcher : launchers.keySet()) {
            launcher.setGuidanceTarget(target);
            launcher.updateGuidedTargets();
        }
    }

    // ==================== 弹药管理（弹链模式） ====================

    /**
     * 弹药池完整重建。<br>
     * 由 onVehicleStructureChanged() 和首次初始化触发：遍历所有 launcher 的
     * {@link LauncherSubsystem#getRoutes()}，按交付规格分组。<br>
     * 池是"HUD 弹链选项卡 + 弹链选择"的数据源，条目只描述"哪条路给哪种弹链、此刻还有多少"；路由不读池
     * ——它从 {@code launcher.getRoutes()} 取候选并现算代价（见 {@link #findSupplier}），因为池是控制器级、
     * 跨所有管共享的，装不下逐消费者的量。
     */
    private void rebuildAmmoPool() {
        Map<AmmoBelt, List<RouteEntry>> pool = new HashMap<>();
        Set<IAmmoSupplier> visited = new HashSet<>();

        for (LauncherSubsystem launcher : launchers.keySet()) {
            if (launcher.isDestroyed() || !launcher.isActive()) continue;
            for (AmmoPath route : launcher.getRoutes()) {
                IAmmoSupplier provider = route.provider();
                if (!visited.add(provider)) continue; // 同一台架只进池一次

                AmmoBelt belt = provider.getDeliverySpec();
                if (belt == null) continue;
                pool.computeIfAbsent(belt, k -> new ArrayList<>())
                        .add(new RouteEntry(route, belt, provider.getRemainingCount()));
            }
        }

        this.ammoPool = Collections.unmodifiableMap(pool);
        this.tickSincePoolRebuild = 0;
        selectDefaultBelt();
    }

    /**
     * 保证选中的弹链在池里：未选中或选中的链已消失（结构变化后它的供给者被拆掉）时改选第一条。<br>
     * 池为空时保持 null：没有可选的链，路由随后落到无弹链的兜底供给者。
     * <p>
     * <b>调用线程：</b>主线程（{@link #rebuildAmmoPool()}）。
     */
    private void selectDefaultBelt() {
        if (ammoPool.isEmpty() || ammoPool.containsKey(selectedBelt)) return;
        selectedBelt = ammoPool.keySet().stream().min(BELT_ORDER).orElse(null);
        pushSyncedBelt();
    }

    /**
     * 轻量刷新弹药池 availableCount（不改变结构，仅更新数量）。<br>
     * 每 10 tick 调用一次，通过条目里那条路的提供者获取实时计数。
     */
    private void refreshAmmoPoolCounts() {
        Map<AmmoBelt, List<RouteEntry>> pool = this.ammoPool;
        if (pool.isEmpty()) return;
        Map<AmmoBelt, List<RouteEntry>> updated = new HashMap<>();
        for (Map.Entry<AmmoBelt, List<RouteEntry>> entry : pool.entrySet()) {
            AmmoBelt belt = entry.getKey();
            List<RouteEntry> updatedEntries = new ArrayList<>(entry.getValue().size());
            for (RouteEntry le : entry.getValue()) {
                updatedEntries.add(new RouteEntry(le.route(), le.belt(),
                        le.provider().getRemainingCount()));
            }
            updated.put(belt, Collections.unmodifiableList(updatedEntries));
        }
        this.ammoPool = Collections.unmodifiableMap(updated);
    }

    /**
     * 在可用弹链列表中循环切换选中的弹链。
     */
    private void cycleSelectedBelt(boolean reverse) {
        List<AmmoBelt> belts = getAvailableBelts();
        if (belts.isEmpty()) {
            selectedBelt = null;
        } else {
            int idx = belts.indexOf(selectedBelt);
            if (idx < 0) {
                // 未选中，或选中的链已不在池里：从第一条开始
                selectedBelt = belts.getFirst();
            } else {
                int step = reverse ? -1 : 1;
                selectedBelt = belts.get(Math.floorMod(idx + step, belts.size()));
            }
        }
        pushSyncedBelt();
    }

    /**
     * 把服务端的选择写进同步值（仅服务端）。<br>
     * 客户端读到后经 {@link #applySyncedBelt(String)} 落到本机的 {@link #selectedBelt}。
     */
    private void pushSyncedBelt() {
        if (getLevel().isClientSide()) return;
        getSynchedData().set(SELECTED_BELT, Optional.ofNullable(selectedBelt));
    }

    /**
     * 客户端落地服务端的选择。<br>
     * 池里已经有这份规格就改选；还没有（同步值先于发现结果到达）就暂存，等 {@link #onTick()} 重试。
     */
    private void applySyncedBelt(@Nullable AmmoBelt spec) {
        if (spec == null) {
            selectedBelt = null;
            pendingSelectedBelt = null;
            return;
        }
        AmmoBelt matched = findBelt(spec);
        if (matched != null) {
            selectedBelt = matched;
            pendingSelectedBelt = null;
        } else {
            pendingSelectedBelt = spec;
        }
    }

    /**
     * 在弹药池里按交付规格找弹链。
     *
     * @return 池里的那份规格；还没有这条链时返回 null
     */
    @Nullable
    private AmmoBelt findBelt(AmmoBelt spec) {
        if (ammoPool.containsKey(spec)) return spec;
        for (AmmoBelt candidate : ammoPool.keySet()) {
            if (AmmoBelt.compareSpec(candidate, spec) == 0) return candidate;
        }
        return null;
    }

    /**
     * 这条路的提供者交付的规格是否就是选中的那条弹链。<br>
     * 规格为 null（没有可交付内容）时不算——没有规格的提供者不进入候选。
     */
    private static boolean deliversBelt(IAmmoSupplier provider, @Nullable AmmoBelt belt) {
        if (belt == null) return true;
        AmmoBelt spec = provider.getDeliverySpec();
        return spec != null && AmmoBelt.compareSpec(spec, belt) == 0;
    }

    /**
     * 这条路的提供者此刻是否能把这一份交到炮闩里：有交付规格，且炮闩接受它。<br>
     * 弹种尚未解码（内容包缺投射物定义）时交付规格本身能解码但炮闩不接受，交给这条判定拒绝。
     */
    private static boolean deliversAccepted(IAmmoSupplier provider, LauncherSubsystem launcher) {
        AmmoBelt spec = provider.getDeliverySpec();
        return spec != null && launcher.canAcceptBelt(spec);
    }

    /**
     * 路是否合法：四个硬条件全部成立才算候选。<br>
     * <ol>
     *   <li>运输者可工作：{@link IAmmoTransporter#isOperational()}</li>
     *   <li>提供者可工作：{@link IAmmoSupplier#isSupplyOperational()}</li>
     *   <li>本管炮闩接受提供者的交付规格：{@link #deliversAccepted}</li>
     * </ol>
     * 第四条"运输者没被别人的作业占着"由调用方按 {@link IAmmoTransporter#isClaimedByOther} 判——它要把
     * 当前路自己排除在外时更好读。硬条件与代价分工固定：条件决定"能不能选"，代价只决定"选哪条"。
     */
    private static boolean isLegal(AmmoPath route, LauncherSubsystem launcher) {
        if (!route.transporter().isOperational()) return false;
        IAmmoSupplier provider = route.provider();
        return provider.isSupplyOperational() && deliversAccepted(provider, launcher);
    }

    /**
     * 一条路的代价，按路缓存：同一次选路内同一条路只算一次（人力路的估价要扫座位，是最贵的一次读）。<br>
     * 缓存随调用丢弃，不跨 tick 保留，也不写回发现表或弹药池。
     */
    private static int cost(AmmoPath route, LauncherSubsystem launcher, Map<AmmoPath, Integer> costs) {
        Integer cached = costs.get(route);
        if (cached != null) return cached;
        int value = launcher.ticksToNextRound(route);
        costs.put(route, value);
        return value;
    }

    /**
     * 路的身份全序：先按运输者、再按提供者的 {@link AmmoRef}（宿主 SubPart ID → 声明序序号）。<br>
     * 只用于代价相等时的决胜，使同一份载具状态下每次摊派的结果一致。
     */
    private static int compareIdentity(AmmoPath a, AmmoPath b) {
        int byTransporter = AmmoRef.ofTransporter(a.transporter()).compareTo(AmmoRef.ofTransporter(b.transporter()));
        if (byTransporter != 0) return byTransporter;
        return AmmoRef.ofProvider(a.provider()).compareTo(AmmoRef.ofProvider(b.provider()));
    }

    /**
     * 当前路是否值得留：合法性判定、选中链成员与代价比较，三段依次判定。<br>
     * <ol>
     *   <li>合法性（四个硬条件）：不成立立刻换路，不等在途的那一发——切链与路由在同一 tick 内先后执行，
     *       推迟一步就会从旧链取到一发与选项卡不符的弹</li>
     *   <li>选中链成员：提供者的交付规格必须就是选项卡上那条链，否则切链后还会从旧链取弹</li>
     *   <li>代价比较：候选严格更早拿到下一份才换，相等或更慢都保持；代价取自
     *       {@link #findSupplier} 建好的同一份局部估价，两条路不会被算两次</li>
     * </ol>
     * 没排上候选时由 {@link #findSupplier} 的兜底分支返回当前路本身，那一路在路由的相等判定处就保持绑定，
     * 不走本方法。
     *
     * @param current   当前指认，可为 null（此时一律该换）
     * @param candidate {@link #findSupplier} 给出的最优候选，非 null 且不等于 current
     * @param belt      选中的弹链，null = 未选
     * @param costs     本次选路的代价缓存（已含两条路）
     * @return true 表示留着当前路
     */
    private boolean isWorthKeeping(LauncherSubsystem launcher, @Nullable AmmoPath current,
                                   AmmoPath candidate, @Nullable AmmoBelt belt,
                                   Map<AmmoPath, Integer> costs) {
        if (current == null || !isLegal(current, launcher)) return false;
        if (!deliversBelt(current.provider(), belt)) return false;
        return cost(candidate, launcher, costs) >= cost(current, launcher, costs);
    }

    /**
     * 为发射器选定一条路：先取选中弹链上的路，没有再退到任意可用的路。<br>
     * 兜底覆盖面更广——同一条频道上也可能出现没有弹链概念的提供者，只认选中链会让它永远选不上。
     * <p>
     * 兜底还有一个前提：<b>选中弹链上确实没有能接这活的提供者</b>。弹链上有人、只是暂时没弹时应当等它，
     * 而不是跑去用别的弹链——否则每 tick 都会在两条弹链之间来回换（换路 → 取消在途交付 → 下个 tick 又
     * 换回来），一发都装不上。守住当前路时同样要求它在选中弹链上：选中链暂时空着就等它再生，不从别的链
     * 借弹，打出去的弹种因此总是选项卡上写的那一种。
     * <p>
     * 候选都是没被占用的运输者（已有别的作业占着的独占运输者不进候选，见
     * {@link IAmmoTransporter#isClaimedByOther}）；排序键是 {@link LauncherSubsystem#ticksToNextRound}
     * ——"沿这条路拿到下一份还要多久"，含人工段的全部加成，与换路比较同源。代价相等时按路的身份决胜。
     *
     * @param costs 每次调用新建的代价缓存，供 {@link #isWorthKeeping} 复用
     * @return 选定的路；无可用路时返回 null
     */
    @Nullable
    private AmmoPath findSupplier(LauncherSubsystem launcher, @Nullable AmmoBelt selectedBelt,
                                  Map<AmmoPath, Integer> costs) {
        List<AmmoPath> routes = launcher.getRoutes();
        List<AmmoPath> beltRoutes = new ArrayList<>(routes.size());
        for (AmmoPath route : routes) {
            if (deliversBelt(route.provider(), selectedBelt)) beltRoutes.add(route);
        }

        List<AmmoPath> usable = new ArrayList<>();
        for (AmmoPath route : beltRoutes) {
            if (isLegal(route, launcher) && !route.transporter().isClaimedByOther(launcher)) usable.add(route);
        }
        boolean beltHasTaker = beltRoutes.stream().anyMatch(route -> isLegal(route, launcher));
        if (usable.isEmpty() && !beltHasTaker) {
            for (AmmoPath route : routes) {
                if (usable.contains(route)) continue;
                if (isLegal(route, launcher) && !route.transporter().isClaimedByOther(launcher)) usable.add(route);
            }
        }
        if (usable.isEmpty()) {
            // 没有更该选的：当前路要同时满足"还能供弹"和"在选中弹链上"才守住它。
            // 只判前者会在切到一条暂时空着的链后继续从旧链取弹，打出去的弹种和选项卡对不上。
            AmmoPath current = launcher.getCurrentRoute();
            if (current == null || !isLegal(current, launcher)) return null;
            return deliversBelt(current.provider(), selectedBelt) ? current : null;
        }
        return usable.stream()
                .min(Comparator
                        .comparingInt((AmmoPath route) -> cost(route, launcher, costs))
                        .thenComparing((a, b) -> compareIdentity(a, b)))
                .orElse(null);
    }

    /**
     * 弹药路由：为每根管选定一条路（{@link LauncherSubsystem#getCurrentRoute()}）。<br>
     * 由 {@link #onTick()} 在主线程调用，与运输者的装填计时、发射器的取弹同步。
     * <p>
     * <b>两端都执行。</b>指认是装填预测的起点：发射器受理作业要先有一条路，客户端等权威下发就只能晚一个
     * 业务 tick 才受理，服务端那一份已经在推进——它只好改认，而镜像作业永远比服务端晚一拍。两端跑的是
     * 同一套判据（发现结果、本端占用表、本端库存与估价，后两者 P2 起两端各自维护），同一批输入给出同一
     * 对配对，于是同一 tick 受理同一份作业（编号也同号）。
     * <p>
     * 本端选出来的只是一个预测，权威那一对由服务端下发：服务端只在它的选择变化时写
     * {@code ROUTE_TRANSPORTER_ID}／{@code ROUTE_PROVIDER_ID}，客户端在收尾处按整对收口
     * （{@code LauncherSubsystem#applySyncedRoute}）。两端算得一样时那一次是空操作
     * （{@code setCurrentRoute} 比对相等就返回），算得不一样时按权威重新指认并收尾本端的在途预测——
     * 预测的弹种错了比丢一拍进度更糟，所以分歧一律向权威收口。
     */
    private void routeAmmoToLaunchers() {
        if (!isActive() || isDestroyed()) return;

        // 弹药池尚未重建（handshake 未完成），跳过路由，等待下一次 onTick 重建
        if (needsAmmoPoolUpdate) return;

        // 释放：已经不能发射的管不再持有作业，它占的独占运输者必须让给别人。
        // 控制器自己被停用或摧毁时不走这条——发射器的 onTick 在开火指令判定之前就取弹，
        // 机器确实还在被使用，此时释放占用会允许第二根管占上同一台独占运输者。
        for (LauncherSubsystem launcher : new ArrayList<>(launchers.keySet())) {
            if ((launcher.isDestroyed() || !launcher.isActive()) && launcher.getCurrentRoute() != null) {
                launcher.setCurrentRoute(null);
            }
        }

        List<LauncherSubsystem> activeLaunchers = new ArrayList<>();
        for (LauncherSubsystem launcher : launchers.keySet()) {
            if (!launcher.isDestroyed() && launcher.isActive()) activeLaunchers.add(launcher);
        }
        // 按名字排序：launchers 是无序 Map，不定序会让分配结果每 tick 抖动
        activeLaunchers.sort(Comparator.comparing(l -> l.name));

        AmmoBelt belt = selectedBelt;
        for (LauncherSubsystem launcher : activeLaunchers) {
            AmmoPath current = launcher.getCurrentRoute();

            // ① 占用检查：独占运输者已被别的活跃作业占着 → 本管置空（旧存档里的双重绑定由此消解）。
            //    置空收尾的是本管自己的作业，别人的占用不受影响，因此下面重选时那台机器仍不会进候选
            if (current != null && current.transporter().isClaimedByOther(launcher)) {
                launcher.setCurrentRoute(null);
                current = null;
            }

            Map<AmmoPath, Integer> costs = new HashMap<>();
            AmmoPath candidate = findSupplier(launcher, belt, costs);

            // ④ 没有更该选的（含兜底返回当前路）：保持。占用随作业存续，不需要在这里续写
            if (candidate == current || (candidate != null && candidate.equals(current))) continue;

            // ③ 选中弹链上已无合法路：清掉指认，膛内那发照打（退膛是显式操作）
            if (candidate == null) {
                launcher.setCurrentRoute(null);
                continue;
            }

            // ⑤⑥ 当前不合法，或候选严格更早拿到下一份 → 换路；否则保持
            if (isWorthKeeping(launcher, current, candidate, belt, costs)) continue;

            // 换路：setCurrentRoute 内部按身份收尾本管在旧路上的作业。
            // 旧作业的库存从未扣减（扣减只发生在交付那一刻），因此换路不丢失任何一份弹药
            launcher.setCurrentRoute(candidate);
        }

    }

    // ==================== 公开查询方法 ====================

    /**
     * 当前选中的弹链，null = 无选择。
     */
    @Nullable
    public AmmoBelt getSelectedBelt() {
        return selectedBelt;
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

    /**
     * 可用弹链列表，供 HUD 弹种选择菜单。<br>
     * 顺序同 {@link #BELT_ORDER}，也就是默认选中与轮切所用的顺序。
     */
    public List<AmmoBelt> getAvailableBelts() {
        return ammoPool.keySet().stream().sorted(BELT_ORDER).toList();
    }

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

    /**
     * 服务端按可用弹链稳定下标直接切换弹链，与 {@link SignalPins#AMMO_SELECT} 共享同一归属门控。
     *
     * @param index    目标弹链在 {@link #getAvailableBelts()} 中的下标
     * @param sender   请求切弹的发送者（如操作座位）
     * @param priority 发送者在对应频道上的越级量
     * @return 校验通过且下标合法时返回 true
     */
    public boolean selectBeltByIndex(int index, ISignalSender sender, int priority) {
        if (getLevel() == null || getLevel().isClientSide() || !isActive() || isDestroyed()) return false;
        if (!isSenderUsable(sender) || !isAuthorizedForAmmoSelect(sender, priority)) return false;
        List<AmmoBelt> belts = getAvailableBelts();
        if (index < 0 || index >= belts.size()) return false;
        selectedBelt = belts.get(index);
        pushSyncedBelt();
        return true;
    }

    /**
     * 同一步向各管发布的指向和授权。扣弹前可收紧或撤销授权，扣弹后只读本发已绑定的数据。
     * 由所属控制器创建，避免混用别的控制器的射手或扳机。
     */
    final class ShotRequest {
        @Nullable private final ControlSlot slot;
        private final boolean debug;
        final Vec3 target;
        final Vec3 execution;
        final Vec3 origin;
        final float tolerance;
        @Nullable final WeaponFireControl.Result correction;
        /** 物理线程只向这次授权绑定的站施加冲击。 */
        @Nullable final WeaponRecoil station;

        private ShotRequest(@Nullable ControlSlot slot, Vec3 target, Vec3 execution, float tolerance,
                            @Nullable WeaponRecoil station) {
            this.station = station;
            this.slot = slot;
            this.debug = debugAutoFire;
            this.target = target;
            this.execution = execution;
            // 无站级限速的旧输入可缺少眼位，逻辑管此时从控制器安装基座检查穿墙。
            this.origin = slot != null && slot.input.aimOrigin != null ? slot.input.aimOrigin
                    : SparkMathKt.toVec3(getSubPart().getBody().getPhysicsLocation(new Vector3f()));
            this.tolerance = tolerance;
            var computer = fireControl;
            this.correction = computer == null ? null : computer.executing();
        }

        WeaponControllerSubsystem controller() {
            return WeaponControllerSubsystem.this;
        }

        /** 主线程扣弹前复核本次授权。负数表示已撤销。 */
        float liveTolerance() {
            if (!isActive() || isDestroyed()) return -1;
            if (debug) return debugAutoFire && debugFiring ? tolerance : -1;
            if (slot == null || currentControl() != slot) return -1;
            return Math.min(tolerance, triggerTolerance(slot));
        }
    }

    // ==================== 齐射/轮射 ====================

    /**
     * 齐射：所有已瞄准的发射器同时开火。<br>
     * 每根发射器都会收到同一瞄准点；只有通过瞄准门的发射器收到开火标记。
     */
    private void fireSalvo(List<LauncherSubsystem> aimedLaunchers, ShotRequest request, int aimPriority) {
        rippleFiringLauncher = null;
        publishLauncherCommands(request, aimPriority, aimedLaunchers);
    }

    /**
     * 轮射：每一轮只让一根管持有开火标记，两次之间隔 {@code ripple_interval}。<br>
     * 每轮从轮转位置起沿序列找<b>第一根此刻能打的管</b>：装填中、膛内空或换装锁定的管只让位一轮，
     * 这一次发火的机会给后面那根；一根都不能打时本步只更新瞄准点、不标记开火，轮转位置原地不动，
     * 下一物理步再试。一根管的装填因此只影响它自己的那一轮。
     * <p>
     * 能打的判据是 {@link LauncherSubsystem#isFireReady()}——"膛内或可回充弹链有弹，且不在换装中"的
     * 主线程快照，与 HUD 的就绪口径一致。两端各跑一份同条件的选择，客户端的炮口特效因此仍落在本端
     * 选中的那根管上。
     * <p><b>调用线程：</b>物理线程（{@link #onPrePhysicsTick()}）。
     */
    private void fireRipple(List<LauncherSubsystem> aimedLaunchers, ShotRequest request, int aimPriority) {
        if (aimedLaunchers.isEmpty()) return;
        if (rippleTickCounter > 0) {
            rippleTickCounter--;
            List<LauncherSubsystem> firingLaunchers = rippleFiringLauncher != null
                    && aimedLaunchers.contains(rippleFiringLauncher)
                    ? List.of(rippleFiringLauncher)
                    : List.of();
            publishLauncherCommands(request, aimPriority, firingLaunchers);
            return;
        }

        LauncherSubsystem launcher = nextReadyLauncher(aimedLaunchers);
        rippleFiringLauncher = launcher;
        publishLauncherCommands(request, aimPriority,
                launcher == null ? List.of() : List.of(launcher));
        if (launcher == null) return; // 全都在装填：不占轮转位置，下一物理步再试
        // 计数单位是物理子步（onPrePhysicsTick 每子步跑一次），而一游戏 tick 跑 tps/20 个子步：
        // 服务端 100 Hz、客户端 60 Hz，按"每 tick 一步"折算会让同一份 ripple_interval 差出 3～5 倍。
        rippleTickCounter = Math.round(attr.staticAttribute.getRippleInterval() * getPhysicsLevel().getTps());
    }

    /**
     * 物理线程为每根发射器发布包含同一目标点的请求，并用 firing 集合区分持续开火与仅瞄准。
     * 每个发射器都保留本控制器独立的信号槽，轮射切换时不会覆盖其他控制器的请求。
     *
     * @param request 本步期望点、执行点及授权条件
     * @param aimPriority 胜出瞄准来源的频道优先级
     * @param firingLaunchers 本步要求开火的发射器，其余发射器只接收瞄准请求
     */
    private void publishLauncherCommands(ShotRequest request, int aimPriority,
                                         Collection<LauncherSubsystem> firingLaunchers) {
        for (Map.Entry<LauncherSubsystem, String> entry : launchers.entrySet()) {
            sendSignalToTarget(entry.getValue(), SignalPins.FIRE_COMMAND, entry.getKey(),
                    new LauncherSubsystem.FireCommand(request.execution, firingLaunchers.contains(entry.getKey()),
                            shotOwner, aimPriority, request));
        }
    }

    /**
     * 从轮转位置开始沿序列找第一根此刻能开火的管，并把轮转位置移到它的下一根。
     * <p>
     * 就绪判据读 {@link LauncherSubsystem#isFireReady()}：它是发射器在主线程定值、物理线程只读的
     * 快照（未摧毁、已启用、不在换装中、膛内或可回充弹链有弹），物理步因此不碰发射器那份可变弹药状态。
     * <p>
     * 一根都不能开火时轮转位置不动并返回 {@code null}——下一次尝试仍从同一根开始，
     * 顺序不会因为一段装填而整体错位。
     *
     * @param aimedLaunchers 本物理步满足瞄准容差的发射器，按射击顺序排列
     * @return 本轮选中的发射器，全部未就绪时为空
     */
    @Nullable
    private LauncherSubsystem nextReadyLauncher(List<LauncherSubsystem> aimedLaunchers) {
        int index = readyIndex(aimedLaunchers, rippleIndex);
        if (index < 0) return null;
        rippleIndex = (index + 1) % aimedLaunchers.size();
        return aimedLaunchers.get(index);
    }

    /**
     * 物理线程为轮射与预览只读选管。只有实际下发开火请求时由调用方推进轮转位置。
     *
     * @param launchers 本次可选的发射器，按射击顺序排列
     * @param cursor 下次挑管的起始下标，按候选数循环
     * @return 首根就绪管的下标，空列表或全部未就绪时返回 -1
     */
    static int readyIndex(List<LauncherSubsystem> launchers, int cursor) {
        int size = launchers.size();
        if (size == 0) return -1;
        int start = Math.floorMod(cursor, size);
        for (int offset = 0; offset < size; offset++) {
            int index = (start + offset) % size;
            if (launchers.get(index).isFireReady()) return index;
        }
        return -1;
    }

    /**
     * 释放对所有已绑定执行器的控制权。<br>
     * 向各执行器实例的到达频道发送 {@link EmptySignal}，执行器按自己的频道优先级判定为无请求。<br>
     * <b>调用线程：</b>可能从主线程（onTick releaseAllControl）或物理线程（onPrePhysicsTick）调用。
     * 执行器侧输入槽为并发 Map，线程安全。
     */
    private void releaseAllControl() {
        for (Map.Entry<TurretDriverSubsystem, String> entry : turrets.entrySet()) {
            sendSignalToTarget(entry.getValue(), SignalPins.TARGET_ROTATION, entry.getKey(), EmptySignal.INSTANCE);
        }
        for (Map.Entry<LauncherSubsystem, String> entry : launchers.entrySet()) {
            sendSignalToTarget(entry.getValue(), SignalPins.FIRE_COMMAND, entry.getKey(), EmptySignal.INSTANCE);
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
     * @return 可供物理线程消费的控制快照，无输入时为空
     */
    @Nullable
    private ControlSlot selectControlInput(List<RankedInputSlot> rankedInputs) {
        if (rankedInputs.isEmpty()) return null;
        RankedInputSlot best = rankedInputs.getFirst();
        AimInputSignal aim = toAimInput(best.entry.getValue());
        if (aim == null || !TargetLockSensor.finite(aim.aimPoint)
                || (aim.aimOrigin != null && !TargetLockSensor.finite(aim.aimOrigin))) return null;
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
        if ((track || compute) && aim.target != null && aim.target.isLockable()) {
            Vec3 point = aim.target.point(1);
            if (TargetLockSensor.finite(point)) lockPoint = point;
        }
        WeaponAim base = WeaponAim.resolve(aim, track ? lockPoint : null);
        var result = compute ? fireControl.tick(sender, aim, base, lockPoint) : null;
        LivingEntity shooter = base.firing() || debugAutoFire ? selectShotOwner(aim) : null;
        return new ControlSlot(sender, best.channel, best.priority, aim.origin.revision(), base, shooter, compute, result,
                aim, Map.copyOf(triggers));
    }

    /** 本刻唯一胜出的输入。物理步只核对目标身份，目标采样留在主线程。 */
    private record ControlSlot(ISignalSender sender, String channel, int priority, long revision, WeaponAim aim,
                               @Nullable LivingEntity shooter, boolean fireControl,
                               @Nullable WeaponFireControl.Result result, AimInputSignal input,
                               Map<String, Float> triggers) {
    }

    /**
     * 两线程只核对获准的槽位。撤回输入、换组或换锁可立即作废旧指令，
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
     * 两线程只校验手动测距解与最新视线是否匹配，不读取目标对象。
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
                && slot.input.target == live.target && slot.input.origin.fireControl() == live.origin.fireControl();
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
     * @return 该值对应的决策；不是控制输入时为 {@code null}
     */
    @Nullable
    private static AimInputSignal toAimInput(@Nullable Object value) {
        if (value instanceof AimInputSignal aim) return aim;
        if (value instanceof Vec3 point) return new AimInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD);
        if (value instanceof Vector3f point) {
            return new AimInputSignal(new Vec3(point.x, point.y, point.z), Vec2.ZERO, AimTargetState.Mode.WORLD);
        }
        return null;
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

    /**
     * 事件车道接收 {@link SignalPins#AMMO_SELECT} 切弹指令，并受当前 {@link SignalPins#AIM_FIRE} 归属门控保护。
     */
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
            case NEXT_AMMO_TYPE -> cycleSelectedBelt(false);
            case PREV_AMMO_TYPE -> cycleSelectedBelt(true);
            case SELECT_AMMO_TYPE_1 -> selectBeltAt(0);
            case SELECT_AMMO_TYPE_2 -> selectBeltAt(1);
            case SELECT_AMMO_TYPE_3 -> selectBeltAt(2);
            case SELECT_AMMO_TYPE_4 -> selectBeltAt(3);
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
    private void selectBeltAt(int index) {
        List<AmmoBelt> belts = getAvailableBelts();
        if (index < 0 || index >= belts.size()) return;
        selectedBelt = belts.get(index);
        pushSyncedBelt();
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
