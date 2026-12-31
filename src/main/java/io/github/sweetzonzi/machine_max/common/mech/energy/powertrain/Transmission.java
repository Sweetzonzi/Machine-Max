package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import io.github.sweetzonzi.machine_max.common.mech.energy.ShaftReduction;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.EngineSubsystem;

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

        List<double[]> rows = new ArrayList<>(), extra = new ArrayList<>(), friction = new ArrayList<>();
        List<Actuator> controls = new ArrayList<>();
        List<Actuator> fixed = new ArrayList<>();
        boolean drivesAxle = physical.stream().anyMatch(shaft -> shaft.kind == Kind.AXLE);
        // 分动器的输入由曲轴定速。用一条上游刚接关系作主元，每只支路箱拥有自己的离合。
        Map<Shaft, Shaft> roots = new LinkedHashMap<>();
        Map<Key, Shaft> index = new HashMap<>();
        for (var shaft : members) index.put(shaft.key, shaft);
        for (Shaft source : physical) if (drivesAxle && source.branched && source.system() instanceof EngineSubsystem) {
            Shaft next = source;
            for (int i = 0; i < members.size() && next.outputs.size() == 1; i++) {
                next = index.get(next.outputs.getFirst().target);
                if (next == null || next.kind == Kind.GEAR) break;
                if (next.kind == Kind.RIGID && next.installed.size() > 1) {
                    roots.putIfAbsent(next, source);
                    break;
                }
            }
        }
        for (Shaft s : shafts) {
            if (s.freeRoot != null) {
                roots.put(s, s.freeRoot);
                rows.add(link(column, s.freeRoot, s.freeRoot.outputs.getFirst()));
            } else if (s.kind == Kind.RIGID) {
                var root = roots.get(s);
                if (root != null) rows.add(link(column, root, root.outputs.getFirst()));
                for (int j = 0; j < s.outputs.size(); j++) {
                    var out = s.outputs.get(j);
                    var child = index.get(out.target);
                    double[] row = link(column, s, out);
                    if (root != null && child.kind == Kind.GEAR) {
                        friction.add(row);
                        controls.add(child.control);
                    } else if (root == null && j == 0) rows.add(row);
                    else {
                        extra.add(row);
                        fixed.add(new Actuator(s.key, out.slot));
                    }
                }
            } else {
                double[] row = new double[members.size()];
                row[column.get(s.key)] = 1;
                for (var out : s.outputs) row[column.get(out.target)] -= s.ratio * out.ratio / s.outputs.size();
                rows.add(row);
            }
        }
        rows.addAll(extra);
        for (Shaft s : members) {
            if (s.kind == Kind.AXLE || s.kind == Kind.DRIVE || s.kind == Kind.STEERING
                    || s.kind == Kind.SOURCE && drivesAxle && !roots.containsValue(s)) {
                double[] row = new double[members.size()];
                row[column.get(s.key)] = 1;
                if (s.kind == Kind.SOURCE) {
                    var out = s.outputs.getFirst();
                    row[column.get(out.target)] -= out.ratio;
                }
                friction.add(row);
                controls.add(s.control);
            }
            if (s.kind == Kind.DIFFERENTIAL) {
                var outputs = s.freeEnd < 0 ? s.outputs : s.installed;
                for (int i = 1; i < outputs.size(); i++) {
                    var out = outputs.get(i);
                    double[] row = new double[members.size()];
                    for (int end : new int[]{0, i}) {
                        double sign = end == 0 ? 1 : -1;
                        if (end == s.freeEnd) {
                            row[column.get(s.key)] += sign * outputs.size();
                            for (var e : s.outputs) row[column.get(e.target)] -= sign * e.ratio;
                        } else {
                            var e = outputs.get(end);
                            row[column.get(e.target)] += sign * e.ratio;
                        }
                    }
                    friction.add(row);
                    controls.add(new Actuator(s.key, out.slot));
                }
            }
        }
        fixed.addAll(controls);
        limits = fixed.toArray(Actuator[]::new);
        if (limits.length > 128) throw new IllegalArgumentException("Rotary row limit");
        int rigid = rows.size();
        rows.addAll(friction);
        reduced = new ShaftReduction(ports.length, shafts.length, rigid, rows.toArray(double[][]::new));
    }

    /**
     * 物理线程生成单出口速度约束。
     * @param column 端口与中间轴列号
     * @param shaft 上游轴
     * @param out 带符号速比的出口
     * @return 上游转速减折算出口转速的系数
     */
    private static double[] link(Map<Key, Integer> column, Shaft shaft, PowertrainWiring.Output out) {
        var row = new double[column.size()];
        row[column.get(shaft.key)] = 1;
        row[column.get(out.target)] -= out.ratio;
        return row;
    }
}
