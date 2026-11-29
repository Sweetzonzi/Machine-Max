package io.github.sweetzonzi.machine_max.common.mech.subsystem;

/** 汽车和摩托共用的阿克曼转向几何，不读写物理状态。 */
final class AckermannSteering {
    private AckermannSteering() {
    }

    /**
     * 根据转向半径和单轮相对转向中心的位置计算期望关节转角。
     *
     * @param signedRadius 带符号的非零转向半径（m），左转为正、右转为负
     * @param lateralOffset 车轮相对转向中心的横向偏移（m），向右为正
     * @param longitudinalOffset 车轮相对转向中心的纵向偏移（m），向后为正，可包含倾角投影
     * @return 期望关节转角（rad），位于转向中心所在轴上的车轮返回零（分母非零时）
     */
    static float wheelAngle(double signedRadius, double lateralOffset, double longitudinalOffset) {
        // 半径的符号已决定圆心在哪一侧；横向偏移始终沿车身坐标取值，反打时内外轮才会交换。
        return (float) Math.atan(longitudinalOffset / (signedRadius + lateralOffset));
    }
}
