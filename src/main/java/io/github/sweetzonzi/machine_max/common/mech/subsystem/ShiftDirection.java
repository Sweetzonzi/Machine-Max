package io.github.sweetzonzi.machine_max.common.mech.subsystem;

/**
 * 地面车控的自动换挡方向推断：从车速、油门与驾驶者身份定出这一拍该往哪个方向选挡。
 *
 * <p>方向只有三档：{@link #FORWARD} 往前进挡选、{@link #REVERSE} 往倒挡选、{@link #HOLD} 这一拍不换挡。
 * 两个阈值固定在这里：车速 {@code 0.5} 格/秒以上算“在动”，此时方向由车速符号给出，油门只决定踩多深；
 * 停下时方向由身份决定——无人驾驶读油门的符号（负油门即倒车请求），有人驾驶读当前挡位比率的符号
 * （挂在哪一侧就继续往哪一侧走）。</p>
 *
 * <p>有人驾驶分支判比率而不是“挡位序号是否为负”：{@code getCurrentGear()} 是 {@code gearRatios} 的下标，
 * 永远非负，拿它判倒挡得到的结果恒为假。真正表达“倒挡”的只有比率的符号。</p>
 *
 * <p>推断结果只用于选挡，不参与方向的表达：倒车靠变速箱的负比率（发动机）或动力源自身的反转
 * （电动机），两者的符号口径见 {@link AbstractGroundControllerSubsystem#calculateAvgSpeedAndControl()}。</p>
 *
 * <p><b>调用线程：</b>物理线程（车控在物理步内调用）。本类无可变状态。</p>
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
     * @param reverseGearEngaged 当前挡位比率是否为负，即挡位挂在倒挡一侧；只在有人驾驶且停下时读取
     * @return {@link #FORWARD}、{@link #REVERSE} 或 {@link #HOLD}
     */
    static byte infer(double speed, float throttle, boolean autonomous, boolean reverseGearEngaged) {
        if (Math.abs(speed) >= MOVING_SPEED) {
            return speed > 0 ? FORWARD : REVERSE;
        }
        if (autonomous) {
            if (throttle > THROTTLE_DEAD_ZONE) return FORWARD;
            if (throttle < -THROTTLE_DEAD_ZONE) return REVERSE;
            return HOLD;
        }
        return reverseGearEngaged ? REVERSE : FORWARD;
    }
}
