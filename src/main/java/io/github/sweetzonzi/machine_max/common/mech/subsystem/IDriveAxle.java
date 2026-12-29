package io.github.sweetzonzi.machine_max.common.mech.subsystem;

/** 动力图的真实轮轴端口，由轮驱或履带主动轮驱动器实现。 */
public interface IDriveAxle {
    /** 物理线程读当前关节相对角速度（rad/s）。跨端口比较请使用同一步的 PowertrainFrame。 */
    float getRollingSpeed();

    /** 轮端额定驱动力矩（N·m）。 */
    double maxDriveTorque();

    /** 达到此角速度后本轴的驱动力矩预算为零（rad/s）。 */
    double maxDriveSpeed();

    /** 驱动轮滚动半径（m），无有效轮面时为零。 */
    float getRollingRadius();
}
