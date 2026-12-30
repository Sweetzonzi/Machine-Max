package io.github.sweetzonzi.machine_max.common.mech.subsystem;

/**
 * 分离踏板模式的方向门控。运动时只允许同向驱动，停稳后自动驾驶读取有符号油门，
 * 玩家使用驾驶席选择的方向。固定电驱也可以选倒车，实际源轴符号由传动路径确定。
 */
final class ShiftDirection {

    /** 往前进挡选。 */
    static final byte FORWARD = 1;

    /** 往倒挡选。 */
    static final byte REVERSE = -1;

    /** 这一拍不换挡。 */
    static final byte HOLD = 0;

    /** 车速阈值（格/秒）：绝对值到此以上，方向由车速给出。 */
    private static final double MOVING_SPEED = 0.5;

    /** 油门阈值：停下时符号的绝对值要到这个量才当作方向请求，避开摇杆死区与噪声。 */
    private static final float THROTTLE_DEAD_ZONE = 0.05f;

    private ShiftDirection() {
    }

    /**
     * 推断本拍自动换挡的方向。
     *
     * @param speed              车身纵向速度，单位格/秒，正为前进、负为倒车
     * @param throttle           本拍油门，范围 [-1, 1]，负值表示倒车驱动请求
     * @param autonomous         是否无人驾驶（AI 代理、非玩家操作者或无驾驶者）
     * @param reverseSelected 玩家是否选择倒车，仅停车时读取
     * @return {@link #FORWARD}、{@link #REVERSE} 或 {@link #HOLD}
     */
    static byte infer(double speed, float throttle, boolean autonomous, boolean reverseSelected) {
        if (Math.abs(speed) >= MOVING_SPEED) {
            return speed > 0 ? FORWARD : REVERSE;
        }
        if (autonomous) {
            if (throttle > THROTTLE_DEAD_ZONE) return FORWARD;
            if (throttle < -THROTTLE_DEAD_ZONE) return REVERSE;
            return HOLD;
        }
        return reverseSelected ? REVERSE : FORWARD;
    }
}
