package io.github.sweetzonzi.machine_max.client.render.gui.hud;

/** 客户端每帧采样一个预览标记。只平滑超距时的几何，是否可锁始终取当刻观测。 */
final class TargetRangeMotion {
    private static final double MIN_SPREAD = 2.0;
    private static final double MAX_SPREAD = 19.0;
    private static final double KICK = 10.0;
    private static final double EASE_MS = 45.0;
    private static final double CLOSE_MS = 165.0;
    private static final double KICK_MS = 280.0;
    private static final double FLASH_MS = 145.0;
    private static final double MESSAGE_MS = 1100.0;

    private long lastFrame = -1;
    private long rejected = -1;
    private long closed = -1;
    private double fraction;
    private boolean tooFar;

    /** 更换候选或退出标记层时丢弃上一目标的过渡和短按反馈。 */
    void reset() {
        lastFrame = rejected = closed = -1;
        fraction = 0;
        tooFar = false;
    }

    /** 由玩家的超距短按触发一次，连续短按从最近一次计时。 */
    void reject(long nowNanos) {
        rejected = nowNanos;
    }

    /**
     * @param shortfall 本轮观察距离超出实际锁定距离的部分，单位为格
     * @param band 同一目标有效发现距离与锁定距离之差，单位为格
     * @param nowNanos 画面时钟，单位纳秒
     */
    void update(double shortfall, double band, long nowNanos) {
        if (shortfall > 0) {
            double desired = band > 0 ? Math.clamp(shortfall / band, 0.0, 1.0) : 1.0;
            double blend = tooFar ? 1.0 - Math.exp(-elapsed(lastFrame, nowNanos) / EASE_MS) : 1.0;
            fraction += (desired - fraction) * blend;
        } else {
            // 在门限附近来回穿越时不连续播放合拢回弹。
            if (tooFar && elapsed(closed, nowNanos) >= 2 * CLOSE_MS) closed = nowNanos;
            fraction = 0;
            rejected = -1;
        }
        tooFar = shortfall > 0;
        lastFrame = nowNanos;
    }

    /** @return 单侧尖括号相对稳态的外移量，单位为文档像素，负数为合拢过冲 */
    double spread() {
        if (!tooFar) return -2.0 * pulse(closed, CLOSE_MS);
        return MIN_SPREAD + (MAX_SPREAD - MIN_SPREAD) * fraction + KICK * pulse(rejected, KICK_MS);
    }

    /** @return 远处的笔画略收细，贴近锁定距离时恢复完整线宽 */
    double strokeScale() {
        return 1.0 - 0.16 * fraction;
    }

    /** @return 尖括号不透明度，文字始终独立显示 */
    double opacity() {
        return !tooFar || flashing() ? 1.0 : 0.92 - 0.40 * fraction;
    }

    boolean flashing() {
        return elapsed(rejected, lastFrame) < FLASH_MS;
    }

    boolean showShortfall() {
        return elapsed(rejected, lastFrame) < MESSAGE_MS;
    }

    private double pulse(long start, double durationMs) {
        double ms = elapsed(start, lastFrame);
        return ms >= durationMs ? 0 : Math.sin(Math.PI * ms / durationMs);
    }

    private static double elapsed(long start, long nowNanos) {
        return start < 0 ? Double.POSITIVE_INFINITY : Math.max(0, nowNanos - start) / 1_000_000.0;
    }
}
