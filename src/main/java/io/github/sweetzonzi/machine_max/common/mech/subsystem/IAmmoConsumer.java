package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 发射器登记运输者和提供者，拓扑变化后按需组合供给路径。
 * 服务端按管选择路径，受理后将路径直接保存在作业里，客户端只解析同步的提供者。
 */
public interface IAmmoConsumer {

    /** 服务端当前选择的供给路径。 */
    @Nullable AmmoPath getCurrentRoute();

    /** 拓扑不变时复用去重排序后的所有可达路径。 */
    List<AmmoPath> getRoutes();

    /** 在本管可达的提供者中查找显示引用。 */
    @Nullable IAmmoSupplier resolveProvider(AmmoRef ref);

    /**
     * 登记一台被发现的运输者（装弹机）。
     *
     * @param transporter 运输者实例
     * @param channelName 本次发现命中的到达频道（只作登记键，不参与路由）
     */
    void addTransporter(IAmmoTransporter transporter, String channelName);

    /**
     * 登记一台被发现的提供者（弹药架）。<br>
     * 只在型号声明了完整人力流程（{@code human_reload_time > 0}）时才登记：库存持有者没有机械段，
     * 它在人力路上充当提供者，没有人工段的型号不能让"取弹不花时间"成立。
     *
     * @param provider    提供者实例
     * @param channelName 本次发现命中的到达频道（只作登记键，不参与路由）
     */
    void addProvider(IAmmoSupplier provider, String channelName);

    /**
     * 本接收者当前唯一的那一份装填作业；{@code null} 表示没有进行中的作业。<br>
     * 只读口：运输者（放行、占用校验）、人员附件与显示层都从这里读取同一份作业，不各自保存一份分配记录。
     */
    @Nullable ReloadJob getReloadJob();

    /**
     * 判断此接收者是否可以接受指定弹药类型。<br>
     * 兼容性校验由接收者端在运行时逐发执行。
     */
    boolean canAccept(ProjectileType type);
}
