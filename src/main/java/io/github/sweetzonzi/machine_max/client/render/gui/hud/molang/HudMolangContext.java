package io.github.sweetzonzi.machine_max.client.render.gui.hud.molang;

import cn.solarmoon.spark_core.molang.SparkMolangContext;
import cn.solarmoon.spark_core.molang.runtime.binding.QueryBinding;
import cn.solarmoon.spark_core.molang.runtime.binding.StringQueryBinding;
import cn.solarmoon.spark_core.molang.runtime.value.MutableObjectBinding;
import cn.solarmoon.spark_core.molang.runtime.value.ObjectProperty;
import cn.solarmoon.spark_core.molang.runtime.value.Value;
import com.mojang.datafixers.util.Pair;
import io.github.sweetzonzi.machine_max.client.input.SeatSwitchClient;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import net.minecraft.network.chat.Component;

public class HudMolangContext extends SparkMolangContext<HudRuntimeElement> {
    protected HudRuntimeElement.Frame frame = new HudRuntimeElement.Frame(
            HudViewSnapshot.EMPTY, HudPartSnapshot.EMPTY, HudWeaponSnapshot.EMPTY, HudVehicleSnapshot.EMPTY, false);
    protected String alias;
    protected int repeatIndex = -1;
    private HudVehicleSnapshot.Seat seat;
    private final MutableObjectBinding variables = new MutableObjectBinding() {
        @Override
        public ObjectProperty getProperty(String name) {
            if (alias != null && alias.equalsIgnoreCase(name))
                return ObjectProperty.property(Value.of(repeatIndex), true);
            var stored = super.getProperty(name);
            if (stored != null) return stored;
            return getEntity() == null ? null : ObjectProperty.property(Value.of(getEntity().getVariables().get(name)), false);
        }

        @Override
        public boolean set(String name, Value value) {
            if (alias != null && alias.equalsIgnoreCase(name))
                throw new IllegalArgumentException("只读重复项下标: " + name);
            return super.set(name, value);
        }
    };

    public HudMolangContext() {
        super();
    }

    @Override
    public void reset(HudRuntimeElement element, double animationTime) {
        super.reset(element, animationTime);
        frame = element.frame();
        alias = null;
        repeatIndex = -1;
        clearRepeat();
    }

    protected void clearRepeat() {
        seat = null;
    }

    public void useFrame(HudRuntimeElement.Frame frame) {
        this.frame = frame;
    }

    @Override
    public MutableObjectBinding getVariableStorage() {
        return variables;
    }

    public RepeatScope enterRepeat(String collection, Object key, String indexAlias) {
        if (!collection.equals("vehicle.seats")) throw new IllegalArgumentException("未知 HUD 集合: " + collection);
        if (!(key instanceof Pair<?, ?> identity) || !(identity.getFirst() instanceof Integer subPartId))
            throw new IllegalArgumentException("本轮快照不存在座位: " + key);
        var seats = frame.vehicle().seats();
        for (int i = 0; i < seats.size(); i++) {
            var candidate = seats.get(i);
            if (candidate.subPartId() != subPartId || !candidate.key().equals(identity.getSecond())) continue;
            var previous = seat;
            var scope = new RepeatScope(() -> seat = previous);
            seat = candidate;
            alias = indexAlias;
            repeatIndex = i;
            return scope;
        }
        throw new IllegalArgumentException("本轮快照不存在座位: " + key);
    }

    /** 模板重复项的临时求值作用域；关闭时恢复当前项与下标别名。 */
    public final class RepeatScope implements AutoCloseable {
        private final String previousAlias = alias;
        private final int previousIndex = repeatIndex;
        private final Runnable restore;
        private boolean closed;

        RepeatScope(Runnable restore) {
            this.restore = restore;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            restore.run();
            alias = previousAlias;
            repeatIndex = previousIndex;
        }
    }

    private HudVehicleSnapshot.Seat requireSeat() {
        if (seat == null) throw new IllegalStateException("seat.* 需要 vehicle.seats 当前项作用域");
        return seat;
    }

    @QueryBinding(value = "index", namespace = "seat")
    public double seatIndex() {
        requireSeat();
        return repeatIndex;
    }

    @QueryBinding(value = "number", namespace = "seat")
    public double seatNumber() {
        requireSeat();
        return repeatIndex + 1;
    }

    @StringQueryBinding(value = "name", namespace = "seat")
    public String seatName() {
        return requireSeat().name();
    }

    @StringQueryBinding(value = "entity_name", namespace = "seat")
    public String seatEntityName() {
        return requireSeat().entityName();
    }

    @QueryBinding(value = "occupied", namespace = "seat")
    public double seatOccupied() {
        return requireSeat().occupied() ? 1 : 0;
    }

    @QueryBinding(value = "available", namespace = "seat")
    public double seatAvailable() {
        return requireSeat().available() ? 1 : 0;
    }

    @QueryBinding(value = "current", namespace = "seat")
    public double seatCurrent() {
        return seatNumber() == frame.vehicle().current() ? 1 : 0;
    }

    @QueryBinding(value = "next", namespace = "seat")
    public double seatNext() {
        return seatNumber() == frame.vehicle().next() ? 1 : 0;
    }

    @QueryBinding(value = "pending", namespace = "seat")
    public double seatPending() {
        return seatNumber() == frame.vehicle().pending() ? 1 : 0;
    }

    @QueryBinding(value = "failed", namespace = "seat")
    public double seatFailed() {
        return requireSeat().failed() ? 1 : 0;
    }

    @StringQueryBinding(value = "state", namespace = "seat")
    public String seatState() {
        var value = requireSeat();
        return value.failed() ? "failed" : seatCurrent() != 0 ? "current" : seatPending() != 0 ? "pending"
                : seatNext() != 0 ? "next" : value.occupied() ? "occupied" : value.available() ? "empty" : "unavailable";
    }

    @QueryBinding(value = "camera_pos_x", namespace = "hud")
    public double hud_camera_pos_x() {
        return frame.view().x();
    }

    @QueryBinding(value = "camera_pos_y", namespace = "hud")
    public double hud_camera_pos_y() {
        return frame.view().y();
    }

    @QueryBinding(value = "camera_pos_z", namespace = "hud")
    public double hud_camera_pos_z() {
        return frame.view().z();
    }

    @QueryBinding(value = "view_heading_deg", namespace = "hud")
    public double hud_view_heading_deg() {
        return frame.view().heading();
    }

    @StringQueryBinding(value = "view_heading_cardinal", namespace = "hud")
    public String hud_view_heading_cardinal() {
        double heading = ((frame.view().heading() % 360) + 360) % 360;
        int sector = (int) Math.floor((heading + 22.5) / 45) % 8;
        return switch (sector) {
            case 0 -> "N";
            case 1 -> "NE";
            case 2 -> "E";
            case 3 -> "SE";
            case 4 -> "S";
            case 5 -> "SW";
            case 6 -> "W";
            default -> "NW";
        };
    }

    @QueryBinding(value = "view_pitch_deg", namespace = "hud")
    public double hud_view_pitch_deg() {
        return frame.view().pitch();
    }

    @QueryBinding(value = "view_roll_deg", namespace = "hud")
    public double hud_view_roll_deg() {
        return frame.view().roll();
    }

    @QueryBinding(value = "fov_deg", namespace = "hud")
    public double hud_fov_deg() {
        return frame.view().fov();
    }

    @QueryBinding(value = "current_zoom", namespace = "hud")
    public double hud_current_zoom() {
        return frame.view().zoom();
    }

    /**
     * 当前 HUD 宿主（子系统）的本地化名称；失败时返回可定位的占位文本。
     */
    @StringQueryBinding(value = "host_name", namespace = "hud")
    public String hud_host_name() {
        HudRuntimeElement entity = getEntity();
        if (entity == null) return "NO HOST";
        if (!(entity.host() instanceof AbstractSubsystem subsystem)) return "NO SUBSYSTEM";
        String key = subsystem.getName();
        if (key == null || key.isBlank()) return "NO NAME";
        String text = Component.translatable(key).getString();
        return text.isBlank() ? "EMPTY NAME" : text;
    }

    @QueryBinding(value = "screen_width", namespace = "hud")
    public double hud_screen_width() {
        return frame.view().width();
    }

    @QueryBinding(value = "screen_height", namespace = "hud")
    public double hud_screen_height() {
        return frame.view().height();
    }

    @QueryBinding(value = "seat_count", namespace = "vehicle")
    public double vehicleSeatCount() {
        return frame.vehicle().seats().size();
    }

    @QueryBinding(value = "seat_right", namespace = "vehicle")
    public double vehicleSeatRight(double number) {
        return frame.vehicle().seat(number).right();
    }

    @QueryBinding(value = "seat_up", namespace = "vehicle")
    public double vehicleSeatUp(double number) {
        return frame.vehicle().seat(number).up();
    }

    @QueryBinding(value = "seat_forward", namespace = "vehicle")
    public double vehicleSeatForward(double number) {
        return frame.vehicle().seat(number).forward();
    }

    @QueryBinding(value = "seat_has_position", namespace = "vehicle")
    public double vehicleSeatHasPosition(double number) {
        return frame.vehicle().seat(number).hasPosition() ? 1 : 0;
    }

    @StringQueryBinding(value = "seat_name", namespace = "vehicle")
    public String vehicleSeatName(double number) {
        return frame.vehicle().seat(number).name();
    }

    @StringQueryBinding(value = "seat_entity_name", namespace = "vehicle")
    public String vehicleSeatEntityName(double number) {
        return frame.vehicle().seat(number).entityName();
    }

    @QueryBinding(value = "seat_occupied", namespace = "vehicle")
    public double vehicleSeatOccupied(double number) {
        return frame.vehicle().seat(number).occupied() ? 1 : 0;
    }

    @QueryBinding(value = "seat_available", namespace = "vehicle")
    public double vehicleSeatAvailable(double number) {
        return frame.vehicle().seat(number).available() ? 1 : 0;
    }

    @QueryBinding(value = "current_seat_number", namespace = "vehicle")
    public double vehicleCurrentSeatNumber() {
        return frame.vehicle().current();
    }

    @QueryBinding(value = "next_seat_number", namespace = "vehicle")
    public double vehicleNextSeatNumber() {
        return frame.vehicle().next();
    }

    @QueryBinding(value = "pending_seat_number", namespace = "vehicle")
    public double vehiclePendingSeatNumber() {
        return frame.vehicle().pending();
    }

    @StringQueryBinding(value = "seat_switch_key", namespace = "vehicle")
    public String vehicleSeatSwitchKey() {
        return frame.vehicle().switchKey();
    }

    @QueryBinding(value = "seat_chord_armed", namespace = "vehicle")
    public double vehicleSeatChordArmed() {
        return SeatSwitchClient.isChordArmed() ? 1 : 0;
    }

    @QueryBinding(value = "seat_map_visible", namespace = "vehicle")
    public double vehicleSeatMapVisible() {
        return frame.vehicle().mapVisible() ? 1 : 0;
    }

    /**
     * 宿主 HUD 所在的部件，求值时刻现取。
     * <p>
     * HUD 宿主恒为子系统（座位、视点、武器控制器），由它反查所在零件；宿主不是子系统或尚未挂上
     * 零件时返回 {@code null}，调用方按「没有本件」处理。子系统归属的零件在实例存续期间不变，
     * 因此每个绑定各取一次不会读到半新半旧的一对。
     *
     * @return 宿主零件；没有宿主时为 {@code null}
     */
    private AbstractPart<?> part() {
        HudRuntimeElement entity = getEntity();
        if (entity == null || !(entity.host() instanceof AbstractSubsystem subsystem)) return null;
        return subsystem.getSubPart().part;
    }

    /**
     * 在宿主零件内按名现查一个子系统实例。
     * <p>
     * 查找口径与动画、粒子的 {@code MechMolangContext} 相同：走 {@code AbstractPart#findSubsystem}，
     * 可命中本件任一子零件上的实例，但不跨零件。名字在本件内唯一，取不到的两种原因（零件不存在、
     * 名字写错）都折成 {@code null}，不写日志。
     *
     * @param name 完整子系统实例键，例如 {@code subsystem.machine_max.engine}
     * @return 现查到的实例；不存在时为 {@code null}
     */
    private AbstractSubsystem subsystem(String name) {
        AbstractPart<?> part = part();
        return part == null ? null : part.findSubsystem(name);
    }

    @QueryBinding(value = "durability", namespace = "local")
    public double local_durability() {
        return frame.part().number("local.durability");
    }

    @QueryBinding(value = "max_durability", namespace = "local")
    public double local_max_durability() {
        return frame.part().number("local.max_durability");
    }

    @QueryBinding(value = "is_destroyed", namespace = "local")
    public double local_is_destroyed() {
        return frame.part().number("local.is_destroyed");
    }

    /**
     * HUD 求值线程按名查找宿主的预设连接点或自定义孔。
     *
     * @param name 本件连接点名
     * @return 当前连接点，缺少宿主或连接点时返回 null
     */
    private AbstractConnector connector(String name) {
        AbstractPart<?> part = part();
        return part == null ? null : part.findConnector(name);
    }

    /**
     * HUD 求值线程读取连接状态。
     *
     * @param name 本件连接点名
     * @return 已连接返回 1，否则返回 0
     */
    @QueryBinding(value = "has_connector", namespace = "local")
    public double local_has_connector(String name) {
        AbstractConnector c = connector(name);
        return c != null && c.hasPart() ? 1.0 : 0.0;
    }

    @QueryBinding(value = "has_subsystem", namespace = "local")
    public double local_has_subsystem(String name) {
        return subsystem(name) != null ? 1.0 : 0.0;
    }

    @QueryBinding(value = "subsystem_durability", namespace = "local")
    public double local_subsystem_durability(String name) {
        AbstractSubsystem sub = subsystem(name);
        return sub != null ? sub.getDurability() : 0.0;
    }

    @QueryBinding(value = "subsystem_max_durability", namespace = "local")
    public double local_subsystem_max_durability(String name) {
        AbstractSubsystem sub = subsystem(name);
        return sub != null ? sub.getMaxDurability() : 0.0;
    }

    @QueryBinding(value = "subsystem_active", namespace = "local")
    public double local_subsystem_active(String name) {
        AbstractSubsystem sub = subsystem(name);
        return sub != null && sub.isActive() ? 1.0 : 0.0;
    }

    @QueryBinding(value = "subsystem_destroyed", namespace = "local")
    public double local_subsystem_destroyed(String name) {
        AbstractSubsystem sub = subsystem(name);
        return sub != null && sub.isDestroyed() ? 1.0 : 0.0;
    }

    /**
     * {@code local.subsystem_value(name, field)} —— 按本件实例名与字段名读一个表现数值。
     * <p>
     * 字段词表与语义由子系统自己的 {@link AbstractSubsystem#readPresentationValue(String)} 定义，
     * 与动画、粒子、交互区使用的 {@code MechMolangContext#localSubsystemValue} 是同一份实现：
     * 车控三项、引擎与电动机的转速负载、变速箱档位在两侧的同名查询里读数相同。HUD 不复制词表，
     * 新增字段无需改客户端。
     * <p>
     * 缺实例、字段不支持或读数非有限时返回 {@code 0.0}；需要区分「零」与「没读数」时用
     * {@link #local_has_subsystem_value(String, String)}。
     *
     * @param name  当前变体中的完整子系统实例键，例如 {@code subsystem.machine_max.engine}
     * @param field 精确小写字段键，区分大小写
     * @return 读数；没有可用读数时为 {@code 0.0}
     */
    @QueryBinding(value = "subsystem_value", namespace = "local")
    public double local_subsystem_value(String name, String field) {
        AbstractSubsystem sub = subsystem(name);
        return sub != null ? sub.getPresentationValue(field) : 0.0;
    }

    /**
     * {@code local.has_subsystem_value(name, field)} —— 本端此刻有没有这个字段的可用读数。
     * <p>
     * 判据是「本端当前有读数」，不是「类型声明了这个字段」：方向盘回中一类合法的零同样算有读数。
     * 取值为 {@code 1.0}／{@code 0.0}，可直接作三元条件。
     *
     * @param name  完整子系统实例键，语义见 {@link #local_subsystem_value(String, String)}
     * @param field 精确小写字段键，区分大小写
     * @return 有读数时 {@code 1.0}，否则 {@code 0.0}
     */
    @QueryBinding(value = "has_subsystem_value", namespace = "local")
    public double local_has_subsystem_value(String name, String field) {
        AbstractSubsystem sub = subsystem(name);
        return sub != null && sub.hasPresentationValue(field) ? 1.0 : 0.0;
    }

    /**
     * HUD 求值线程按主线程发布的游戏刻读取位移。
     *
     * @param name 本件连接点名
     * @param axis XYZ 轴号 0～2
     * @return 位移（米），无法读取时返回零
     */
    @QueryBinding(value = "connector_offset", namespace = "local")
    public double local_connector_offset(String name, int axis) {
        AbstractConnector c = connector(name);
        return c == null ? 0.0 : c.sampleHudPivot(axis, false, frame.part().gameTime());
    }

    /**
     * HUD 求值线程按主线程发布的游戏刻读取旋转。
     *
     * @param name 本件连接点名
     * @param axis XYZ 轴号 0～2
     * @return 旋转角（度），无法读取时返回零
     */
    @QueryBinding(value = "connector_rotation", namespace = "local")
    public double local_connector_rotation(String name, int axis) {
        AbstractConnector c = connector(name);
        return c == null ? 0.0 : c.sampleHudPivot(axis, true, frame.part().gameTime());
    }

    @QueryBinding(value = "hp", namespace = "global")
    public double global_hp() {
        return frame.part().number("global.hp");
    }

    @QueryBinding(value = "max_hp", namespace = "global")
    public double global_max_hp() {
        return frame.part().number("global.max_hp");
    }

    @QueryBinding(value = "energy", namespace = "global")
    public double global_energy() {
        return frame.part().number("global.energy");
    }

    @QueryBinding(value = "max_energy", namespace = "global")
    public double global_max_energy() {
        return frame.part().number("global.max_energy");
    }

    @QueryBinding(value = "get", namespace = "local")
    public double localGet(String name) {
        return frame.part().number("local.get:" + name);
    }

    @StringQueryBinding(value = "get_str", namespace = "local")
    public String localGetStr(String name) {
        return frame.part().string("local.get:" + name);
    }

    @QueryBinding(value = "get", namespace = "global")
    public double globalGet(String name) {
        return frame.part().number("global.get:" + name);
    }

    @StringQueryBinding(value = "get_str", namespace = "global")
    public String globalGetStr(String name) {
        return frame.part().string("global.get:" + name);
    }

}
