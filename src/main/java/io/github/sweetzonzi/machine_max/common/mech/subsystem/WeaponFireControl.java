package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.ballistics_framework.api.trajectory.FiringSolution;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem.LaunchSample;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem.FireControlFrame;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr.FireMode;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControl;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControlConfig;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.TargetMotionTracker;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.List;

/**
 * 绑定于一套执行器。主线程每游戏刻选择输入并解算，物理线程提供参考管和控制权采样。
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
    /** 物理线程当前实际下发的解。每台控制器每次结算独有的引用，随发射命令送到炮口。 */
    @Nullable private Result executing;

    private record Source(ISignalSender sender, long revision) {
        boolean matches(ISignalSender current, long generation) {
            return sender == current && revision == generation;
        }
    }

    private record Capture(Source source, @Nullable LauncherSubsystem launcher,
                           @Nullable LaunchSample launch, boolean authority, long tick) {}

    record Result(Capture input, BallisticProjectileType round, FireControlFrame frame,
                  @Nullable WeaponAim command, @Nullable FireControlFrame prediction, long tick) {}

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
     * 物理线程在本步没有有效控制输入时切断来源。
     * 同一来源再次接管时也要建立独立的采样序列。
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
     * @param sender 主线程选出的发送者
     * @param revision 原始信号的操作来源代次
     * @param aimed 本步满足开火容差的发射器，按轮射顺序排列
     * @param held 轮射期间持有扳机的发射器，没有时为空
     * @param cursor 轮射下次挑管的起始下标，按候选数循环
     */
    void capture(ISignalSender sender, long revision, List<LauncherSubsystem> aimed,
                 @Nullable LauncherSubsystem held, int cursor) {
        Capture previous = capture;
        Source source = previous != null && previous.source.matches(sender, revision)
                ? previous.source : new Source(sender, revision);
        LauncherSubsystem launcher = reference(aimed, held, cursor);
        LaunchSample launch = launcher == null || !launcher.isActive() || launcher.isDestroyed()
                || launcher.getSubPart().isRemoved ? null : launcher.sampleLaunch();
        boolean authority = launch != null && config.compensates() && hasAuthority(launcher);
        capture = new Capture(source, launcher, launch, authority, logicalTick);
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
        if (index >= 0) return candidates.get(index);
        // 未对准时也要保持预测采样，不能借参考管推进轮射游标。
        if (!ripple) return null;
        int reference = WeaponControllerSubsystem.readyIndex(launchers, cursor);
        return reference < 0 ? null : launchers.get(reference);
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
        if (turrets.isEmpty()) return launcher.attr.staticAttribute.canSteer();
        for (var turret : turrets.keySet()) {
            if (!turret.controlledBy(controller)) return false;
        }
        return true;
    }

    /**
     * 主线程按本刻胜出输入与物理步采样求解，和基础指向一并发布。
     * 预测始终可使用锁定运动。手瞄修正只使用手动射线的实测点，不借用锁定距离或速度。
     *
     * @param sender 本刻控制来源
     * @param signal 未替换世界点的输入
     * @param aim 本机选定的基础指向
     * @param lockPoint 主线程采样的锁定点，单位为格，无有效锁定时为空
     * @return 同一来源和参考管的结算，交接、过期或无有效弹种时为空
     */
    @Nullable
    Result tick(ISignalSender sender, AimInputSignal signal, WeaponAim aim, @Nullable Vec3 lockPoint) {
        long now = ++logicalTick;
        Capture input = capture;
        if (input == null || !fresh(input.tick, now) || !input.source.matches(sender, signal.origin.revision())) {
            tracked = null;
            motion.clear();
            return null;
        }
        if (tracked != input.source) {
            tracked = input.source;
            motion.clear();
        }
        TargetIdentity id = lockPoint == null ? null : TargetIdentity.of(signal.target);
        Vec3 velocity = motion.sample(id, lockPoint, now);
        LaunchSample launch = input.launch;
        // 此刻装填与扣弹已结算，取当前弹种配对物理步的位姿。
        var type = input.launcher == null ? null : input.launcher.readyRound();
        if (launch == null || type == null || type.hasGuidance() || type.usesSweep() || !validLauncher(input)) {
            return null;
        }
        float speed = input.launcher.muzzleSpeed(type, launch.velocityMultiplier());
        var shot = new FireControl.Shot(launch.origin(), launch.direction(), speed, launch.platformVelocity(),
                type.getBallisticConfig(), type.getThrustProfile(), type.getMaxLifetime());
        Vec3 reference = aim.tracking() ? lockPoint : null;
        if (input.authority && !aim.tracking() && (config.compensateDrop() || config.compensatePlatformMotion())) {
            reference = WeaponAim.measureAim(input.launcher, signal, shot.origin(), config.maxRange());
        }
        FiringSolution solution = input.authority && reference != null
                ? FireControl.solve(config, shot, reference, aim.tracking() ? velocity : null) : null;
        var frame = new FireControlFrame(input.launcher, shot, reference, velocity, solution, id, lockPoint);
        WeaponAim command = solution == null ? null
                : aim.corrected(shot.origin(), reference, solution.direction(), signal.origin.mount());
        // 手瞄视线大幅转动后，旧测距解失效；实际炮口的落点和独立锁定预测仍可显示。
        var prediction = command != null && !aim.tracking() && config.predicts() && controller.getLevel().isClientSide()
                ? new FireControlFrame(input.launcher, shot, null, velocity, null, id, lockPoint) : null;
        return new Result(input, type, frame, command, prediction, now);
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
     * 两线程复核发布结果的来源、炮管、弹种和采样时效。
     *
     * @param value 主线程本次发布的火控结果，可能为空
     * @return 参考管与弹种仍可用于本次预测或修正时为真
     */
    private boolean current(@Nullable Result value) {
        Capture live = capture;
        return value != null && live != null && value.input.source == live.source
                && fresh(value.tick, logicalTick) && value.input.launcher == live.launcher
                && validLauncher(live) && value.round == live.launcher.readyRound()
                && value.input.launch.velocityMultiplier() == live.launch.velocityMultiplier()
                && (value.command == null || live.authority);
    }

    /**
     * 两线程校验手动测距解。目标跟踪无需从观察视线取距离。
     *
     * @param value 本刻火控结算
     * @param aim 生成解时的基础指向
     * @param manual 本来源最新的手动瞄准点，单位为格
     * @return 当前可继续使用本刻解算距离时为真
     */
    private static boolean matchesAim(Result value, WeaponAim aim, Vec3 manual) {
        return aim.tracking() || value.command == null
                || WeaponAim.sameDirection(value.frame.shot().origin(), aim.aimPoint(), manual);
    }

    /**
     * 主线程或渲染线程只读已发布的预测输入。
     *
     * @param value 当前控制来源的结算
     * @param aim 本刻基础指向
     * @param manual 最新手瞄点，单位为格
     * @return 有效预测输入，无有效采样时为空
     */
    @Nullable
    FireControlFrame frame(@Nullable Result value, WeaponAim aim, Vec3 manual) {
        if (!current(value)) return null;
        return matchesAim(value, aim, manual) ? value.frame : value.prediction;
    }

    /**
     * 物理线程只在控制权和参考管仍有效时应用主线程给出的修正。
     *
     * @param value 当前控制来源的结算
     * @param aim 本刻基础指向
     * @param manual 最新手瞄点，单位为格，仅用于作废过期测距解
     * @return 本步执行指令，无解或失权时使用基础指向
     */
    WeaponAim command(@Nullable Result value, WeaponAim aim, Vec3 manual) {
        executing = current(value) && value.command != null && matchesAim(value, aim, manual)
                && hasAuthority(value.frame.launcher()) ? value : null;
        return executing == null ? aim : executing.command;
    }
}
