package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import com.jme3.math.Vector3f;

/** 单个接触斑的滑动耗功与落笔节拍。物理线程只使用无状态计算，实例由主线程持有。 */
final class RutTrail {
    static final float EXIT_SPEED = 1f;
    static final float ENTER_SPEED = 2f;
    static final double TRACK_MIN_SPEED = .25;
    static final double FOOTPRINT = .16; // 等效接地长度，m
    // 单位接地面积耗功，J/m²。托底刮面按凸子形状汇总各点的功，再按横向宽度分摊。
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
     * 物理线程按单个承重轮的法向冲量估算地压。等效承载长度 0.6 m，松软地表需要 1.5 kPa，
     * 普通土面需要 5 kPa。按步长折算压力，避免用一次碰撞的峰值速度决定正常压印。
     *
     * @param impulse 本步承重轮的总法向冲量，单位 N·s
     * @param dt 物理步长，单位 s
     * @param width 轮面全宽，单位 m
     * @param loose 松软地表传 true
     * @return 本步承载足以形成印迹时为 true
     */
    static boolean loadedTrack(double impulse, float dt, float width, boolean loose) {
        return dt > 0 && width > 0 && Double.isFinite(impulse)
                && impulse >= (loose ? 1_500 : 5_000) * width * .6 * dt;
    }

    /**
     * 主线程判断新受力点是否落在刚压过的同一条带内。只有向后换轮且横移未出带宽才保留前缘。
     *
     * @param dx 相对压印前缘的世界 X 位移，单位 m
     * @param dz 相对压印前缘的世界 Z 位移，单位 m
     * @param tx 沿实际行驶方向的水平单位向量 X 分量
     * @param tz 沿实际行驶方向的水平单位向量 Z 分量
     * @param width 压印全宽，单位 m
     * @return 位于前缘后方且在单次接地区间长度内时为 true
     */
    static boolean behindFront(double dx, double dz, double tx, double tz, double width) {
        double along = dx * tx + dz * tz;
        return along < 0 && along >= -7.99 && Math.abs(dx * tz - dz * tx) <= width * .5;
    }

    /**
     * 主线程估算接地矩形本步扫过的新面积。横向位移沿带长线性变化，
     * 绕带内一点转动时按零点两侧分别积分，避免反向的首尾位移抵消。
     *
     * @param width 接地全宽，单位 m
     * @param length 首尾承载点间距，单位 m
     * @param along 带面中心纵向位移，单位 m
     * @param front 前端有符号横向位移，单位 m
     * @param rear 后端有符号横向位移，单位 m
     * @return 扫过的面积，单位 m²
     */
    static double sweptArea(double width, double length, double along, double front, double rear) {
        double side = front * rear < 0 ? (front * front + rear * rear) / (2 * Math.abs(front - rear))
                : Math.abs(front + rear) * .5;
        return width * Math.abs(along) + (length + FOOTPRINT) * side;
    }

    /**
     * 主线程按整段接地面积分摊摩擦功，按新扫过的面积衰减。压纹只累计行程，强滑移才计算连续沟的深度。
     *
     * @param distance 两端最大移动距离，单位 m
     * @param joules 全带本步滑动耗功，单位 J
     * @param length 首尾承载点间距，单位 m
     * @param swept 本步扫过的新面积，单位 m²，非负
     * @param slip 按法向冲量加权的滑速，单位 m/s
     * @param loose 松软地表传 true
     * @return 0 表示按节距压印，正值为连续沟的深度层数，普通土面上限 2，松软地表上限 4
     */
    int advanceTrack(double distance, double joules, double length, double swept, float slip, boolean loose) {
        int depth = integrate(distance, joules, slip, width * (FOOTPRINT + length), swept);
        if (!entered) uncommittedTravel += distance;
        if (depth == 0) return 0;
        return loose ? Math.max(2, depth) : Math.min(2, depth);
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
        return advance(distance, joules, slip, width);
    }

    /**
     * 主线程按本步投影横宽分摊摩擦功。转动或倾斜时，接地宽度随姿态变化。
     * @param distance 接触斑移动距离，单位 m，非负
     * @param joules 本步接触耗功，单位 J
     * @param slip 最大切向滑速，单位 m/s
     * @param width 投影接地宽度，单位 m，正有限值
     * @return 绝对下切层数，范围 0～4
     */
    int advance(double distance, double joules, float slip, double width) {
        return integrate(distance, joules, slip, width * FOOTPRINT, width * distance);
    }

    /**
     * 主线程按接地斑被新地面替换的比例更新单位面积耗功。纯滑转时直接按面积积分。
     *
     * @param distance 本步行程，单位 m，非负
     * @param joules 本步耗功，单位 J
     * @param slip 切向滑速，单位 m/s
     * @param area 实际接地面积，单位 m²，正有限值
     * @param swept 本步扫过的新面积，单位 m²，非负
     * @return 绝对下切层数 0～4，无效输入或脱离滑动时清零
     */
    private int integrate(double distance, double joules, float slip, double area, double swept) {
        if (!(slip >= (entered ? EXIT_SPEED : ENTER_SPEED)) || !(joules > 0) || !Double.isFinite(joules)
                || !(distance >= 0) || !Double.isFinite(distance) || !(area > 0) || !Double.isFinite(area)
                || !(swept >= 0) || !Double.isFinite(swept)) {
            entered = false;
            workDensity = pitDensity = pitTravel = 0;
            return 0;
        }
        // 接地斑随位移更新。均匀运动下按面积分摊本步功，细分物理步长保持同一积分结果。
        double fraction = -Math.expm1(-swept / area);
        double increment = swept > 0 ? joules * fraction / swept : joules / area;
        workDensity = Math.min(2 * LAYER_TWO, workDensity * (1 - fraction) + increment);
        pitTravel += distance;
        // 只对轮面累计坑深。着地首步最多贡献两层，保留正常滑转的首步功，避免步长改变累计量。
        if (!wheel || pitTravel >= .0625) {
            pitTravel = 0;
            pitDensity = 0;
        } else {
            double density = joules / area;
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
