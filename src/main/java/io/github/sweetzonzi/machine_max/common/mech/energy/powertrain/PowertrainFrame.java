package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Map;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainWiring.Mount;
import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.*;

/**
 * 一个宿主最近一次完成的物理子步。物理线程借用，下一次 finish 覆写。
 * 读数的有效性与通路状态独立，例如空挡下的真实转子可以有有效读数。
 */
public final class PowertrainFrame {
    // 冻结在 finish：下一次 prepare 会清空 Shaft 有效位，并可能替换图、改变端口号。
    static final class Reading {
        final Mount mount;
        final State[] edges;
        final double[] locks;
        Shaft shaft;
        State state = State.INVALID;
        PowertrainGraph graph;
        int row, port;
        double speed, impulse, torque, request, capacity, control, lock, start, opening;
        boolean valid;

        Reading(Mount mount) {
            this.mount = mount;
            edges = new State[mount.outputs.size()];
            locks = new double[edges.length];
        }

        void capture(Map<Key, State> states) {
            Shaft s = shaft;
            state = s == null ? State.INVALID : states.getOrDefault(mount.key, State.INVALID);
            valid = s != null && s.valid();
            graph = valid ? s.graph : null;
            for (int i = 0; i < edges.length; i++) {
                edges[i] = s == null ? State.INVALID : s.edges[i];
                locks[i] = valid && mount.kind == Kind.DIFFERENTIAL
                        ? graph.impulse(graph.lockRow(s, mount.outputs.get(i).slot)) : Double.NaN;
            }
            if (!valid) return;
            port = s.portIndex;
            row = s.controlRow;
            start = s.startSpeed;
            speed = s.omega();
            impulse = s.impulse();
            torque = s.appliedTorque();
            opening = s.opening;
            request = s.request;
            capacity = mount.system instanceof CrossDriveSubsystem ? s.hold : s.clutchLimit();
            control = graph.impulse(row);
            lock = mount.kind == Kind.AXLE ? graph.lockTransfer(port) : 0;
        }
    }

    private final SubsystemController owner;
    private final PowertrainWiring wiring;
    final Reading[] readings;
    private long step;
    private double seconds;
    private boolean published;
    private DriveGroup[] groups;
    private double elapsed;
    private boolean observing;
    private boolean previewRequested;

    /** 物理线程请求本宿主下一个载具子步的旁路观测，连续请求也按 50 ms 节流。 */
    public void requestPreview() { previewRequested = true; }

    PowertrainFrame(SubsystemController owner, PowertrainWiring wiring, Map<Key, Shaft> index) {
        this.owner = owner;
        this.wiring = wiring;
        readings = new Reading[wiring.mounts().size()];
        for (Mount m : wiring.mounts()) {
            Reading r = readings[m.index] = new Reading(m);
            Shaft s = index.get(m.key);
            if (s != null && s.system() == m.system) r.shaft = s;
        }
    }

    boolean matches(PowertrainWiring next, Map<Key, Shaft> index) {
        if (wiring != next) return false;
        for (Reading r : readings) if (index.get(r.mount.key) != r.shaft) return false;
        return true;
    }

    void invalidate() { published = false; }

    void capture(long step, double dt, Map<Key, State> states) {
        this.step = step;
        seconds = dt;
        for (Reading r : readings) r.capture(states);
        published = owner.powertrain() == wiring;
    }

    private void ensureGroups() {
        if (groups != null) return;
        var list = new ArrayList<DriveGroup>();
        for (var group : wiring.groups) {
            if (group.size() > 256 || group.getFirst().affected.isEmpty()) continue;
            for (var m : group) if (m.kind == Kind.AXLE) {
                list.add(new DriveGroup(new ShiftPreview(this, group, wiring.drivers)));
                break;
            }
        }
        groups = list.toArray(DriveGroup[]::new);
    }

    /** 同一车控的手动方向先汇总，再给固定传动和单箱组下发命令。 */
    void control(double dt) {
        if (owner.powertrain() != wiring) return;
        ensureGroups();
        for (var group : groups) group.prepareControl();
        for (var group : groups) group.control(dt);
        if (owner.powertrain() != wiring) return;
        for (var r : readings) {
            if (!(r.mount.system instanceof ITorqueProvider source)) continue;
            for (var driver : wiring.drivers)
                if (driver.hasDriveInput() && driver.controlsSource(source))
                    driver.sendTraction(source, r.shaft == null ? 0 : r.shaft.command);
        }
    }

    void observe(boolean enabled) {
        if (seconds > 0) {
            enabled |= previewRequested;
            for (var driver : wiring.drivers) enabled |= driver.hasDriveInput();
        }
        previewRequested = false;
        if (!enabled || !current()) {
            observing = false;
            elapsed = 0;
            return;
        }
        ensureGroups();
        if (!observing) for (var group : groups) group.preview.restart();
        elapsed += seconds;
        if (observing && elapsed < .05 - 1e-8) return;
        observing = true;
        for (var group : groups) group.preview.sample(elapsed);
        elapsed = 0;
    }

    /** 最近一次实际采样的建议，取样步号见 ShiftPreview.worldStep()。 */
    public @Nullable ShiftPreview preview(ITorqueProvider source) { return previewOf(source); }
    public @Nullable ShiftPreview preview(GearboxSubsystem box) { return previewOf(box); }
    public @Nullable ShiftPreview preview(IDriveAxle axle) { return previewOf(axle); }
    private @Nullable ShiftPreview previewOf(Object system) {
        if (observing()) for (var group : groups) if (group.preview.contains(system)) return group.preview;
        return null;
    }

    boolean observing() { return observing && current(); }
    boolean current() { return published && owner.powertrain() == wiring; }
    public PowertrainWiring wiring() { return wiring; }
    public long worldStep() { return step; }
    /** 载具步长，手动提交没有提供时长时为 NaN。 */
    public double stepSeconds() { return seconds; }

    private @Nullable Reading find(Object system) {
        Mount m = wiring.mount(system);
        return m == null || !current() ? null : readings[m.index];
    }

    private static boolean solved(Reading r) { return r != null && r.valid; }
    private static State status(Reading r) { return r == null ? State.INVALID : r.state; }
    public boolean valid(ITorqueProvider source) { return solved(find(source)); }
    public boolean valid(IDriveAxle axle) { return solved(find(axle)); }
    public boolean valid(GearboxSubsystem box) { return solved(find(box)); }
    public boolean valid(TransmissionSubsystem box) { return solved(find(box)); }
    public State state(ITorqueProvider source) { return status(find(source)); }
    public State state(IDriveAxle axle) { return status(find(axle)); }
    public State state(GearboxSubsystem box) { return status(find(box)); }
    public State state(TransmissionSubsystem box) { return status(find(box)); }

    private static int slot(Reading r, String slot) {
        if (r != null) for (int i = 0; i < r.edges.length; i++)
            if (r.mount.outputs.get(i).slot.equals(slot)) return i;
        return -1;
    }

    /** 输出槽本身的接线或转向离合状态。下游故障传播后的状态用 state 查询。 */
    public State edgeState(TransmissionSubsystem box, String slot) {
        Reading r = find(box);
        int i = slot(r, slot);
        return i < 0 ? State.INVALID : r.edges[i];
    }

    public State edgeState(GearboxSubsystem box) { return edge(find(box)); }
    public State edgeState(ITorqueProvider source) { return edge(find(source)); }
    private static State edge(Reading r) {
        return r == null || r.edges.length == 0 ? State.INVALID : r.edges[0];
    }

    private static double speed(Reading r) { return solved(r) ? r.speed : Double.NaN; }
    public double sourceOmega(ITorqueProvider source) { return speed(find(source)); }
    public double axleOmega(IDriveAxle axle) { return speed(find(axle)); }
    public double boxInputOmega(GearboxSubsystem box) { return speed(find(box)); }
    public double boxInputOmega(TransmissionSubsystem box) { return speed(find(box)); }

    /** 物理线程按箱内轴定位读数。
     * @param box 双流箱
     * @param input 输入轴
     * @return 本步数据，未绑定时为 null
     */
    private Reading find(CrossDriveSubsystem box, CrossDriveSubsystem.Input input) {
        var m = wiring.mount(box, input);
        return m == null || !current() ? null : readings[m.index];
    }

    /** 物理线程查询双流输入所在机构的有效状态。
     * @param box 双流箱
     * @param input 输入轴
     * @return 机构状态，未绑定时为 INVALID
     */
    public State state(CrossDriveSubsystem box, CrossDriveSubsystem.Input input) {
        return status(find(box, input));
    }

    /** 物理线程查询保持制动额定值与请求合成的实际容量。
     * @param box 双流箱
     * @param input 输入轴
     * @return 本步 N·m，未求解时为 NaN
     */
    public double holdCapacity(CrossDriveSubsystem box, CrossDriveSubsystem.Input input) {
        var r = find(box, input);
        return solved(r) ? r.capacity : Double.NaN;
    }

    /** 物理线程查询输入端速度。
     * @param box 双流箱
     * @param input 输入轴
     * @return 角速度 rad/s，无读数为 NaN
     */
    public double boxInputOmega(CrossDriveSubsystem box, CrossDriveSubsystem.Input input) {
        return speed(find(box, input));
    }

    /** 物理线程查询和差机构的净传递量。
     * @param box 双流箱
     * @param input 输入轴
     * @return 含保持反力的角冲量 N·m·s，无读数为 NaN
     */
    public double inputImpulse(CrossDriveSubsystem box, CrossDriveSubsystem.Input input) {
        var r = find(box, input);
        return solved(r) ? r.impulse : Double.NaN;
    }

    /** 物理线程查询施加于轴的保持反力。
     * @param box 双流箱
     * @param input 输入轴
     * @return 有符号角冲量 N·m·s，无读数为 NaN
     */
    public double holdImpulse(CrossDriveSubsystem box, CrossDriveSubsystem.Input input) {
        var r = find(box, input);
        return solved(r) ? -r.control : Double.NaN;
    }

    /** 物理线程读取该箱向下游的交付。
     * @param box 变速箱
     * @return 输入端角冲量 N·m·s，空挡为零，失效为 NaN
     */
    public double inputImpulse(GearboxSubsystem box) {
        var r = find(box);
        return solved(r) ? r.impulse : status(r) == State.OPEN ? 0 : Double.NaN;
    }
    public double boxOutputOmega(GearboxSubsystem box) { return downstream(find(box)); }
    private double downstream(Reading r) {
        if (edge(r) != State.READY) return Double.NaN;
        var out = r.mount.outputs.getFirst();
        return out.destination == null ? Double.NaN : out.ratio * speed(readings[out.destination.index]);
    }

    public double sourceSyncOmega(ITorqueProvider source) {
        Reading r = find(source);
        return solved(r) && r.row >= 0 ? downstream(r) : Double.NaN;
    }

    public double sourceSlip(ITorqueProvider source) {
        Reading r = find(source);
        return solved(r) && r.row >= 0 ? r.speed - downstream(r) : Double.NaN;
    }

    public double sourceStartOmega(ITorqueProvider source) {
        Reading r = find(source);
        return solved(r) ? r.start : Double.NaN;
    }

    /** 信号仲裁和换挡断扭后的实际源轴油门。电机可为负，发动机怠速不计入油门。 */
    public double sourceOpening(ITorqueProvider source) {
        Reading r = find(source);
        return solved(r) ? r.opening : Double.NaN;
    }

    public double sourceTorque(ITorqueProvider source) {
        Reading r = find(source);
        return solved(r) ? r.torque : Double.NaN;
    }

    public double requestedClutchLimit(ITorqueProvider source) {
        Reading r = find(source);
        return solved(r) ? r.request : Double.NaN;
    }

    public double clutchLimit(ITorqueProvider source) {
        Reading r = find(source);
        return solved(r) ? r.capacity : Double.NaN;
    }

    /** 源轴向下游交付的角冲量（N·m·s）。确认自由旋转时传递为零。 */
    public double clutchImpulse(ITorqueProvider source) {
        Reading r = find(source);
        return solved(r) ? -r.impulse : Double.NaN;
    }

    private static double gain(Reading s, Reading a) {
        if (!solved(s) || !solved(a)) return Double.NaN;
        if (s.graph != a.graph) return 0;
        if (s.shaft.branched) return Double.NaN;
        if (s.row < 0) return 0;
        return s.graph.gain(s.row, s.port, a.port);
    }

    public double gain(ITorqueProvider source, IDriveAxle axle) { return gain(find(source), find(axle)); }

    public boolean coupled(ITorqueProvider source, IDriveAxle axle) {
        Reading s = find(source);
        double k = gain(s, find(axle));
        return Double.isFinite(k) && k != 0 && (s.shaft.inputClutch == null || s.capacity > 0);
    }

    public boolean transmitting(ITorqueProvider source, IDriveAxle axle, double tolerance) {
        return Math.abs(driveImpulseFrom(source, axle)) > Math.max(0, tolerance);
    }

    public double driveImpulseFrom(ITorqueProvider source, IDriveAxle axle) {
        Reading s = find(source);
        double k = gain(s, find(axle));
        if (!Double.isFinite(k) || k == 0) return k;
        return k * s.control;
    }

    public double lockImpulse(TransmissionSubsystem box, String slot) {
        Reading r = find(box);
        int i = slot(r, slot);
        return i < 0 ? Double.NaN : r.locks[i];
    }

    /** 该轴上所有限滑行的有符号合计。 */
    public double lockTransfer(IDriveAxle axle) {
        Reading r = find(axle);
        return solved(r) ? r.lock : Double.NaN;
    }

    /** 原始制动行乘子，实际施于轴上的制动冲量取相反数。 */
    public double brakeImpulse(IDriveAxle axle) {
        Reading r = find(axle);
        return solved(r) ? r.control : Double.NaN;
    }

    public double driveImpulse(IDriveAxle axle) {
        Reading r = find(axle);
        return solved(r) ? r.impulse + r.control : Double.NaN;
    }

    public double netImpulse(IDriveAxle axle) {
        Reading r = find(axle);
        return solved(r) ? r.impulse : Double.NaN;
    }
}
