package io.github.sweetzonzi.machine_max.common.mech.subsystem;

/**
 * 物理耦合乘员的标记接口：当乘员自身作为独立刚体通过约束接入座椅、
 * 由物理求解器直接承担质量反作用力时，返回 {@code true} 可让
 * {@link SeatSubsystem} 跳过 {@code setExtraMass}，避免质量双计。
 */
public interface IPhysicalSeatPassenger {
    /**
     * @return 是否由乘员自身物理刚体承担质量（{@code true} 时座椅不叠加额外质量）
     */
    default boolean managesOwnSeatMass() {
        return true;
    }
}
