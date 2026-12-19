package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.ballistics_framework.api.trajectory.FiringSolution;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem.LaunchSample;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem.FireControlFrame;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr.FireMode;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControl;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControlConfig;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.TargetMotionTracker;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.List;

/**
 * 绑定于一套执行器。物理线程发布胜出来源与参考管，主线程每游戏 tick 解算一次。
 * 每次交接都创建独立来源，短暂失权再接管也必须重新取样。
 */
final class WeaponFireControl {
    private final WeaponControllerSubsystem controller;
    private final FireControlConfig config;
    private final List<LauncherSubsystem> launchers;
    private final boolean ripple;
    private final TargetMotionTracker motion = new TargetMotionTracker();
    /** 主线程按本控制器的业务 tick 递增。客户端世界时钟会被服务端校正，不能用来判断采样连续性。 */
    private volatile long logicalTick;
    @Nullable private Source tracked;
    @Nullable private volatile Capture capture;
    @Nullable private volatile Result result;
    /** 物理线程当前实际下发的解。每台控制器每次结算独有的引用，随发射命令送到炮口。 */
    @Nullable private Result executing;

    private record Source(SeatSubsystem seat, long revision) {
        /**
         * 主线程和物理线程核对本次持有控制权的来源。
         *
         * @param observer 需要读取或使用结果的座椅
         * @return 座椅实例、控制组、乘员、视点及锁定身份均匹配时为真
         */
        boolean matches(SeatSubsystem observer) {
            return observer == seat && seat.aimSourceRevision == revision;
        }
    }

    private record Capture(Source source, boolean locked, @Nullable LauncherSubsystem launcher,
                           @Nullable LaunchSample launch, boolean authority, long tick) {}

    record Result(Capture input, BallisticProjectileType round, FireControlFrame frame,
                  @Nullable Vec3 manualAim, @Nullable FireControlFrame impactOnly, long tick) {}

    /**
     * 主线程在执行器发现后建立本次绑定的参考管顺序，齐射按名称和装配内稳定地址排序。
     *
     * @param controller 管理这些执行器的控制器
     * @param config 本型号启用的预测与补偿能力
     */
    WeaponFireControl(WeaponControllerSubsystem controller, FireControlConfig config) {
        this.controller = controller;
        this.config = config;
        ripple = controller.attr.staticAttribute.getDefaultFireMode() == FireMode.RIPPLE;
        launchers = controller.getLaunchers().keySet().stream()
                .sorted(Comparator.comparing(LauncherSubsystem::getName)
                        .thenComparing(launcher -> new AmmoRef(launcher.getSubPart().getId(),
                                launcher.getSubPart().subsystemIndex(launcher))))
                .toList();
    }

    /**
     * 物理线程在本步没有有效座椅输入时切断来源。
     * 同一座椅再次接管时也要建立独立的采样序列。
     */
    void release() {
        capture = null;
        executing = null;
    }

    /**
     * 物理线程为本次发射请求附带实际执行的解，供排队射击核对所属控制器与弹种。
     *
     * @return 与当前指向匹配的结算对象，基础指向时为空
     */
    @Nullable
    Result executing() {
        return executing;
    }

    /**
     * 物理线程在控制器下发本步指令后采样。装填期间也发布来源，允许主线程连续记录锁定运动。
     *
     * @param seat 胜出信号的发送座椅
     * @param aim 座椅给出的基础决策，保留未修正的锁定状态
     * @param aimed 本步满足开火容差的发射器，按轮射顺序排列
     * @param held 轮射期间持有扳机的发射器，没有时为空
     * @param cursor 轮射下次挑管的起始下标，按候选数循环
     */
    void capture(SeatSubsystem seat, AimInputSignal aim, List<LauncherSubsystem> aimed,
                 @Nullable LauncherSubsystem held, int cursor) {
        Capture previous = capture;
        Source source = previous != null && previous.source.matches(seat) && previous.locked == aim.targetMode
                ? previous.source : new Source(seat, seat.aimSourceRevision);
        LauncherSubsystem launcher = reference(aimed, held, cursor);
        LaunchSample launch = launcher == null || !launcher.isActive() || launcher.isDestroyed()
                || launcher.getSubPart().isRemoved ? null : launcher.sampleLaunch();
        boolean authority = launch != null && config.compensates() && hasAuthority(launcher);
        capture = new Capture(source, aim.targetMode, launcher, launch, authority, logicalTick);
    }

    /**
     * 物理线程只读挑选本步参考管。轮射优先取持续开火的管，齐射按稳定顺序取首管。
     *
     * @param aimed 本步满足开火容差的发射器
     * @param held 当前轮射管，空值表示本轮没有持有者
     * @param cursor 轮射下次挑管的起始下标
     * @return 单管本身或多管中的就绪参考管，缺少候选时为空
     */
    @Nullable
    private LauncherSubsystem reference(List<LauncherSubsystem> aimed, @Nullable LauncherSubsystem held, int cursor) {
        // 单管装填期间也可采样位姿，主线程可在装填完成的当刻直接配对。
        if (launchers.size() == 1) return launchers.getFirst();
        if (ripple && held != null && aimed.contains(held) && held.isFireReady()) return held;
        List<LauncherSubsystem> candidates = ripple ? aimed : launchers;
        int index = WeaponControllerSubsystem.readyIndex(candidates, ripple ? cursor : 0);
        return index < 0 ? null : candidates.get(index);
    }

    /**
     * 物理线程按各执行器实际采用的控制槽复核单管控制权。
     *
     * @param launcher 当前参考管
     * @return 持有单管及对应炮塔轴，或持有可独立修正的单管时为真
     */
    private boolean hasAuthority(LauncherSubsystem launcher) {
        if (launchers.size() != 1 || !launcher.controlledBy(controller)) return false;
        var turrets = controller.getTurrets();
        if (turrets.isEmpty()) return launcher.attr.staticAttribute.getFireCorrectionMaxAngle() > 0
                && launcher.attr.staticAttribute.getFireCorrectionMaxAngularVelocity() > 0;
        for (var turret : turrets.keySet()) {
            if (!turret.controlledBy(controller)) return false;
        }
        return true;
    }

    /**
     * 主线程在业务 tick 收尾采样目标运动并按本发弹种求解。
     * 失权或待发弹失效时显式清空发布值，锁定运动只在同一来源内连续采样。
     */
    void tick() {
        long now = ++logicalTick;
        Capture input = capture;
        if (input == null || !fresh(input.tick, now) || !authorized(input.source)) {
            tracked = null;
            motion.clear();
            result = null;
            return;
        }
        if (tracked != input.source) {
            tracked = input.source;
            motion.clear();
        }
        SeatSubsystem seat = input.source.seat;
        TargetIdentity id = seat.confirmedTargetIdentity();
        Vec3 target = id != null && input.locked ? seat.targetLock().point(1) : null;
        Vec3 velocity = motion.sample(id, target, now);
        LaunchSample launch = input.launch;
        // 此刻装填与扣弹已结算，取当前弹种配对物理步的位姿，不能复用本 tick 已射出弹种的解。
        var type = input.launcher == null ? null : input.launcher.readyRound();
        if (launch == null || type == null || type.hasGuidance() || type.usesSweep() || !validLauncher(input)) {
            result = null;
            return;
        }
        float speed = input.launcher.muzzleSpeed(type, launch.velocityMultiplier());
        var shot = new FireControl.Shot(launch.origin(), launch.direction(), speed, launch.platformVelocity(),
                type.getBallisticConfig(), type.getThrustProfile(), type.getMaxLifetime());
        Vec3 manual = null;
        if (input.authority && id == null && !input.locked && (config.compensateDrop() || config.compensatePlatformMotion())) {
            manual = seat.manualAimPoint();
            if (manual != null) target = seat.measureAim(manual, shot.origin(), config.maxRange());
        }
        FiringSolution solution = input.authority && target != null
                ? FireControl.solve(config, shot, target, velocity) : null;
        var frame = new FireControlFrame(input.launcher, shot, target, velocity, solution, target != null ? id : null);
        // 大幅甩镜会使手动测距解失效，实际炮口的落点预测仍可使用同一份发射状态。
        var impactOnly = solution != null && !input.locked && config.predictImpact() && controller.getLevel().isClientSide()
                ? new FireControlFrame(input.launcher, shot, null, null, null, null) : null;
        result = new Result(input, type, frame, manual, impactOnly, now);
    }

    /**
     * 主线程核对操作者与活动武器组。仅供观察联动的频道不能用机炮弹道修正其他武器的指向。
     *
     * @param source 最近物理步的胜出来源
     * @return 有效乘员通过主、副武器频道控制本机时为真，服务端还要通过实际骑乘校验
     */
    private boolean authorized(Source source) {
        SeatSubsystem seat = source.seat;
        return controller.isActive() && !controller.isDestroyed() && source.matches(seat)
                && seat.canHoldTargetLock() && seat.getSubPart().part.assembly == controller.getSubPart().part.assembly
                && (controller.getLevel().isClientSide() || seat.passenger instanceof Player player && seat.isControlledBy(player))
                && (seat.getActiveMainWeaponControllers().contains(controller)
                        || seat.getActiveSecondaryWeaponControllers().contains(controller));
    }

    /**
     * 两线程只读检查参考管的工作状态，禁止遍历弹链。
     *
     * @param input 物理步的发射状态
     * @return 发射器可用且持有有效炮口采样时为真
     */
    private static boolean validLauncher(Capture input) {
        return input.launcher != null && !input.launcher.getSubPart().isRemoved
                && input.launcher.isActive() && !input.launcher.isDestroyed()
                && input.launch != null;
    }

    /**
     * 两线程按本控制器的逻辑刻检查快照，允许主线程收尾前的物理步读到上次结算。
     *
     * @param tick 快照采样时的本地逻辑刻
     * @param now 当前本地逻辑刻
     * @return 快照来自当前逻辑刻或相邻上一刻时为真
     */
    private static boolean fresh(long tick, long now) {
        return tick == now || tick == now - 1;
    }

    /**
     * 主线程和物理线程配对同一来源、同一发射器和弹种的快照。
     *
     * @param seat 当前观察或执行的座椅
     * @return 可消费的本轮结果，交接、过期、换管、换弹、炮管衰减或失权时为空
     */
    @Nullable
    private Result current(SeatSubsystem seat) {
        Result value = result;
        Capture live = capture;
        if (value == null || live == null || value.input.source != live.source || !live.source.matches(seat)
                || !fresh(value.tick, logicalTick) || value.input.launcher != live.launcher
                || !validLauncher(live) || value.round != live.launcher.readyRound()
                || value.input.launch.velocityMultiplier() != live.launch.velocityMultiplier()
                || value.frame.solution() != null && !live.authority) return null;
        return value;
    }

    /**
     * 主线程或渲染线程只读当前发布值，查询不会重新测距或求解。
     *
     * @param seat 读取预测的观察座椅
     * @return 该操作者的当前快照，无有效样本时为空
     */
    @Nullable
    FireControlFrame frame(SeatSubsystem seat) {
        Result value = current(seat);
        if (value == null || !controller.isActive() || controller.isDestroyed() || !seat.canHoldTargetLock()) return null;
        if (value.frame.solution() != null && !value.input.locked) {
            Vec3 manual = seat.manualAimPoint();
            if (manual == null || !WeaponAim.sameDirection(value.frame.shot().origin(), value.manualAim, manual)) {
                return value.impactOnly;
            }
        }
        return value.frame;
    }

    /**
     * 物理线程只消费当前来源的解。手动微调折入同一世界点，炮塔、炮口与瞄准门共享该点。
     *
     * @param seat 当前胜出的座椅
     * @param aim 操作者未修正的瞄准和扳机输入
     * @return 本步完整执行指令，无解、视线突变或失去控制权时返回基础决策
     */
    AimInputSignal command(SeatSubsystem seat, AimInputSignal aim) {
        executing = null;
        Result value = current(seat);
        if (value == null || value.frame.solution() == null || value.input.locked != aim.targetMode
                || !aim.targetMode && !WeaponAim.sameDirection(value.frame.shot().origin(), value.manualAim, aim.aimPoint)
                || !hasAuthority(value.frame.launcher())) return aim;
        var frame = value.frame;
        executing = value;
        var mount = aim.targetMode && (aim.relativeAim.x != 0 || aim.relativeAim.y != 0)
                ? seat.getSubPart().getLocatorWorldTransform(seat.attr.locator) : null;
        return WeaponAim.corrected(aim, frame.shot().origin(), frame.target(), frame.solution().direction(), mount);
    }
}
