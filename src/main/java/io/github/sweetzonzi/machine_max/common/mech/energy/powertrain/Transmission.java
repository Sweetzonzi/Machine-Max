package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import io.github.sweetzonzi.machine_max.common.mech.energy.ShaftReduction;

import java.util.*;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.*;

/**
 * 一个连通轴系的传动方程。只在安装时建立列号和限矩行，求解后按原机构方向恢复轴速和冲量。
 * 真实端口排在中间轴前，减速比约定为输入端速除以输出端速。
 */
final class Transmission {
    final Shaft[] ports;
    final Shaft[] shafts;
    final Actuator[] limits;
    final ShaftReduction reduced;

    Transmission(List<Shaft> members) {
        List<Shaft> physical = new ArrayList<>(), intermediate = new ArrayList<>();
        for (Shaft s : members) {
            if (s.kind == Kind.AXLE || s.kind == Kind.SOURCE) physical.add(s);
            else intermediate.add(s);
        }
        ports = physical.toArray(Shaft[]::new);
        shafts = intermediate.toArray(Shaft[]::new);
        if (ports.length > 128) throw new IllegalArgumentException("Rotary port limit");
        Map<Key, Integer> column = new HashMap<>();
        for (Shaft s : ports) column.put(s.key, column.size());
        for (Shaft s : shafts) column.put(s.key, column.size());

        List<double[]> rows = new ArrayList<>();
        List<Actuator> controls = new ArrayList<>();
        boolean drivesAxle = physical.stream().anyMatch(shaft -> shaft.kind == Kind.AXLE);
        for (Shaft s : shafts) {
            double[] row = new double[members.size()];
            row[column.get(s.key)] = 1;
            for (var out : s.outputs) row[column.get(out.target)] -= s.ratio * out.ratio / s.outputs.size();
            rows.add(row);
        }
        for (Shaft s : members) {
            // 自由输入轴没有通向轮端的传力行，转子间的共轴约束由装图阶段提交。
            if (s.kind == Kind.AXLE || s.kind == Kind.SOURCE && drivesAxle) {
                double[] row = new double[members.size()];
                row[column.get(s.key)] = 1;
                if (s.kind == Kind.SOURCE) {
                    var out = s.outputs.getFirst();
                    row[column.get(out.target)] -= out.ratio;
                }
                rows.add(row);
                controls.add(s.control);
            }
            if (s.kind == Kind.DIFFERENTIAL && s.outputs.size() > 1) {
                var first = s.outputs.getFirst();
                for (int i = 1; i < s.outputs.size(); i++) {
                    var out = s.outputs.get(i);
                    double[] row = new double[members.size()];
                    row[column.get(first.target)] += first.ratio;
                    row[column.get(out.target)] -= out.ratio;
                    rows.add(row);
                    controls.add(new Actuator(s.key, out.slot));
                }
            }
        }
        limits = controls.toArray(Actuator[]::new);
        if (limits.length > 128) throw new IllegalArgumentException("Rotary row limit");
        reduced = new ShaftReduction(ports.length, shafts.length, shafts.length, rows.toArray(double[][]::new));
    }
}
