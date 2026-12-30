package io.github.sweetzonzi.machine_max.common.visual;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.IgnitionEvent;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ThrusterSubsystem;

/** 客户端主线程接收设备表现。公共端仅持有接口，专用服务器不加载任何渲染、音效或发射器实现。 */
public interface ThrusterPresentation {
    /** 每次已去重的点火在主喷口播放一声，所有挂点共享同一瞬时样本。 */
    void ignite(ThrusterSubsystem device, IgnitionEvent event);

    /** 从步末样本维护工作循环和挂点粒子。 */
    void update(ThrusterSubsystem device, float thrust, float load, boolean igniting);

    /** 离开跟踪、拆离、失效时软停并释放持有的引用。 */
    void stop(ThrusterSubsystem device);
}
