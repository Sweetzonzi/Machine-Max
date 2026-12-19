package io.github.sweetzonzi.machine_max.mixin_interface;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITargetLockHost;

import javax.annotation.Nullable;

public interface IEntityMixin {
    @Nullable
    AbstractControllableSubsystem machine_Max$getControllingSubsystem();

    /**
     * 主线程在乘员控制关系变化时写入外部控制子系统。
     *
     * @param subSystem 接管实体的控制子系统，离开时为空
     */
    void machine_Max$setControllingSubsystem(@Nullable AbstractControllableSubsystem subSystem);

    /**
     * 客户端主线程在本地玩家取得机体时绑定自身锁定宿主。座椅接管期间也可登记，重复绑定不打断手势。
     *
     * @param host 与玩家位于同一世界的自身宿主，不占用外部控制字段
     */
    void machine_Max$bindIntrinsicLockHost(ITargetLockHost host);

    /**
     * 客户端主线程在失去机体或释放装配体时解绑。用实例核对归属，防止迟到的释放影响新机体。
     *
     * @param expected 要释放的自身宿主，仅当前引用与其相同时生效
     */
    void machine_Max$unbindIntrinsicLockHost(ITargetLockHost expected);

    /**
     * 客户端主线程读取玩家自身的锁定宿主，供控制关系交接和离开世界时清理。
     *
     * @return 绑定的自身宿主，未绑定时为 {@code null}
     */
    @Nullable
    ITargetLockHost machine_Max$getIntrinsicLockHost();

    /**
     * 客户端主线程按控制关系选择锁定宿主。外部座椅优先，即使它缺少获取能力也不能借用自身传感器。
     *
     * @return 当前绑定的外部或自身宿主，无相应关系时为 {@code null}
     */
    @Nullable
    default ITargetLockHost machine_Max$getActiveLockHost() {
        return machine_Max$getControllingSubsystem() instanceof ITargetLockHost host
                ? host : machine_Max$getIntrinsicLockHost();
    }

    /**
     * 客户端主线程读取生效宿主的绑定代次，识别两次采样间离开又回到同一宿主的情况。
     *
     * @return 本地玩家每次交接时递增的代次，只用于同一玩家实例内比较
     */
    int machine_Max$getLockHostRevision();
}
