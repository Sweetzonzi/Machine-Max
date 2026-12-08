package io.github.sweetzonzi.machine_max.client.render.gui.hud;

/** 横幅的独立时间轴；使用单调毫秒时钟，不依赖游戏 tick、帧率或页面脚本。 */
final class RewardBannerMotion {
    static final long ROUTINE_ROW_HOLD_MS = 3200;
    static final long EVENT_ROW_HOLD_MS = 5000;
    static final long FADE_MS = 240;
    static final long ENTER_MS = 160;
    static final long SCORE_MS = 240;

    private long fadeAt;
    private long enteredAt;
    private double entryFrom;
    private long scoreFrom, scoreTo, scoreAt;

    /**
     * 客户端主线程收包时更新总分和横幅退场时间；淡出中收到战果，从当前透明度恢复。
     *
     * @param now 收包时的单调毫秒时间
     * @param score 横幅累计分数
     * @param lastRowGoneAt 最后一行完成退场的单调毫秒时间，也是横幅开始淡出的时间
     */
    void receive(long now, long score, long lastRowGoneAt) {
        if (fadeAt == 0 || now >= fadeAt) {
            entryFrom = visibility(now);
            enteredAt = now;
        }
        fadeAt = lastRowGoneAt;
        if (scoreTo != score) {
            scoreFrom = displayedScore(now);
            scoreTo = score;
            scoreAt = now;
        }
    }

    double visibility(long now) {
        if (fadeAt == 0) return 0;
        if (now >= fadeAt) return 1 - progress(now, fadeAt, FADE_MS);
        return entryFrom + (1 - entryFrom) * easeOut(now, enteredAt, ENTER_MS);
    }

    boolean active(long now) {
        return fadeAt != 0 && now < fadeAt + FADE_MS;
    }

    long displayedScore(long now) {
        if (scoreFrom == scoreTo || now >= scoreAt + SCORE_MS) return scoreTo;
        long delta = scoreTo - scoreFrom;
        return scoreFrom + Math.min(delta, Math.round(delta * easeOut(now, scoreAt, SCORE_MS)));
    }

    double scorePulse(long now) {
        return scoreTo == scoreFrom ? 0 : 1 - easeOut(now, scoreAt, SCORE_MS);
    }

    void clear() {
        fadeAt = enteredAt = scoreFrom = scoreTo = scoreAt = 0;
        entryFrom = 0;
    }

    static double progress(long now, long start, long duration) {
        return Math.clamp((double) (now - start) / duration, 0, 1);
    }

    static double easeOut(long now, long start, long duration) {
        double remaining = 1 - progress(now, start, duration);
        return 1 - remaining * remaining * remaining;
    }
}
