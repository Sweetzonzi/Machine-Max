package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LightAnimation;

import java.util.concurrent.atomic.AtomicReference;

/**
 * 一盏灯的客户端动画时间线：记录本次点亮时刻，并在熄灭时冻结当前亮度形成淡出尾段。
 *
 * <p>状态快照不可变，经 {@link AtomicReference} 整体发布：主线程/渲染线程更新与读取，
 * MoLang 表现读数所在线程只读当前值，不会看到半更新的激活或熄灭状态。本类只做纯数学，
 * 不读取关卡、不持有宿主引用，所有时刻都由调用方以游戏时钟 tick 给出；暂停时游戏时钟冻结，
 * 动画因此一同冻结。</p>
 *
 * <p>周期波形以本次点亮时刻为零点，连续年龄为 {@code (nowTick - originTick + partialTick) / 20} 秒。
 * 熄灭瞬间把此刻的有效亮度（周期波形 × 淡入进度）冻结为尾段起点，之后只乘单调衰减倍率。
 * 淡出尾段推进完毕、硬切或重新点亮都会丢弃该快照。</p>
 */
public final class LightAnimationState {
    /** 游戏时钟每游戏秒的 tick 数。 */
    private static final double TICKS_PER_SECOND = 20.0;

    /** 不可变时间线快照；{@code fadeStartBrightness} 只在 {@link Status#FADING} 有效。 */
    private record Snapshot(Status status, long originTick, float fadeStartBrightness) {}

    /** 时间线所处阶段。 */
    private enum Status {
        /** 熄灭且无淡出尾段，亮度为 0。 */
        OFF,
        /** 点亮中，按点亮年龄求值并叠加淡入。 */
        ACTIVE,
        /** 已关闭主动请求，正从冻结亮度衰减到 0。 */
        FADING
    }

    /** 单例熄灭快照。 */
    private static final Snapshot OFF = new Snapshot(Status.OFF, 0L, 0.0f);

    /** 当前时间线快照。 */
    private final AtomicReference<Snapshot> snapshot = new AtomicReference<>(OFF);

    /**
     * 开始一次新的点亮。重新点亮会丢弃淡出尾段并从相位零点重新计时。
     *
     * @param nowTick 当前客户端关卡游戏时间，20 tick/s
     */
    public void start(long nowTick) {
        snapshot.set(new Snapshot(Status.ACTIVE, nowTick, 0.0f));
    }

    /**
     * 响应主动关闭：若当前点亮中，则冻结此刻有效亮度；配置了正淡出时长且冻结值大于 0 时，
     * 转入淡出尾段，否则直接熄灭。
     *
     * @param nowTick   当前客户端关卡游戏时间，20 tick/s
     * @param animation 型号的发光包络配置
     */
    public void stop(long nowTick, LightAnimation animation) {
        Snapshot current = snapshot.get();
        if (current.status != Status.ACTIVE) return;
        float frozen = animation.activeFactor(ageSeconds(current, nowTick, 0.0f));
        if (animation.fadeOutTime() > 0.0f && frozen > 0.0f) {
            snapshot.set(new Snapshot(Status.FADING, nowTick, frozen));
        } else {
            snapshot.set(OFF);
        }
    }

    /**
     * 硬切到熄灭：丢弃点亮与淡出状态。用于摧毁、拆离、宿主失效或换维度等不应保留尾段的情况。
     */
    public void reset() {
        snapshot.set(OFF);
    }

    /**
     * 清理已推进到终点的淡出尾段。使用比较交换，避免与并发的重新点亮互相覆盖。
     *
     * @param nowTick   当前客户端关卡游戏时间，20 tick/s
     * @param animation 型号的发光包络配置
     */
    public void pruneExpired(long nowTick, LightAnimation animation) {
        Snapshot current = snapshot.get();
        if (current.status != Status.FADING) return;
        if (elapsedSeconds(current, nowTick, 0.0f) >= animation.fadeOutTime()) {
            snapshot.compareAndSet(current, OFF);
        }
    }

    /**
     * 采样本帧的亮度倍率，乘在灯的静态 {@code intensity} 上。
     *
     * @param nowTick    当前客户端关卡游戏时间，20 tick/s
     * @param partialTick 帧插值系数，与渲染同节拍
     * @param animation  型号的发光包络配置
     * @return {@code [0, 1]} 内的亮度倍率；熄灭或淡出已结束时精确返回 {@code 0}
     */
    public float sample(long nowTick, float partialTick, LightAnimation animation) {
        Snapshot current = snapshot.get();
        return switch (current.status) {
            case OFF -> 0.0f;
            case ACTIVE -> animation.activeFactor(ageSeconds(current, nowTick, partialTick));
            case FADING -> current.fadeStartBrightness
                    * animation.fadeOutFactor(elapsedSeconds(current, nowTick, partialTick));
        };
    }

    /**
     * 是否处于正常点亮阶段（含周期性波形的暗段）。
     *
     * @return 当前快照为点亮时返回 true
     */
    public boolean isActive() {
        return snapshot.get().status == Status.ACTIVE;
    }

    /**
     * 是否处于淡出尾段（尚未清理的过期快照也属于此阶段，但其采样值为 0）。
     *
     * @return 当前快照为淡出时返回 true
     */
    public boolean isFading() {
        return snapshot.get().status == Status.FADING;
    }

    /**
     * 计算点亮年龄。
     *
     * @param active      点亮快照
     * @param nowTick     当前游戏时间
     * @param partialTick 帧插值系数
     * @return 非负连续年龄（秒）；时钟回退时按 0
     */
    private static double ageSeconds(Snapshot active, long nowTick, float partialTick) {
        double ageTicks = (double) (nowTick - active.originTick) + partialTick;
        return Math.max(0.0, ageTicks) / TICKS_PER_SECOND;
    }

    /**
     * 计算从快照起点到当前的连续时间。
     *
     * @param current     起点快照，其 originTick 是起点 tick
     * @param nowTick     当前游戏时间
     * @param partialTick 帧插值系数
     * @return 非负连续秒数；时钟回退时按 0
     */
    private static double elapsedSeconds(Snapshot current, long nowTick, float partialTick) {
        double elapsedTicks = (double) (nowTick - current.originTick) + partialTick;
        return Math.max(0.0, elapsedTicks) / TICKS_PER_SECOND;
    }
}
