package io.github.sweetzonzi.machine_max.common.mech.signal;

import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.PositionTarget;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 主线程传递操作者的原始瞄准、可选目标、扳机和优先级。频道槽位的键标识发送者。
 * {@link #value} 始终是手动世界点。各控制器在主线程独立采样目标并选择指向。
 */
public final class AimInputSignal extends Signal<Vec3> {
    public final Vec3 aimPoint;
    /** 俯仰、偏航，单位为弧度。手瞄时用于无稳轴，跟踪时表示相对目标的微调。 */
    public final Vec2 relativeAim;
    public final AimTargetState.Mode mode;
    /** 本端确认的活动目标，仅主线程可访问。 */
    @Nullable public final Target target;
    /** 来源明确指定的固定点。记忆压制不持有活动目标，也不对遮挡物重新测距。 */
    @Nullable public final PositionTarget positionTarget;
    public final boolean firing;
    public final Origin origin;
    private final boolean viewOnly;
    /** 与手瞄点同次采样的稳定世界起点（格），不能取自正在举起的枪口。 */
    @Nullable public final Vec3 aimOrigin;
    /** 本次扳机允许的总偏角（度），缺省沿用控制器的兼容阈值。 */
    @Nullable public final Float aimToleranceDeg;

    /**
     * 发送端提供的本次操作条件。无需反查发送者的乘员、观察设备或控制组。
     *
     * @param revision 换人、换视点、换组和换锁时更新的来源代次
     * @param observer 射手，用于攻击归属和测距时排除自身，无人操作时可空
     * @param mount 目标微调的局部参考系，无挂点时为空
     * @param fireControl 当前来源是否允许使用弹道火控，只瞄频道为假
     * @param manualAxes 固定炮镜正用相对角手动驱动无稳轴，共用该信号的跟踪机构取零微调
     */
    public record Origin(long revision, @Nullable Entity observer, @Nullable AimPose mount,
                         boolean fireControl, boolean manualAxes) {
        private static final Origin DEFAULT = new Origin(0, null, null, true, false);
    }

    /** 只瞄不开火的一次决策。 */
    public AimInputSignal(Vec3 point, Vec2 relativeAim, AimTargetState.Mode mode) {
        this(point, relativeAim, mode, false, 0);
    }

    /** 只瞄不开火、带越级量的一次决策。 */
    public AimInputSignal(Vec3 point, Vec2 relativeAim, AimTargetState.Mode mode, int priority) {
        this(point, relativeAim, mode, false, priority);
    }

    public AimInputSignal(Vec3 point, Vec2 relativeAim, AimTargetState.Mode mode, boolean firing, int priority) {
        this(point, relativeAim, mode, firing, priority, null);
    }

    /**
     * 主线程创建不依赖座椅的控制输入。
     *
     * @param point 原始世界点，单位为格
     * @param relativeAim 手动相对角或跟踪微调，单位为弧度
     * @param mode 手动瞄准的稳定方式
     * @param firing 是否请求开火
     * @param priority 频道越级量
     * @param target 可选锁定目标
     */
    public AimInputSignal(Vec3 point, Vec2 relativeAim, AimTargetState.Mode mode,
                          boolean firing, int priority, @Nullable Target target) {
        this(point, relativeAim, mode, firing, priority, target, Origin.DEFAULT);
    }

    /**
     * 主线程发布带来源信息的控制输入。
     *
     * @param point 手动世界点，单位为格
     * @param relativeAim 俯仰、偏航，单位为弧度
     * @param mode 手动瞄准的稳定方式
     * @param firing 是否请求开火
     * @param priority 频道越级量
     * @param target 本端锁定目标，无锁时为空
     * @param origin 用于归属、测距和微调的来源快照
     */
    public AimInputSignal(Vec3 point, Vec2 relativeAim, AimTargetState.Mode mode,
                          boolean firing, int priority, @Nullable Target target, Origin origin) {
        this(point, relativeAim, mode, firing, priority, target, origin, null, null);
    }

    /**
     * 主线程把来源、稳定起点和本次的扳机策略一并发布。
     *
     * @param point 手瞄世界点，单位为格
     * @param relativeAim 机构角或微调，单位为弧度
     * @param mode 稳定方式
     * @param firing 本频道是否按下扳机
     * @param priority 频道优先级
     * @param target 本端锁定目标
     * @param origin 来源快照
     * @param aimOrigin 对应 point 的稳定世界起点，单位为格
     * @param aimToleranceDeg 允许偏角，0 至 180 度，180 表示不限
     */
    public AimInputSignal(Vec3 point, Vec2 relativeAim, AimTargetState.Mode mode,
                          boolean firing, int priority, @Nullable Target target, Origin origin,
                          @Nullable Vec3 aimOrigin, @Nullable Float aimToleranceDeg) {
        this(point, relativeAim, mode, firing, priority, target, origin, aimOrigin, aimToleranceDeg, false);
    }

    private AimInputSignal(Vec3 point, Vec2 relativeAim, AimTargetState.Mode mode, boolean firing, int priority,
                           @Nullable Target target, Origin origin, @Nullable Vec3 aimOrigin,
                           @Nullable Float aimToleranceDeg, boolean viewOnly) {
        super(point, priority);
        this.viewOnly = viewOnly;
        if (aimToleranceDeg != null && !(aimToleranceDeg >= 0 && aimToleranceDeg <= 180)) {
            throw new IllegalArgumentException("aimToleranceDeg must be in [0, 180]");
        }
        this.aimOrigin = aimOrigin;
        this.aimToleranceDeg = aimToleranceDeg;
        this.aimPoint = point;
        this.relativeAim = relativeAim;
        this.mode = mode;
        this.firing = firing && !viewOnly;
        this.positionTarget = target instanceof PositionTarget fixed ? fixed : null;
        this.target = positionTarget == null ? target : null;
        this.origin = origin;
    }

    public boolean isViewOnly() { return viewOnly; }

    /**
     * 主线程复制输入时保留指定的目标种类。普通手瞄只提供方向，须由服务端测距。
     * @return 活动目标、明确指定的固定点或空
     */
    @Nullable
    public Target designation() {
        return positionTarget != null ? positionTarget : target;
    }

    /**
     * 主线程为观察联动频道保留瞄准输入，同时禁止扳机与本机弹种的弹道补偿。
     *
     * @return 保留本次目标和来源的只瞄输入
     */
    public AimInputSignal viewOnly() {
        return new AimInputSignal(aimPoint, relativeAim, mode, false, priority, designation(),
                new Origin(origin.revision, origin.observer, origin.mount, false, origin.manualAxes), aimOrigin, null, true);
    }

    @Override
    public AimInputSignal withPriority(int priority) {
        return priority == this.priority ? this
                : new AimInputSignal(aimPoint, relativeAim, mode, firing, priority, designation(), origin,
                        aimOrigin, aimToleranceDeg, viewOnly);
    }

    /** 同一发令方分发到多根线时，只有意图完全相同的扳机才能合并。目标只比较引用。 */
    public boolean sameIntent(AimInputSignal other) {
        return viewOnly == other.viewOnly && origin.equals(other.origin) && target == other.target && mode == other.mode
                && java.util.Objects.equals(positionTarget, other.positionTarget)
                && relativeAim.equals(other.relativeAim) && aimPoint.equals(other.aimPoint)
                && java.util.Objects.equals(aimOrigin, other.aimOrigin);
    }

    /** 复制一份只换扳机位的信号；扳机位相同时返回自身。 */
    public AimInputSignal withFiring(boolean firing) {
        return viewOnly || firing == this.firing ? this
                : new AimInputSignal(aimPoint, relativeAim, mode, firing, priority, designation(), origin,
                        aimOrigin, aimToleranceDeg, viewOnly);
    }
}
