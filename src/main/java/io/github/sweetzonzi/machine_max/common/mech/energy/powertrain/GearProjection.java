package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import io.github.sweetzonzi.machine_max.common.mech.energy.ShaftReduction;

import java.util.Arrays;

/** 固定接线的轮速边界试算。每个节点一行，轮端是单位行，源行表示离合下游。 */
final class GearProjection {
    final int[][] targets;
    final double[][] ratios;
    final boolean[][] released;
    final double[] gear, speed;
    final boolean[] connected, rigid;
    final double[][] gains;
    private final int[] column;
    private final int[] order;
    private final double[][] equations;
    private final boolean[] reachesAxle;

    GearProjection(int[][] targets, double[][] ratios, int[] axles) {
        this.targets = targets;
        this.ratios = ratios;
        int n = targets.length;
        column = new int[n];
        Arrays.fill(column, -1);
        for (int i = 0; i < axles.length; i++) column[axles[i]] = i;
        released = new boolean[n][];
        for (int i = 0; i < n; i++) released[i] = new boolean[targets[i].length];
        gear = new double[n];
        Arrays.fill(gear, 1);
        connected = new boolean[n];
        rigid = new boolean[n];
        reachesAxle = new boolean[n];
        speed = new double[n];
        gains = new double[n][axles.length];
        order = downstreamFirst();
        equations = order == null ? new double[n][n + axles.length] : null;
    }

    // 接线固定时只排一次。保留闭环的完整消元路径，树和分合流路径逐层回推。
    private int[] downstreamFirst() {
        int[] result = new int[targets.length];
        int count = 0;
        while (count < result.length) {
            int before = count;
            outer: for (int i = 0; i < targets.length; i++) {
                if (reachesAxle[i]) continue;
                for (int child : targets[i]) if (child >= 0 && !reachesAxle[child]) continue outer;
                result[count++] = i;
                reachesAxle[i] = true;
            }
            if (count == before) return null;
        }
        return result;
    }

    private boolean propagate(double[] wheels) {
        for (int i : order) {
            double[] row = gains[i];
            Arrays.fill(row, 0);
            connected[i] = false;
            speed[i] = 0;
            if (gear[i] == 0 || !Double.isFinite(gear[i])) continue;
            if (column[i] >= 0) {
                row[column[i]] = 1;
            } else {
                int count = 0;
                for (int j = 0; j < targets[i].length; j++) {
                    if (released[i][j]) continue;
                    int child = targets[i][j];
                    if (rigid[i] && (child < 0 || !connected[child])) continue;
                    if (child < 0 || !connected[child] || ratios[i][j] == 0 || !Double.isFinite(ratios[i][j])) {
                        count = 0;
                        break;
                    }
                    count++;
                }
                if (count == 0) continue;
                // 刚接各支的折算转速必须一致。只用独立的一条速度关系，力矩分担由实交读回。
                double reference = Double.NaN;
                for (int j = 0; j < targets[i].length; j++) {
                    if (released[i][j]) continue;
                    if (rigid[i]) {
                        int child = targets[i][j];
                        if (child < 0 || !connected[child]) continue;
                        double omega = ratios[i][j] * speed[child];
                        if (Double.isFinite(reference)) {
                            if (Math.abs(omega - reference) > 1e-6 * Math.max(1, Math.abs(reference))) return false;
                            continue;
                        }
                        reference = omega;
                    }
                    double scale = gear[i] * ratios[i][j] / (rigid[i] ? 1 : count);
                    double[] downstream = gains[targets[i][j]];
                    for (int w = 0; w < wheels.length; w++) row[w] += scale * downstream[w];
                }
            }
            for (int w = 0; w < wheels.length; w++) speed[i] += row[w] * wheels[w];
            if (!Double.isFinite(speed[i])) return false;
            connected[i] = true;
        }
        return true;
    }

    /** gear=0 表示节点断开。失去一根必需支路的开差整体开路，转向释放单独排除。 */
    boolean solve(double[] wheels) {
        if (order != null) return propagate(wheels);
        int n = gear.length;
        for (int i = 0; i < n; i++) {
            reachesAxle[i] = column[i] >= 0;
            connected[i] = gear[i] != 0 && Double.isFinite(gear[i]);
        }
        // 先传递缺失的反力，再剔除无物理出口的环。带出口的环由消元判秩。
        for (int pass = 0; pass < 2; pass++) {
            boolean changed;
            do {
                changed = false;
                for (int i = 0; i < n; i++) {
                    if (!connected[i] || column[i] >= 0) continue;
                    boolean complete = true, reaches = false;
                    int count = 0;
                    for (int j = 0; j < targets[i].length; j++) {
                        if (released[i][j]) continue;
                        int child = targets[i][j];
                        count++;
                        if (child < 0 || !connected[child] || ratios[i][j] == 0
                                || !Double.isFinite(ratios[i][j])) complete = false;
                        else reaches |= reachesAxle[child];
                    }
                    if (!complete || count == 0 || pass == 1 && !reaches) {
                        connected[i] = false;
                        changed = true;
                    } else if (!reachesAxle[i] && reaches) {
                        reachesAxle[i] = true;
                        changed = true;
                    }
                }
            } while (changed);
        }

        int first = wheels.length;
        for (int i = 0; i < n; i++) {
            double[] row = equations[i];
            Arrays.fill(row, 0);
            row[first + i] = 1;
            if (!connected[i]) continue;
            if (column[i] >= 0) {
                row[column[i]] = -1;
                continue;
            }
            int count = 0;
            for (boolean open : released[i]) if (!open) count++;
            if (rigid[i] && count > 1) return false;
            for (int j = 0; j < targets[i].length; j++) if (!released[i][j])
                row[first + targets[i][j]] -= gear[i] * ratios[i][j] / count;
            double scale = 0;
            for (double v : row) scale = Math.max(scale, Math.abs(v));
            if (!(scale > 0) || !Double.isFinite(scale)) return false;
            for (int j = first; j < row.length; j++) row[j] /= scale;
        }
        if (ShaftReduction.eliminate(equations, first, n, n) >= 0) return false;
        for (int i = 0; i < n; i++) {
            double value = 0;
            for (int w = 0; w < first; w++) {
                gains[i][w] = -equations[i][w];
                value += gains[i][w] * wheels[w];
            }
            if (!Double.isFinite(value)) return false;
            speed[i] = value;
        }
        return true;
    }
}
