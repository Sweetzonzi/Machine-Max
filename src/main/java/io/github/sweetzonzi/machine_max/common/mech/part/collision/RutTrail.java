package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import com.jme3.math.Vector3f;

/** 单个接触斑的滑动耗功与落笔节拍。物理线程只使用无状态计算，实例由主线程持有。 */
final class RutTrail {
    static final float EXIT_SPEED = 1f;
    static final float ENTER_SPEED = 2f;
    private static final double FOOTPRINT = .16; // 等效接地长度，m
    // 单位接地面积耗功，J/m²。钢箱四角分摊载荷时，沙地每条划痕约 1100 J/m²。
    private static final double TIRE_ONE = 1_500;
    private static final double SCRAPE_ONE = 750;
    private static final double LAYER_TWO = 6_000;
    private static final double PIT_THREE = 35_000;
    private static final double PIT_FOUR = 80_000;

    private final double width;
    private final boolean wheel;
    private double workDensity;
    private double pitDensity;
    private double pitTravel;
    private double uncommittedTravel;
    private boolean entered;
    private long lastCommit = Long.MIN_VALUE;

    /**
     * 主线程为一个接触斑创建独立的耗功累计器。
     *
     * @param width 接地全宽，单位 m，范围 (0, 2]
     * @param wheel 轮面传 true，托底点传 false
     */
    RutTrail(float width, boolean wheel) {
        this.width = width;
        this.wheel = wheel;
    }

    /**
     * 物理线程取接触点速度在承载切面上的分量大小。
     *
     * @param velocity 含轮面自转的相对速度，单位 m/s
     * @param normal 指向零件的接触法线，允许非单位向量
     * @return 滑速，单位 m/s。退化法线或无效结果返回零
     */
    static float slipSpeed(Vector3f velocity, Vector3f normal) {
        float n2 = normal.lengthSquared();
        if (!(n2 > 0)) return 0;
        float scale = velocity.dot(normal) / n2;
        float x = velocity.x - scale * normal.x, y = velocity.y - scale * normal.y, z = velocity.z - scale * normal.z;
        float speed = (float) Math.sqrt(x * x + y * y + z * z);
        return Float.isFinite(speed) ? speed : 0;
    }

    /**
     * 物理线程估计滑动摩擦耗功上限。法向冲量已对时间积分。
     *
     * @param friction 合成动摩擦系数
     * @param impulse 本步求解的法向冲量，单位 N·s
     * @param slip 实际切向滑速，单位 m/s
     * @return 耗功，单位 J。无效载荷或滑速过低时返回零
     */
    static double work(float friction, float impulse, float slip) {
        if (!(friction > 0 && impulse > 0 && slip >= EXIT_SPEED)) return 0;
        double joules = (double) friction * impulse * slip;
        return Double.isFinite(joules) ? joules : 0;
    }

    /**
     * 主线程推进一个物理子步。接触斑移动时按距离衰减，原地滑转按接地面积积分。
     *
     * @param distance 本步落点的水平位移，单位 m，非负
     * @param joules 合并同一接触斑各点的耗功，单位 J
     * @param slip 接触斑最大切向滑速，单位 m/s
     * @return 绝对下切层数 0～4。输入无效或滑动结束时清空耗功并返回零
     */
    int advance(double distance, double joules, float slip) {
        if (!(slip >= (entered ? EXIT_SPEED : ENTER_SPEED)) || !(joules > 0) || !Double.isFinite(joules)
                || !(distance >= 0) || !Double.isFinite(distance)) {
            entered = false;
            workDensity = pitDensity = pitTravel = 0;
            return 0;
        }
        // 接地斑随位移更新。均匀运动下按面积分摊本步功，细分物理步长保持同一积分结果。
        double fraction = -Math.expm1(-distance / FOOTPRINT);
        double increment = distance > 0 ? joules * fraction / (width * distance) : joules / (width * FOOTPRINT);
        workDensity = Math.min(2 * LAYER_TWO, workDensity * (1 - fraction) + increment);
        pitTravel += distance;
        // 只对轮面累计坑深。着地首步最多贡献两层，保留正常滑转的首步功，避免步长改变累计量。
        if (!wheel || pitTravel >= .0625) {
            pitTravel = 0;
            pitDensity = 0;
        } else {
            double density = joules / (width * FOOTPRINT);
            pitDensity += entered ? density : Math.min(LAYER_TWO, density);
        }
        entered = true;
        uncommittedTravel += distance;
        if (pitDensity >= PIT_FOUR) return 4;
        if (pitDensity >= PIT_THREE) return 3;
        if (workDensity >= LAYER_TWO) return 2;
        return workDensity >= (wheel ? TIRE_ONE : SCRAPE_ONE) ? 1 : 0;
    }

    /**
     * 主线程检查时间和距离两个提交条件。
     *
     * @param tick 服务端世界时刻，单位 tick
     * @return 首笔或任一条件满足时为 true
     */
    boolean ready(long tick) {
        return lastCommit == Long.MIN_VALUE || uncommittedTravel >= .5 || tick - lastCommit >= 4;
    }

    /**
     * 主线程把提交时刻与弧长起点对齐到当前落点。
     *
     * @param tick 移交待提交段时的世界时刻，单位 tick
     */
    void committed(long tick) {
        lastCommit = tick;
        uncommittedTravel = 0;
    }

    /**
     * 主线程检查折返、段长和中点到弦的距离。
     *
     * @param ax 起点世界 X，单位 m
     * @param az 起点世界 Z，单位 m
     * @param bx 中间点世界 X，单位 m
     * @param bz 中间点世界 Z，单位 m
     * @param cx 终点世界 X，单位 m
     * @param cz 终点世界 Z，单位 m
     * @return 无折返、量化后长度安全且中点偏差不超过 1/256 m 时为 true
     */
    static boolean canMerge(double ax, double az, double bx, double bz, double cx, double cz) {
        double ux = bx - ax, uz = bz - az, vx = cx - bx, vz = cz - bz;
        if (ux * vx + uz * vz < 0) return false;
        double dx = cx - ax, dz = cz - az, chord2 = dx * dx + dz * dz;
        double cross = ux * vz - uz * vx;
        return chord2 <= 7.99 * 7.99 && cross * cross * 65536 <= chord2;
    }
}
