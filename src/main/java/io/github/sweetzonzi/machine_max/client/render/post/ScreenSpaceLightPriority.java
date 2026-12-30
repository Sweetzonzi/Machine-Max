package io.github.sweetzonzi.machine_max.client.render.post;

/**
 * 光源来源的优先级常量：数值越小越优先。
 *
 * <p>容量表按 {@code (优先级升序, 投影半径降序)} 保留候选，因此车灯优先于火光、火光优先于光束、
 * 光束优先于枪口火光、枪口火光优先于推进器点火闪光、点火闪光优先于命中光、命中光优先于推进器持续尾焰、
 * 持续尾焰优先于曳光（0 / 10 / 12 / 15 / 16 / 17 / 18 / 20）。优先级不是保留名额：高优先级占满容量时
 * 低优先级来源会被全部排除。</p>
 *
 * <p>优先级由来源实例显式声明（{@link ScreenSpaceLightSource#priority()}），不由枚举声明顺序决定；
 * 同一来源需要两种优先级时拆成两个来源实例。本类只提供常量，不持有状态。</p>
 */
public final class ScreenSpaceLightPriority {

    /** 载具车灯（P4/P5 接入） */
    public static final int VEHICLE_LIGHT = 0;
    /** 爆炸火光（P2 接入） */
    public static final int EXPLOSION_LIGHT = 10;
    /** 武器光束（线光源 + 落点点光） */
    public static final int BEAM_LIGHT = 12;
    /**
     * 枪口火光。
     *
     * <p>排在爆炸火光之后、曳光之前：它比曳光更"事件性"（开火当帧才存在）、通常也更靠近相机，
     * 但重要性低于一次起爆。</p>
     */
    public static final int MUZZLE_FLASH = 15;
    /** 推进器点火瞬闪（短寿命脉冲，优先级紧随枪口火光之后） */
    public static final int THRUSTER_IGNITION = 16;
    /** 短时的命中表面照明。 */
    public static final int IMPACT_LIGHT = 17;
    /** 推进器持续尾焰（低于爆炸/光束/枪口/命中光，避免多喷口挤占关键战斗光效） */
    public static final int THRUSTER_WORKING = 18;
    /** 投射物曳光 */
    public static final int PROJECTILE_TRACER = 20;

    private ScreenSpaceLightPriority() {
    }
}
