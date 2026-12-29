package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import java.util.List;

/**
 * 扭矩提供者接口，用于查询动力源在指定转速下能输出的最大扭矩。<p>
 * 引擎和电动机均实现此接口，供控制器（如变速箱自动换挡逻辑）统一查询。
 */
public interface ITorqueProvider {

    /**
     * 按速度绝对值计算内阻多项式，符号随转动方向，静止时无阻力。
     * @param factors 常数项起按幂次升序排列的阻力矩系数
     * @param speed 有符号轴速，rad/s
     * @return 从驱动矩中扣除的带符号阻力矩，N·m
     */
    static double dragTorque(List<Double> factors, double speed) {
        double drag = 0;
        for (int i = factors.size() - 1; i >= 0; --i) {
            drag = drag * Math.abs(speed) + factors.get(i);
        }
        return Math.signum(speed) * drag;
    }

    /**
     * 查询指定转速下该动力源能提供的最大扭矩
     *
     * @param rotSpeed 转速 (rad/s)
     * @return 最大扭矩 (N·m)
     */
    double getTorqueAtSpeed(double rotSpeed);

    /**
     * 查询指定转速下该动力源的内部阻尼/阻力矩。
     * 返回带符号的值，正值表示阻碍正方向旋转、负值表示阻碍负方向旋转。
     *
     * @param rotSpeed 转速 (rad/s)
     * @return 内部阻力矩 (N·m)
     */
    double getDampingTorque(double rotSpeed);
}
