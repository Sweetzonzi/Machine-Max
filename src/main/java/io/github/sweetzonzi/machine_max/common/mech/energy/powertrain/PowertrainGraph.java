package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import com.jme3.bullet.RotaryGraph;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;

import java.util.*;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.*;

/**
 * 一个独立轴系的 Bullet 绑定。端口表和行表只在安装时生成，步进和反算始终沿相同下标。
 * 物理线程在全世界换图成功后才把句柄发布到各根轴。
 */
final class PowertrainGraph {
    final RotaryGraph.Builder builder = new RotaryGraph.Builder();
    private final Shaft[] members;
    private final Transmission transmission;
    private final RotaryGraph.Port[] ports;
    private final RotaryGraph.Row[] rows;
    private final Map<Actuator, Integer> rowIndices = new HashMap<>();
    private final double[] speeds, multipliers;
    private final Shaft[] rowOwners;
    private final double[] capacities, lockMax;
    private final double[][] leverage;
    private final double[] maxTorque, maxSpeed;
    RotaryGraph solver;
    long generation;
    boolean accepting;
    private long before;
    private boolean valid;

    PowertrainGraph(List<Shaft> group) {
        members = group.toArray(Shaft[]::new);
        transmission = new Transmission(group);
        ports = new RotaryGraph.Port[transmission.ports.length];
        rows = new RotaryGraph.Row[transmission.limits.length];
        speeds = new double[ports.length];
        multipliers = new double[rows.length];
        rowOwners = new Shaft[rows.length];
        capacities = new double[rows.length];
        lockMax = new double[rows.length];
        leverage = new double[rows.length][ports.length];
        maxTorque = new double[ports.length];
        maxSpeed = new double[ports.length];
        for (int i = 0; i < ports.length; i++) {
            Shaft shaft = transmission.ports[i];
            if (shaft.system() instanceof IDriveAxle axle) {
                maxTorque[i] = axle.maxDriveTorque();
                maxSpeed[i] = axle.maxDriveSpeed();
            }
            ports[i] = shaft.joint == null ? builder.absoluteRotor(shaft.source.rotor(), shaft.body)
                    : builder.axle(shaft.joint, 0, 1);
        }
        for (int r = 0; r < rows.length; r++) {
            List<RotaryGraph.Term> terms = new ArrayList<>();
            for (int i = 0; i < ports.length; i++) {
                double c = transmission.reduced.coefficient(r, i);
                if (c != 0) terms.add(ports[i].times(c));
            }
            rows[r] = builder.clutch(terms.toArray(RotaryGraph.Term[]::new));
            rowIndices.put(transmission.limits[r], r);
            for (Shaft shaft : members)
                if (shaft.key.equals(transmission.limits[r].key())) rowOwners[r] = shaft;
            double limit = Double.POSITIVE_INFINITY;
            for (int i = 0; i < ports.length; ++i) {
                if (transmission.ports[i].kind != Kind.AXLE) continue;
                double gain = Math.abs(transmission.reduced.coefficient(r, i)) * transmission.reduced.capacity(r, 1);
                leverage[r][i] = gain;
                if (gain > 0) limit = Math.min(limit, maxTorque[i] / gain);
            }
            if (Double.isFinite(limit)) lockMax[r] = limit;
        }
    }

    /**
     * 物理线程按消元后的力矩系数同时约束所有源和限滑行。最坏同向叠加不能超过轮端额定值。
     * 行车制动、驻车制动使用独立的摩擦行，不占驱动预算。
     * @param index 本步有效的安装索引
     */
    void limitDrives(Map<Key, Shaft> index) {
        for (int r = 0; r < rows.length; ++r) {
            Shaft owner = rowOwners[r];
            if (owner.kind == Kind.SOURCE) {
                capacities[r] = owner.requestedClutch();
            } else if (owner.system() instanceof TransmissionSubsystem diff) {
                double spread = 0;
                for (int j = 0; j < owner.outputs.size(); ++j) {
                    var out = owner.outputs.get(j);
                    spread = Math.max(spread, Math.abs(index.get(out.target).lastSpeed() * out.ratio - owner.lastSpeed()));
                }
                capacities[r] = lockMax[r] * diff.lockFraction(owner.lastSpeed(), spread);
            }
        }
        for (int i = 0; i < ports.length; ++i) {
            Shaft wheel = transmission.ports[i];
            if (wheel.kind != Kind.AXLE) continue;
            double budget = Math.abs(wheel.lastSpeed()) < maxSpeed[i] ? maxTorque[i] : 0;
            limitWheel(leverage, capacities, i, budget);
        }
        for (int r = 0; r < rows.length; ++r) {
            if (rowOwners[r].kind == Kind.SOURCE) rowOwners[r].capDrive(capacities[r]);
            if (rowOwners[r].kind == Kind.DIFFERENTIAL) limit(r, capacities[r]);
        }
    }

    /** 生产与试算按同一轮端顺序缩放整行容量。反向贡献也占用预算。 */
    static void limitWheel(double[][] gains, double[] capacity, int axle, double budget) {
        double demand = 0;
        for (int r = 0; r < capacity.length; r++) demand += Math.abs(gains[r][axle]) * capacity[r];
        if (demand <= budget) return;
        for (int r = 0; r < capacity.length; r++)
            if (gains[r][axle] != 0) capacity[r] *= budget / demand;
    }

    boolean matches(List<Shaft> group) {
        if (members.length != group.size()) return false;
        for (int i = 0; i < members.length; ++i)
            if (members[i] != group.get(i) || members[i].dirty) return false;
        return true;
    }

    void attach(RotaryGraph solver, long generation) {
        this.solver = solver;
        this.generation = generation;
        for (var shaft : members) shaft.graph = this;
        for (int i = 0; i < ports.length; i++) {
            Shaft shaft = transmission.ports[i];
            shaft.port = ports[i];
            shaft.portIndex = i;
            shaft.controlRow = rowIndices.getOrDefault(shaft.control, -1);
        }
    }

    void detach() {
        accepting = valid = false;
        for (var shaft : members) shaft.unbind();
    }

    void begin() {
        valid = false;
        accepting = true;
        before = solver.step();
    }

    RotaryGraph.Status status() {
        return accepting || solver.step() == before ? null : solver.status();
    }

    void limit(Actuator control, double nm) {
        Integer row = rowIndices.get(control);
        if (row != null) {
            if (rowOwners[row].kind == Kind.SOURCE) {
                rowOwners[row].request = nm;
                rowOwners[row].capDrive(nm);
            } else limit(row, nm);
        }
    }

    void limit(int row, double nm) {
        if (!accepting) throw new IllegalStateException("No prepared substep");
        solver.capacity(rows[row], transmission.reduced.capacity(row, nm));
    }

    double impulse(Actuator control) {
        Integer row = rowIndices.get(control);
        return row == null ? Double.NaN : impulse(row);
    }

    double impulse(int row) {
        return valid && row >= 0 ? transmission.reduced.impulse(transmission.shafts.length + row, multipliers)
                : Double.NaN;
    }

    // 以下两个查询只依赖编译时数据，跨子步可随冻结的端口号读取。
    double gain(int sourceRow, int rotor, int axle) {
        return -transmission.reduced.coefficient(sourceRow, axle)
                / transmission.reduced.coefficient(sourceRow, rotor);
    }

    int lockRow(Shaft owner, String slot) {
        for (int r = 0; r < rows.length; r++)
            if (rowOwners[r] == owner && transmission.limits[r].slot().equals(slot)) return r;
        return -1;
    }

    double driveLimit(int row) { return capacities[row]; }

    double lockTransfer(int axle) {
        double impulse = 0;
        for (int r = 0; r < rows.length; ++r)
            if (rowOwners[r].kind == Kind.DIFFERENTIAL)
                impulse -= transmission.reduced.coefficient(r, axle) * multipliers[r];
        return impulse;
    }

    void finish() {
        accepting = false;
        if (status() != RotaryGraph.Status.SOLVED) return;
        for (int i = 0; i < ports.length; ++i) {
            Shaft shaft = transmission.ports[i];
            speeds[i] = solver.omega(ports[i]);
            if (shaft.source != null) shaft.source.capture();
        }
        for (Shaft shaft : members) if (!shaft.current()) return;
        for (int i = 0; i < ports.length; ++i) {
            transmission.ports[i].publish(speeds[i], solver.impulse(ports[i]));
        }
        for (int r = 0; r < rows.length; ++r) multipliers[r] = solver.multiplier(rows[r]);
        for (int i = 0; i < transmission.shafts.length; ++i) {
            transmission.shafts[i].publish(transmission.reduced.speed(i, speeds),
                    transmission.reduced.impulse(i, multipliers));
        }
        valid = true;
    }
}
