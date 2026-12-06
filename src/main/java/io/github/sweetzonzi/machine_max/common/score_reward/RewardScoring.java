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

    /** 一次连接断开的暂定分值，与整车是否分裂无关。 */
    public static int connectorDetach() {
        return 50;
    }

    /**
     * @return 一次子系统瘫痪的暂定分数
     */
    public static int subsystemDisable() {
        return 100;
    }

    /**
     * @return 一个部件被摧毁的暂定分数
     */
    public static int partDestroy() {
        return 150;
    }

    /**
     * @return 一台载具被摧毁的暂定分数
     */
    public static int vehicleDestroy() {
        return 500;
    }

    /**
     * @return 一次断带的暂定分数
     */
    public static int trackBreak() {
        return 100;
    }
}
