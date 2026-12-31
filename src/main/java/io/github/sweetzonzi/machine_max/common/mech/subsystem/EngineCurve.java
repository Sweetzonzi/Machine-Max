package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 型号共享的满负荷净扭矩曲线。加载线程编译规格或扭矩点，物理线程无分配查询。
 * 两点之间功率随转速线性变化，扭矩为 a + b/ω，两个量的极值都落在节点上。
 */
public final class EngineCurve extends TorqueCurve {
    /** 超转比例每增加 4 个百分点，燃烧矩乘以 1/5。 */
    private static final double OVERSPEED_DECAY = 25 * Math.log(5);
    private static final Codec<List<Double>> PAIR = Codec.DOUBLE.listOf(2, 2);
    private static final Codec<List<Double>> RPM = Codec.either(Codec.DOUBLE, PAIR).xmap(
            v -> v.map(n -> List.of(n, n), List::copyOf),
            v -> v.getFirst().equals(v.getLast()) ? Either.left(v.getFirst()) : Either.right(v));

    /** 两种输入互斥。保留规格以便型号往返编码，显式点表保持作者给定的分段。 */
    private record Definition(double idle, Optional<Double> red, Optional<Double> power, Optional<Double> torque,
                              Optional<List<Double>> torqueRpm, Optional<List<Double>> powerRpm,
                              Optional<Double> idleRatio, Optional<Double> redRatio,
                              Optional<Map<String, Double>> points) {
        static final MapCodec<Definition> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                Codec.DOUBLE.optionalFieldOf("idle_rpm", 500.0).forGetter(Definition::idle),
                Codec.DOUBLE.optionalFieldOf("red_line_rpm").forGetter(Definition::red),
                Codec.DOUBLE.optionalFieldOf("max_power").forGetter(Definition::power),
                Codec.DOUBLE.optionalFieldOf("max_torque").forGetter(Definition::torque),
                RPM.optionalFieldOf("max_torque_rpm").forGetter(Definition::torqueRpm),
                RPM.optionalFieldOf("max_power_rpm").forGetter(Definition::powerRpm),
                Codec.DOUBLE.optionalFieldOf("idle_rpm_torque_ratio").forGetter(Definition::idleRatio),
                Codec.DOUBLE.optionalFieldOf("red_line_power_ratio").forGetter(Definition::redRatio),
                Codec.unboundedMap(Codec.STRING, Codec.DOUBLE).optionalFieldOf("torque_curve")
                        .forGetter(Definition::points)
        ).apply(i, Definition::new));

        /** 加载线程校验外部数据并选择唯一曲线来源。
         * @return 编译完成的型号曲线，失败时标明字段或转速键
         */
        DataResult<EngineCurve> compile() {
            if (!rpmInRange(idle)) return DataResult.error(() -> "idle_rpm must be a representable positive rpm");
            if (points.isPresent()) {
                if (power.isPresent() || torque.isPresent() || torqueRpm.isPresent() || powerRpm.isPresent()
                        || idleRatio.isPresent() || redRatio.isPresent())
                    return DataResult.error(() -> "torque_curve excludes peak and ratio fields");
                return parsePoints(points.get(), false).flatMap(rows -> {
                    double last = rows.getLast().getFirst(), end = red.orElse(last);
                    if (!rpmInRange(end) || end <= idle || last > end)
                        return DataResult.error(() -> "red_line_rpm must exceed idle_rpm and cover torque_curve");
                    return finish(rows, end);
                });
            }
            if (power.isEmpty() || torque.isEmpty() || torqueRpm.isEmpty() || powerRpm.isEmpty())
                return DataResult.error(() -> "specify torque_curve or max_torque, max_torque_rpm, max_power and max_power_rpm");
            double end = red.orElse(7500.0), t = torque.get(), p = power.get();
            double ta = torqueRpm.get().getFirst(), tb = torqueRpm.get().getLast();
            double pa = powerRpm.get().getFirst(), pb = powerRpm.get().getLast();
            double low = idleRatio.orElse(.5), high = redRatio.orElse(.9);
            if (!positive(t) || !positive(p) || !rpmInRange(end) || !Double.isFinite(t * end))
                return DataResult.error(() -> "max_torque, max_power and red_line_rpm must be positive and finite");
            if (!(idle < ta && ta <= tb && tb <= pa && pa <= pb && pb <= end))
                return DataResult.error(() -> "require idle_rpm < max_torque_rpm <= max_power_rpm <= red_line_rpm with ordered ranges");
            if (!(low > 0 && low <= 1 && high >= 0 && high <= 1))
                return DataResult.error(() -> "require 0 < idle_rpm_torque_ratio <= 1 and 0 <= red_line_power_ratio <= 1");
            double cross = p / (t * RAD);
            if (cross < tb * (1 - 1e-12) || cross > pa * (1 + 1e-12))
                return DataResult.error(() -> "max_power must be between " + (t * tb * RAD) + " and " + (t * pa * RAD) + " W");
            var rows = new ArrayList<List<Double>>();
            rows.add(List.of(idle, t * low));
            append(rows, ta, t, 0);
            if (tb > ta) rows.add(List.of(tb, t));
            if (pa > tb) append(rows, pa, p / (pa * RAD), 0);
            if (pb > pa) rows.add(List.of(pb, p / (pb * RAD)));
            if (end > pb) append(rows, end, p * high / (end * RAD), 0);
            return finish(rows, end);
        }

        /** 加载线程检查编译结果，避免极近的节点或异常输入向物理步传递非有限值。
         * @param rows 递增的转速与满开净矩点表
         * @param end 红线转速，rpm
         * @return 可查询的曲线或数值范围错误
         */
        private DataResult<EngineCurve> finish(List<List<Double>> rows, double end) {
            EngineCurve curve = new EngineCurve(this, rows, end);
            if (!curve.valid()) return DataResult.error(() -> "invalid torque_curve segment or peak");
            if (!positive(curve.torqueAt(idle * RAD)))
                return DataResult.error(() -> "torque_curve requires positive torque at idle_rpm");
            return DataResult.success(curve);
        }

        /** 加载线程计算规格曲线上非平台段的满开净矩。
         * @param n 怠速至红线间的转速，rpm
         * @return 净扭矩，N·m
         */
        double sample(double n) {
            double t = torque.get(), p = power.get();
            double ta = torqueRpm.get().getFirst(), tb = torqueRpm.get().getLast();
            if (n <= ta) {
                double u = (n - idle) / (ta - idle), v = idleRatio.orElse(.5);
                return t * (v + (1 - v) * u * (1 + u * (1 - u)));
            }
            double pa = powerRpm.get().getFirst(), pb = powerRpm.get().getLast();
            if (n < pa) {
                double u = (n - tb) / (pa - tb);
                double a = Math.max(0, p - t * tb * RAD) * (1 - u);
                double b = Math.max(0, t * pa * RAD - p) * u;
                return (p - (a > 0 ? a * (a / (a + b)) : 0)) / (n * RAD);
            }
            double u = (n - pb) / (red.orElse(7500.0) - pb);
            return p * (1 - (1 - redRatio.orElse(.9)) * u * u) / (n * RAD);
        }

        /** 加载线程按功率弦线的四分点和中点误差细分，峰值和平台端点始终保留。
         * @param rows 已按 rpm 递增排列的点表
         * @param n 右端点转速，rpm
         * @param t 右端点扭矩，N·m
         * @param depth 当前二分深度，最多 10 层
         */
        void append(List<List<Double>> rows, double n, double t, int depth) {
            double left = rows.getLast().getFirst(), mid = (left + n) * .5;
            if (depth < 10 && left < mid && mid < n) {
                double start = rows.getLast().getLast() * left;
                for (double u = .25; u < 1; u += .25) {
                    double at = left + (n - left) * u;
                    double diff = Math.abs(sample(at) - (start * (1 - u) + n * t * u) / at);
                    if (diff > torque.get() * .001 || diff * at * RAD > power.get() * .001) {
                        append(rows, mid, sample(mid), depth + 1);
                        append(rows, n, t, depth + 1);
                        return;
                    }
                }
            }
            rows.add(List.of(n, t));
        }
    }

    public static final MapCodec<EngineCurve> CODEC = Definition.CODEC.flatXmap(Definition::compile,
            curve -> DataResult.success(curve.definition));
    private final Definition definition;
    private final double redLineTorque;
    public final double idleRpm;

    /** 加载线程编译有序点表。数组仅由型号内部持有。
     * @param definition 已校验的内容包输入
     * @param rows 转速 rpm 与净矩 N·m，至少两点
     * @param end 红线转速，rpm
     */
    private EngineCurve(Definition definition, List<List<Double>> rows, double end) {
        super(rows, end);
        this.definition = definition;
        idleRpm = definition.idle;
        redLineTorque = torqueAt(end * RAD);
    }

    /**
     * 物理线程查询满耐久满开净矩。首点以下从静止线性起升，末点至红线保持末点功率。
     * @param speed 有符号角速度，rad/s
     * @return 净扭矩，N·m。反转、超红线或非有限转速返回零
     */
    public double torqueAt(double speed) {
        if (!(speed > 0 && speed <= Math.nextUp(redLineRpm * RAD))) return 0;
        return interpolate(speed);
    }

    /**
     * 物理线程按超转比例衰减满开燃烧矩。以红线处的燃烧矩为基准，轴端另扣实际轴速的内阻。
     * @param speed 大于红线的轴速，rad/s
     * @param redDrag 红线处受停转限制的内阻矩，N·m
     * @return 满耐久满开燃烧矩，N·m，随超转趋于零
     */
    double overspeedBurn(double speed, double redDrag) {
        double excess = speed / (redLineRpm * RAD) - 1;
        return (redLineTorque + redDrag) * Math.exp(-OVERSPEED_DECAY * excess);
    }

    /**
     * 物理线程计算红线以内允许运行时的曲轴净矩。调速器仅提供受怠速点能力限制的补油。
     * @param speed 有符号轴速，rad/s
     * @param opening 驾驶开度，0 到 1
     * @param drag 已受停转限制的有符号内阻矩，N·m
     * @param health 耐久引起的燃烧矩倍率，0 到 1
     * @param inertia 源轴转动惯量，kg·m²
     * @param dt 正的物理步长，秒
     * @return 有符号净扭矩，N·m
     */
    double netTorque(double speed, double opening, double drag, double health, double inertia, double dt) {
        double idle = idleRpm * RAD;
        double burn = speed > 0 ? opening * health * (torqueAt(speed) + drag) : 0;
        if (speed < idle * 1.05) {
            double request = drag + (idle - speed) * inertia / Math.max(.1, dt);
            double limit = health * (torqueAt(idle) + Math.max(0, drag));
            burn = Math.max(burn, Math.min(limit, request));
        }
        return burn - drag;
    }
}
