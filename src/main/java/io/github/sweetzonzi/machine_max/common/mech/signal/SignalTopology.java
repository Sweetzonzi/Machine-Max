package io.github.sweetzonzi.machine_max.common.mech.signal;

import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.InteractBox;

import java.util.Collection;
import java.util.Objects;

/**
 * 装配体结构变化时共用的信号状态清理与首跳表重建操作。
 *
 * <p>装配体只负责在自己的成员变化点更新归属、连接端点与订阅，然后按顺序调用：
 * 本类的 {@link #clearSignalStorage} → {@link #rebuildSignalTargets} →
 * {@link SubsystemController#onVehicleStructureChanged()}。传入的成员集合是当前仍属于该装配体的
 * 全部 Part，只按 {@link AbstractPart} 的公共结构读取，不要求装配体公开成员表。</p>
 *
 * <p><b>调用线程：</b>主线程。整个流程由装配体串行调度，物理线程不得在两步之间读取首跳表。</p>
 */
public final class SignalTopology {
    private SignalTopology() {
    }

    /**
     * 清空装配体总线和当前全体成员的信号状态。
     *
     * <p>先清空 {@link SubsystemController} 的总线频道与 MoLang 存储；随后对每个 Part 清空自身输入
     * 频道与存储、逐个清空子系统的输入频道与已发布反馈、清空连接点信号端口的输入频道。
     * 正常业务状态、订阅集合与持久数据不受影响；已经离开的成员在调用本方法前由装配体解除归属与
     * 订阅，其正常拆卸流程负责清理自身状态。先清空再重建首跳表与发现，新绑定面对的输入槽为空。</p>
     *
     * @param parts      当前成员部件集合，至少包含装配体内的全部 Part
     * @param controller 该装配体的子系统控制器，非空
     * @throws NullPointerException 任一参数为 {@code null} 时抛出
     */
    public static void clearSignalStorage(Collection<? extends AbstractPart<?>> parts,
                                          SubsystemController controller) {
        Objects.requireNonNull(parts, "parts");
        Objects.requireNonNull(controller, "controller").clearSignalStorage();
        for (AbstractPart<?> part : parts) {
            if (part == null) continue;
            part.clearSignalStorage();
            for (AbstractSubsystem subsystem : part.getAllSubsystems()) {
                subsystem.clearSignalStorage();
            }
            for (AbstractConnector connector : part.allConnectors.values()) {
                connector.signalPort.getSignalInputChannels().clear();
            }
        }
    }

    /**
     * 按当前归属与配对连接重建全部成员的首跳表。
     *
     * <p>对每个 Part 依次重建：全部子系统的目标表（子系统名、{@code local}、{@code global}、交互区名、
     * 连接点名）；全部连接点的 {@code SignalPort}（接收侧 {@code signal_targets} 与频道转译）；
     * 全部交互区的目标表。目标名解析作用域是所属 Part 的全部子零件；本方法只重建首跳表，
     * 不写信号槽、不触发接收回调。配置里已删除的频道不会留在表中。</p>
     *
     * @param parts 当前成员部件集合，至少包含装配体内的全部 Part
     * @throws NullPointerException {@code parts} 为 {@code null} 时抛出
     */
    public static void rebuildSignalTargets(Collection<? extends AbstractPart<?>> parts) {
        Objects.requireNonNull(parts, "parts");
        for (AbstractPart<?> part : parts) {
            if (part == null) continue;
            for (AbstractSubsystem subsystem : part.getAllSubsystems()) {
                subsystem.setTargetFromNames();
            }
            for (AbstractConnector connector : part.allConnectors.values()) {
                connector.signalPort.setTargetFromNames();
            }
            for (SubPart subPart : part.subParts.values()) {
                if (subPart.interactBoxes == null) continue;
                for (InteractBox interactBox : subPart.interactBoxes.values()) {
                    interactBox.setTargetFromNames();
                }
            }
        }
    }
}