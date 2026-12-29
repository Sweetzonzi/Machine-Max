package io.github.sweetzonzi.machine_max.probe;

import static java.lang.Math.*;

/**
 * 旋转图的小规模参考解。输入为消去无质量轴后的约束行，正冲量阻止正滑差。
 * 只在探针里枚举活动集，便于核对单轴闭式解和多轴的力矩符号。
 */
final class ShaftGraphReference {
    /** b 是转速的线性组合，capacity 是这一行坐标下的扭矩上限。 */
    record Row(double[] b, double stiffness, double damping, double twist, double capacity) {
        static Row clutch(double limit, double... b) {
            return new Row(b, 0, 0, 0, limit);
        }

        double compliance(double dt) {
            double d = damping + dt * stiffness;
            return d == 0 ? 0 : 1 / (dt * d);
        }

        double nextTwist(double dt, double impulse) {
            double d = damping + dt * stiffness;
            return d == 0 ? 0 : twist + (impulse - dt * stiffness * twist) / d;
        }
    }

    record Result(double[] rowImpulse, double[] nodeImpulse, double[] predicted) {}

    static Result solve(double dt, double[] inertia, double[] free, Row... rows) {
        int m = rows.length, n = free.length;
        if (m > 6 || inertia.length != n || !(dt > 0)) throw new IllegalArgumentException();
        for (double j : inertia) if (!(j > 0) || !Double.isFinite(j)) throw new IllegalArgumentException();
        double[][] a = new double[m][m];
        double[] rhs = new double[m], bounds = new double[m];
        int faces = 1;
        for (int i = 0; i < m; i++) {
            var r = rows[i];
            if (r.b.length != n || r.capacity < 0 || r.stiffness < 0 || r.damping < 0)
                throw new IllegalArgumentException();
            double compliance = r.compliance(dt);
            a[i][i] = compliance;
            bounds[i] = dt * r.capacity;
            rhs[i] = compliance * dt * r.stiffness * r.twist;
            for (int k = 0; k < n; k++) {
                rhs[i] += r.b[k] * free[k];
                for (int j = 0; j < m; j++) a[i][j] += r.b[k] * rows[j].b[k] / inertia[k];
            }
            faces *= 3;
        }
        for (int mask = 0; mask < faces; mask++) {
            double[] p = tryFace(mask, a, rhs, bounds);
            if (p == null) continue;
            double[] node = new double[n], speed = free.clone();
            for (int k = 0; k < n; k++) {
                for (int i = 0; i < m; i++) node[k] -= rows[i].b[k] * p[i];
                speed[k] += node[k] / inertia[k];
            }
            return new Result(p, node, speed);
        }
        throw new IllegalStateException("No regular KKT solution for probe");
    }

    // 0 自由，1 下界，2 上界。固定行直接写入方程，回代后检查梯度方向。
    private static double[] tryFace(int mask, double[][] a, double[] rhs, double[] bounds) {
        int m = rhs.length;
        int[] side = new int[m];
        double[][] mat = new double[m][m + 1];
        for (int i = 0; i < m; i++, mask /= 3) {
            side[i] = mask % 3;
            if (side[i] == 0) {
                System.arraycopy(a[i], 0, mat[i], 0, m);
                mat[i][m] = rhs[i];
            } else {
                if (!Double.isFinite(bounds[i])) return null;
                mat[i][i] = 1;
                mat[i][m] = side[i] == 1 ? -bounds[i] : bounds[i];
            }
        }
        for (int i = 0; i < m; i++) {
            int pivot = i;
            for (int j = i + 1; j < m; j++)
                if (abs(mat[j][i]) > abs(mat[pivot][i])) pivot = j;
            if (abs(mat[pivot][i]) < 1e-12) return null;
            double[] swap = mat[pivot];
            mat[pivot] = mat[i];
            mat[i] = swap;
            double diag = mat[i][i];
            for (int j = i; j <= m; j++) mat[i][j] /= diag;
            for (int k = 0; k < m; k++) {
                if (k == i) continue;
                double coef = mat[k][i];
                for (int j = i; j <= m; j++) mat[k][j] -= coef * mat[i][j];
            }
        }
        double[] p = new double[m];
        for (int i = 0; i < m; i++) {
            p[i] = mat[i][m];
            if (!Double.isFinite(p[i]) || abs(p[i]) > bounds[i] + 1e-9) return null;
        }
        for (int i = 0; i < m; i++) {
            double g = -rhs[i];
            for (int k = 0; k < m; k++) g += a[i][k] * p[k];
            if (side[i] == 0 && abs(g) > 1e-8 || side[i] == 1 && g < -1e-8
                    || side[i] == 2 && g > 1e-8) return null;
        }
        return p;
    }
}
