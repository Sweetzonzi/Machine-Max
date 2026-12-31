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
    private final double[] capacities;
    private final int[] commonInput;
    private final double[] inputGain;
    private final int[] sourceColumn;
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
        commonInput = new int[rows.length];
        inputGain = new double[rows.length];
        sourceColumn = new int[rows.length];
        Arrays.fill(sourceColumn, -1);
        for (int i = 0; i < ports.length; i++) {
            Shaft shaft = transmission.ports[i];
            ports[i] = shaft.joint == null ? builder.absoluteRotor(shaft.source.rotor(), shaft.body)
                    : builder.axle(shaft.joint, 0, 1);
        }
        // 自由输入轴只有转子端口。刚接反力计入各自的转子冲量，下游传递量为零。
        if (rows.length == 0) {
            for (int i = 1; i < ports.length; i++) {
                double gain = transmission.ports[i].outputs.getFirst().ratio
                        / transmission.ports[0].outputs.getFirst().ratio;
                builder.rigid(ports[i].times(1), ports[0].times(-gain));
            }
        }
        Map<GearboxSubsystem, Integer> inputs = new IdentityHashMap<>();
        for (int r = 0; r < rows.length; r++) {
            var actuator = transmission.limits[r];
            rowIndices.put(actuator, r);
            for (Shaft shaft : members)
                if (shaft.key.equals(actuator.key())) rowOwners[r] = shaft;
            Shaft owner = rowOwners[r];
            commonInput[r] = r;
            inputGain[r] = 1;
            boolean source = owner.kind == Kind.SOURCE;
            if (source) {
                int column = 0;
                while (transmission.ports[column] != owner) column++;
                sourceColumn[r] = column;
                // 共箱输入先刚性并轴，只有一条摩擦约束跨过离合。保持每个转子的独立惯量。
                Integer lead = owner.inputClutch == null ? null : inputs.putIfAbsent(owner.inputClutch, r);
                if (lead != null) {
                    commonInput[r] = lead;
                    inputGain[r] = owner.inputRatio / rowOwners[lead].inputRatio;
                    rows[r] = builder.rigid(ports[column].times(1), ports[sourceColumn[lead]].times(-inputGain[r]));
                    continue;
                }
            }
            List<RotaryGraph.Term> terms = new ArrayList<>();
            for (int i = 0; i < ports.length; i++) {
                double c = transmission.reduced.coefficient(r, i);
                if (c != 0) terms.add(ports[i].times(c));
            }
            var termsArray = terms.toArray(RotaryGraph.Term[]::new);
            rows[r] = r < transmission.reduced.rigidCount() || source && owner.inputClutch == null ? builder.rigid(termsArray) : builder.clutch(termsArray);
        }
    }

    /**
     * 物理线程汇总同一变速箱输入侧的接合容量，独立提交各差速器的限滑摩擦矩。
     * @param dt 正的子步时长，s
     */
    void engage(double dt) {
        Arrays.fill(capacities, 0);
        for (int r = 0; r < rows.length; ++r) {
            Shaft owner = rowOwners[r];
            if (owner.inputClutch != null) {
                owner.request = owner.clutchRequest(owner.startSpeed, owner.driveTorque, dt, owner.spinUpTorque);
                capacities[commonInput[r]] += Math.abs(inputGain[r]) * owner.request;
            } else if (owner.system() instanceof CrossDriveSubsystem cross) {
                var input = owner.kind == Kind.DRIVE ? CrossDriveSubsystem.Input.DRIVE : CrossDriveSubsystem.Input.STEERING;
                owner.hold = capacities[r] = cross.holdCapacity(input);
                limit(r, capacities[r]);
            } else if (owner.system() instanceof GearboxSubsystem box) {
                for (int j = 0; j < ports.length; j++) {
                    Shaft source = transmission.ports[j];
                    if (!source.branched || !(source.system() instanceof EngineSubsystem engine)) continue;
                    double factor = Math.abs(transmission.reduced.coefficient(r, j));
                    if (factor == 0) continue;
                    capacities[r] += box.clutchCapacity(engine, source.startSpeed, source.driveTorque,
                            dt, source.spinUpTorque, source.creep) / factor;
                }
                solver.capacity(rows[r], capacities[r]);
            } else if (owner.kind == Kind.DIFFERENTIAL && owner.system() instanceof TransmissionSubsystem diff) {
                capacities[r] = diff.lockCapacity();
                limit(r, capacities[r]);
            }
        }
        for (int r = 0; r < rows.length; r++) {
            if (rowOwners[r].inputClutch == null) continue;
            var owner = rowOwners[r];
            owner.clutchLimit = capacities[commonInput[r]] / Math.abs(inputGain[r]);
            if (commonInput[r] == r) limit(r, owner.clutchLimit);
        }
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
        for (Shaft shaft : members) {
            shaft.graph = this;
            shaft.controlRow = rowIndices.getOrDefault(shaft.control, -1);
        }
        for (int i = 0; i < ports.length; i++) {
            Shaft shaft = transmission.ports[i];
            shaft.port = ports[i];
            shaft.portIndex = i;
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
        if (row < transmission.reduced.rigidCount()) return;
        if (sourceColumn[row] >= 0 && rowOwners[row].inputClutch == null) return;
        if (rowOwners[row].system() instanceof CrossDriveSubsystem) rowOwners[row].hold = nm;
        int lead = commonInput[row];
        solver.capacity(rows[lead], transmission.reduced.capacity(lead, nm * Math.abs(inputGain[row])));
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

    /**
     * 物理线程读取本步限滑行提交值。
     * @param row 差速器在本图中的有效约束行号
     * @return 限滑容量，单位 N·m，开放时为零
     */
    double lockCapacity(int row) { return capacities[row]; }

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
        // 并轴约束重排了输入行。逐个转子用其真实反冲量还原消元前各条传力路径。
        for (int r = 0; r < rows.length; ++r) {
            multipliers[r] = solver.multiplier(rows[r]);
            // 并轴行在安装时表达为两转子之差。把乘子还原至各自通往共同下游的行。
            int lead = commonInput[r];
            if (lead != r) {
                multipliers[lead] -= inputGain[r] * multipliers[r]
                        / transmission.reduced.coefficient(lead, sourceColumn[lead]);
                multipliers[r] /= transmission.reduced.coefficient(r, sourceColumn[r]);
            }
        }
        for (int i = 0; i < transmission.shafts.length; ++i) {
            transmission.shafts[i].publish(transmission.reduced.speed(i, speeds),
                    transmission.reduced.impulse(i, multipliers));
        }
        valid = true;
    }
}
