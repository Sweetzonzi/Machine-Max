package io.github.sweetzonzi.machine_max.common.mech.assembly;

import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPartHitDamage;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 载具与外部身体装配体共用的部件宿主契约。
 *
 * <p>宿主负责部件生命周期、拓扑、子系统和动画调度。部件种类的接纳规则与是否创建 MM 代理实体
 * 是两个独立选择：身体宿主可以接纳普通装备，同时让所有子零件由自己的实体体系承载。</p>
 * <p>使用前先检查接纳规则，再分配实例或改变拓扑。装配体 UUID 与部件 UUID 用于成员管理和持久身份；
 * 子零件运行时状态可通过其对象 ID 独立寻址，具体载荷选择相应入口。</p>
 */
public interface IPartAssembly {

    // ========================================
    // 身份标识
    // ========================================

    /** 装配体唯一标识，用于碰撞过滤中判定"同装配体"、网络同步等 */
    UUID getAssemblyId();

    /** 主线程按当前成员采集同步数据。调用方只读，部件的增减由宿主负责。 */
    Map<UUID, ? extends AbstractPart<?>> getPartMap();

    /**
     * 持有拓扑的宿主直接返回自己的实例。默认实现供自管成员表的宿主在物理线程按需绑定，
     * 要求成员表可并发读取，并在接线变化后调用 {@link SubsystemController#onVehicleStructureChanged()}。
     */
    default AssemblyTopology<? extends AbstractPart<?>> getTopology() {
        return getSubsystemController().topologyFor(this);
    }

    /**
     * 主线程读取宿主显式建立的采集入口。临时关节拓扑仅供物理线程使用。
     * @return 随结构失效的缓存，未参与几何采集的宿主返回空
     */
    default @Nullable AssemblyGeometry getAssemblyGeometry() {
        return null;
    }

    /**
     * 主线程按需合并本装配体的刚体盒，离线时取布放位姿。宿主管理器在快照就绪时调用
     * {@link AssemblyGeometry#invalidatePhysics()}，业务订阅者在较低优先级读取。
     * @return 整体几何，宿主未提供缓存、成员状态不全或几何无效时为空
     */
    default @Nullable AssemblyGeometry.Sample getPhysicsGeometry() {
        var geometry = getAssemblyGeometry();
        return geometry == null ? null : geometry.physics();
    }

    /**
     * 客户端主线程读取本刻已完成的几何采集，不触发成员遍历。
     * @return 当前呈现右端的几何快照，未采集或批次失效时为空
     */
    default @Nullable AssemblyGeometry.Sample getPresentationGeometry() {
        var geometry = getAssemblyGeometry();
        return geometry == null ? null : geometry.presentation();
    }

    /** 每个宿主实例独享的位姿基线，随装配体一起释放。 */
    AssemblySync.PoseBaseline getSyncPoses();

    /** 所在世界 */
    Level getLevel();

    /** 查询宿主是否挂入世界。载具的登记状态与运行资格由对象管理器判断。 */
    boolean isInLevel();

    /** 任意线程查询装配体物理挂入结果。外部宿主可沿用自己的挂入实现。 */
    default boolean isPhysicsAttached() {
        return isInLevel();
    }

    /**
     * 判断宿主是否允许接纳该静态部件种类，不修改任何运行状态。
     *
     * <p>创建前用于避免分配无效资源；添加部件、连接拓扑等变更入口也应重复执行必要的类型检查。
     * 载具只接受普通部件，外部宿主可定义自己的允许范围。</p>
     */
    boolean acceptsPartType(AbstractPartType type);

    /**
     * 按运行时 UUID 查找本装配体已持有的部件。
     *
     * <p>供装配体自身的成员管理、保存与身份核对使用；不能在查询中创建部件。
     * 默认返回空，持有可寻址成员的宿主应覆盖。</p>
     *
     * @param id 部件实例 UUID，不是型号注册名
     * @return 已持有部件；未命中时返回 {@code null}
     */
    default AbstractPart<?> findPart(UUID id) { return null; }

    // ========================================
    // 基本属性
    // ========================================

    /** 装配体名称 */
    String getAssemblyName();

    /**
     * 修改装配体显示名称；具体实现负责需要的同步和持久化。
     */
    void setAssemblyName(String name);

    /** 返回所有部件的总质量，供控制与物理规则查询。 */
    float getTotalMass();

    /**
     * 装配体当前 HP（用于 Molang {@code global.hp}）。
     * <p>未实现 HP 概念的装配体可保持默认返回 0。</p>
     */
    default float getHp() {
        return 0f;
    }

    /**
     * 装配体 HP 上限（用于 Molang {@code global.max_hp}）。
     * <p>未实现 HP 概念的装配体可保持默认返回 0。</p>
     */
    default float getMaxHp() {
        return 0f;
    }

    // ========================================
    // 零件管理
    // ========================================

    /** 接纳部件并建立宿主归属、信号路由与子系统索引；实现应拒绝不接受的部件种类。 */
    void addPart(AbstractPart<?> part);

    /** 从装配体解除部件归属并更新相关索引；具体销毁或转移规则由宿主实现决定。 */
    void removePart(AbstractPart<?> part);

    // ========================================
    // 拓扑操作 —— 替代 VehicleCore 的 attachConnector / detachConnector
    // ========================================

    /**
     * 连接两个 Connector 并更新拓扑图
     *
     * @param connector1 连接点1
     * @param connector2 连接点2（其一必须是 SimpleConnector）
     * @param newPart    本次导入的部件实例；仅连接已有部件时可为 null
     */
    void connect(AbstractConnector connector1, AbstractConnector connector2, @Nullable AbstractPart<?> newPart);

    /** 断开指定 Connector，触发图分裂检测 */
    void disconnect(AbstractConnector connector);

    // ========================================
    // 子系统与能量
    // ========================================

    /** 获取子系统控制器（ISignalBus + 信号存储 + 子系统生命周期管理） */
    SubsystemController getSubsystemController();

    // ========================================
    // 动画
    // ========================================

    /**
     * 向装配体内的全部部件广播一次性动画事件，即本装配体对 {@code global} 事件地址的实现。
     *
     * <p>事件从哪个零件发出都一样：发起方的频道到达总线后由总线转给宿主，宿主把事件名交给每个
     * 部件，各部件用自己的动画状态机决定是否响应，没有对应控制器的部件忽略未知事件。零件扇出不经过
     * 信号线网，拆件与接线不影响它；需要"沿实际接线到达另一个零件"的投递走端口而不是这里。</p>
     * <p>宿主的部件不承载动画时保持默认空实现。</p>
     *
     * @param eventName 动画状态机事件名，与内容里的频道同名
     */
    default void broadcastInteractionEvent(String eventName) {
    }

    // ========================================
    // 伤害传递
    // ========================================

    /** 接收种类策略折算后的部件伤害，由宿主决定是否以及如何扣除装配体 HP。 */
    void onPartDamage(AbstractPart<?> part, float damage);

    /**
     * 一次结算的通告：携带本零件本次结算产生的全部命中记录。
     * <p>
     * 与 {@link #onPartDamage(AbstractPart, float)} 的差别只在粒度——后者只有一个折算后的总量，
     * 前者还带有逐次命中的金额与协议上下文（伤害来源、命中几何），
     * 供需要把伤害继续投递给承载实体的装配体使用。
     * 记录里的零件字段让"把多个零件的记录汇总成一个扁平列表"的场景自带来源信息。
     * 通告发生在结算过程中（{@code LevelTickEvent.Post} 内），若实现要把伤害投递给承载实体，
     * 必须自行推迟到全部零件结算之后。
     * </p>
     * <p>默认实现把记录折算为总量后调用 {@link #onPartDamage(AbstractPart, float)}，因此只实现该重载的装配体照常工作。</p>
     */
    default void onPartDamage(AbstractPart<?> part, List<SubPartHitDamage> hits) {
        float total = 0f;
        for (SubPartHitDamage hit : hits) {
            total += hit.vehicleDamage();
        }
        if (total > 0f) onPartDamage(part, total);
    }

    // ========================================
    // 物理
    // ========================================

    /**
     * 权威物理线程借用本装配体的整机质量属性与施力接口。仅在宿主的求解前作用域内有效。
     *
     * @return 同一步共享一个实例，步外、冻结或没有可用动态成员时返回 null
     */
    @Nullable
    default AssemblyDynamics dynamics() {
        return getSubsystemController().dynamics();
    }

    /** 请求唤醒装配体的刚体；不挂入物理空间，也不变更载具的活跃资格。 */
    void activatePhysics();
}
