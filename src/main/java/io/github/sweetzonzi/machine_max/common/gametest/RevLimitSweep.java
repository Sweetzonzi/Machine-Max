package io.github.sweetzonzi.machine_max.common.gametest;

import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.SourceShaft;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.EngineSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITorqueProvider;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.EngineSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.EngineSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;

/** 仅供限转试验使用。红线以下使用随包净矩，红线上方按燃烧矩衰减并扣除实时内阻。 */
enum RevLimitSweep {
    K25(25), HARD(0), K5(5), K10(10), K20(20), K30(30), K40(40), K60(60), K100(100),
    RPM100(0), TARGET5(0);

    private static final double RAD = Math.PI / 30;
    private final double k;

    RevLimitSweep(double k) {
        this.k = k;
    }

    /**
     * 主线程或物理线程计算无量纲指数的系数。
     * @param model 随包发动机型号
     * @return 超额转速比例每增加 1 对应的负指数幅值，硬断油以正无穷表示
     */
    private double slope(EngineSubsystemStaticAttr model) {
        double red = model.curve.redLineRpm * RAD;
        return switch (this) {
            case HARD -> Double.POSITIVE_INFINITY;
            case RPM100 -> model.curve.redLineRpm / 100;
            case TARGET5 -> {
                double drag = ITorqueProvider.dragTorque(model.dampingFactors, 1.05 * red);
                yield Math.max(0, Math.log(redBurn(model) / drag) / .05);
            }
            default -> k * Math.log(5);
        };
    }

    /**
     * 主线程或物理线程计算红线处满耐久、满开度的燃烧矩。
     * @param model 发动机型号
     * @return 红线净矩与内阻之和，N·m
     */
    private static double redBurn(EngineSubsystemStaticAttr model) {
        double red = model.curve.redLineRpm * RAD;
        return model.curve.torqueAt(red) + ITorqueProvider.dragTorque(model.dampingFactors, red);
    }

    /**
     * 主线程生成只对本试验车辆生效的发动机。各型号保留相同的红线内曲线和控制输入。
     * @param hull 发动机安装部位
     * @param name 实例名
     * @param attr 动力和信号接线
     * @return 完成限转系数计算的实例
     */
    EngineSubsystem engine(SubPart hull, String name, EngineSubsystemAttr attr) {
        if (this == K25) return new EngineSubsystem(hull, name, attr);
        double rate = slope(attr.staticAttribute);
        double burn = redBurn(attr.staticAttribute);
        return new EngineSubsystem(hull, name, attr) {
            /**
             * 物理线程查询发动机净矩，驱动与选挡试算使用相同关系。
             * @param speed 轴速，rad/s
             * @param opening 油门，0 至 1
             * @param dt 物理步长，s
             * @param active 是否允许运行
             * @return 净矩，N·m
             */
            @Override
            public double torqueAt(double speed, double opening, double dt, boolean active) {
                if (!active || speed <= RED_LINE_SPEED) return super.torqueAt(speed, opening, dt, active);
                double drag = shaft.limitDrag(speed, getDampingTorque(speed), dt);
                if (RevLimitSweep.this == HARD) return -drag;
                double health = .3 + .7 * Math.sqrt(getDurability() / getMaxDurability());
                return opening * health * burn * Math.exp(-rate * (speed / RED_LINE_SPEED - 1)) - drag;
            }
        };
    }

    /**
     * 物理线程按独立转子动力学扫描加载成功的发动机。初速取红线，全油门恒外载，最后一秒统计波动。
     * @return 各型号的红线参数、空载和带载时序摘要，CSV 表
     */
    static String bench() {
        var csv = new StringBuilder("engine,mode,rpm,inertia,netRed,dragRed,rate,dt,load,peakPct,meanPct,spanPct,torqueSpanPct\n");
        MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.forEach((id, attr) -> {
            if (!(attr instanceof EngineSubsystemStaticAttr model)) return;
            double red = model.curve.redLineRpm * RAD;
            double net = model.curve.torqueAt(red);
            double burn = redBurn(model);
            if (!(net > 0 && burn > net)) return;
            for (var mode : values()) for (double dt : new double[]{.005, .010, .020}) {
                for (double load : new double[]{0, .5, .8, .9, .95}) {
                    var shaft = new SourceShaft(model.inertia, red);
                    double rate = mode.slope(model);
                    double peak = 0, lo = Double.POSITIVE_INFINITY, hi = 0, sum = 0;
                    double tMin = Double.POSITIVE_INFINITY, tMax = Double.NEGATIVE_INFINITY;
                    int second = (int) Math.round(1 / dt);
                    for (int i = 0; i < 8 * second; i++) {
                        double w = shaft.speed();
                        double torque;
                        if (w <= red) {
                            torque = model.curve.torqueAt(w);
                        } else {
                            double ratio = mode == HARD ? 0 : Math.exp(-rate * (w / red - 1));
                            torque = burn * ratio - shaft.limitDrag(ITorqueProvider.dragTorque(model.dampingFactors, w), dt);
                        }
                        shaft.advanceFree(torque - net * load, dt);
                        double after = shaft.speed();
                        if (!(after > model.curve.idleRpm * RAD * 1.05 && Double.isFinite(after)))
                            throw new IllegalStateException("限转试验超出高转速区间 " + id);
                        peak = Math.max(peak, after);
                        if (i < 7 * second) continue;
                        lo = Math.min(lo, after);
                        hi = Math.max(hi, after);
                        sum += after;
                        tMin = Math.min(tMin, torque);
                        tMax = Math.max(tMax, torque);
                    }
                    csv.append(id).append(',').append(mode).append(',').append(model.curve.redLineRpm)
                            .append(',').append(model.inertia).append(',').append(net).append(',').append(burn - net)
                            .append(',').append(mode == HARD ? 0 : rate).append(',').append(dt).append(',').append(load)
                            .append(',').append(100 * (peak / red - 1)).append(',').append(100 * (sum / second / red - 1))
                            .append(',').append(100 * (hi - lo) / red).append(',').append(100 * (tMax - tMin) / net).append('\n');
                }
            }
        });
        return csv.toString();
    }
}
