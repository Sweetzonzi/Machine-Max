package io.github.sweetzonzi.machine_max.common.mech.projectile;

/**
 * 投射物稳定性。所有函数可在任意线程调用，路程均为世界中的实际毫米数。
 * 正值记录尚可穿越的加权厚度，负值的绝对值记录失稳后的路程，零为两段的交界。
 */
final class ProjectileStability {
    private ProjectileStability() {}

    /**
     * 任意线程求失稳进度。
     *
     * @param d 稳定距离，mm，零表示无限稳定
     * @param state 有符号稳定距离，mm
     * @return 0 到 1 的进度
     */
    static double progress(double d, double state) {
        return d > 0 ? Math.clamp(-state / d, 0.0, 1.0) : 0;
    }

    /**
     * 任意线程求当前有效穿深与基础余额之比。
     *
     * @param d 稳定距离，mm
     * @param state 有符号稳定距离，mm
     * @param floor 充分失稳的效率，范围为 0 到 1
     * @return 穿深效率
     */
    static double efficiency(double d, double state, double floor) {
        return 1 - (1 - floor) * progress(d, state);
    }

    /**
     * 任意线程沿一段均匀介质推进。稳定阶段按实心占比和材质计费，越过零点后只计实距。
     *
     * @param d 稳定距离，mm
     * @param state 段首有符号稳定距离，mm
     * @param mm 路程，mm，非负
     * @param weight 每毫米的稳定消耗，空气为零
     * @return 段末有符号稳定距离，mm
     */
    static double advance(double d, double state, double mm, double weight) {
        if (!(d > 0)) return 0;
        if (!(mm > 0)) return state;
        if (state > 0) {
            if (!(weight > 0)) return state;
            double stable = state / weight;
            if (mm < stable) return state - mm * weight;
            return Math.max(-d, stable - mm);
        }
        return Math.max(-d, state - mm);
    }

    /**
     * 任意线程积分空气段上的失稳进度。线性发展部分按梯形计算，饱和部分按全长计算。
     *
     * @param d 稳定距离，mm
     * @param state 段首有符号稳定距离，mm
     * @param mm 空气段长，mm
     * @return 进度沿路程的积分，单位为米
     */
    static double airExposure(double d, double state, double mm) {
        if (!(d > 0) || state > 0 || !(mm > 0)) return 0;
        double ramp = Math.min(mm, Math.max(0, d + state));
        return (mm - ramp * (d + state - 0.5 * ramp) / d) * 0.001;
    }

    /**
     * 任意线程积分实体段上的 1/η。均匀材料拆成多个体素切片时，基础穿深消耗保持一致。
     *
     * @param d 稳定距离，mm
     * @param state 段首有符号稳定距离，mm
     * @param mm 实距，mm，非负
     * @param weight 每毫米的稳定消耗，含实心占比
     * @param floor 充分失稳的效率，范围为 0 到 1
     * @return 计算基础穿深扣款的等效长度，mm，效率为零时为正无穷
     */
    static double equivalentLength(double d, double state, double mm, double weight, double floor) {
        if (!(d > 0) || floor >= 1 || mm <= 0) return mm;
        double stable = state > 0 ? state / weight : 0;
        if (mm <= stable) return mm;
        double developing = Math.max(0, d + Math.min(state, 0));
        double ramp = Math.min(mm - stable, developing);
        double tail = mm - stable - ramp;
        double length = stable;
        if (ramp > 0) {
            double slope = (1 - floor) / d;
            double endEfficiency = floor + slope * (developing - ramp);
            length += Math.log1p(slope * ramp / endEfficiency) / slope;
        }
        return tail > 0 ? length + tail / floor : length;
    }

    /**
     * 任意线程在末片内反求停点。仅跨越效率变化区间时需要二分，误差小于片长的千万分之一。
     *
     * @param d 稳定距离，mm
     * @param state 段首有符号稳定距离，mm
     * @param mm 片长，mm
     * @param weight 每毫米的稳定消耗
     * @param floor 充分失稳的效率
     * @param allowance 余额允许的等效长度，mm
     * @return 片内钻深，mm
     */
    static double depth(double d, double state, double mm, double weight, double floor, double allowance) {
        if (!(allowance > 0)) return 0;
        if (!(d > 0) || floor >= 1 || (state > 0 && state >= mm * weight)) return Math.min(allowance, mm);
        if (state <= -d) return floor > 0 ? Math.min(allowance * floor, mm) : 0;
        double lo = 0, hi = mm;
        for (int i = 0; i < 25; i++) {
            double mid = (lo + hi) * 0.5;
            if (equivalentLength(d, state, mid, weight, floor) <= allowance) lo = mid;
            else hi = mid;
        }
        return (lo + hi) * 0.5;
    }
}
