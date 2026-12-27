package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBeltSpec;
import net.minecraft.world.entity.LivingEntity;

/** 一次受理对应一个作业实例。预留、乘员和槽位引用同一实例，旧作业无法释放后来者。 */
public final class ReloadJob {
    public enum Stage { HUMAN, MACHINE }

    final AmmoPath path;
    final AmmoBeltSpec spec;
    private final int round;
    int reservedCount;
    SeatSubsystem seat;
    LivingEntity person;
    int nextMarker;
    private Stage stage;
    private int totalTicks, elapsedTicks, pausedTicks;
    private double humanRate = 1;

    public ReloadJob(AmmoPath path, AmmoBeltSpec spec, int round, Stage stage, int totalTicks) {
        this.path = path;
        this.spec = spec;
        this.round = round;
        this.stage = stage;
        this.totalTicks = Math.max(0, totalTicks);
    }

    public int round() { return round; }
    public AmmoBeltSpec spec() { return spec; }
    public AmmoPath path() { return path; }
    public int reservedCount() { return reservedCount; }

    /** 当前阶段 */
    public Stage stage() {
        return stage;
    }

    /** 人工段当前的时间倍率；机械段为 1 */
    public double humanRate() {
        return humanRate;
    }

    /** 本阶段的实际时长（tick） */
    public int totalTicks() {
        return totalTicks;
    }

    /** 进度坐标（见类文档；与 {@link #totalTicks()} 一起给出完成比例） */
    public int elapsedTicks() {
        return elapsedTicks;
    }

    /** 连续推不动的 tick 数；任何一次有效推进都把它清零 */
    public int pausedTicks() {
        return pausedTicks;
    }

    /** 距离本阶段完成还剩多少 tick */
    public int remainingTicks() {
        return Math.max(0, totalTicks - elapsedTicks);
    }

    /**
     * 已完成比例（0~1）。<br>
     * 本阶段时长为 0 时恒为 1：没有要等的人或机构动作，作业在受理的那一 tick 里走完，读进度的一方
     * 因此不必为零分母另设分支。
     */
    public float progress() {
        if (totalTicks <= 0) return 1f;
        return Math.clamp((float) elapsedTicks / totalTicks, 0f, 1f);
    }

    /** 本阶段是否已走完；时长为 0 的作业从一开始就是走完的 */
    public boolean isComplete() {
        return elapsedTicks >= totalTicks;
    }

    /**
     * 推进本阶段的时间。推进量由执行者给出，作业只负责累计。
     *
     * @param ticks 本 tick 可推进的 tick 数；{@code <= 0} 表示本 tick 推不动（缺弹、机构受阻、没有执行者），
     *              记一次暂停
     */
    public void advance(int ticks) {
        if (ticks <= 0) {
            pausedTicks++;
            return;
        }
        pausedTicks = 0;
        elapsedTicks = Math.min(totalTicks, elapsedTicks + ticks);
    }
    public void enterMachineStage(int machineTicks) {
        stage = Stage.MACHINE;
        totalTicks = Math.max(0, machineTicks);
        elapsedTicks = 0;
        pausedTicks = 0;
        humanRate = 1.0;
    }

    /**
     * 人工段换人后的重定时：剩余量按新倍率换算，进度比例保持不变。<br>
     * 人变快时剩余 tick 变少，剩下的进度比例仍然接着走；人变慢时剩余 tick 变多，进度条<b>不会</b>倒退
     * ——为此进度坐标与总时长一起缩放（比例不变，两者同乘一个系数），因此 {@link #elapsedTicks()} 在换人
     * 前后不是同一把尺子，只有它与 {@link #totalTicks()} 的比值可以跨换人比较。
     * <p>新倍率不是有限正数时不处理：作业保持原速率，由调用方决定是否换人。
     *
     * @param newRate 新的人工段时间倍率（岗位倍率 × 个人倍率）
     * @return true 表示时长被改写，调用方需要重发一次时长与进度基线
     */
    public boolean retimeHuman(double newRate) {
        if (stage != Stage.HUMAN || !Double.isFinite(newRate) || newRate <= 0) return false;
        if (humanRate == newRate) return false;
        // 剩余标准人力（不乘倍率）折算成新倍率下的实际 tick：倍率是时间乘数，越大越慢
        int remaining = Math.max(1, (int) Math.ceil((totalTicks - elapsedTicks) * newRate / humanRate));
        humanRate = newRate;
        if (elapsedTicks <= 0) {
            // 还没动：比例是 0，只剩一个剩余量要换
            totalTicks = remaining;
            return true;
        }
        if (elapsedTicks >= totalTicks) {
            // 已经走完：没有剩余量可换算，进度保持在 100%
            return true;
        }
        double ratio = (double) elapsedTicks / totalTicks;
        int scaledElapsed = (int) Math.round(ratio * remaining / (1.0 - ratio));
        scaledElapsed = Math.max(0, Math.min(scaledElapsed, Integer.MAX_VALUE - remaining));
        elapsedTicks = scaledElapsed;
        totalTicks = scaledElapsed + remaining;
        return true;
    }
}
