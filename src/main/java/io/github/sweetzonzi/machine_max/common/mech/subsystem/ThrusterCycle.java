package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.energy.EnergyGrid;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ThrusterSubsystemStaticAttr;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicReference;

/**
 * 一台设备的固定曲线、可调时段和连续开度。物理线程按准备、申报、交付顺序推进。
 * 机身几何、电网的连续分配与网络交接由外层处理。主线程只读已交付状态，停机、读档通过替换快照使在途预览失效。
 */
final class ThrusterCycle {
    private final ThrusterSubsystemStaticAttr model;
    @Nullable private final ThrusterSubsystemStaticAttr.Ignition ignition;

    /** 同一次成功交付的存档进度与表现读数。只在状态变化时发布。 */
    record State(int stage, double remaining, double error, double opening, long sequence,
                 double impulse, float thrust, boolean igniting) {
        /** 主线程或物理线程抹去瞬时出力，按生命周期决定是否保留已付进度。 */
        State silent(boolean terminate) {
            return terminate ? idle(sequence) : new State(stage, remaining, error, opening, sequence, 0, 0, false);
        }

        static State idle(long sequence) {
            return new State(-1, 0, 0, 0, sequence, 0, 0, false);
        }
    }

    private final AtomicReference<State> current = new AtomicReference<>(State.idle(0));
    private final EnergyGrid.Prepayment payment = new EnergyGrid.Prepayment();
    private State start;

    // 本步预览。控制器可多次查询，只有 commit 会推进曲线和开度。
    private double dt;
    private int nextStage;
    private double nextRemaining;
    private double nextError;
    private double nextOpening;
    private double adjustable;
    private double area;
    private double fixed;
    private float demand;
    private volatile boolean accepted;

    ThrusterCycle(ThrusterSubsystemStaticAttr model) {
        this.model = model;
        ignition = model.getIgnition().orElse(null);
    }

    /** @return 物理步内固定曲线是否占用点火通道，含只有一次冲量的首步。 */
    boolean busy() { return accepted || current.get().stage >= 0; }

    /** @return 物理线程本步可以发起点火的设备状态，不含宿主与电网判据。 */
    boolean canIgnite() {
        return ignition != null && !busy() && valid() && dt > 0 && start.sequence < Long.MAX_VALUE;
    }

    /** @return 固定曲线与起步在本步的总冲量，N·s。 */
    double knownImpulse() { return fixed; }

    /** @return 可控时长折算为整步的满推上界，N。 */
    float availableThrust() { return dt > 0 ? (float) (model.getMaxThrust() * (adjustable / dt)) : 0; }

    /** @return 跨线程只读的最近一次已交付状态。 */
    State state() { return current.get(); }
    long sequence() { return state().sequence; }
    int stage() { return state().stage; }
    double opening() { return state().opening; }
    float thrust() { return state().thrust; }

    /** @return 物理线程的预览是否属于当前生命周期。 */
    boolean valid() { return start != null && start == state(); }

    /**
     * 物理线程打开本步并预算已付段。无效步长不推进。
     *
     * @param seconds 宿主的本步时长，s
     */
    void begin(double seconds) {
        if (accepted) end();
        dt = seconds > 0 && Double.isFinite(seconds) ? seconds : 0;
        // 外部宿主可传入按整数频率计算的 float 步长。仅还原精确匹配该频率的值。
        if (dt > 0 && dt == (float) dt) {
            double frequency = Math.rint(1d / dt);
            if (frequency > 0 && frequency <= Integer.MAX_VALUE && dt == 1f / (int) frequency) {
                dt = 1d / frequency;
            }
        }
        start = state();
        nextOpening = start.opening;
        demand = 0;
        area = 0;
        preview();
    }

    /**
     * 物理线程在几何预检通过后整付并接受单次请求。拒绝不改变开度或曲线。
     *
     * @param grid 装配体电网，零消耗型号可为空
     * @return 本步首次接受时为真
     */
    boolean tryIgnite(@Nullable EnergyGrid grid) {
        if (!canIgnite()) return false;
        if (ignition.energy() > 0 && (grid == null || !grid.tryPayPhysics(ignition.energy(), payment))) return false;
        accepted = true;
        preview();
        return true;
    }

    /** 物理线程从已付进度出发逐段取交集。用局部浮点间距识别恰好落在步边界的段尾。 */
    private void preview() {
        nextStage = start.stage;
        nextRemaining = start.remaining;
        nextError = start.error;
        if (accepted && !ignition.stages().isEmpty()) {
            nextStage = 0;
            nextRemaining = ignition.stages().getFirst().duration();
            nextError = 0;
        }
        adjustable = dt;
        fixed = accepted ? ignition.impulse() : 0;
        while (nextStage >= 0 && adjustable > 0) {
            var stages = ignition.stages();
            double h = Math.min(adjustable, nextRemaining);
            fixed += stages.get(nextStage).thrust() * h;
            adjustable -= h;
            // 补偿反复从长段中扣除短步长的舍入误差，避免段尾多占一个物理步。
            double debit = h + nextError;
            double left = nextRemaining - debit;
            nextError = (left - nextRemaining) + debit;
            nextRemaining = left;
            double tolerance = 8 * Math.ulp(Math.max(dt, stages.get(nextStage).duration()));
            if (nextRemaining <= tolerance) {
                nextError = 0;
                if (++nextStage == stages.size()) {
                    nextStage = -1;
                    nextRemaining = 0;
                } else nextRemaining = stages.get(nextStage).duration();
            }
            if (adjustable <= 8 * Math.ulp(dt)) adjustable = 0;
        }
    }

    /** 物理线程在申报阶段切断连续通道，交付时将开度归零，保留点火冲量与已付固定段。 */
    void cutThrottle() {
        nextOpening = 0;
        area = 0;
        demand = 0;
    }

    /**
     * 物理线程在可调时段上积分线性斜坡。固定段冻结开度，峰值功率按整步时间平均。
     *
     * @param throttle 本步目标开度
     * @return 持续通道需求，W
     */
    float requestPower(float throttle) {
        if (adjustable <= 0 || model.getMaxThrust() == 0) return 0;
        double target = Float.isFinite(throttle) ? Math.clamp(throttle, 0f, 1f) : 0;
        double opening = start.opening;
        double response = model.getResponseTime();
        double reach = Math.abs(target - opening) * response;
        double ramp = Math.min(adjustable, reach);
        nextOpening = reach <= adjustable ? target : opening + Math.copySign(ramp / response, target - opening);
        area = (opening + nextOpening) * ramp * 0.5 + nextOpening * (adjustable - ramp);
        demand = (float) (model.getMaxPower() * (area / dt));
        return demand;
    }

    /** 物理线程按本步需求计算实供比例，零功耗设备始终可用。 */
    private double ratio(float supplied) {
        return model.getMaxPower() == 0 ? 1
                : demand > 0 && Float.isFinite(supplied) ? Math.clamp((double) supplied / demand, 0, 1) : 0;
    }

    /**
     * 物理线程预览出力，交付前不改变已付段或序号。
     *
     * @param supplied 实供功率，W
     * @return 本步沿轴冲量，N·s
     */
    double impulse(float supplied) {
        return fixed + model.getMaxThrust() * area * ratio(supplied);
    }

    /**
     * 物理线程仅在刚体交付成功后确认进度和点火序号。生命周期已切换时不覆盖主线程状态。
     *
     * @param supplied 持续通道实际分到的功率，W
     * @return 沿安装轴交付的总冲量，N·s
     */
    double commit(float supplied) {
        double result = impulse(supplied);
        payment.settle(true);
        float thrust = nextStage >= 0 ? ignition.stages().get(nextStage).thrust()
                : (float) (model.getMaxThrust() * nextOpening * ratio(supplied));
        if (accepted || start.stage != nextStage || start.remaining != nextRemaining || start.error != nextError
                || start.opening != nextOpening || start.thrust != thrust || start.impulse != result
                || start.igniting != (nextStage >= 0)) {
            current.compareAndSet(start, new State(nextStage, nextRemaining, nextError, nextOpening,
                    start.sequence + (accepted ? 1 : 0), result, thrust, nextStage >= 0));
        }
        return result;
    }

    /** 物理线程撤销尚未交付的首步，保留上次成功交付的曲线进度。 */
    void reject() {
        payment.settle(false);
        if (start != null && (start.impulse != 0 || start.thrust != 0 || start.igniting)) {
            current.compareAndSet(start, start.silent(false));
        }
    }

    /** 物理线程在 finally 中结清异常路径的预付，步外禁止重入。 */
    void end() {
        payment.settle(false);
        start = null;
        dt = 0;
        if (accepted) accepted = false;
        fixed = 0;
        demand = 0;
    }

    /** 主线程停机或物理线程发现损坏时终止出力，保留单调点火序号。 */
    void stop() {
        current.updateAndGet(state -> state.silent(true));
    }

    /** 主线程休眠时冻结已付进度并撤销本步输出。 */
    void pause() {
        current.updateAndGet(state -> state.silent(false));
    }

    /**
     * 客户端主线程按成功点火次数差恢复同批脉冲。单次收包设上限，避免异常序号造成无界声画开销。
     *
     * @param sequence 实例累计成功次数，非负
     * @param thrust 同批步末推力，N
     * @param igniting 固定段是否在执行
     * @param baseline 全量只建立基线，装配中途加入的实例由安装存档提供起点
     * @return 本次应播放的首闪数，重复或过期样本返回零
     */
    int receive(long sequence, float thrust, boolean igniting, boolean baseline) {
        long previous = state().sequence;
        if (!baseline && sequence < previous) return 0;
        current.set(new State(-1, 0, 0, 0, sequence, 0, thrust, igniting));
        return baseline || ignition == null ? 0 : (int) Math.min(sequence - previous, 64L);
    }

    /**
     * 主线程保存已交付进度。起步冲量和本步预付不进入存档。
     *
     * @return 独立的 thruster 子标签
     */
    CompoundTag save() {
        State snapshot = state();
        var tag = new CompoundTag();
        tag.putInt("stage", snapshot.stage);
        tag.putDouble("remaining", snapshot.remaining);
        tag.putDouble("opening", snapshot.opening);
        tag.putLong("sequence", snapshot.sequence);
        return tag;
    }

    /**
     * 加载线程按当前型号恢复已付进度。无标签从空闲开始，非法进度清空且不产生点火事件。
     *
     * @param tag thruster 子标签
     * @return 数据有效时为真，失配时由安装实例记录定位信息
     */
    boolean load(@Nullable CompoundTag tag) {
        current.set(State.idle(0));
        if (tag == null) return true;
        if (!tag.contains("stage", Tag.TAG_INT) || !tag.contains("remaining", Tag.TAG_ANY_NUMERIC)
                || !tag.contains("opening", Tag.TAG_ANY_NUMERIC) || !tag.contains("sequence", Tag.TAG_LONG)) return false;
        long savedSequence = tag.getLong("sequence");
        if (savedSequence < 0) return false;
        current.set(State.idle(savedSequence));
        int index = tag.getInt("stage");
        double seconds = tag.getDouble("remaining");
        double u = tag.getDouble("opening");
        if (!(u >= 0 && u <= 1) || model.getMaxThrust() == 0 && u > 0 || !Double.isFinite(seconds)) return false;
        if (index == -1) {
            if (seconds != 0) return false;
        } else if (ignition == null || savedSequence == 0 || index < 0 || index >= ignition.stages().size()
                || seconds <= 0 || seconds > ignition.stages().get(index).duration()) return false;
        current.set(new State(index, seconds, 0, u, savedSequence, 0, 0, false));
        return true;
    }
}
