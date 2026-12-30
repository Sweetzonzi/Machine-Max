package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 型号共享的电磁扭矩上限，正反转对称。电门方向、供电限制和机械内阻由电机处理。 */
public final class MotorCurve extends TorqueCurve {
    /** 加载线程保留作者选择的规格或点表，以同一种形式写回。 */
    private record Definition(Optional<Double> power, Optional<Double> torque, Optional<Double> red,
                              Optional<Double> ratio, Optional<Map<String, Double>> points) {
        static final MapCodec<Definition> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                Codec.DOUBLE.optionalFieldOf("max_power").forGetter(Definition::power),
                Codec.DOUBLE.optionalFieldOf("max_torque").forGetter(Definition::torque),
                Codec.DOUBLE.optionalFieldOf("red_line_rpm").forGetter(Definition::red),
                Codec.DOUBLE.optionalFieldOf("red_line_power_ratio").forGetter(Definition::ratio),
                Codec.unboundedMap(Codec.STRING, Codec.DOUBLE).optionalFieldOf("torque_curve")
                        .forGetter(Definition::points)
        ).apply(i, Definition::new));

        /** 加载线程把恒扭矩与高转功率段编译为点表。
         * @return 可用曲线或互斥、物理范围错误
         */
        DataResult<MotorCurve> compile() {
            if (points.isPresent()) {
                if (power.isPresent() || torque.isPresent() || ratio.isPresent())
                    return DataResult.error(() -> "torque_curve excludes max_power, max_torque and red_line_power_ratio");
                return parsePoints(points.get(), true).flatMap(this::finish);
            }
            double p = power.orElse(0.0), t = torque.orElse(100.0);
            double end = red.orElse(10000.0), high = ratio.orElse(.8);
            if (!positive(p) || !positive(t) || !rpmInRange(end) || !(high >= 0 && high <= 1))
                return DataResult.error(() -> "require positive max_power, max_torque and red_line_rpm, red_line_power_ratio in [0,1]");
            double base = p / (t * RAD);
            if (!rpmInRange(base) || base > end * (1 + 1e-12))
                return DataResult.error(() -> "motor base rpm must be positive and at most red_line_rpm");
            var rows = new ArrayList<List<Double>>(3);
            rows.add(List.of(0.0, t));
            if (base * RAD < end * RAD) {
                rows.add(List.of(base, t));
                rows.add(List.of(end, high * p / (end * RAD)));
            } else {
                rows.add(List.of(end, t));
            }
            return finish(rows);
        }

        /** 加载线程核对红线和全域峰值。
         * @param rows 以零转速起始的有序电磁扭矩点表，rpm → N·m
         * @return 可用于供电预算和传动限矩的曲线，失败时指出无效字段
         */
        private DataResult<MotorCurve> finish(List<List<Double>> rows) {
            double last = rows.getLast().getFirst(), end = red.orElse(last);
            if (!rpmInRange(end) || end < last)
                return DataResult.error(() -> "red_line_rpm must cover torque_curve");
            MotorCurve curve = new MotorCurve(this, rows, end);
            if (!curve.valid()) return DataResult.error(() -> "motor requires finite torque and a positive power peak");
            return DataResult.success(curve);
        }
    }

    public static final MapCodec<MotorCurve> CODEC = Definition.CODEC.flatXmap(Definition::compile,
            curve -> DataResult.success(curve.definition));
    private final Definition definition;

    /** 加载线程创建电机曲线。
     * @param definition 型号输入
     * @param rows 已校验的电磁扭矩点表，rpm → N·m
     * @param end 红线转速，rpm
     */
    private MotorCurve(Definition definition, List<List<Double>> rows, double end) {
        super(rows, end);
        this.definition = definition;
    }

    /** 物理线程查询电磁扭矩幅值。超转时每增加红线的 10%，可用功率减半。
     * @param speed 有符号的转子角速度，rad/s
     * @return 满耐久满电门电磁扭矩，N·m，非有限转速返回零
     */
    public double torqueAt(double speed) {
        if (!Double.isFinite(speed)) return 0;
        double w = Math.abs(speed), red = redLineRpm * RAD;
        double limit = interpolate(w);
        return w <= red ? limit : limit * Math.pow(.5, (w - red) / (.1 * red));
    }
}
