package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import org.jetbrains.annotations.Nullable;

/**
 * 持有库存和交付规格。服务端按 ReloadJob 对象预留、扣减和撤销，客户端读取绝对库存与可申请量。
 * 每份预留不超过一条弹链长度。运输者决定用时与执行资源，接收者持有装填进度。
 */
public interface IAmmoSupplier {

    /**
     * 装填阶段：没有进行中的作业时提供者此刻在忙什么。作业本身的推进由接收者的 {@link ReloadJob} 表达；
     * 本枚举只服务显示层——它据它区分"等待供弹"与"等待再生"。
     */
    enum ReloadPhase {
        /** 没有进行中的装填或再生 */
        IDLE,
        /** 一份交付正在推进（接收者有作业） */
        LOADING,
        /** 弹仓补货中：按速率逐发再生下一发 */
        REGENERATING,
        /** 弹仓补货中：打空后的整批回充冷却 */
        REFILLING
    }
    /**
     * 提供者自身此刻是否具备交付能力：机构启用、未摧毁（含 30% 恢复锁存）、供能条件满足。<br>
     * 与"有没有可分配的弹"（{@link #hasAmmo()}）和"本次作业有没有有效预留"（{@link #holdsReservation}）
     * 分开：空仓但机构健康为 true（它照常再生），满仓但机构损坏为 false。
     * <p>
     * 不启动计时、不修改库存，因此可以在每个 tick 的路由里调用。修理完成后无需重新握手。
     */
    boolean isSupplyOperational();

    /**
     * 剩余弹药计数，供显示与选择：按提供者的口径报<b>可申请</b>的数量（已按身份预留的那一份不计入）。
     * -1 表示无计数概念（如无限供给）。
     */
    int getRemainingCount();

    /**
     * 此刻是否有可供<b>新作业</b>申请的弹药：{@link #getRemainingCount()} 大于 0（-1 表示无计数概念，
     * 按有货）。判据是"有没有可分配的弹"，不是"够不够一整份"：不足一份时交付剩余的全部。
     */
    default boolean hasAmmo() {
        int count = getRemainingCount();
        return count < 0 || count > 0;
    }

    /** 下一发的弹种，null = 无弹药或无交付规格 */
    @Nullable ProjectileType getSuppliedType();

    /** 只读的交付模板。路由、选弹与交付复用其规格，实际发数由预留决定。 */
    @Nullable AmmoBelt getDeliverySpec();

    /**
     * 提供者的最大容量。-1 表示无容量概念（如无限供给）。
     */
    default int getCapacity() {
        return -1;
    }

    /** 服务端预留一份，返回承诺发数。重复申请沿用原份额，无法受理时返回零。 */
    int reserve(ReloadJob key);

    /** 按作业身份一次性扣除库存。返回实交数量，未持有预留时返回零。 */
    int deliverReserved(ReloadJob key);

    /**
     * 按身份撤销一条作业的预留：只减少承诺，不改动实际库存、不补弹。<br>
     * 重复撤销、撤销不存在的身份都是无操作。正常收尾只有接收者在写这张表。
     * <p><b>调用线程：</b>主线程（服务端）。
     */
    void releaseReservation(ReloadJob key);

    /** 检查服务端是否仍持有该作业指定数量的预留。 */
    boolean holdsReservation(ReloadJob key, int reservedCount);

    /** 同规格的未用弹链按余量整份退回。拒收时保持库存不变。 */
    boolean returnBelt(AmmoBelt belt);

    /** 独立退膛的一发只保留弹种。默认不接收散弹。 */
    default boolean returnRound(ProjectileType round) {
        return false;
    }

    /**
     * HUD 弹链名。<br>
     * 返回值<b>仅供显示</b>：不得用于比对、查找或路由。需要标识弹链时用 {@link #getDeliverySpec()} 的内容
     * 规格，需要标识弹种时用 {@link #getSuppliedType()}。
     * <p><b>仅在客户端调用</b>：文本取自玩家语言的翻译键。
     */
    String getLabel();

    /**
     * 没有进行中的作业时，提供者此刻在忙哪一段。<br>
     * 默认不区分再生形态（{@link ReloadPhase#IDLE}）：只有按速率补货的实现才覆写。
     */
    default ReloadPhase getRefillPhase() {
        return ReloadPhase.IDLE;
    }

    /** 当前再生阶段的进度（0~1）；没有再生时返回 0。 */
    default float getRefillProgress() {
        return 0f;
    }

    /** 当前再生阶段剩余 tick；没有再生时返回 0。 */
    default int getRefillRemainingTicks() {
        return 0;
    }
}
