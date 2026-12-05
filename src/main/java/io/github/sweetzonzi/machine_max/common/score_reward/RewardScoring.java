package io.github.sweetzonzi.machine_max.common.score_reward;

public final class RewardScoring {
    public static final int SCORE_PER_RP = 10;

    private RewardScoring() {}

    public static int repair() {
        return 10;
    }

    public static int experience(int xp) {
        return Math.clamp((long) xp * 10, 0, Integer.MAX_VALUE);
    }

    public static int hit(float damage) {
        return Math.round(damage * 10);
    }

    public static int entityKill() {
        return 100;
    }
}
