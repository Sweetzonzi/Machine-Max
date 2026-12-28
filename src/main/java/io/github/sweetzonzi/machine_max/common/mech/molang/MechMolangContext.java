package io.github.sweetzonzi.machine_max.common.mech.molang;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.molang.SparkMolangContext;
import cn.solarmoon.spark_core.molang.runtime.binding.QueryBinding;
import cn.solarmoon.spark_core.molang.runtime.binding.StringQueryBinding;
import io.github.sweetzonzi.machine_max.common.mech.energy.EnergyGrid;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

/**
 * Machine-Max 的 MoLang 求值上下文，继承 {@link SparkMolangContext}。
 * <p>
 * 动画体已上移到 {@link AbstractPart}，因此命名空间重划为：
 * <ul>
 *   <li>{@code local.*} —— 当前动画体（AbstractPart<?>）：耐久、连接点、子系统、信号存储</li>
 *   <li>{@code global.*} —— 所属装配体（VehicleCore / MechUnit 等）：HP、能源、装配体信号存储</li>
 * </ul>
 * 通过 {@code @QueryBinding} / {@code @StringQueryBinding} 注解映射为 Context 实例方法，
 * 编译器生成直接 {@code INVOKEVIRTUAL} 字节码，零反射开销。
 * <p>
 * 泛型约束为 {@code IAnimatable<AbstractPart<?>>}，因此 {@code getEntity().getAnimatable()}
 * 直接返回 {@link AbstractPart}，无需 instanceof 检查。
 */
public class MechMolangContext extends SparkMolangContext<IAnimatable<AbstractPart<?>>> {

    /** 无参构造（供编译器创建原型实例用） */
    public MechMolangContext() {
        super();
    }

    /** 绑定 AbstractPart<?> 的构造 */
    public MechMolangContext(@Nullable IAnimatable<AbstractPart<?>> animatable) {
        super(animatable);
    }

    // ======================== 辅助方法 ========================

    /** 获取当前动画体（AbstractPart<?>），null 安全 */
    @Nullable
    private AbstractPart<?> part() {
        IAnimatable<?> e = getEntity();
        if (e == null) return null;
        Object animatable = e.getAnimatable();
        // 动画体直接是 AbstractPart<?>（正常物理线程 / 直接 reset 的路径）
        if (animatable instanceof AbstractPart<?> p) return p;
        // 动画体不是 AbstractPart<?>（如 ModelAnimatable 持有 Player），
        // 尝试从玩家乘坐的座椅找到所属零件，再取 AbstractPart<?>
        if (animatable instanceof Player player
                && player instanceof IEntityMixin mixin
                && mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat
                && seat.getOwner() instanceof ISubsystemHost host) {
            return host.getSubPart().part;
        }
        return null;
    }

    /** 获取所属装配体 */
    @Nullable
    private IPartAssembly assembly() {
        AbstractPart<?> p = part();
        return p != null ? p.getAssembly() : null;
    }

    /** 获取装配体子系统控制器 */
    @Nullable
    private SubsystemController subsystems() {
        IPartAssembly a = assembly();
        return a != null ? a.getSubsystemController() : null;
    }

    /**
     * 获取代表 AbstractPart<?> 耐久的子零件（rootSubPart）。
     * <p>AbstractPart<?> 自身无单耐久，且 {@code getSharedDurability()} 在 shareDurability=false 时恒为 0，
     * 故此处以 rootSubPart 代表 AbstractPart<?> 耐久。</p>
     */
    @Nullable
    private SubPart root() {
        AbstractPart<?> p = part();
        return p != null ? p.getRootSubPart() : null;
    }

    // ======================== local.* 命名空间（当前动画体 AbstractPart<?>） ========================

    @QueryBinding(value = "durability", namespace = "local")
    public double localDurability() { SubPart s = root(); return s != null ? s.getDurability() : 0.0; }

    @QueryBinding(value = "max_durability", namespace = "local")
    public double localMaxDurability() { SubPart s = root(); return s != null ? s.getMaxDurability() : 0.0; }

    @QueryBinding(value = "is_destroyed", namespace = "local")
    public double localIsDestroyed() { SubPart s = root(); return s != null && s.isDestroyed() ? 1.0 : 0.0; }

    @QueryBinding(value = "has_connector", namespace = "local")
    public double localHasConnector(String name) {
        AbstractPart<?> p = part(); if (p == null) return 0.0;
        AbstractConnector c = p.findConnector(name);
        return c != null && c.hasPart() ? 1.0 : 0.0;
    }

    /**
     * 部件动画及条件表达式按物理子步读取连接点位移。
     *
     * @param name 本件连接点名
     * @param axis XYZ 轴号 0～2
     * @return 位移（米），无法读取时返回零
     */
    @QueryBinding(value = "connector_offset", namespace = "local")
    public double localConnectorOffset(String name, int axis) {
        return connectorPivot(name, axis, false);
    }

    /**
     * 部件动画及条件表达式按物理子步读取连接点旋转。
     *
     * @param name 本件连接点名
     * @param axis XYZ 轴号 0～2
     * @return 旋转角（度），无法读取时返回零
     */
    @QueryBinding(value = "connector_rotation", namespace = "local")
    public double localConnectorRotation(String name, int axis) {
        return connectorPivot(name, axis, true);
    }

    /**
     * 物理线程和主线程的部件表达式共用物理时钟。
     *
     * @param name 本件连接点名
     * @param axis XYZ 轴号 0～2
     * @param rotation 是否读取旋转角
     * @return 位移（米）或旋转角（度），无法读取时返回零
     */
    private double connectorPivot(String name, int axis, boolean rotation) {
        AbstractPart<?> p = part();
        AbstractConnector c = p == null ? null : p.findConnector(name);
        return c == null ? 0.0 : c.sampleAnimationPivot(axis, rotation, c.getPhysicsLevel().getTickCount());
    }

    @QueryBinding(value = "has_subsystem", namespace = "local")
    public double localHasSubsystem(String name) {
        AbstractPart<?> p = part(); return p != null && p.findSubsystem(name) != null ? 1.0 : 0.0;
    }

    @QueryBinding(value = "subsystem_durability", namespace = "local")
    public double localSubsystemDurability(String name) {
        AbstractPart<?> p = part(); if (p == null) return 0.0;
        AbstractSubsystem sub = p.findSubsystem(name);
        return sub != null ? sub.getDurability() : 0.0;
    }

    @QueryBinding(value = "subsystem_max_durability", namespace = "local")
    public double localSubsystemMaxDurability(String name) {
        AbstractPart<?> p = part(); if (p == null) return 0.0;
        AbstractSubsystem sub = p.findSubsystem(name);
        return sub != null ? sub.getMaxDurability() : 0.0;
    }

    @QueryBinding(value = "subsystem_active", namespace = "local")
    public double localSubsystemActive(String name) {
        AbstractPart<?> p = part(); if (p == null) return 0.0;
        AbstractSubsystem sub = p.findSubsystem(name);
        return sub != null && sub.isActive() ? 1.0 : 0.0;
    }

    @QueryBinding(value = "subsystem_destroyed", namespace = "local")
    public double localSubsystemDestroyed(String name) {
        AbstractPart<?> p = part(); if (p == null) return 0.0;
        AbstractSubsystem sub = p.findSubsystem(name);
        return sub != null && sub.isDestroyed() ? 1.0 : 0.0;
    }

    /**
     * {@code local.subsystem_value(name, field)} —— 按本件实例名与字段名读一个合成表现数值。
     * <p>
     * 实例查找复用 {@link AbstractPart#findSubsystem(String)}，因此可以命中本件任一 SubPart 上的
     * 子系统，但不跨 Part：同名实例在别的零件上不会被查到。字段由子系统按名字显式公开，不做
     * getter 反射、不按显示名或频道名猜测。
     * <p>
     * 缺实例、字段不支持、本端还没有样本或读数非有限时返回 {@code 0.0}，与"读数本来就是零"
     * 无法区分；需要区分时用 {@link #localHasSubsystemValue(String, String)}。这里不写日志，
     * 字面量错误由 {@code checkContent} 在构建期拦下。
     *
     * @param name  当前变体中的完整子系统实例键，例如 {@code subsystem.machine_max.car_controller}
     * @param field 精确小写字段键，区分大小写
     * @return 读数；没有可用读数时为 {@code 0.0}
     */
    @QueryBinding(value = "subsystem_value", namespace = "local")
    public double localSubsystemValue(String name, String field) {
        AbstractPart<?> p = part(); if (p == null) return 0.0;
        AbstractSubsystem sub = p.findSubsystem(name);
        return sub != null ? sub.getPresentationValue(field) : 0.0;
    }

    /**
     * {@code local.has_subsystem_value(name, field)} —— 本件该实例此刻有没有这个字段的可用读数。
     * <p>
     * 判据是"本端当前有读数"，不是"类型声明了这个字段"，也不保证样本足够新：合法的 {@code 0.0}
     * （方向盘回中、油门松开）同样算有读数。停用与离座不会一律判成缺值。取值为 {@code 1.0}／
     * {@code 0.0}，可直接作三元条件。
     *
     * @param name  完整子系统实例键，语义见 {@link #localSubsystemValue(String, String)}
     * @param field 精确小写字段键，区分大小写
     * @return 有读数时 {@code 1.0}，否则 {@code 0.0}
     */
    @QueryBinding(value = "has_subsystem_value", namespace = "local")
    public double localHasSubsystemValue(String name, String field) {
        AbstractPart<?> p = part(); if (p == null) return 0.0;
        AbstractSubsystem sub = p.findSubsystem(name);
        return sub != null && sub.hasPresentationValue(field) ? 1.0 : 0.0;
    }

    /** local.get(channel) — 读取 AbstractPart<?> 信号存储 */
    @QueryBinding(value = "get", namespace = "local")
    public double localGet(String channel) {
        AbstractPart<?> p = part(); if (p == null) return 0.0;
        Object val = p.getSignalStorage().get(channel);
        return val instanceof Number n ? n.doubleValue() : 0.0;
    }

    /** local.get_str(channel) — 字符串版本，null → ?? 兜底 */
    @StringQueryBinding(value = "get_str", namespace = "local")
    public String localGetStr(String channel) {
        AbstractPart<?> p = part(); if (p == null) return null;
        Object val = p.getSignalStorage().get(channel);
        return val != null ? val.toString() : null;
    }

    // ======================== global.* 命名空间（所属装配体） ========================

    @QueryBinding(value = "hp", namespace = "global")
    public double globalHp() { IPartAssembly a = assembly(); return a != null ? a.getHp() : 0.0; }

    @QueryBinding(value = "max_hp", namespace = "global")
    public double globalMaxHp() { IPartAssembly a = assembly(); return a != null ? a.getMaxHp() : 0.0; }

    @QueryBinding(value = "energy", namespace = "global")
    public double globalEnergy() {
        SubsystemController c = subsystems(); if (c == null) return 0.0;
        EnergyGrid g = c.getEnergyGrid();
        return g != null ? g.getTotalStoredEnergy() : 0.0;
    }

    @QueryBinding(value = "max_energy", namespace = "global")
    public double globalMaxEnergy() {
        SubsystemController c = subsystems(); if (c == null) return 0.0;
        EnergyGrid g = c.getEnergyGrid();
        return g != null ? g.getMaxStoredEnergy() : 0.0;
    }

    /** global.get(key) — 读取装配体信号存储 */
    @QueryBinding(value = "get", namespace = "global")
    public double globalGet(String key) {
        SubsystemController c = subsystems(); if (c == null) return 0.0;
        Object val = c.signalStorage.get(key);
        return val instanceof Number n ? n.doubleValue() : 0.0;
    }

    /** global.get_str(key) — 字符串版本，null → ?? 兜底 */
    @StringQueryBinding(value = "get_str", namespace = "global")
    public String globalGetStr(String key) {
        SubsystemController c = subsystems(); if (c == null) return null;
        Object val = c.signalStorage.get(key);
        return val != null ? val.toString() : null;
    }
}
