package io.github.sweetzonzi.machine_max.common.mech.signal;

import io.github.sweetzonzi.machine_max.common.mech.control.aim.AimTargetState;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

/**
 * 一次完整的武器控制决策：指向哪里、是否开火、越级量多少。<br>
 * 发送者身份由频道槽位的键承载，不在信号里；接收者读到的槽位因此同时给出归属与内容。
 * <p>
 * 世界点使用双精度；{@code relativeAim} 是无稳轴的绝对相对角，弧度，x=俯仰、y=偏航；
 * {@code mode} 指定哪些轴用世界点求解、哪些轴用相对角。
 * <p>
 * {@code firing} 只表达"该来源此刻要求开火"，实际发火还要过武器控制器的瞄准容差门——
 * 发射器当前指向与目标点的偏差（{@code aim_tolerance_deg}）。
 */
public final class AimInputSignal extends Signal<Vec3> {
    /** 世界目标点，同时作为 Signal 的值供世界点接收者读取。 */
    public final Vec3 aimPoint;
    /** 无稳轴保持的绝对相对角；重复读取不能累计成增量。 */
    public final Vec2 relativeAim;
    /** 指定哪些轴使用世界点求解，哪些轴使用 relativeAim。 */
    public final AimTargetState.Mode mode;
    /** 该来源此刻是否要求开火。 */
    public final boolean firing;

    /** 只瞄不开火的一次决策。 */
    public AimInputSignal(Vec3 point, Vec2 relativeAim, AimTargetState.Mode mode) {
        this(point, relativeAim, mode, false, 0);
    }

    /** 只瞄不开火、带越级量的一次决策。 */
    public AimInputSignal(Vec3 point, Vec2 relativeAim, AimTargetState.Mode mode, int priority) {
        this(point, relativeAim, mode, false, priority);
    }

    public AimInputSignal(Vec3 point, Vec2 relativeAim, AimTargetState.Mode mode, boolean firing, int priority) {
        super(point, priority);
        this.aimPoint = point;
        this.relativeAim = relativeAim;
        this.mode = mode;
        this.firing = firing;
    }

    @Override
    public AimInputSignal withPriority(int priority) {
        return priority == this.priority ? this
                : new AimInputSignal(aimPoint, relativeAim, mode, firing, priority);
    }

    /** 复制一份只换扳机位的信号；扳机位相同时返回自身。 */
    public AimInputSignal withFiring(boolean firing) {
        return firing == this.firing ? this
                : new AimInputSignal(aimPoint, relativeAim, mode, firing, priority);
    }
}
