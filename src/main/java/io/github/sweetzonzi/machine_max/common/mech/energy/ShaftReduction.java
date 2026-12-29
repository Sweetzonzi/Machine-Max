package io.github.sweetzonzi.machine_max.common.mech.energy;

import java.util.Arrays;

/**
 * 把无惯量传动轴从速度约束里消去，同时保留内部轴速度和机构冲量的反算关系。
 * 前几列是飞轮的绝对角速度和刚体关节的相对角速度，其余列是没有独立储能的轴。刚性行在前，有限矩行在后。
 * 设原矩阵为 C、行变换为 T，则提交给求解器的是 TC，有界行的原始冲量由 T 的转置还原。
 * 每一根被消去的轴都必须满足净角冲量为零。
 */
public final class ShaftReduction {
    /**
     * 对已缩放的轴方程原地作主元消元。试算只带轮轴列，完整编译还带行冲量的反算列。
     * @return 第一个不可解的中间轴，成功为 -1
     */
    public static int eliminate(double[][] work, int ports, int junctions, int rigidRows) {
        for (int j = 0; j < junctions; j++) {
            int col = ports + j;
            int pivot = j;
            for (int r = j + 1; r < rigidRows; r++)
                if (Math.abs(work[r][col]) > Math.abs(work[pivot][col])) pivot = r;
            if (Math.abs(work[pivot][col]) <= RANK_TOLERANCE)
                return j;
            double[] row = work[pivot];
            work[pivot] = work[j];
            work[j] = row;
            double value = row[col];
            for (int c = 0; c < row.length; c++) row[c] /= value;
            row[col] = 1;
            for (int r = 0; r < work.length; r++) {
                if (r == j || work[r][col] == 0) continue;
                double factor = work[r][col];
                for (int c = 0; c < row.length; c++) work[r][c] -= factor * row[c];
                work[r][col] = 0;
            }
        }
        return -1;
    }

    private static final double RANK_TOLERANCE = 1e-12;

    private final int ports;
    private final int rigid;
    private final int width;
    private final double[][] work;
    private final double[] scale;

    /**
     * 主线程或物理线程在拓扑或速比变化时编译，内部复制输入矩阵。
     * 仅用刚性关系消去中间轴，避免把两个独立离合器的容量错误合并。
     *
     * @param ports 正数，物理端口数
     * @param junctions 非负，无惯量轴数
     * @param rigidRows 原矩阵开头的刚性行数
     * @param rows 每行长度为 ports + junctions 的有限速度系数，按原机构顺序传入
     * @throws IllegalArgumentException 轴无确定的刚性速度关系、行退化、内力不可辨或数值无效
     */
    public ShaftReduction(int ports, int junctions, int rigidRows, double[]... rows) {
        if (ports <= 0 || junctions < 0 || rigidRows < junctions || rigidRows > rows.length)
            throw new IllegalArgumentException("Invalid port count or insufficient rigid rows");
        this.ports = ports;
        rigid = rigidRows - junctions;
        width = Math.addExact(ports, junctions);
        work = new double[rows.length][Math.addExact(width, rows.length)];
        scale = new double[rows.length - junctions];
        for (int r = 0; r < rows.length; r++) {
            if (rows[r].length != width) throw new IllegalArgumentException("Wrong width at row " + r);
            double largest = 0;
            for (double x : rows[r]) largest = Math.max(largest, Math.abs(x));
            if (!(largest > 0) || !Double.isFinite(largest))
                throw new IllegalArgumentException("Invalid port weights at row " + r);
            // 仅缩放刚性行，有限矩行必须保留定义容量时使用的轴和单位。
            double divisor = r < rigidRows ? largest : 1;
            for (int c = 0; c < width; c++) work[r][c] = rows[r][c] / divisor;
            work[r][width + r] = 1 / divisor;
        }
        int failure = eliminate(work, ports, junctions, rigidRows);
        if (failure >= 0) throw new IllegalArgumentException("Undetermined massless shaft " + failure);
        for (double[] row : work) for (double v : row)
            if (!Double.isFinite(v)) throw new IllegalArgumentException("Unrepresentable shaft reduction");

        for (int r = 0; r < scale.length; r++) {
            double[] row = work[junctions + r];
            // 第一个非零系数归一到 +1，匹配 Spark 有界行的约定。保留符号用于反算冲量。
            int first = 0;
            while (first < ports && row[first] == 0) first++;
            if (first == ports || Math.abs(row[first]) < RANK_TOLERANCE)
                throw new IllegalArgumentException("Degenerate reduced row " + r);
            scale[r] = row[first];
            for (int c = 0; c < row.length; c++) {
                row[c] /= scale[r];
                if (!Double.isFinite(row[c])) throw new IllegalArgumentException("Unrepresentable row " + r);
            }
        }
        checkIndependence(junctions);
    }

    /**
     * 编译线程校验刚性回路。重复的理想路径不能唯一决定每条路径的载荷。
     *
     * @param start 消元后首个保留行的偏移量
     */
    private void checkIndependence(int start) {
        double[][] basis = new double[rigid][];
        for (int r = 0; r < rigid; ++r) {
            double[] row = Arrays.copyOf(work[start + r], ports);
            double length = 0;
            for (double value : row) length = Math.hypot(length, value);
            for (int i = 0; i < ports; ++i) row[i] /= length;
            for (int prior = 0; prior < r; ++prior) {
                double dot = 0;
                for (int i = 0; i < ports; ++i) dot += row[i] * basis[prior][i];
                for (int i = 0; i < ports; ++i) row[i] -= dot * basis[prior][i];
            }
            length = 0;
            for (double value : row) length = Math.hypot(length, value);
            if (!(length > RANK_TOLERANCE))
                throw new IllegalArgumentException("Indeterminate rigid load sharing at row " + r);
            for (int i = 0; i < ports; ++i) row[i] /= length;
            basis[r] = row;
        }
    }

    /** @return 编译后需要提交的行数，包括刚性行和有限矩行 */
    public int rowCount() {
        return scale.length;
    }

    /** @return 编译后开头的刚性行数，后面的有限矩行保持输入顺序 */
    public int rigidCount() {
        return rigid;
    }

    /**
     * 物理线程安装时读取，零系数端口可省略。
     * @param row 编译后的行下标
     * @param port 物理端口下标
     * @return 转速系数，首个非零项为 +1
     */
    public double coefficient(int row, int port) {
        return work[width - ports + java.util.Objects.checkIndex(row, scale.length)]
                [java.util.Objects.checkIndex(port, ports)];
    }

    /**
     * 物理线程将原机构声明的限矩折到求解行的定义轴。
     * @param row 编译后的有限矩行下标
     * @param nm 原机构的非负限矩，单位 N·m
     * @return 求解行限矩，单位 N·m
     */
    public double capacity(int row, double nm) {
        if (row < rigid || !(nm >= 0) || !Double.isFinite(scale[row] * nm))
            throw new IllegalArgumentException("Invalid capacity");
        return Math.abs(scale[row]) * nm;
    }

    /**
     * 物理线程步后按已解端速反算中间转速。该值不作为下一步状态。
     * @param shaft 中间轴下标，从 0 起
     * @param omega 所有物理端口相对安装体的角速度，单位 rad/s
     * @return 对应轴的相对角速度，单位 rad/s
     */
    public double speed(int shaft, double[] omega) {
        if (omega.length != ports) throw new IllegalArgumentException("Expected all physical speeds");
        double[] row = work[java.util.Objects.checkIndex(shaft, width - ports)];
        double result = 0;
        for (int i = 0; i < ports; ++i) result -= row[i] * omega[i];
        return result;
    }

    /**
     * 物理线程步后按传入的机构顺序恢复有符号冲量，包括消去的刚性行。
     * @param originalRow 输入矩阵的行下标
     * @param multipliers 求解器各行的累计冲量，单位 N·m·s
     * @return 原机构冲量，单位 N·m·s
     */
    public double impulse(int originalRow, double[] multipliers) {
        if (multipliers.length != scale.length) throw new IllegalArgumentException("Expected all row impulses");
        int column = width + java.util.Objects.checkIndex(originalRow, work.length);
        double result = 0;
        for (int i = 0; i < scale.length; ++i)
            result += work[width - ports + i][column] * multipliers[i];
        return result;
    }
}
