package io.github.sweetzonzi.machine_max.common.control;

/** Spring2 伺服的速度前馈。所有位置与位移使用关节原生单位（m 或 rad）。 */
public final class ServoControl {
    private ServoControl() {
    }

    /**
     * 物理线程将 Spring2 的位置误差修正比例换算成提前步数。
     * 在速度和力矩充足时，求解器每步消除 ERP 比例的误差。
     *
     * @param erp 本步有效的电机 ERP，未单独设置时使用物理世界的关节 ERP
     * @return 从步首位置起算的提前步数，无效比例返回零
     */
    public static float leadSteps(float erp) {
        float steps = 1f / erp;
        return steps > 0f && Float.isFinite(steps) ? steps : 0f;
    }

    /**
     * 物理线程按期望单步位移提前伺服目标。限速只作用于前馈分量，实际出力由求解器限幅。
     * 上下限反序代表自由轴，有限轴的输入应与行程在同一圈。
     *
     * @param position 本步参考位置
     * @param delta 期望单步位移，与位置同单位
     * @param maxStep 伺服每步最大位移，正数
     * @param steps 从参考位置算起的提前步数
     * @param lower 行程下限
     * @param upper 行程上限
     * @return 限位后的伺服目标，无有效前馈时保留原位置
     */
    public static float advance(float position, float delta, float maxStep, float steps, float lower, float upper) {
        if (delta == 0f || !Float.isFinite(delta) || !(maxStep > 0f) || !(steps > 0f)) return position;
        float target = position + Math.clamp(delta, -maxStep, maxStep) * steps;
        if (!Float.isFinite(target)) return position;
        return lower <= upper ? Math.clamp(target, lower, upper) : target;
    }

    /**
     * 物理线程从相邻两次动画或 IK 目标估计位移。当前目标已在步末，提前量需扣除一步。
     * 连续旋转轴按最短弧差分，有限轴沿实际行程差分。跨过整个伺服减速区的跳变只做位置跟随。
     *
     * @param previous 上一步限位后的目标，首次接管时为 NaN
     * @param current 本步限位后的目标
     * @param angular 是否为旋转轴
     * @param maxStep 伺服每步最大位移，正数
     * @param leadSteps 从步首算起的提前步数
     * @param lower 行程下限
     * @param upper 行程上限
     * @return 仅用于电机的目标，首步、跳变或无有效前馈时返回当前目标
     */
    public static float sampledTarget(float previous, float current, boolean angular, float maxStep,
                                      float leadSteps, float lower, float upper) {
        if (!Float.isFinite(previous) || previous == current || leadSteps <= 1f) return current;
        float delta = current - previous;
        if (angular && lower > upper && Math.abs(delta) > Math.PI) {
            delta = (float) Math.IEEEremainder(delta, 2 * Math.PI);
        }
        // 超过 maxStep / ERP 时，原位置误差已经足以请求最高速度，避免对切换姿态外推。
        if (Math.abs(delta) > maxStep * leadSteps) return current;
        return advance(current, delta, maxStep, leadSteps - 1f, lower, upper);
    }
}
