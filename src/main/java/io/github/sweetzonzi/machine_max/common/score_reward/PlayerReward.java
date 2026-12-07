package io.github.sweetzonzi.machine_max.common.score_reward;

import net.minecraft.sounds.SoundEvent;
import org.jetbrains.annotations.Nullable;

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

    /**
     * 这条战果在客户端播放的提示音。
     *
     * <p>按类型推导，不参与编码：战果类型编号本来就在批次里传输（{@code RewardType#writeType}），
     * 两端解出同一个具体类，因此两端算出同一个 {@link RewardSounds} 常量，不需要再同步事件本身。</p>
     *
     * <p>默认没有声音：修复、经验等战果只更新横幅。子类按自身语义覆盖。</p>
     *
     * @return 提示音事件；本战果不出声时为 {@code null}
     */
    @Nullable
    public SoundEvent getSoundEvent() {
        return null;
    }
}
