package io.github.sweetzonzi.machine_max.common.mech.part.collision;

/**
 * 服务端物理线程的单轮面反馈。所有方向都用轮胎切平面的前向和侧向坐标表示。
 * 求解前只读紧邻的已完成子步，求解后按支撑冲量合并本步各点。
 */
final class WheelGrip {
    private int lastStep;
    private float load;
    private float forward;
    private float side;
    private double usageSum;

    /**
     * 物理线程为一个接触点选择主轴和正交轴。主轴的正负号不改变双边摩擦约束。
     *
     * @param step 当前物理子步序号
     * @param slipForward 胎面相对地面的纵向滑移速度，单位 m/s
     * @param slipSide 胎面相对地面的侧向滑移速度，单位 m/s
     * @param rollingSpeed 轮心相对路面的前向分速，单位 m/s，倒车为负
     * @param muForward 纵滑曲线给出的非负纵向摩擦系数
     * @param muSide 侧偏曲线给出的非负侧向摩擦系数
     * @param scale 刚体、路面及湿滑修正的非负乘积
     * @return 本步主方向、第二轴长度和对应的摩擦上限，供求解和结算共用
     */
    Contact resolve(int step, float slipForward, float slipSide, float rollingSpeed,
                    float muForward, float muSide, float scale) {
        float speed = (float) Math.hypot(slipForward, slipSide);
        // 主轴及时对准滑移。第二轴按相对车速逐渐卸载，让高速出弯的小幅残余横滑能被纠正。
        float alignment = smooth((speed - .01f) / .24f);
        float fullSlide = Math.max(.5f, .06f * Math.abs(rollingSpeed));
        float sliding = smooth((speed / fullSlide - .1f) / .9f);
        float usage = lastStep == step - 1 && load > 0 ? (float) (usageSum / load) : 0;
        float x = 1, y = 0;
        float length = (float) Math.hypot(forward, side);
        if (usage > .001f && length > 1e-6f) {
            x = forward / length;
            y = side / length;
        }
        if (alignment > 0) {
            // 按短弧混合两条无向轴，避免制动或倒车时反平行向量相消。
            float k = (x * slipForward + y * slipSide < 0 ? -alignment : alignment) / speed;
            x = x * (1 - alignment) + slipForward * k;
            y = y * (1 - alignment) + slipSide * k;
            float norm = (float) Math.hypot(x, y);
            x /= norm;
            y /= norm;
        }

        // 椭圆半径取决于实际求解轴。两行独立限幅，接近饱和或明显滑移时收窄第二轴。
        float mu = radius(x, y, muForward, muSide);
        float secondary = 1 - Math.max(sliding, smooth((usage - .8f) / .2f));
        if (mu > 0) secondary *= Math.min(1, radius(-y, x, muForward, muSide) / mu);
        return new Contact(this, x, y, secondary, mu,
                Math.max(.001f, scale * muForward), Math.max(.001f, scale * muSide));
    }

    /**
     * 物理线程按单位方向取摩擦椭圆半径。
     *
     * @param x 主轴纵向分量
     * @param y 主轴侧向分量
     * @param a 非负纵向半径
     * @param b 非负侧向半径
     * @return 有效半径，退化的椭圆在零轴方向取零
     */
    private static float radius(float x, float y, float a, float b) {
        if (x == 0) return b;
        if (y == 0) return a;
        double denominator = Math.hypot(x * b, y * a);
        return denominator > 0 ? (float) ((double) a * b / denominator) : 0;
    }

    /**
     * 物理线程计算两端斜率为零的过渡权重。
     *
     * @param value 过渡区间内的相对位置，可越界
     * @return 零到一的连续权重
     */
    private static float smooth(float value) {
        float t = Math.clamp(value, 0f, 1f);
        return t * t * (3 - 2 * t);
    }

    /** 一个子步内的接触数据。第二行方向为 (-y, x) 乘 secondary。 */
    record Contact(WheelGrip wheel, float x, float y, float secondary, float mu,
                   float effectiveForward, float effectiveSide) {
        /**
         * 物理线程将求解器行冲量还原为轮胎纵横冲量。每个接触点只在求解后计入一次。
         *
         * @param step 已完成的子步序号
         * @param normal 正向支撑冲量，单位 N·s
         * @param first 作用在轮胎上的第一行冲量，单位 N·s
         * @param second 作用在轮胎上的第二行冲量，单位 N·s，尚未乘方向长度
         */
        void collect(int step, float normal, float first, float second) {
            if (!(normal > 0) || !Float.isFinite(normal) || !Float.isFinite(first) || !Float.isFinite(second)) return;
            if (wheel.lastStep != step) {
                wheel.lastStep = step;
                wheel.load = wheel.forward = wheel.side = 0;
                wheel.usageSum = 0;
            }
            second *= secondary;
            float longitudinal = x * first - y * second;
            float lateral = y * first + x * second;
            wheel.load += normal;
            wheel.forward += longitudinal;
            wheel.side += lateral;
            // 按 Jn 加权，避免轻触点独占反馈。各点先算利用率，异向冲量不会互相抵消。
            wheel.usageSum += Math.hypot(longitudinal / effectiveForward, lateral / effectiveSide);
        }
    }
}
