package io.github.sweetzonzi.machine_max.common.score_reward;

/** 一次已经确认并计分的战果。子类保存各自的数据，不负责合并、入账或发送。 */
public abstract class PlayerReward {
    /** 目标无法在收件人的世界中引用时使用。 */
    public static final int NO_TARGET = -1;
    private final int score;

    /**
     * 构造尚未合并的单次战果。
     *
     * @param score 服务端给出的非负横幅分数，不是研发点；零分也可以播报
     */
    protected PlayerReward(int score) {
        if (score < 0) throw new IllegalArgumentException("Negative reward score");
        this.score = score;
    }

    public final int score() {
        return score;
    }
}
