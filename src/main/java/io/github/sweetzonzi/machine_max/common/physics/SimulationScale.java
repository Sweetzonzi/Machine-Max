package io.github.sweetzonzi.machine_max.common.physics;

/**
 * 一个游戏会话的交战距离压缩倍率。服务端启动和远端登录时各发布一次，
 * 主线程、物理线程和音效线程共享不可变值。自由飞行的世界速度统一以格每秒表示。
 *
 * @param compression 每格对应的参考自由飞行米数，有限且在 [1, 8] 内
 */
public record SimulationScale(float compression) {
    public static final float DEFAULT = 3f;
    public static final float MAX = 8f;
    private static volatile SimulationScale active = new SimulationScale(DEFAULT);

    /** 校验配置和网络入口，禁止零分母和非有限物理量。 */
    public SimulationScale {
        if (!(compression >= 1 && compression <= MAX)) {
            throw new IllegalArgumentException("Invalid engagement compression: " + compression);
        }
    }

    /**
     * 各线程共享当前会话的尺度。
     * @return 最近一次发布的不可变快照，未进入世界时初值为默认尺度
     */
    public static SimulationScale current() {
        return active;
    }

    /**
     * 主线程在进入世界时发布服务端生效值。集成服的本地登录共用服务端快照。
     * @param scale 服务端启动时冻结的倍率
     */
    public static void install(SimulationScale scale) {
        if (!active.equals(scale)) active = scale;
    }

    /**
     * 物理线程和声音播放方使用相同的海平面音速。
     * @return 传播速度，格每秒
     */
    public float soundSpeed() {
        return 340.29f / compression;
    }

    /**
     * 物理线程用世界空速计算零部件升阻力。参考空速为 K 倍世界空速，动压与空速平方成正比。
     * 乘数只作用于空气的二次项，黏性阻力、浮力及弹道积分各自使用其独立参数。
     *
     * @return 无量纲动压倍率 K²
     */
    public float dynamicPressureMultiplier() {
        return compression * compression;
    }

    /**
     * 主线程与物理线程计算相对炮口初速，平台世界速度由调用方另行叠加。
     * @param base 弹种名义初速，米每秒
     * @param multiplier 炮管倍率，含耐久影响
     * @param bonus 名义固定加成，米每秒
     * @return 世界中的相对炮口初速，格每秒
     */
    public float muzzleSpeed(float base, float multiplier, float bonus) {
        return (base * multiplier + bonus) / compression;
    }

    /**
     * 物理线程按名义标定判断热痕等绝对速率阈值。
     * @param speed 世界速率，格每秒
     * @return 等效速率，米每秒
     */
    public float referenceSpeed(float speed) {
        return speed * compression;
    }

    /**
     * 物理线程按相对炮口速率求后坐动量，按入射和出射的速率差求命中冲量。
     * @param mass 参与结算的质量，千克
     * @param speed 世界速率或速率差，格每秒
     * @return 等效动量或动量损失，牛顿秒
     */
    public float momentum(float mass, float speed) {
        return mass * referenceSpeed(speed);
    }

    /**
     * 物理线程用速率平方求动能，也接受入射、出射速率的平方差。
     * @param mass 结算质量，千克
     * @param speedSquared 非负速率平方或平方差，格²每秒²
     * @return 等效动能或耗能，焦耳
     */
    public double kineticEnergy(float mass, double speedSquared) {
        return 0.5 * mass * speedSquared * compression * compression;
    }
}
