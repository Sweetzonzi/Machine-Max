package io.github.sweetzonzi.machine_max.common.mech.projectile;

/** 穿深与速率的双向换算。无世界状态，物理线程和伤害结算线程共用。 */
final class Penetration {
    private Penetration() {}

    /**
     * 任意线程按实际命中速度折算穿深。常穿深弹的余额保存在投射物上。
     *
     * @param speed 命中速率，米每秒
     * @param baseSpeed 基准速率，米每秒，正数
     * @param basePen 基准穿深或常穿深弹余额，mm RHA
     * @param exponent 速度幂指数，非负
     * @return 非负穿深，非法输入或溢出时为零
     */
    static float atSpeed(float speed, float baseSpeed, float basePen, float exponent) {
        if (!(speed >= 0 && basePen > 0 && exponent >= 0) || !Float.isFinite(speed)
                || !Float.isFinite(basePen) || !Float.isFinite(exponent)) return 0;
        if (exponent == 0) return basePen;
        if (!(baseSpeed > 0) || !Float.isFinite(baseSpeed)) return 0;
        float pen = (float) (basePen * Math.pow((double) speed / baseSpeed, exponent));
        return Float.isFinite(pen) ? pen : 0;
    }

    /**
     * 任意线程线性扣除防护值。跨段速度以单精度发布，等值耗尽允许四个单精度舍入单位。
     *
     * @param available 入射穿深，mm RHA
     * @param cost 本次接触实际消耗，mm RHA
     * @return 剩余穿深，耗尽或输入非法时为零
     */
    static double remaining(double available, double cost) {
        if (!(available > 0 && available <= Float.MAX_VALUE && cost >= 0)) return 0;
        double left = available - cost;
        return left > 4.0 * Math.ulp((float) available) ? left : 0;
    }

    /**
     * 任意线程将命中时的有效防护换算到基础余额。目标对穿深的独立修正仅作用于本层。
     *
     * @param available 当前基础余额，mm RHA
     * @param incoming 本次命中初始基础穿深，mm RHA
     * @param effective 计入失稳后的有效穿深，mm RHA
     * @param modified 经目标修正的有效穿深，mm RHA
     * @param armor 防护值，mm RHA
     * @return 基础余额，耗尽为零
     */
    static float afterContact(float available, float incoming, float effective, float modified, float armor) {
        if (!(effective > 0 && incoming > 0)) return 0;
        double budget = available * ((double) modified / effective);
        double cost = armor * ((double) incoming / effective);
        return (float) Math.min(available, remaining(budget, cost));
    }

    /**
     * 任意线程由剩余穿深反推速率。同一接触的动量、动能与弹道均取此值。
     *
     * @param speed 入射速率，米每秒
     * @param incoming 入射穿深，mm RHA
     * @param left 剩余穿深，mm RHA
     * @param exponent 速度幂指数，零表示速率与穿深独立
     * @return 出射速率，米每秒，耗尽或非法时为零，最大为入射速率
     */
    static float exitSpeed(float speed, double incoming, double left, float exponent) {
        if (!(speed > 0 && incoming > 0 && left > 0 && exponent >= 0) || !Float.isFinite(speed)
                || !Double.isFinite(incoming) || !Double.isFinite(left) || !Float.isFinite(exponent)) return 0;
        if (exponent == 0 || left >= incoming) return speed;
        return (float) (speed * Math.pow(left / incoming, 1.0 / exponent));
    }
}
