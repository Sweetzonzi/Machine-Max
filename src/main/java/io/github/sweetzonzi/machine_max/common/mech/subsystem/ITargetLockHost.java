package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetLockSoundAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 能独立持锁的子系统。座椅和自身带传感器的控制中枢各自组合一份 {@link TargetLock}。
 * 双端只在主线程使用，装配完成后才查询观察源。同步字段及操作者关系由宿主管理。
 */
public interface ITargetLockHost {
    /**
     * 取得安装子系统的本端世界。
     *
     * @return 宿主所属的世界
     */
    Level getLevel();

    /**
     * 取得持锁子系统的安装位置，用于上行寻址。
     *
     * @return 安装宿主的子零件
     */
    SubPart getSubPart();

    /**
     * 取得该宿主的持锁状态和本地观测。
     *
     * @return 在子系统生命周期内唯一的锁定对象
     */
    TargetLock targetLock();

    /**
     * 客户端主线程在应用同步增量前后核对本地操作者。仅当前玩家实际控制的宿主提供提示音。
     *
     * @return 本地操作者的音效配置，未接管、失活或宿主不提供提示音时为空
     */
    default @Nullable TargetLockSoundAttr localTargetSounds() {
        return null;
    }

    /**
     * 判断本端宿主是否具有操作权并且能工作，独立于当前观察设备的获取能力。
     *
     * @return 可以保有锁定时为真，交出操作权或停用时为假
     */
    boolean canHoldTargetLock();

    /**
     * 服务端在按地址找到宿主后核实操作者。
     *
     * @param player 请求锁定或清锁的发包者
     * @return 玩家实际控制该可用宿主时为真
     */
    boolean isControlledBy(Player player);

    /**
     * 取得本次遮挡射线的实体上下文。
     *
     * @return 观察者实体，缺失时无法发现目标
     */
    @Nullable Entity targetSensorObserver();

    /**
     * 按宿主的装配关系排除自身、操作者以及同一装配体的目标。
     *
     * @param target 本端枚举出的目标
     * @return 属于自身、不可选取时为真
     */
    boolean isOwnTarget(Target target);

    /**
     * 主线程检查宿主是否允许自动获取这一个目标。仅在空锁时使用，手动选择仍走传感器规则。
     *
     * @param candidate 已通过传感器获取条件的本端目标
     * @return 宿主明确允许自动获取时为真，默认仅接受手动锁定
     */
    default boolean canAutoAcquireTarget(Target candidate) {
        return false;
    }

    /**
     * 按本端已确认的观察源读取能力。设备失效时不能借用虚拟观察者的配置。
     *
     * @return 当前来源的能力，来源无效或仅能观察时为空
     */
    @Nullable ViewpointTargeting currentTargeting();

    /**
     * 在 {@link #currentTargeting()} 有效时区分实体设备和虚拟观察者。
     *
     * @return 实体设备，虚拟观察者返回空
     */
    @Nullable AbstractViewpointSubsystem currentEntityViewpoint();

    /**
     * 采样虚拟观察者的物理位置，独立于画面和镜头偏置。
     *
     * @return 格为单位的世界点，无法采样时为空
     */
    @Nullable Vec3 targetLockAnchor();

    /**
     * 校验取得锁定的来源，其有效性不随当前视角切换。
     *
     * @param owner 获取时的实体设备，空值表示宿主的虚拟观察者
     * @return 来源在位、可用且具备锁定能力时为真
     */
    boolean isTargetLockOwnerValid(@Nullable AbstractViewpointSubsystem owner);

    /**
     * 服务端提交新身份后通知宿主写入自己的同步字段，并按当前操作权刷新输出。
     *
     * @param identity 确认的目标身份，清锁时为空
     */
    void onTargetLockChanged(@Nullable TargetIdentity identity);
}
