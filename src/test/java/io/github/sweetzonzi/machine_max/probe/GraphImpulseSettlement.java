package io.github.sweetzonzi.machine_max.probe;

import io.github.sweetzonzi.machine_max.probe.ShaftGraphReference.Row;

import java.util.Optional;

import static java.lang.Math.*;

/**
 * 1D 隐式图的步后参考解。行向量 b 的前段作用在有惯量轴，尾段作用在端口。
 * p 为正时给每个自由度 -b*p。端口给定实交冲量，零惯量汇合点等价于给定零冲量的端口。
 * 仅供小图验算，枚举有界行的活动面，不把轮胎预测行或代理车身惯量带到结算。
 */
final class GraphImpulseSettlement {
    private static final double TOL = 1e-7;

    record Result(double[] impulses, double[] omega, double[] impliedPortSpeed, boolean pathsIdentifiable) {
        /** 互补条件的速度残差。独立检查实交可分解、实际端速能否同时满足该分解。 */
        double slipDefect(double dt, double[] actual, Row... rows) {
            if (actual.length != impliedPortSpeed.length || rows.length != impulses.length)
                throw new IllegalArgumentException();
            double defect = 0;
            for (int i = 0; i < rows.length; ++i) {
                Row r = rows[i];
                if (r.capacity() == 0) continue;
                double gap = r.compliance(dt) * (dt * r.stiffness() * r.twist() - impulses[i]);
                for (int k = 0; k < omega.length; k++) gap += r.b()[k] * omega[k];
                for (int k = 0; k < actual.length; k++) gap += r.b()[k + omega.length] * actual[k];
                double cap = dt * r.capacity();
                if (impulses[i] >= cap - TOL) gap = min(0, gap);
                else if (impulses[i] <= -cap + TOL) gap = max(0, gap);
                defect = max(defect, abs(gap));
            }
            return defect;
        }
    }

    /** 空结果表示端口冲量与拓扑或容量不相容。端速乘子可能不唯一，不能用它覆盖 Bullet 实测值。 */
    static Optional<Result> solve(double dt, double[] inertia, double[] free, double[] delivered, Row... rows) {
        int n = free.length, m = rows.length, ports = delivered.length;
        if (n != inertia.length || m == 0 || m > 10 || !(dt > 0) || !Double.isFinite(dt))
            throw new IllegalArgumentException();
        for (int k = 0; k < n; k++)
            if (!(inertia[k] > 0) || !Double.isFinite(inertia[k]) || !Double.isFinite(free[k]))
                throw new IllegalArgumentException();
        for (double y : delivered) if (!Double.isFinite(y)) throw new IllegalArgumentException();
        int faces = 1;
        for (Row r : rows) {
            if (r.b().length != n + ports || !(r.capacity() >= 0) || !(r.stiffness() >= 0)
                    || !(r.damping() >= 0) || !Double.isFinite(r.stiffness() + r.damping())
                    || !Double.isFinite(r.twist())) throw new IllegalArgumentException();
            for (double b : r.b()) if (!Double.isFinite(b)) throw new IllegalArgumentException();
            if (r.capacity() > 0 && Double.isFinite(r.capacity())) faces *= 3;
        }
        double[][] h = new double[m][m];
        double[] rhs = new double[m], cap = new double[m];
        int size = m + ports;
        for (int i = 0; i < m; ++i) {
            Row r = rows[i];
            cap[i] = dt * r.capacity();
            h[i][i] = r.compliance(dt);
            rhs[i] = h[i][i] * dt * r.stiffness() * r.twist();
            for (int k = 0; k < n; ++k) {
                rhs[i] += r.b()[k] * free[k];
                for (int j = 0; j < m; ++j)
                    h[i][j] += r.b()[k] * rows[j].b()[k] / inertia[k];
            }
        }
        Result best = null;
        double minimum = Double.POSITIVE_INFINITY;
        boolean unique = true;
        // 固定活动行的 p，求其余行的驻点。比较各可行面的目标值，兼容冗余端口与奇异乘子。
        for (int face = 0; face < faces; ++face) {
            double[][] a = new double[size][size + 1];
            int code = face;
            for (int i = 0; i < m; ++i) {
                int side = 0;
                if (cap[i] == 0) side = 1;
                else if (Double.isFinite(cap[i])) {
                    side = code % 3;
                    code /= 3;
                }
                if (side == 0) {
                    System.arraycopy(h[i], 0, a[i], 0, m);
                    a[i][size] = rhs[i];
                } else {
                    a[i][i] = 1;
                    a[i][size] = side == 1 ? -cap[i] : cap[i];
                }
                for (int k = 0; k < ports; ++k) {
                    double c = -rows[i].b()[n + k];
                    a[m + k][i] = c;
                    if (side == 0) a[i][m + k] = c;
                }
            }
            for (int k = 0; k < ports; ++k) a[m + k][size] = delivered[k];
            double[] x = new double[size];
            int rank = reduce(a, m, x);
            if (face == 0) unique = rank == m;
            if (rank < 0) continue;
            double cost = 0;
            boolean feasible = true;
            for (int i = 0; i < m; ++i) {
                if (abs(x[i]) > cap[i] + TOL) feasible = false;
                cost -= rhs[i] * x[i];
                for (int j = 0; j < m; j++) cost += .5 * x[i] * h[i][j] * x[j];
            }
            for (int k = 0; k < ports; ++k) {
                double error = delivered[k];
                for (int i = 0; i < m; i++) error += rows[i].b()[n + k] * x[i];
                if (abs(error) > TOL) feasible = false;
            }
            if (!feasible || !(cost < minimum)) continue;
            minimum = cost;
            double[] p = new double[m], w = free.clone(), v = new double[ports];
            System.arraycopy(x, 0, p, 0, m);
            for (int k = 0; k < ports; k++) v[k] = x[m + k];
            for (int k = 0; k < n; k++)
                for (int i = 0; i < m; i++) w[k] -= rows[i].b()[k] * p[i] / inertia[k];
            best = new Result(p, w, v, unique);
        }
        return Optional.ofNullable(best);
    }

    // 先消冲量列，再消端速乘子列。缺少独立冲量列时仅能确定合力，路径分担不具可辨识性。
    private static int reduce(double[][] a, int m, double[] x) {
        int n = a.length, rank = 0, impulses = 0;
        int[] pivot = new int[n];
        for (int c = 0; c < n; c++) {
            int best = rank;
            for (int r = rank + 1; r < n; r++)
                if (abs(a[r][c]) > abs(a[best][c])) best = r;
            if (abs(a[best][c]) < 1e-11) continue;
            double[] swap = a[rank];
            a[rank] = a[best];
            a[best] = swap;
            double d = a[rank][c];
            for (int j = c; j <= n; j++) a[rank][j] /= d;
            for (int r = 0; r < n; r++) {
                if (r == rank) continue;
                d = a[r][c];
                for (int j = c; j <= n; j++) a[r][j] -= d * a[rank][j];
            }
            if (c < m) impulses++;
            pivot[rank++] = c;
        }
        for (int r = rank; r < n; ++r) if (abs(a[r][n]) > TOL) return -1;
        for (int r = 0; r < rank; ++r) x[pivot[r]] = a[r][n];
        return impulses;
    }
}
