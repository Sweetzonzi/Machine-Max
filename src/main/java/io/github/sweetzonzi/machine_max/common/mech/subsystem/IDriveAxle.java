package io.github.sweetzonzi.machine_max.common.mech.subsystem;

/** 动力图的真实轮轴端口，由轮驱或履带主动轮驱动器实现。 */
public interface IDriveAxle {
    /** 物理线程读当前关节相对角速度（rad/s）。跨端口比较请使用同一步的 PowertrainFrame。 */
    float getRollingSpeed();

    /** 驱动轮滚动半径（m），无有效轮面时为零。 */
    float getRollingRadius();
}
