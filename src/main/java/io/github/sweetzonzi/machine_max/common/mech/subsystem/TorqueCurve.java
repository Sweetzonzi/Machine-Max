package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.mojang.serialization.DataResult;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 型号共享的扭矩点表。加载线程计算峰值与分段系数，物理线程无分配查询。
 * 正转速之间功率线性插值，电机从静止到第一个正转速点按扭矩线性插值。
 */
abstract sealed class TorqueCurve permits EngineCurve, MotorCurve {
    static final double RAD = Math.PI / 30;
    private static final Pattern RPM_KEY = Pattern.compile("[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");
    private final double[] omega, torque, slopes;
    public final double redLineRpm, maxTorque, maxPower;
    /** 首个连续峰值区间，单点时起止相同，单位 rpm。 */
    public final double torqueStartRpm, torqueEndRpm, powerStartRpm, powerEndRpm;

    /** 加载线程校验键值并按数值转速排序，拒绝不同拼写指向同一转速。
     * @param table 转速字符串到扭矩幅值的映射，rpm → N·m
     * @param motor 电机允许显式零转速，也可用首个正转速点指定起步扭矩
     * @return 至少两行有序点，失败时指出无效字段
     */
    static DataResult<List<List<Double>>> parsePoints(Map<String, Double> table, boolean motor) {
        if (table.size() < 2) return DataResult.error(() -> "torque_curve needs at least two points");
        var rows = new ArrayList<List<Double>>(table.size());
        for (var entry : table.entrySet()) {
            String key = entry.getKey();
            if (!RPM_KEY.matcher(key).matches())
                return DataResult.error(() -> "invalid torque_curve rpm key '" + key + "'");
            double n = Double.parseDouble(key), t = entry.getValue();
            boolean zero = motor && n == 0 && key.matches("0+(?:\\.0+)?(?:[eE][+-]?[0-9]+)?");
            if ((!zero && !rpmInRange(n)) || t < 0 || !Double.isFinite(t * n))
                return DataResult.error(() -> "torque_curve[" + key + "] invalid rpm or torque");
            rows.add(List.of(n, t));
        }
        rows.sort(Comparator.comparingDouble(List::getFirst));
        for (int i = 1; i < rows.size(); i++) {
            double n = rows.get(i).getFirst();
            if (n * RAD <= rows.get(i - 1).getFirst() * RAD)
                return DataResult.error(() -> "torque_curve has indistinguishable speeds at " + n + " rpm");
        }
        if (motor && rows.getFirst().getFirst() > 0) rows.addFirst(List.of(0.0, rows.getFirst().getLast()));
        return DataResult.success(rows);
    }

    /** 加载线程编译有序点表。扭矩和功率分别按 N·m 和 W 统计。
     * @param rows 递增转速及对应扭矩，电机以零转速点开始
     * @param end 红线转速，rpm，覆盖全部点
     */
    TorqueCurve(List<List<Double>> rows, double end) {
        redLineRpm = end;
        int n = rows.size();
        omega = new double[n];
        torque = new double[n];
        slopes = new double[n];
        double t = 0, p = 0;
        for (int i = 0; i < n; i++) {
            omega[i] = rows.get(i).getFirst() * RAD;
            torque[i] = rows.get(i).getLast();
            t = Math.max(t, torque[i]);
            p = Math.max(p, torque[i] * omega[i]);
            if (i > 0) slopes[i] = (torque[i] - torque[i - 1]) * omega[i - 1] / (omega[i] - omega[i - 1]);
        }
        maxTorque = t;
        int firstT = 0;
        while (torque[firstT] < t * (1 - 1e-9)) firstT++;
        int lastT = firstT;
        while (lastT + 1 < n && torque[lastT + 1] >= t * (1 - 1e-9)) lastT++;
        torqueStartRpm = rows.get(firstT).getFirst();
        torqueEndRpm = rows.get(lastT).getFirst();

        // 首段若扭矩下降超过一半，功率抛物线的顶点严格落在段内。
        if (omega[0] == 0 && torque[1] < .5 * torque[0]) {
            double fraction = .5 / (1 - torque[1] / torque[0]);
            double peak = (.5 * torque[0]) * (omega[1] * fraction);
            if (peak >= p) {
                maxPower = peak;
                powerStartRpm = powerEndRpm = rows.get(1).getFirst() * fraction;
                return;
            }
        }
        maxPower = p;
        int firstP = 0;
        while (torque[firstP] * omega[firstP] < p * (1 - 1e-9)) firstP++;
        int lastP = firstP;
        while (lastP + 1 < n && torque[lastP + 1] * omega[lastP + 1] >= p * (1 - 1e-9)) lastP++;
        powerStartRpm = rows.get(firstP).getFirst();
        powerEndRpm = lastP == n - 1 ? end : rows.get(lastP).getFirst();
    }

    /** 加载线程检查分段系数和峰值，避免异常输入进入物理步。
     * @return 有限且存在正功率时为真
     */
    final boolean valid() {
        for (double slope : slopes) if (!Double.isFinite(slope)) return false;
        return positive(maxPower) && Double.isFinite(maxTorque * 1.5);
    }

    /** 加载线程校验转速。音效采样使用单精度且覆盖两倍红线。
     * @param rpm 转速，rpm
     * @return 正转速可由音效和物理两端表示时为真
     */
    static boolean rpmInRange(double rpm) {
        return (float) rpm > 0 && Float.isFinite((float) rpm * 2);
    }

    /** 加载线程检查物理量。
     * @param value 待检数值
     * @return 仅有限正数为真
     */
    static boolean positive(double value) {
        return value > 0 && Double.isFinite(value);
    }

    /** 物理线程查询曲线上限，末点以外保持末点功率。调用方处理方向和超转。
     * @param speed 非负有限角速度，rad/s
     * @return 满开扭矩幅值，N·m
     */
    final double interpolate(double speed) {
        if (omega[0] == 0 && speed < omega[1])
            return torque[0] + (torque[1] - torque[0]) * (speed / omega[1]);
        if (speed <= omega[0]) return torque[0] * (speed / omega[0]);
        int i = Arrays.binarySearch(omega, speed);
        if (i >= 0) return torque[i];
        i = ~i;
        if (i == omega.length) return torque[i - 1] * (omega[i - 1] / speed);
        return torque[i] + slopes[i] * ((speed - omega[i]) / speed);
    }
}
