package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import com.jme3.bullet.RotaryGraph;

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
        for (int i = 0; i < ports.length; i++) {
            Shaft shaft = transmission.ports[i];
            ports[i] = shaft.joint == null ? builder.rotor(shaft.rotor, shaft.body, 1, 0, 0)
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
        for (var shaft : members) shaft.graph = this;
        for (int i = 0; i < ports.length; i++) {
            Shaft shaft = transmission.ports[i];
            shaft.port = ports[i];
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
        if (row != null) limit(row, nm);
    }

    void limit(int row, double nm) {
        if (!accepting) throw new IllegalStateException("No prepared substep");
        solver.capacity(rows[row], transmission.reduced.capacity(row, nm));
    }

    double impulse(Actuator control) {
        Integer row = rowIndices.get(control);
        return valid && row != null ? transmission.reduced.impulse(transmission.shafts.length + row, multipliers)
                : Double.NaN;
    }

    void finish() {
        accepting = false;
        if (status() != RotaryGraph.Status.SOLVED) return;
        for (Shaft shaft : transmission.ports) if (shaft.source != null) shaft.source.capture();
        for (Shaft shaft : members) if (!shaft.current()) return;
        for (int i = 0; i < ports.length; ++i) {
            speeds[i] = solver.omega(ports[i]);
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
